package jobapply.tools;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * 系统经 {@code browser_run_code_unsafe} 代发的固定页面脚本（C016；P-003 起脚本本身在 classpath 的 {@code browser/*.js}）：
 * 超时后的检查、填写前的只读检查、选下拉、设日期。模型不能调用 {@code browser_run_code_unsafe}，也给不了代码；Java 这里只负责
 * 加载脚本、把参数以 JSON 嵌进开头那一行 {@code const args = …;}（{@link #code}）。脚本返回结构化 JSON，给模型的话由
 * {@link PlaywrightMcpClient} 按状态码拼。
 * <p>
 * 每个脚本 = 开头的参数 + 共用的页面函数 {@link #DOM}（{@code page-dom.js}：找弹出层、选项、读输入框状态、日期面板、
 * 月份解析）+ 自己的步骤。点击都用 Playwright 的真实点击，只落在触发元素和弹出层里的选项 / 日期格上；不点按钮（确定、提交、
 * 下一步），不按回车，关弹出层最多按一次 Escape。脚本自己有 15 秒的时限，比 MCP 调用的超时短。
 */
final class PageScripts {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 共用的页面函数（{@code browser/page-dom.js}）。 */
    static final String DOM = load("page-dom.js");
    /** 动作超时之后的检查（只读，{@code browser/diagnose.js}）。 */
    static final String DIAGNOSE = load("diagnose.js");
    /** 填写之前的只读检查（{@code browser/inspect.js}）。 */
    static final String INSPECT = load("inspect.js");
    /** 选下拉（{@code browser/select.js}）。 */
    static final String SELECT = load("select.js");
    /** 设日期（{@code browser/date.js}）。 */
    static final String DATE = load("date.js");

    private PageScripts() {
    }

    /** 一段可以交给 {@code browser_run_code_unsafe} 的代码：参数只以 JSON 嵌进开头那一行。 */
    static String code(String steps, Map<String, Object> args) {
        return "async (page) => {\nconst args = " + JSON.writeValueAsString(args) + ";\n" + DOM + "\n" + steps + "\n}";
    }

    private static String load(String name) {
        String resource = "browser/" + name;
        try (InputStream in = PageScripts.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("打包里缺少页面脚本：" + resource);
            }
            return new String(in.readAllBytes(), UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("读取页面脚本失败：" + resource, e);
        }
    }
}
