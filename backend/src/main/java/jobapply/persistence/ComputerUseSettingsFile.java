package jobapply.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.yaml.snakeyaml.error.YAMLException;

/** 投递时使用 Computer Use 的授权开关。未设置时沿用 Playwright MCP。 */
public final class ComputerUseSettingsFile {

    private final Path file;

    public ComputerUseSettingsFile(StorageLayout layout) {
        this.file = layout.computerUseYaml();
    }

    public boolean enabled() {
        if (!Files.exists(file)) {
            return false;
        }
        Object loaded;
        try {
            loaded = FrontmatterFile.yaml().load(AtomicFiles.read(file));
        } catch (YAMLException e) {
            throw new StorageFormatException(file.toString(), "不是合法的 YAML", e);
        }
        if (!(loaded instanceof Map<?, ?> map) || !(map.get("enabled") instanceof Boolean enabled)) {
            throw new StorageFormatException(file.toString(), "需要布尔值 enabled");
        }
        return enabled;
    }

    public void write(boolean enabled) {
        AtomicFiles.write(file, FrontmatterFile.yaml().dump(Map.of("enabled", enabled)));
    }
}
