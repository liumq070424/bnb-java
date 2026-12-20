package bnb.server.net;

/**
 * 连接层向上层（路由 / 业务层）回调的监听接口（S-01，接口约定 §7.2）。
 *
 * <p>回调均在 {@link ClientConnection} 的读线程（线程名 {@code conn-<id>-read}）中串行执行：
 * <ul>
 *   <li>{@link #onLine(ClientConnection, String)}：收到一条非空文本行（已去掉行结束符 {@code \n} 或 {@code \r\n}，
 *       不超过 {@link bnb.common.GameConfig#MAX_MESSAGE_BYTES} 字节）；空行不会回调；</li>
 *   <li>{@link #onDisconnected(ClientConnection)}：连接已关闭，每个连接**只回调一次**。</li>
 * </ul>
 * 回调实现不得阻塞读线程（发送走 {@link ClientConnection#send}，非阻塞入队）。
 */
public interface ConnectionListener {

    /**
     * 收到一条非空文本行。
     *
     * @param conn    来源连接
     * @param rawLine 行内容（UTF-8 解码，不含行结束符）
     */
    void onLine(ClientConnection conn, String rawLine);

    /**
     * 连接已断开（正常关闭、对端断开、超时、超长行、写失败、慢消费等统一在此通知）。
     *
     * @param conn 已关闭的连接
     */
    void onDisconnected(ClientConnection conn);
}
