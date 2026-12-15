package jobapply.harness.plugins;

import jobapply.domain.AgentRun;
import jobapply.harness.policies.SubmitGuard;
import jobapply.harness.runtime.Loop;
import jobapply.harness.runtime.LoopEvent;
import jobapply.tools.BrowserException;
import jobapply.tools.BrowserFillTools;
import jobapply.tools.Ending;
import jobapply.tools.PageSnapshot;
import jobapply.tools.Workbench;

/**
 * 申请 Mode 开始时的页面与驱动指引：系统先确认标签页是这个岗位的（不是就打开岗位链接），将目标页的画面和快照交给模型；
 * 并在每次拼装系统提示词时，按当前浏览器驱动动态追加简短指引（Computer Use 或 Playwright MCP），避免维护两份大提示词。
 * 工作台刚启动、还没选定简历时（C021）先不打开 Chrome，等模型第一次用浏览器工具时再开（{@link BrowserFillTools}）。
 * 浏览器断开时直接停下等用户；没回应时告诉模型由它再开；读不到页面时停下请用户看一下。
 */
public final class JobPagePlugin implements Plugin {

    private static final String COMPUTER_USE_GUIDANCE = """
            # 当前浏览器驱动：Computer Use（Chrome 直连）

            - **看图按坐标操作为主**：先观察最新画面，再用 `computer_use` 发出单个动作（带最新 `frame`）。点击/拖拽坐标（`x`/`y`/`toX`/`toY`）与局部放大 `crop` 同属当前图像的像素坐标（左上角为原点）。缺少画面、画面过期或用户交回控制时先用 `action=observe` 重新观察，不盲目重放动作。
            - **键盘与输入**：先点目标确认焦点和已有值，再用 `action=type` 输入（支持多行文本）；`action=key` 支持导航键与 `Cmd/Ctrl+A/C/X/V/Z`、`Cmd/Ctrl+Shift+Z`（`Escape` 关弹出层、`Tab` 移焦触发校验）。禁止用回车或空格触发提交。
            - **上传与结构化辅助**：`browser_file_upload` 用 `target` 和文件编号直接上传（如 `files=[1]`）；C 级 `{KEY}` 占位符只能交给支持占位符的结构化表单工具（`browser_fill_form` / `browser_type` / `browser_select_option` / `browser_set_date`），绝不通过 `computer_use` 传递占位符或明文；原生 `<select>` 可用 `browser_select_option`，原生日期/年月框可用 `browser_set_date`，成组独立普通字段也可按需用 `browser_fill_form` / `browser_type`，自绘下拉与日历用 `computer_use` 看图操作。
            - **核对与边界**：每次动作后检查返回的新画面与字段读回，确认值正确且无校验错误再继续（需跟踪核对时可带 `field`/`target`/`value`/`fact`）。严禁借坐标、按键或其他工具绕过最终提交限制。""";

    private static final String PLAYWRIGHT_GUIDANCE = """
            # 当前浏览器驱动：Playwright MCP

            - **批量填表与专用控件**：一页里能确定的字段优先用 `browser_fill_form` 一次填完；下拉和级联用 `browser_select_option`，日期用 `browser_set_date`（只完成一半或没选中时按返回的选项原文结合对应 skill 分步处理）。
            - **单步交互与读回**：点击用 `browser_click`，单字段/富文本/自动补全输入用 `browser_type`，按键用 `browser_press_key`，上传用 `browser_file_upload`（文件编号），需要重新读取整页状态或校验结果时用 `browser_snapshot` / `browser_find`。
            - **核对与边界**：只使用最新快照里的 `ref`，每次写操作后核对返回快照中的实际值与校验提示；C 级 `{KEY}` 占位符仅原样交给表单工具，严禁绕过最终提交限制。""";

    private final Workbench bench;
    private final BrowserFillTools browser;

    public JobPagePlugin(Workbench bench, BrowserFillTools browser) {
        this.bench = bench;
        this.browser = browser;
    }

    @Override
    public void context(ContextView view) {
        String guidance = browser.computerUse() ? COMPUTER_USE_GUIDANCE : PLAYWRIGHT_GUIDANCE;
        String base = view.system();
        view.system(base == null || base.isBlank() ? guidance : base + "\n\n" + guidance);
    }

    @Override
    public void on(LoopEvent event, Loop loop) {
        if (!(event instanceof LoopEvent.Started) || browser.deferred()) {
            return;
        }
        BrowserFillTools.ObservedPage opening;
        try {
            opening = browser.start();
        } catch (BrowserException.Disconnected e) {
            loop.end(new Ending.Disconnected(e.getMessage()));
            return;
        } catch (BrowserException.Stalled e) {
            // 浏览器这次没回应：不停下，告诉模型，由它再打开或换做法（C011-fix）
            bench.setLatest(null);
            loop.add(AgentRun.Turn.page("系统打开岗位页时浏览器没有回应（" + e.getMessage() + "）。用 browser_navigate 再打开一次"
                    + "岗位链接 " + bench.run().url() + "；一直没有回应时用 ask_user 请用户看一下 Chrome。"));
            return;
        } catch (BrowserException.ToolFailed e) {
            loop.end(new Ending.Waiting("读不到当前页面（" + e.getMessage() + "）。确认 Chrome 里这个页面开着，然后回复，我再试一次。"));
            return;
        }
        PageSnapshot latest = opening.page();
        bench.setLatest(latest);
        if (latest != null) {
            loop.showPage(latest, opening.description(), opening.image());
            SubmitGuard.pageWarning(latest).ifPresent(warning -> loop.add(AgentRun.Turn.note("系统提醒：" + warning)));
        }
    }
}
