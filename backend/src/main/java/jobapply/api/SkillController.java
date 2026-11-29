package jobapply.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import jobapply.harness.context.SkillLibrary;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.Trash;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 设置页「Skill」（P-002 第 4 组 Step 1）：列出 skill、从本机目录或 {@code .zip} 导入、启用 / 停用、软删进回收站。
 * 改动下一次运行扫描 skill 目录时就生效。
 */
@RestController
@RequestMapping("/api/skills")
public class SkillController {

    /** 从本机目录导入：{@code path} 是含 {@code SKILL.md} 的目录。 */
    public record ImportRequest(String path) {
    }

    public record EnabledRequest(Boolean enabled) {
    }

    /** @param trash 回收站里这次删除的目录（相对 storage） */
    public record DeleteResponse(String name, String trash) {
    }

    private final SkillLibrary library;

    public SkillController(StorageLayout layout, Clock clock) {
        this.library = new SkillLibrary(layout, new Trash(layout, clock));
    }

    @GetMapping
    public SkillLibrary.Listing list() {
        return library.list();
    }

    @PostMapping("/import")
    public ResponseEntity<SkillLibrary.Entry> importDirectory(@RequestBody ImportRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(library.importDirectory(request.path()));
    }

    @PostMapping(value = "/import/zip", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<SkillLibrary.Entry> importZip(@RequestParam("file") MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            return ResponseEntity.status(HttpStatus.CREATED).body(library.importZip(in));
        } catch (IOException e) {
            throw new UncheckedIOException("读取上传的压缩包失败", e);
        }
    }

    @PatchMapping("/{name}")
    public SkillLibrary.Entry setEnabled(@PathVariable String name, @RequestBody EnabledRequest request) {
        if (request.enabled() == null) {
            throw new IllegalArgumentException("要写 enabled（true / false）");
        }
        return library.setEnabled(name, request.enabled());
    }

    @DeleteMapping("/{name}")
    public DeleteResponse delete(@PathVariable String name) {
        return new DeleteResponse(name, library.remove(name));
    }
}
