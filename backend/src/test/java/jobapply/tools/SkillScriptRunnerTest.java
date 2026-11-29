package jobapply.tools;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jobapply.domain.AgentRun;
import jobapply.harness.context.SkillCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** P-002 {@code run_skill_script}：子进程环境不含密钥、只能执行目标 skill 的 scripts/、超时能中止。 */
class SkillScriptRunnerTest {

    @TempDir
    Path root;

    private final SkillScriptRunner runner = new SkillScriptRunner();

    @Test
    void childEnvironmentIsBuiltFromScratch() throws IOException {
        Path skill = skill("env-dump", "env.sh", "#!/bin/sh\n/usr/bin/env\n");

        SkillScriptRunner.Result result = runner.run(skill, "env.sh", List.of(), Duration.ofSeconds(20), () -> false);

        assertThat(result.exitCode()).isZero();
        Set<String> names = new HashSet<>();
        for (String line : result.output().split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                names.add(line.substring(0, eq));
            }
        }
        // sh 自己会补 PWD / SHLVL / _，macOS 会补 __CF_USER_TEXT_ENCODING；其余只能是显式放进去的几个
        Set<String> allowed = new HashSet<>(SkillScriptRunner.ENV_NAMES);
        allowed.addAll(List.of("PWD", "OLDPWD", "SHLVL", "_", "__CF_USER_TEXT_ENCODING"));
        assertThat(allowed).containsAll(names);
        assertThat(names).noneMatch(name -> name.matches("(?i).*(KEY|TOKEN|SECRET|PASSWORD|CREDENTIAL).*"));
        // JVM 自己的环境变量（除了显式构造的名字）一个都没带进去
        for (Map.Entry<String, String> parent : System.getenv().entrySet()) {
            if (!allowed.contains(parent.getKey())) {
                assertThat(result.output()).doesNotContain(parent.getKey() + "=");
            }
        }
        assertThat(runner.cleanEnvironment(skill).keySet()).containsExactlyElementsOf(SkillScriptRunner.ENV_NAMES);
    }

    @Test
    void onlyFilesInsideTheSkillsScriptsFolderRun() throws IOException {
        Path skill = skill("a-skill", "ok.sh", "#!/bin/sh\necho hi\n");
        Path other = skill("b-skill", "other.sh", "#!/bin/sh\necho other\n");
        Files.createSymbolicLink(skill.resolve("scripts/link.sh"), other.resolve("scripts/other.sh"));

        assertThat(runner.run(skill, "scripts/ok.sh", List.of(), null, () -> false).output()).contains("hi");
        for (String bad : List.of("../SKILL.md", "../../b-skill/scripts/other.sh", "/bin/echo", "link.sh",
                "missing.sh")) {
            assertThatThrownBy(() -> runner.run(skill, bad, List.of(), null, () -> false))
                    .as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void disabledSkillCannotRunThroughTheTool() throws IOException {
        skill("a-skill", "ok.sh", "#!/bin/sh\necho hi\n");
        Files.writeString(root.resolve("a-skill").resolve(SkillCatalog.DISABLED_MARKER), "", UTF_8);
        SkillCatalog catalog = SkillCatalog.scan(root, 8_000);

        ToolOutcome outcome = SkillScriptTools.run(input("{\"skill\":\"a-skill\",\"script\":\"ok.sh\"}"), catalog,
                runner, () -> false);

        assertThat(outcome.result().status()).isEqualTo(AgentRun.ToolResult.FAILED);
        assertThat(outcome.result().text()).contains("已停用");
    }

    @Test
    void timeoutKillsTheScript() throws IOException {
        Path skill = skill("slow", "sleep.sh", "#!/bin/sh\necho start\nsleep 30\necho never\n");

        SkillScriptRunner.Result result = runner.run(skill, "sleep.sh", List.of(), Duration.ofSeconds(1),
                () -> false);

        assertThat(result.timedOut()).isTrue();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.millis()).isLessThan(10_000);
        assertThat(result.output()).contains("start").doesNotContain("never");
    }

    @Test
    void stopAbortsTheScript() throws IOException {
        Path skill = skill("slow", "sleep.sh", "#!/bin/sh\nsleep 30\n");
        long started = System.currentTimeMillis();

        SkillScriptRunner.Result result = runner.run(skill, "sleep.sh", List.of(), Duration.ofSeconds(60),
                () -> System.currentTimeMillis() - started > 300);

        assertThat(result.stopped()).isTrue();
        assertThat(result.millis()).isLessThan(10_000);
    }

    private Path skill(String name, String script, String content) throws IOException {
        Path dir = root.resolve(name);
        Files.createDirectories(dir.resolve("scripts"));
        Files.writeString(dir.resolve("SKILL.md"), "---\nname: " + name + "\ndescription: 测试\n---\n正文\n", UTF_8);
        Files.writeString(dir.resolve("scripts").resolve(script), content, UTF_8);
        return dir;
    }

    private static ToolInput input(String json) {
        return new ToolInput(new AgentRun.ToolCall("call-1", SkillScriptTools.RUN_SKILL_SCRIPT, json));
    }
}
