package jobapply.persistence;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import jobapply.domain.AgentRun;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 一次性存储迁移（P-003 D）：把存量记录改成新格式，读的代码里不再留兜底分支。应用启动时跑（选好数据位置以后），
 * 幂等：只改还是旧格式的文件，跑第二次什么都不做。每个要改的文件先原样复制进
 * {@code storage/.migrations/<时间>/}（保持相对路径），再原子替换。
 * <ul>
 *   <li>投递段运行记录 {@code runs/<job>.json}：C019 之前只有 {@code plan} 的，改成 {@code state.steps}；结束时
 *       没有 {@code lastPage}、给用户的话里写着「页面显示已经投递了」的，补 {@code lastPage.showsSubmitted = true}。</li>
 *   <li>对话（投递段 {@code conversation}、Session 和后续段的 {@code transcript.jsonl}、Subagent 的 {@code turns}）：
 *       以回报 / 结束说明前缀开头、没有 {@code kind} 的 note 补 {@code kind}；没有 {@code status} 的工具结果按结果开头
 *       补状态（原来读的时候猜的那套规则，只在这里用一次）。</li>
 *   <li>填写报告：只有 {@code fill-report.md} 的，解析生成 {@code fill-report.json}（不改 Markdown，不用备份）。</li>
 * </ul>
 * 读不出来的单个文件记日志跳过，不挡启动。回收站（{@code .trash/}）里的不动。
 */
public final class StorageMigration {

