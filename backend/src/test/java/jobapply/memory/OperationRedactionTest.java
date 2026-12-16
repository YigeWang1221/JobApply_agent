package jobapply.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 操作经验蒸馏的底线（P-006 T04）：交给模型、写进卡片的文字里不留 personal.env 值、个人资料值、C 级值、邮箱电话与 Base64。
 * 数据全部虚构。
 */
class OperationRedactionTest {

    @Test
    void personalValuesNeverReachTheModelOrCards() {
        OperationTrails.Redaction redaction = new OperationTrails.Redaction(
                Map.of("ID_NUMBER", "X1234567"), Map.of("name@zh", "李小明", "school@zh", "示例大学"));

        String out = redaction.apply("""
                1. browser_type element=姓名输入框 → failed：回显 李小明 / 示例大学
                2. 证件 X1234567；期望薪资：30k；mail demo.user@example.com，tel 13800001111
                3. 截图 data:image/jpeg;base64,%s""".formatted("QUJD".repeat(60)));

        assertThat(out).doesNotContain("李小明", "示例大学", "X1234567", "30k", "demo.user@example.com",
                "13800001111", "QUJDQUJD");
        assertThat(out).contains("{name}", "{school}", "{ID_NUMBER}", "browser_type element=姓名输入框");
    }
}
