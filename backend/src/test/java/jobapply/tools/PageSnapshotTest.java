package jobapply.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import jobapply.harness.policies.GuardDecision;
import jobapply.harness.policies.SubmitGuard;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PageSnapshotTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void parsesPageSnapshotAndModalSections() {
        PageSnapshot page = PageSnapshot.parse("""
                ### Ran Playwright code
                ```js
                await page.goto('https://jobs.example.com/1');
                ```
                ### Page
                - Page URL: https://jobs.example.com/login?next=1
                - Page Title: 登录 - 示例招聘
                - Console: 0 errors, 1 warnings
                ### Modal state
                - ["alert" dialog with message "hi"]: can be handled by browser_handle_dialog
                ### Snapshot
                ```yaml
                - textbox "密码" [ref=e3]
                - button "登录" [ref=e4]
                ```
                """);

        assertThat(page.url()).isEqualTo("https://jobs.example.com/login?next=1");
        assertThat(page.title()).isEqualTo("登录 - 示例招聘");
        assertThat(page.snapshot()).isEqualTo("- textbox \"密码\" [ref=e3]\n- button \"登录\" [ref=e4]");
        assertThat(page.modalState()).contains("alert");
        assertThat(page.visibleText()).contains("登录 - 示例招聘").contains("textbox \"密码\"");
    }

    @Test
    void toleratesCrlfAndMissingTitleAndSnapshot() {
        PageSnapshot page = PageSnapshot.parse("### Page\r\n- Page URL: https://jobs.example.com/\r\n");

        assertThat(page.url()).isEqualTo("https://jobs.example.com/");
        assertThat(page.title()).isEmpty();
        assertThat(page.snapshot()).isEmpty();
        assertThat(page.modalState()).isEmpty();
    }

    @Test
    void refusesToGuessWithoutPageSection() {
        assertThatThrownBy(() -> PageSnapshot.parse("### Snapshot\n- button \"登录\""))
                .isInstanceOf(BrowserException.ToolFailed.class)
                .hasMessageContaining("Page");
        assertThatThrownBy(() -> PageSnapshot.parse("### Page\n- Page Title: x"))
                .isInstanceOf(BrowserException.ToolFailed.class)
                .hasMessageContaining("Page URL");
        assertThatThrownBy(() -> PageSnapshot.parse(null)).isInstanceOf(BrowserException.ToolFailed.class);
    }

    @Test
    void readsChromeNodesInTreeOrderAndUsesDomReferences() {
        PageSnapshot page = ChromeView.page(JSON.readTree("""
                {"url":"https://jobs.example.com/login?next=1","title":"登录 - 示例招聘"}
                """), JSON.readTree("""
                [
                  {"nodeId":"4","role":{"value":"dialog"},"childIds":["5","6"]},
                  {"nodeId":"1","role":{"value":"RootWebArea"},"childIds":["2","4"]},
                  {"nodeId":"2","ignored":true,"childIds":["3"]},
                  {"nodeId":"3","backendDOMNodeId":31,"role":{"value":"textbox"},
                   "name":{"value":"姓名"},"value":{"value":"示例姓名"},"properties":[{"name":"focused","value":{"value":true}}]},
                  {"nodeId":"6","role":{"value":"button"},"name":{"value":"确定"},"backendDOMNodeId":62,"childIds":["7"]},
                  {"nodeId":"5","role":{"value":"StaticText"},"name":{"value":"确认提交申请？"}},
                  {"nodeId":"7","role":{"value":"image"},"name":{"value":"箭头"},"backendDOMNodeId":71}
                ]
                """), "[File chooser]");

        assertThat(page.url()).isEqualTo("https://jobs.example.com/login?next=1");
        assertThat(page.title()).isEqualTo("登录 - 示例招聘");
        assertThat(page.modalState()).contains("File chooser");
        assertThat(page.visibleText()).containsSubsequence("姓名", "dialog", "确认提交申请？", "确定");
        assertThat(page.snapshot()).contains("[focused] [ref=e31]");
        var index = SnapshotIndex.of(page);
        assertThat(index.find("e31").orElseThrow().text()).isEqualTo("示例姓名");
        assertThat(index.find("e71")).isEmpty();
        assertThat(SubmitGuard.click(page, "e62")).isInstanceOf(GuardDecision.Reject.class);
    }

    @Test
    void keepsAncestorContextWhenFindingAField() {
        PageSnapshot page = ChromeView.page(JSON.readTree("""
                {"url":"https://jobs.example.com/"}
                """), JSON.readTree("""
                [
                  {"nodeId":"1","role":{"value":"group"},"name":{"value":"工作许可"},"childIds":["2"]},
                  {"nodeId":"2","backendDOMNodeId":45,"role":{"value":"textbox"},"name":{"value":"补充说明"},
                   "value":{"value":"示例内容"},"childIds":["3"]},
                  {"nodeId":"3","role":{"value":"StaticText"},"name":{"value":"示例内容"}}
                ]
                """), "");
        assertThat(page.title()).isEmpty();
        assertThat(ChromeView.find(page, Map.of("text", "补充说明"))).contains("e45", "已省略").doesNotContain("示例内容");
        assertThat(ChromeView.find(page, Map.of("regex", "示例.*"))).isEqualTo("No matches");
    }

    @Test
    void reportsDialogWithoutReadingItsContentsAndRejectsMissingPage() {
        var target = JSON.readTree("""
                {"url":"https://jobs.example.com/"}
                """);
        PageSnapshot dialog = ChromeView.page(target, null, "dialog with message，需用户处理");
        assertThat(dialog.snapshot()).isEmpty();
        assertThat(SubmitGuard.pageWarning(dialog)).isPresent();
        assertThatThrownBy(() -> ChromeView.page(JSON.readTree("{}"), null, ""))
                .isInstanceOf(BrowserException.ToolFailed.class).hasMessageContaining("网址");
        assertThatThrownBy(() -> ChromeView.page(target, JSON.readTree("[]"), ""))
                .isInstanceOf(BrowserException.ToolFailed.class).hasMessageContaining("页面结构");
    }
}
