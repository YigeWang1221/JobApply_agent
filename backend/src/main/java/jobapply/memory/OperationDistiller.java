package jobapply.memory;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import jobapply.domain.AgentRun;
import jobapply.persistence.JobThreadStore;
import jobapply.persistence.RunLog;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.StorageWrites;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 操作经验蒸馏（P-006 T04）：把投递日志里「高摩擦但最终解决」的控件片段（{@link OperationTrails}）交给现有模型，提炼成
 * 脱敏的<b>操作经验卡</b>（页面 / 控件特征、目标、踩坑现象、验证有效的打法），追加到
 * {@code review/operations/<site>.md}，由 {@link ExperienceIndex} 作为独立类型 {@code operation} 建索引。
 * <p>
 * 什么时候做：启动后在后台对一遍，之后每次填写报告写完（一次投递段收尾时）过一会儿再对一遍。只看运行记录变了、且不在跑的
 * 工作台；做过的片段记在 {@link StorageLayout#operationLedger()}，卡片里也带着片段编号，不会重复蒸馏。一个工作台一次
 * 调用模型（最多 {@link #PER_JOB} 段）。没配置模型时跳过，下次再试。
 * <p>
 * 交给模型和写进卡片的文字都过 {@link OperationTrails.Redaction}；卡片里没有截图、Base64、填写的值和 C 级明文。
 */
public final class OperationDistiller implements AutoCloseable {

    /** 一个工作台一次最多蒸馏几段（按卡壳次数挑最多的）。 */
    static final int PER_JOB = 5;
    private static final int FIELD_CHARS = 240;
    private static final Logger log = LoggerFactory.getLogger(OperationDistiller.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern EPISODE = Pattern.compile("<!-- episode: (\\S+) -->");
    private static final Pattern SITE = Pattern.compile("[a-z0-9.-]{1,100}");

    static final String SYSTEM_PROMPT = """
            你在整理一个求职投递 Agent 的操作经验。下面每个「片段」是它在招聘网站上操作某个控件时连续踩坑、最后换了打法成功的过程\
            （工具名、元素描述、结果第一行；填写的值已经去掉）。为每个片段写一张简短的操作经验卡，给以后遇到同类页面 / 控件时参考：
            - title：一句话标题，写控件和坑，例如「城市级联下拉 · 选项列表不弹出」；
            - page：站点 / 页面特征（招聘系统、页面或表单模块），不写公司里的个人信息；
            - control：控件特征（类型、外观、行为）；
            - goal：当时要完成什么；
            - pitfall：踩坑现象（哪种做法没反应 / 报什么错 / 连续几次）；
            - approach：最后验证有效的打法，写成可参考的做法，不写成必须遵守的规则。
            严禁写入任何个人信息、填写的值、账号、联系方式、{KEY} 占位符背后的内容；看到 {...} 或 [已省略] 只当作「某个值」。
            如果片段只是网络超时、偶发错误、没有换打法，或者和「已有经验」里的标题说的是同一件事，useful 写 false（其余字段可留空）。
            按片段编号逐个返回，episode 填片段编号。""";

    static final String SCHEMA = """
            {"type":"object","additionalProperties":false,"required":["cards"],
             "properties":{"cards":{"type":"array","items":{"type":"object","additionalProperties":false,
               "required":["episode","useful","title","page","control","goal","pitfall","approach"],
               "properties":{"episode":{"type":"string"},"useful":{"type":"boolean"},"title":{"type":"string"},
                 "page":{"type":"string"},"control":{"type":"string"},"goal":{"type":"string"},
                 "pitfall":{"type":"string"},"approach":{"type":"string"}}}}}}""";

    /** {@code cache/rag/operations.json}：每个工作台上次看过的运行文件指纹，和做过的片段编号。 */
    private record Ledger(Map<String, String> jobs, Set<String> episodes) {

        Ledger {
            jobs = jobs == null ? new HashMap<>() : new HashMap<>(jobs);
            episodes = episodes == null ? new HashSet<>() : new HashSet<>(episodes);
        }
    }

    private final StorageLayout layout;
    private final Clock clock;
    private final Supplier<Optional<ChatModel>> model;
    private final ExperienceIndex index;
    private final JobThreadStore runs;
    private final RunLog runLog;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "operation-distill");
        thread.setDaemon(true);
        return thread;
    });
    private AutoCloseable listening;

    /**
     * @param model 用哪个模型蒸馏（辅助模型，没有时主模型）；没配置时为空，这次跳过
     * @param index 写完卡片后通知它更新索引；为 null 时不通知（检索前它自己也会对一遍）
     */
    public OperationDistiller(StorageLayout layout, Clock clock, Supplier<Optional<ChatModel>> model,
                              ExperienceIndex index) {
        this.layout = layout;
        this.clock = clock;
        this.model = model;
        this.index = index;
        this.runs = new JobThreadStore(layout, clock);
        this.runLog = new RunLog(layout, clock);
    }

    /** 启动后过一分钟对一遍；之后每次填写报告写完再排一次（连续写入合成一次）。不阻塞调用方。 */
    public void start() {
        listening = StorageWrites.listen(file -> {
            if (file.getFileName() != null && file.getFileName().toString().equals("fill-report.md")
                    && file.toAbsolutePath().normalize().startsWith(layout.root())) {
                request(120);
            }
        });
        request(60);
    }

    private void request(long delaySeconds) {
        if (pending.compareAndSet(false, true)) {
            worker.schedule(() -> {
                pending.set(false);
                try {
                    distillAll();
                } catch (RuntimeException e) {
                    log.warn("操作经验蒸馏：这一遍没做完（{}）", e.getClass().getSimpleName());
                }
            }, delaySeconds, TimeUnit.SECONDS);
        }
    }

    /** 对一遍所有工作台；返回这次新写了几张卡。 */
    int distillAll() {
        Ledger ledger = loadLedger();
        Set<String> done = new HashSet<>(ledger.episodes());
        done.addAll(writtenEpisodes());
        int written = 0;
        for (Path project : dirs(layout.projectsDir())) {
            String projectId = project.getFileName().toString();
            for (Path job : dirs(project.resolve("jobs"))) {
                String jobId = job.getFileName().toString();
                try {
                    written += distillJob(projectId, jobId, ledger, done);
                } catch (StructuredCall.StepFailed e) {
                    log.warn("操作经验蒸馏：{} 没做成（{}）", jobId, e.getMessage());
                } catch (NoModel e) {
                    saveLedger(ledger);
                    return written;
                } catch (RuntimeException e) {
                    log.warn("操作经验蒸馏：跳过 {}（{}）", jobId, e.getClass().getSimpleName());
                }
            }
        }
        saveLedger(ledger);
        if (written > 0 && index != null) {
            index.requestSync();
        }
        return written;
    }

    private static final class NoModel extends RuntimeException {
    }

    private int distillJob(String projectId, String jobId, Ledger ledger, Set<String> done) {
        Path runFile = layout.agentRun(jobId);
        Path logFile = runLog.path(projectId, jobId);
        if (!Files.isRegularFile(runFile) || !Files.isRegularFile(logFile)) {
            return 0;
        }
        String fingerprint = fingerprint(runFile) + "/" + fingerprint(logFile);
        if (fingerprint.equals(ledger.jobs().get(jobId))) {
            return 0;
        }
        AgentRun run = runs.findRun(jobId).orElse(null);
        if (run == null || AgentRun.RUNNING.equals(run.status())) {
            return 0;
        }
        List<OperationTrails.Episode> episodes = OperationTrails.episodes(run, runLog.read(projectId, jobId)).stream()
                .filter(e -> !done.contains(e.id())).limit(PER_JOB).toList();
        if (episodes.isEmpty()) {
            ledger.jobs().put(jobId, fingerprint);
            return 0;
        }
        ChatModel chat;
        try {
            chat = model.get().orElseThrow(NoModel::new);
        } catch (NoModel e) {
            throw e;
        } catch (RuntimeException e) {
            // 模型没配好（提供方不在、Key 没设）：这一遍不做，下次再试
            throw new NoModel();
        }
        OperationTrails.Redaction redaction = OperationTrails.Redaction.of(layout, clock, projectId);
        StringBuilder user = new StringBuilder();
        Set<String> sites = new HashSet<>();
        for (OperationTrails.Episode episode : episodes) {
            user.append(redaction.apply(OperationTrails.describe(episode))).append('\n');
            sites.add(episode.site());
        }
        List<String> known = new ArrayList<>();
        sites.forEach(site -> known.addAll(titles(site)));
        if (!known.isEmpty()) {
            user.append("已有经验（标题）：\n");
            known.stream().limit(40).forEach(title -> user.append("- ").append(title).append('\n'));
        }
        JsonNode json = StructuredCall.call(chat, "操作经验蒸馏", SYSTEM_PROMPT, user.toString(), SCHEMA).json();
        Map<String, OperationTrails.Episode> byId = new LinkedHashMap<>();
        episodes.forEach(e -> byId.put(e.id(), e));
        int written = 0;
        for (JsonNode card : json.path("cards")) {
            OperationTrails.Episode episode = byId.get(card.path("episode").asString(""));
            if (episode == null || !card.path("useful").asBoolean(false)) {
                continue;
            }
            Map<String, String> fields = new LinkedHashMap<>();
            for (String key : List.of("title", "page", "control", "goal", "pitfall", "approach")) {
                fields.put(key, clean(redaction.apply(card.path(key).asString(""))));
            }
            if (fields.values().stream().anyMatch(String::isBlank)) {
                continue;
            }
            append(episode, fields);
            written++;
        }
        episodes.forEach(e -> {
            ledger.episodes().add(e.id());
            done.add(e.id());
        });
        ledger.jobs().put(jobId, fingerprint);
        return written;
    }

    /** 追加一张卡；文件不在时先写标题。 */
    private void append(OperationTrails.Episode episode, Map<String, String> card) {
        String site = SITE.matcher(episode.site()).matches() ? episode.site() : "unknown";
        Path file = layout.reviewOperationsDir().resolve(site + ".md");
        String old = read(file);
        StringBuilder out = new StringBuilder(old.isEmpty()
                ? "# 操作经验 · " + site + "\n> 生成文件：从投递日志蒸馏的脱敏操作经验（P-006 T04），是参考不是规则，可直接修改或删除。\n"
                : old.endsWith("\n") ? old : old + "\n");
        out.append("\n## ").append(card.get("title")).append('\n')
                .append("<!-- episode: ").append(episode.id()).append(" -->\n")
                .append("- 站点 / 页面：").append(episode.host() == null ? "" : episode.host() + " · ")
                .append(card.get("page")).append('\n')
                .append("- 控件：").append(card.get("control")).append('\n')
                .append("- 目标：").append(card.get("goal")).append('\n')
                .append("- 踩坑：").append(card.get("pitfall")).append('\n')
                .append("- 有效打法：").append(card.get("approach")).append('\n')
                .append("- 记录于：").append(LocalDate.now(clock)).append('\n');
        write(file, out.toString());
    }

    /** 这个站点已有卡片的标题（给模型去重用）。 */
    private List<String> titles(String site) {
        if (!SITE.matcher(site).matches()) {
            return List.of();
        }
        return read(layout.reviewOperationsDir().resolve(site + ".md")).lines()
                .filter(line -> line.startsWith("## ")).map(line -> line.substring(3).strip()).toList();
    }

    /** 已经写进卡片的片段编号（清单被删时靠它去重）。 */
    private Set<String> writtenEpisodes() {
        Set<String> out = new HashSet<>();
        for (Path file : files(layout.reviewOperationsDir())) {
            Matcher matcher = EPISODE.matcher(read(file));
            while (matcher.find()) {
                out.add(matcher.group(1));
            }
        }
        return out;
    }

    private static String clean(String text) {
        String line = text.replace('\n', ' ').replace("<!--", "").replace("-->", "").strip();
        return line.length() > FIELD_CHARS ? line.substring(0, FIELD_CHARS) + "…" : line;
    }

    private Ledger loadLedger() {
        Path file = layout.operationLedger();
        if (!Files.isRegularFile(file)) {
            return new Ledger(null, null);
        }
        try {
            return JSON.readValue(file.toFile(), new TypeReference<Ledger>() {
            });
        } catch (RuntimeException e) {
            return new Ledger(null, null);
        }
    }

    private void saveLedger(Ledger ledger) {
        write(layout.operationLedger(), JSON.writeValueAsString(ledger));
    }

    private static String fingerprint(Path file) {
        try {
            return Files.size(file) + ":" + Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return "";
        }
    }

    private static String read(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file, UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** 先写临时文件再替换。 */
    private static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), ".op", ".tmp");
            try {
                Files.writeString(temp, text, UTF_8);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("写操作经验失败：" + file.getFileName(), e);
        }
    }

    private static List<Path> dirs(Path dir) {
        return list(dir, true);
    }

    private static List<Path> files(Path dir) {
        return list(dir, false).stream().filter(f -> f.getFileName().toString().endsWith(".md")).toList();
    }

    private static List<Path> list(Path dir, boolean directories) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(dir)) {
            return children.filter(p -> directories ? Files.isDirectory(p) : Files.isRegularFile(p))
                    .filter(p -> !p.getFileName().toString().startsWith(".")).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
        if (listening != null) {
            try {
                listening.close();
            } catch (Exception e) {
                // 只是移除监听
            }
        }
    }
}
