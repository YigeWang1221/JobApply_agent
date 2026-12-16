package jobapply.harness.plugins;

import jobapply.persistence.AttachmentStore;
import jobapply.persistence.StorageLayout;

/**
 * 本机原生应用操作插件（P-005 T03）：以串行插件方式挂载进统一 {@code session} Mode，
 * 确保附件图片可见并向系统提示词追加 macOS 原生应用操作指引，不割裂 Session 原有的简历、候选池、搜索与记忆能力。
 */
public final class DesktopPlugin implements Plugin {

    public static final String GUIDANCE = """
            # 本机原生应用操作（已开启）

            当前对话已启用 macOS 原生应用工具 `desktop`，可与本 Session 的简历、候选池、搜索、记忆和附件一起使用。

            - 用 `open` 激活目标应用，用最新 `frame` 和图像像素坐标（或 `ref`）操作；新建文稿可用 `Cmd+N`，窗口切换或接管后先 `observe` 再继续，保留用户已做的修改。
            - `desktop` 不操作浏览器、钥匙串/密码管理器或密钥文件，不输入敏感资料与 `{KEY}` 占位符，最终提交交给用户。需要登录、验证码、权限或用户决定时用 `ask_user`。""";

    private final StorageLayout layout;
    private final String project;
    private final String session;

    public DesktopPlugin(StorageLayout layout, String project, String session) {
        this.layout = layout;
        this.project = project;
        this.session = session;
    }

    @Override
    public void context(ContextView view) {
        if (layout != null && project != null && session != null) {
            view.attachments(new AttachmentStore(layout.sessionAttachmentsDir(project, session)));
        }
        String base = view.system();
        view.system(base == null || base.isBlank() ? GUIDANCE : base + "\n\n" + GUIDANCE);
    }
}
