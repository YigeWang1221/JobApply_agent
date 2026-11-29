package jobapply.harness.context;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.Trash;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** P-002 外部 skill 导入：导入后马上能扫到、能读；停用后不进目录；zip-slip 拒绝；软删进回收站。 */
class SkillLibraryTest {

    private static final String SKILL = """
            ---
            name: pdf-tools
            description: 读写 PDF 的经验
            ---
            先看 references/usage.md。
            """;

    @TempDir
    Path storage;
    @TempDir
    Path outside;

    private StorageLayout layout() {
        return new StorageLayout(storage);
    }

    private SkillLibrary library() {
        return new SkillLibrary(layout(), new Trash(layout(), Clock.systemDefaultZone()));
    }

    @Test
    void importsDirectoryWithReferencesAndIsReadable() throws IOException {
        Path source = outside.resolve("pdf-tools");
        Files.createDirectories(source.resolve("references"));
        Files.writeString(source.resolve("SKILL.md"), SKILL, UTF_8);
        Files.writeString(source.resolve("references/usage.md"), "用法", UTF_8);

        SkillLibrary.Entry entry = library().importDirectory(source.toString());

        assertThat(entry.name()).isEqualTo("pdf-tools");
        assertThat(entry.enabled()).isTrue();
        assertThat(layout().playbookSkills().resolve("pdf-tools/references/usage.md")).hasContent("用法");
        SkillCatalog catalog = SkillCatalog.scan(layout());
        assertThat(catalog.find("pdf-tools")).isPresent();
        assertThat(catalog.load("pdf-tools").body()).contains("references/usage.md");
        assertThatThrownBy(() -> library().importDirectory(source.toString()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("同名");
    }

    @Test
    void disabledSkillIsSkippedAndCanBeEnabledAgain() throws IOException {
        library().importZip(new ByteArrayInputStream(zip("pdf-tools/SKILL.md", SKILL)));

        library().setEnabled("pdf-tools", false);
        SkillCatalog catalog = SkillCatalog.scan(layout());
        assertThat(catalog.find("pdf-tools")).isEmpty();
        assertThat(catalog.disabled()).extracting(SkillCatalog.Skill::name).containsExactly("pdf-tools");
        assertThatThrownBy(() -> catalog.load("pdf-tools")).hasMessageContaining("已停用");
        assertThat(library().list().skills()).singleElement().extracting(SkillLibrary.Entry::enabled).isEqualTo(false);

        library().setEnabled("pdf-tools", true);
        assertThat(SkillCatalog.scan(layout()).find("pdf-tools")).isPresent();
    }

    @Test
    void rejectsZipSlip() throws IOException {
        byte[] bad = zip("SKILL.md", SKILL, "../../evil.txt", "x");

        assertThatThrownBy(() -> library().importZip(new ByteArrayInputStream(bad)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("越出");
        assertThat(storage.resolve("playbook/.importing/evil.txt")).doesNotExist();
        assertThat(SkillCatalog.scan(layout()).skills()).isEmpty();
    }

    @Test
    void removeMovesIntoTrash() throws IOException {
        library().importZip(new ByteArrayInputStream(zip("SKILL.md", SKILL)));

        String entry = library().remove("pdf-tools");

        assertThat(entry).startsWith(".trash/");
        assertThat(storage.resolve(entry).resolve("playbook/skills/pdf-tools/SKILL.md")).exists();
        assertThat(SkillCatalog.scan(layout()).find("pdf-tools")).isEmpty();
    }

    private static byte[] zip(String... pairs) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes, UTF_8)) {
            for (int i = 0; i < pairs.length; i += 2) {
                out.putNextEntry(new ZipEntry(pairs[i]));
                out.write(pairs[i + 1].getBytes(UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
