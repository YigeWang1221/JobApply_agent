package jobapply.harness.context;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import jobapply.persistence.FrontmatterFile;
import jobapply.persistence.PlaybookSeeder;
import jobapply.persistence.StorageFormatException;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.Trash;

/**
 * 设置页的 Skill 管理（P-002 第 4 组 Step 1）：列出 {@code storage/playbook/skills/} 下的 skill，导入外部标准 skill
 * （本地目录或 {@code .zip}，含 {@code SKILL.md} 和 {@code references/}、{@code scripts/} 等子目录），启用 / 停用，
 * 软删进 {@code storage/.trash/}。
 * <p>
 * 导入的 skill 放在 {@code playbook/skills/<name>/}（{@code name} 取 {@code SKILL.md} 的 frontmatter），先解压 / 复制到
 * {@code playbook/.importing/} 暂存、校验通过后一步挪过去；下一次扫描 {@link SkillCatalog} 就能看到、{@code read_skill} 能读。
 * 停用 = 在 skill 目录里放 {@value SkillCatalog#DISABLED_MARKER}，扫描时跳过。
 */
public final class SkillLibrary {

    /**
     * 列表里的一个 skill。
     *
     * @param path       相对 skill 根目录的 {@code SKILL.md} 路径
     * @param bundled    是不是预置 skill（删掉后下次启动会补回）
     * @param hasScripts 目录里有没有 {@code scripts/}（能用 {@code run_skill_script} 执行）
     */
    public record Entry(String name, String description, String path, String group, boolean enabled, boolean bundled,
                        boolean hasScripts) {
    }

    /** 列表：可用 + 已停用的 skill（按路径排序），和读不出来的文件。 */
    public record Listing(List<Entry> skills, List<SkillCatalog.Unavailable> unavailable) {
    }

    /** 导入、启停、删除互相串行（进程内）。 */
    private static final Object LOCK = new Object();

    private final StorageLayout layout;
    private final Trash trash;

    public SkillLibrary(StorageLayout layout, Trash trash) {
        this.layout = layout;
        this.trash = trash;
    }

    public Listing list() {
        SkillCatalog catalog = SkillCatalog.scan(layout);
        List<Entry> entries = new ArrayList<>();
        catalog.skills().forEach(skill -> entries.add(entry(catalog, skill, true)));
        catalog.disabled().forEach(skill -> entries.add(entry(catalog, skill, false)));
        entries.sort(Comparator.comparing(Entry::path));
        return new Listing(entries, catalog.unavailable());
    }

    /** 从本机一个目录导入：目录下直接要有 {@code SKILL.md}。符号链接不复制。 */
    public Entry importDirectory(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("要写 skill 目录的路径");
        }
        Path source = Path.of(path.strip()).toAbsolutePath().normalize();
        Path skillFile = source.resolve(SkillCatalog.FILE_NAME);
        if (!Files.isRegularFile(skillFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("这个目录下没有 SKILL.md（不支持符号链接）：" + source);
        }
        Path staging = newStaging();
        try {
            Path copy = staging.resolve("skill");
            copyTree(source, copy);
            return install(copy);
        } finally {
            deleteTree(staging);
        }
    }

    /**
     * 从 {@code .zip} 导入：{@code SKILL.md} 在压缩包根目录，或在唯一的一层顶层目录里（{@code __MACOSX/} 忽略）。
     * 条目路径越出解压目录（zip-slip，例如 {@code ../x}、绝对路径）时整个导入失败。
     */
    public Entry importZip(InputStream zip) {
        Path staging = newStaging();
        try {
            Path raw = staging.resolve("raw");
            unzip(zip, raw);
            return install(skillRoot(raw));
        } finally {
            deleteTree(staging);
        }
    }

