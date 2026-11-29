package jobapply.tools;

import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import jobapply.harness.context.SkillCatalog;
import jobapply.harness.runtime.RunControl;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * {@code run_skill_script}（P-002 第 4 组 Step 2）：执行一个已启用 skill 自带的 {@code scripts/} 里的脚本，
 * 输出交回模型。执行细节（干净环境变量、超时 / 停止、输出截断）在 {@link SkillScriptRunner}。
 * 只认 {@link SkillCatalog#skills()} 里的（已停用、读不出来的 skill 不能执行）。
 */
public final class SkillScriptTools {

    public static final String RUN_SKILL_SCRIPT = "run_skill_script";

    static final ToolDefinition DEFINITION = Tool.definition(RUN_SKILL_SCRIPT,
            "Run a script bundled in a skill's scripts/ folder (after read_skill tells you to). The script runs "
                    + "locally with the skill folder as working directory, no environment secrets, stdin closed; "
                    + "stdout and stderr come back (truncated if long). Only files inside scripts/ of an enabled "
                    + "skill can run. .py runs with python3, .sh with bash, .js/.mjs/.cjs with node.",
            """
            {"type":"object","properties":{\
            "skill":{"type":"string","description":"Skill name from the catalog"},\
            "script":{"type":"string","description":"File inside the skill's scripts/ folder, e.g. extract.py"},\
            "args":{"type":"array","items":{"type":"string"},"description":"Command-line arguments"},\
            "timeout_seconds":{"type":"integer","description":"Default 60, max 300"}},\
            "required":["skill","script"]}""");

    private SkillScriptTools() {
    }

    /** 工具集 {@code skill-scripts}。 */
    public static List<Tool> create(RunContext ctx) {
        SkillScriptRunner runner = new SkillScriptRunner();
        return List.of(Tool.of(DEFINITION, input -> run(input, ControlTools.catalog(ctx), runner, stop(ctx))));
    }

    static ToolOutcome run(ToolInput input, SkillCatalog catalog, SkillScriptRunner runner, BooleanSupplier stop) {
        String name = input.text("skill");
        SkillCatalog.Skill skill = name == null ? null : catalog.find(name).orElse(null);
        if (skill == null) {
            boolean disabled = name != null && catalog.disabled().stream().anyMatch(s -> s.name().equals(name));
            return ToolOutcome.failed(input.call(), "失败：" + (disabled ? "skill 已停用：" + name
                    : "没有这个 skill：" + name));
        }
        Object seconds = input.args().get("timeout_seconds");
        Duration timeout = seconds instanceof Number number ? Duration.ofSeconds(number.longValue()) : null;
        SkillScriptRunner.Result result;
        try {
            result = runner.run(catalog.directory(skill), input.text("script"), input.strings("args"), timeout, stop);
        } catch (IllegalArgumentException e) {
            return ToolOutcome.failed(input.call(), "失败：" + e.getMessage());
        }
        String head = result.timedOut() ? "超时，已中止（" + result.millis() / 1000 + " 秒）"
                : result.stopped() ? "用户要求停止，已中止"
                : "退出码 " + result.exitCode() + "（" + result.millis() + " ms）";
        String text = head + "\n\n" + (result.output().isBlank() ? "（没有输出）" : result.output());
        return result.exitCode() == 0 ? ToolOutcome.done(input.call(), text) : ToolOutcome.failed(input.call(), text);
    }

    /** 这次运行的停止开关（{@code BaseAgent} 放进上下文）；没有时永不停止，靠超时。 */
    private static BooleanSupplier stop(RunContext ctx) {
        return ctx.has(RunControl.class) ? ctx.slot(RunControl.class).stop() : () -> false;
    }
}