    private static final Logger log = LoggerFactory.getLogger(StorageMigration.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** 原来按给用户的话判断「页面像已投递」时找的那句（{@code SubmitWords.SUBMITTED_NOTICE}）。 */
    private static final String SUBMITTED_NOTICE = "页面显示已经投递了。";

    private final StorageLayout layout;
    private final Clock clock;
    private Path backupDir;
    private final List<String> migrated = new ArrayList<>();

    public StorageMigration(StorageLayout layout, Clock clock) {
        this.layout = layout;
        this.clock = clock;
    }

    /** 跑一遍；返回改过（或新生成）的文件，相对 storage 根目录。 */
    public List<String> run() {
        for (Path file : children(layout.root().resolve("runs"), ".json")) {
            migrateJson(file, true);
        }
        for (String projectId : layout.projectIds()) {
            for (Path file : children(layout.subrunsDir(projectId), ".json")) {
                migrateJson(file, false);
            }
            for (String sessionId : layout.sessionIds(projectId)) {
                migrateTranscript(layout.transcript(projectId, sessionId));
            }
            for (String jobId : layout.jobIds(projectId)) {
                migrateTranscript(layout.followupTranscript(projectId, jobId));
                try {
                    Path json = FillReportWriter.migrate(layout, projectId, jobId);
                    if (json != null) {
                        migrated.add(layout.relative(json));
                    }
                } catch (RuntimeException e) {
                    log.warn("填写报告 {}/{} 读不出来，没有生成 JSON：{}", projectId, jobId, e.getMessage());
                }
            }
        }
        if (!migrated.isEmpty()) {
            log.info("存储迁移（P-003）改了 {} 个文件，原文件备份在 {}：{}", migrated.size(),
                    backupDir == null ? "（无）" : layout.relative(backupDir), migrated);
        }
        return List.copyOf(migrated);
    }

    // ---- 运行记录与 Subagent 记录（整份 JSON） ----

    private void migrateJson(Path file, boolean agentRun) {
        String text = AtomicFiles.read(file);
        ObjectNode root;
        try {
            if (!(JSON.readTree(text) instanceof ObjectNode node)) {
                return;
            }
            root = node;
        } catch (JacksonException e) {
            log.warn("{} 不是合法的 JSON，跳过迁移", layout.relative(file));
            return;
        }
        boolean changed = false;
        if (agentRun) {
            JsonNode state = root.get("state");
            if ((state == null || state.isNull()) && root.get("plan") != null && root.get("plan").isArray()) {
                root.putObject("state").set("steps", root.get("plan"));
                changed = true;
            }
            if (root.has("plan")) {
                root.remove("plan");
                changed = true;
            }
            JsonNode lastPage = root.get("lastPage");
            JsonNode message = root.get("message");
            if ((lastPage == null || lastPage.isNull()) && message != null && message.isString()
                    && message.asString().contains(SUBMITTED_NOTICE)) {
                ObjectNode page = root.putObject("lastPage");
                page.putNull("url");
                page.putNull("approved");
                page.put("showsSubmitted", true);
                changed = true;
            }
        }
        if (root.get(agentRun ? "conversation" : "turns") instanceof ArrayNode turns) {
            for (JsonNode turn : turns) {
                if (turn instanceof ObjectNode t) {
                    changed |= migrateTurn(t);
                }
            }
        }
        if (changed) {
            replace(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n");
        }
    }

    // ---- 对话 jsonl ----

    private void migrateTranscript(Path file) {
        if (!Files.exists(file)) {
            return;
        }
        String text = AtomicFiles.read(file);
        List<String> lines = new ArrayList<>();
        boolean changed = false;
        for (String line : text.lines().toList()) {
            String next = line;
            try {
                if (!line.isBlank() && JSON.readTree(line) instanceof ObjectNode turn && migrateTurn(turn)) {
                    next = JSON.writeValueAsString(turn);
                    changed = true;
                }
            } catch (JacksonException e) {
                // 读不出来的行原样留着（和迁移前一样）
            }
            lines.add(next);
        }
        if (changed) {
            replace(file, String.join("\n", lines) + (text.endsWith("\n") ? "\n" : ""));
        }
    }

    /** 一条对话：note 补 {@code kind}，工具结果补 {@code status}。返回有没有改。 */
    private static boolean migrateTurn(ObjectNode turn) {
        boolean changed = false;
        JsonNode role = turn.get("role");
        JsonNode text = turn.get("text");
        JsonNode kind = turn.get("kind");
        if (role != null && AgentRun.Turn.NOTE.equals(role.asString()) && (kind == null || kind.isNull())
                && text != null && text.isString()) {
            String value = text.asString();
            String next = value.startsWith(AgentRun.Turn.REPORT) ? AgentRun.Turn.REPORT_KIND
                    : value.startsWith(AgentRun.Turn.STATUS) ? AgentRun.Turn.STATUS_KIND : null;
            if (next != null) {
                turn.put("kind", next);
                changed = true;
            }
        }
        if (turn.get("results") instanceof ArrayNode results) {
            for (JsonNode item : results) {
                if (item instanceof ObjectNode result && (result.get("status") == null || result.get("status").isNull())) {
                    JsonNode body = result.get("text");
                    result.put("status", statusOf(body == null || body.isNull() ? null : body.asString()));
                    changed = true;
                }
            }
        }
        return changed;
    }

    /** 原来读旧记录时按结果开头猜状态的规则（迁移后读的代码里不再有）。 */
    static String statusOf(String text) {
        String head = text == null ? "" : text.strip();
        if (head.startsWith("被拒绝") || head.startsWith("没有点") || head.startsWith("没有执行")) {
            return AgentRun.ToolResult.REJECTED;
        }
        return head.startsWith("失败") || head.startsWith("没有开始") ? AgentRun.ToolResult.FAILED
                : AgentRun.ToolResult.DONE;
    }

    // ---- 备份与写回 ----

    private void replace(Path file, String content) {
        backup(file);
        AtomicFiles.write(file, content);
        migrated.add(layout.relative(file));
    }

    private void backup(Path file) {
        if (backupDir == null) {
            String stamp = LocalDateTime.now(clock).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            backupDir = layout.root().resolve(".migrations").resolve("p003-" + stamp);
        }
        Path target = backupDir.resolve(layout.relative(file));
        try {
            Files.createDirectories(target.getParent());
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException e) {
            throw new UncheckedIOException("迁移前备份失败：" + layout.relative(file), e);
        }
    }

    private static List<Path> children(Path dir, String suffix) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().endsWith(suffix)).sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("读不了目录：" + dir, e);
        }
    }
}
