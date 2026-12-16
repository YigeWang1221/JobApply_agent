package jobapply.tools;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * 执行一个 skill 自带的 {@code scripts/} 里的脚本（P-002 第 4 组 Step 2，{@code run_skill_script} 的执行部分）。
 * <ul>
 *   <li>只执行 skill 目录下 {@code scripts/} 里的普通文件（解析符号链接后仍要在里面），工作目录是 skill 目录</li>
 *   <li>子进程的环境变量从空开始显式构造：只有 {@code PATH}、{@code HOME}、{@code USER}、{@code LANG}、{@code TMPDIR}、
 *       {@code PYTHONIOENCODING} 和 {@code SKILL_DIR}，不继承 JVM 的任何环境变量，所以 {@code .env} /
 *       {@code personal.env} 里的值和 API Key 类变量都带不进去（dev-limit.md「密钥与 C 级明文不外泄」）</li>
 *   <li>超时或调用方要求停止时连同子孙进程一起强制结束；stdout 和 stderr 合在一起，超过上限截断并注明</li>
 *   <li>stdin 立刻关闭，脚本不能等输入</li>
 * </ul>
 * 解释器按扩展名选：{@code .py} → {@code python3}，{@code .sh} → {@code bash}，{@code .js/.mjs/.cjs} → {@code node}，
 * 其它文件要有可执行权限，直接执行（靠 shebang）。解释器在构造出来的 {@code PATH} 里找。
 */
public final class SkillScriptRunner {

    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
    public static final Duration MAX_TIMEOUT = Duration.ofSeconds(300);
    /** 交回模型的输出最多多少个字符。 */
    public static final int OUTPUT_LIMIT = 12_000;
    /** 子进程环境变量的全部名字。 */
    static final List<String> ENV_NAMES = List.of("PATH", "HOME", "USER", "LANG", "TMPDIR", "PYTHONIOENCODING",
            "SKILL_DIR");

    private static final List<String> SYSTEM_PATH = List.of("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/bin",
            "/usr/sbin", "/sbin");
    /** 读输出时最多留多少字节（其余照样读掉，免得子进程写满管道卡住）。 */
    private static final int BYTE_LIMIT = OUTPUT_LIMIT * 4;

    /**
     * 一次执行的结果。
     *
     * @param exitCode 退出码；超时 / 中止时为 -1
     * @param output   合并后的输出（已截断时末尾带说明）
     * @param timedOut 超时被结束
     * @param stopped  调用方要求停止被结束
     */
    public record Result(int exitCode, String output, boolean truncated, boolean timedOut, boolean stopped,
                         long millis) {
    }

    private final List<String> path;

    public SkillScriptRunner() {
        this(defaultPath());
    }

    SkillScriptRunner(List<String> path) {
        this.path = List.copyOf(path);
    }

