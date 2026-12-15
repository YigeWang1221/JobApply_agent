package jobapply.tools;

import java.util.Map;
import tools.jackson.databind.JsonNode;

/** 只绑定一个 Chrome 目标页。标签页切换、重排和同址多页都不改变该会话的输入去向。 */
final class CdpSession implements AutoCloseable {

    private final CdpConnection connection;
    private final String id;
    private final String targetId;
    private volatile Integer fileChooser;
    private volatile boolean dialogOpen;

    CdpSession(CdpConnection connection, String id, String targetId) {
        this.connection = connection;
        this.id = id;
        this.targetId = targetId;
    }

    String targetId() {
        return targetId;
    }

    JsonNode targetInfo() {
        return connection.call(null, "Target.getTargetInfo", Map.of("targetId", targetId)).path("targetInfo");
    }

    JsonNode call(String method, Map<String, Object> params) {
        return connection.call(id, method, params);
    }

    /** 由连接的接收线程更新，不能在这里发送命令等待回执。 */
    void event(String method, JsonNode params) {
        switch (method) {
            case "Page.fileChooserOpened" -> fileChooser = params.has("backendNodeId")
                    ? params.path("backendNodeId").asInt() : null;
            case "Page.javascriptDialogOpening" -> dialogOpen = true;
            case "Page.javascriptDialogClosed" -> dialogOpen = false;
            case "Page.frameNavigated" -> {
                if (!params.path("frame").has("parentId")) {
                    fileChooser = null;
                    dialogOpen = false;
                }
            }
        }
    }

    Integer fileChooser() {
        return fileChooser;
    }

    void clearFileChooser() {
        fileChooser = null;
    }

    boolean dialogOpen() {
        return dialogOpen;
    }

    /** 仅解除调试会话，用户的页面继续保留。 */
    @Override
    public void close() {
        connection.detach(id);
    }
}
