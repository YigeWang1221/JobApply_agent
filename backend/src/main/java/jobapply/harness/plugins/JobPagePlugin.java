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
            # 当前浏览器驱动：Computer Use（纯视觉 Chrome 直连）

            - **统一走纯视觉操作**：所有点击、输入、下拉、日历和滚动统一用 `computer_use`，不再混用 DOM 填表工具，避免焦点与状态冲突。
            - **批量提速（`action=batch`）**：同一屏内能看清位置的多个连续操作（例如填同一张卡片的 3~5 个框，或点日期框→输年份→等待），优先打包进一次 `batch` 的 `actions` 数组按序执行，批尾自动返回新图；动作坐标（`x`/`y`/`toX`/`toY`）与 `crop` 均用当前视口图像像素坐标（左上角为原点），带最新 `frame`。
            - **长表单全貌与直跳**：页面较长时先用 `action=overview` 看带左侧 `scrollY` 标尺的整页缩略概览，再用 `action=scroll_to`（传 `scrollY` 或 `ratio`）一步跳到目标区块看高清图操作，减少逐屏盲滚。
            - **底线与专用通道**：文件上传用 `browser_file_upload`（传 `target` + 文件编号）；已登记的 C 级 `{KEY}` 占位符只能用 `browser_type` 填入，绝不经 `computer_use` 传占位符或明文；禁止用回车、空格或点击绕过最终提交限制。""";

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