    /**
     * 执行 {@code skillDir/scripts/<script>}。
     *
     * @param stop 每 100ms 查一次，返回 true 时结束子进程
     * @throws IllegalArgumentException 脚本不在 {@code scripts/} 里、不存在、或者找不到解释器
     */
    public Result run(Path skillDir, String script, List<String> args, Duration timeout, BooleanSupplier stop) {
        Path file = resolve(skillDir, script);
        List<String> command = new ArrayList<>(command(file));
        command.addAll(args);
        Duration limit = timeout == null || timeout.isZero() || timeout.isNegative() ? DEFAULT_TIMEOUT
                : timeout.compareTo(MAX_TIMEOUT) > 0 ? MAX_TIMEOUT : timeout;
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(skillDir.toFile())
                .redirectErrorStream(true);
        builder.environment().clear();
        builder.environment().putAll(cleanEnvironment(skillDir));
        long started = System.nanoTime();
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IllegalArgumentException("脚本启动失败：" + e.getMessage(), e);
        }
        try {
            process.getOutputStream().close();
        } catch (IOException e) {
            // stdin 关不掉不影响执行
        }
        Capture capture = new Capture(process.getInputStream());
        Thread reader = Thread.ofVirtual().start(capture);
        boolean timedOut = false;
        boolean stopped = false;
        long deadline = started + limit.toNanos();
        try {
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                if (stop != null && stop.getAsBoolean()) {
                    stopped = true;
                    break;
                }
                if (System.nanoTime() >= deadline) {
                    timedOut = true;
                    break;
                }
            }
        } catch (InterruptedException e) {
            stopped = true;
            Thread.currentThread().interrupt();
        }
        if (timedOut || stopped) {
            kill(process);
        }
        try {
            reader.join(Duration.ofSeconds(2));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        String text = capture.text();
        boolean truncated = capture.overflow || text.length() > OUTPUT_LIMIT;
        if (text.length() > OUTPUT_LIMIT) {
            text = text.substring(0, OUTPUT_LIMIT);
        }
        if (truncated) {
            text += "\n\n（输出超过 " + OUTPUT_LIMIT + " 个字符，后面的已截断。）";
        }
        int exit = timedOut || stopped ? -1 : process.exitValue();
        return new Result(exit, text, truncated, timedOut, stopped, millis);
    }

    /**
     * 子进程的环境变量：从空开始，只放 {@link #ENV_NAMES} 这几个，值都不取自 JVM 的环境变量（{@code HOME}、{@code USER}、
     * {@code TMPDIR} 取 JVM 系统属性）。
     */
    Map<String, String> cleanEnvironment(Path skillDir) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PATH", String.join(File.pathSeparator, path));
        env.put("HOME", System.getProperty("user.home"));
        env.put("USER", System.getProperty("user.name"));
        env.put("LANG", "en_US.UTF-8");
        env.put("TMPDIR", System.getProperty("java.io.tmpdir"));
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("SKILL_DIR", skillDir.toAbsolutePath().normalize().toString());
        return env;
    }

    /** {@code skillDir/scripts/} 里的这个文件；越出 {@code scripts/}（包括符号链接指出去）时抛出。 */
    static Path resolve(Path skillDir, String script) {
        if (script == null || script.isBlank()) {
            throw new IllegalArgumentException("要写 script（scripts/ 里的文件名，例如 extract.py）");
        }
        String relative = script.strip().replace('\\', '/');
        if (relative.startsWith("scripts/")) {
            relative = relative.substring("scripts/".length());
        }
        Path scripts = skillDir.toAbsolutePath().normalize().resolve("scripts");
        Path file = scripts.resolve(relative).normalize();
        if (!file.startsWith(scripts) || file.equals(scripts)) {
            throw new IllegalArgumentException("只能执行这个 skill 的 scripts/ 里的文件：" + script);
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("scripts/ 里没有这个文件：" + relative);
        }
        try {
            if (!file.toRealPath().startsWith(scripts.toRealPath())) {
                throw new IllegalArgumentException("只能执行这个 skill 的 scripts/ 里的文件：" + script);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("读不了脚本：" + relative, e);
        }
        return file;
    }

    /** 按扩展名选解释器；没有合适的就直接执行（要有可执行权限）。 */
    List<String> command(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String interpreter = name.endsWith(".py") ? "python3"
                : name.endsWith(".sh") ? "bash"
                : name.endsWith(".js") || name.endsWith(".mjs") || name.endsWith(".cjs") ? "node"
                : null;
        if (interpreter == null) {
            if (!Files.isExecutable(file)) {
                throw new IllegalArgumentException("不认识这种脚本，也没有可执行权限：" + file.getFileName()
                        + "（支持 .py / .sh / .js / .mjs / .cjs，或带 shebang 的可执行文件）");
            }
            return List.of(file.toString());
        }
        return List.of(find(interpreter), file.toString());
    }

    /** 在构造出来的 {@code PATH} 里找解释器（不用 JVM 自己的 PATH）。 */
    private String find(String program) {
        String executable = File.separatorChar == '\\' ? program + ".exe" : program;
        for (String dir : path) {
            Path candidate = Path.of(dir, executable);
            if (Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        throw new IllegalArgumentException("本机找不到 " + program + "（在 " + String.join(File.pathSeparator, path) + " 里找过）");
    }

    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 系统目录，加上 App 自带的 node（{@code JOBAPPLY_RESOURCES/node}，只取路径，不传给子进程别的变量）。 */
    private static List<String> defaultPath() {
        List<String> dirs = new ArrayList<>();
        String resources = System.getProperty("JOBAPPLY_RESOURCES", System.getenv("JOBAPPLY_RESOURCES"));
        if (resources != null && !resources.isBlank()) {
            dirs.add(Path.of(resources, "node").toString());
        }
        dirs.addAll(SYSTEM_PATH);
        return dirs;
    }

    /** 读子进程输出：留前 {@link #BYTE_LIMIT} 个字节，其余读掉丢弃。 */
    private static final class Capture implements Runnable {

        private final InputStream in;
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private volatile boolean overflow;

        Capture(InputStream in) {
            this.in = in;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[8192];
            try (in) {
                for (int n; (n = in.read(buffer)) != -1; ) {
                    synchronized (kept) {
                        int room = BYTE_LIMIT - kept.size();
                        if (room > 0) {
                            kept.write(buffer, 0, Math.min(room, n));
                        }
                        if (n > room) {
                            overflow = true;
                        }
                    }
                }
            } catch (IOException e) {
                // 子进程被结束时管道断开，已经读到的照样交回
            }
        }

        String text() {
            synchronized (kept) {
                return kept.toString(UTF_8);
            }
        }
    }
}
