package jobapply.tools;

import java.util.List;

/** 一条到日常 Chrome 的连接。标签页的身份是目标 ID，网址和序号只用于展示。 */
interface ChromeDriver extends AutoCloseable {
    record Tab(String id, String url, String title, String openerId) {
    }

    List<Tab> tabs();

    String create(String url);

    ChromePage attach(String targetId);

    void activate(String targetId);

    void closeTab(String targetId);

    boolean alive();

    /** 只断开连接，绝不关闭 Chrome。 */
    @Override
    void close();
}