    /** 启用或停用一个 skill（已是这个状态时什么也不做）。 */
    public Entry setEnabled(String name, boolean enabled) {
        synchronized (LOCK) {
            SkillCatalog catalog = SkillCatalog.scan(layout);
            SkillCatalog.Skill skill = require(catalog, name);
            Path marker = catalog.directory(skill).resolve(SkillCatalog.DISABLED_MARKER);
            try {
                if (enabled) {
                    Files.deleteIfExists(marker);
                } else if (!Files.exists(marker)) {
                    Files.writeString(marker, "用户在设置页停用了这个 skill；删掉本文件或在设置页打开即可恢复。\n", UTF_8);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("改不了 skill 的启用状态：" + name, e);
            }
            return entry(catalog, skill, enabled);
        }
    }

    /** 软删：整个 skill 目录挪进回收站。返回回收站里这次删除的目录（相对 storage）。 */
    public String remove(String name) {
        synchronized (LOCK) {
            SkillCatalog catalog = SkillCatalog.scan(layout);
            SkillCatalog.Skill skill = require(catalog, name);
            return layout.relative(trash.moveSkill(skill.name(), catalog.directory(skill)));
        }
    }

    // ---- 导入 ----

    /** 校验暂存好的 skill 目录，挪到 {@code playbook/skills/<name>/}。 */
    private Entry install(Path skillDir) {
        String text;
        try {
            text = Files.readString(skillDir.resolve(SkillCatalog.FILE_NAME), UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("读不了 SKILL.md", e);
        }
        String name;
        try {
            Object value = FrontmatterFile.parse(text, SkillCatalog.FILE_NAME).frontmatter().get("name");
            name = value instanceof String s ? s.strip() : "";
            if (!SkillCatalog.NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("SKILL.md 的 name 要是小写字母、数字和连字符：" + name);
            }
            // 和扫描用同一套校验：description 必填、applies_to 等格式
            SkillCatalog.parse(name + "/" + SkillCatalog.FILE_NAME, text);
        } catch (StorageFormatException e) {
            throw new IllegalArgumentException("SKILL.md 格式不对：" + e.getMessage(), e);
        }
        synchronized (LOCK) {
            SkillCatalog catalog = SkillCatalog.scan(layout);
            Path target = layout.playbookSkills().resolve(name);
            if (find(catalog, name).isPresent() || Files.exists(target)) {
                throw new IllegalArgumentException("已经有同名 skill：" + name + "。要替换就先在列表里删掉它，再导入");
            }
            // 带进来的停用标记不算数：导入的 skill 默认启用
            try {
                Files.deleteIfExists(skillDir.resolve(SkillCatalog.DISABLED_MARKER));
                Files.createDirectories(target.getParent());
                try {
                    Files.move(skillDir, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(skillDir, target);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("放不进 skill 目录：" + name, e);
            }
            SkillCatalog after = SkillCatalog.scan(layout);
            SkillCatalog.Skill skill = require(after, name);
            return entry(after, skill, true);
        }
    }

    private static void unzip(InputStream zip, Path raw) {
        try (ZipInputStream in = new ZipInputStream(zip, UTF_8)) {
            Files.createDirectories(raw);
            boolean any = false;
            for (ZipEntry item; (item = in.getNextEntry()) != null; ) {
                String entryName = item.getName().replace('\\', '/');
                Path target = raw.resolve(entryName).normalize();
                if (target.equals(raw)) {
                    continue;
                }
                if (!target.startsWith(raw)) {
                    throw new IllegalArgumentException("压缩包里有越出目录的路径，拒绝导入：" + item.getName());
                }
                if (item.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    any = true;
                }
            }
            if (!any) {
                throw new IllegalArgumentException("不是有效的 .zip，或者压缩包是空的");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("解压失败：" + e.getMessage(), e);
        }
    }

    /** 压缩包里 skill 的根目录：根目录有 {@code SKILL.md}，或者唯一一个顶层目录里有。 */
    private static Path skillRoot(Path raw) {
        if (Files.isRegularFile(raw.resolve(SkillCatalog.FILE_NAME))) {
            return raw;
        }
        List<Path> dirs;
        try (Stream<Path> children = Files.list(raw)) {
            dirs = children.filter(Files::isDirectory)
                    .filter(dir -> !dir.getFileName().toString().equals("__MACOSX"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("读不了解压目录", e);
        }
        if (dirs.size() == 1 && Files.isRegularFile(dirs.getFirst().resolve(SkillCatalog.FILE_NAME))) {
            return dirs.getFirst();
        }
        throw new IllegalArgumentException("压缩包里没找到 SKILL.md（要在根目录，或者唯一的一层文件夹里）");
    }

    private static void copyTree(Path source, Path target) {
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                if (Files.isSymbolicLink(path)) {
                    continue;
                }
                Path to = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(to);
                } else if (Files.isRegularFile(path)) {
                    Files.createDirectories(to.getParent());
                    Files.copy(path, to, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("复制 skill 目录失败：" + source, e);
        }
    }

    private Path newStaging() {
        Path staging = layout.playbookDir().resolve(".importing").resolve(UUID.randomUUID().toString());
        try {
            return Files.createDirectories(staging);
        } catch (IOException e) {
            throw new UncheckedIOException("建不了导入暂存目录", e);
        }
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            // 暂存目录删不掉不影响导入结果；下次导入用新的子目录
        }
    }

    // ---- 查找 ----

    private static Optional<SkillCatalog.Skill> find(SkillCatalog catalog, String name) {
        return catalog.find(name).or(() -> catalog.disabled().stream()
                .filter(skill -> skill.name().equals(name)).findFirst());
    }

    private static SkillCatalog.Skill require(SkillCatalog catalog, String name) {
        return find(catalog, name == null ? "" : name)
                .orElseThrow(() -> new IllegalArgumentException("没有这个 skill：" + name));
    }

    private static Entry entry(SkillCatalog catalog, SkillCatalog.Skill skill, boolean enabled) {
        return new Entry(skill.name(), skill.description(), skill.path(), skill.group(), enabled,
                PlaybookSeeder.isBundled(skill.path()), Files.isDirectory(catalog.directory(skill).resolve("scripts")));
    }
}
