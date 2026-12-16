package jobapply.tools;

import java.util.List;
import jobapply.harness.policies.FieldIntent;

/**
 * 浏览器填写工具报告的一件事，由 {@code ApplicationStatePlugin} 自动记进申请状态（C019）和报告草稿：
 * 填了 / 核对上了、没填上的原因和见过的选项、交给用户亲填的 C 级字段、被拒绝的提交类按钮。
 * 工具只报告事实，不碰申请状态。
 */
public sealed interface FillEvent {

    /**
     * 写操作或视觉核对：{@code before} 是操作之前的页面，{@code after} 是之后的。{@code readBack} 记录下拉、日期脚本
     * 或视觉操作后在目标字段实际读到的值是否对得上（其它工具为 false，由快照核对）。
     */
    record Filled(BrowserTools.Call call, PageSnapshot before, PageSnapshot after, boolean readBack) implements FillEvent {
    }

    /** 填写工具失败（{@code message} 和 {@code options} 已遮值）：每个字段记下原因、见过的选项、是否缺日。 */
    record NotFilled(BrowserTools.Call call, PageSnapshot page, String message, List<String> options,
                     boolean needDay) implements FillEvent {

        public NotFilled {
            options = options == null ? List.of() : List.copyOf(options);
        }

        public NotFilled(BrowserTools.Call call, PageSnapshot page, String message) {
            this(call, page, message, List.of(), false);
        }
    }

    /** 这个字段没有发出（只读框、自定义下拉上键入）：{@code note} 记在字段上。 */
    record Skipped(FieldIntent field, PageSnapshot page, String note) implements FillEvent {
    }

    /** C 级字段交给用户亲填（{@code label} 是字段名，{@code pageTitle} 是所在页面）。 */
    record HandedOff(FieldIntent field, String label, String pageTitle) implements FillEvent {
    }

    /** 提交类按钮被拒绝（报告的守卫记录）。 */
    record Refused(String button) implements FillEvent {
    }
}
