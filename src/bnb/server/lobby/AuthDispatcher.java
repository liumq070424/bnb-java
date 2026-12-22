package bnb.server.lobby;

import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.net.ClientConnection;
import bnb.server.net.ConnectionListener;
import bnb.server.net.RequestException;

import java.util.logging.Logger;

/**
 * S-02 最小认证分发器（实现 {@link ConnectionListener}），替换 S-01 的占位监听器，使真实服务端能够处理登录链路。
 *
 * <p>仅处理认证相关的最小集合（接口约定 §5.1、§6、§7.3 的 S-02 中间态说明）：
 * <ul>
 *   <li>{@code PING|<t>}（任意登录状态）→ {@code PONG|<t>}；缺少字段 → {@code ERROR|400|PING|<说明>}；</li>
 *   <li>{@code LOGIN|<name>} → 调用 {@link LobbyManager#login}：成功由 {@code LobbyManager} 发送
 *       {@code LOGIN_OK|<id>}；失败（{@link RequestException} 402/403/404）回 {@code ERROR|<code>|LOGIN|<说明>}；
 *       缺少字段 → {@code ERROR|400|LOGIN|<说明>}；</li>
 *   <li>未登录时收到其他已解码消息 → {@code ERROR|401|<原消息类型>|请先登录}；</li>
 *   <li>已登录时收到其他消息 → 暂只记录日志（房间 / 大厅 / 对局分发留给 S-04、S-05、S-06）。</li>
 * </ul>
 *
 * <p>不在本任务范围（留给 S-05 {@code MessageRouter}）：未知消息类型 / 解码错误的具体错误应答、畸形报文计数与踢出、
 * 已登录后的完整消息路由。解码失败由 {@link Message#decode(String)} 记录 WARNING 日志，此处直接忽略。
 *
 * <p>断线回调：释放该连接持有的会话（{@link LobbyManager#logout(Session)}），释放昵称并解绑连接。
 */
public final class AuthDispatcher implements ConnectionListener {

    private static final Logger LOGGER = Logger.getLogger(AuthDispatcher.class.getName());

    /** 会话管理器。 */
    private final LobbyManager lobbyManager;

    /**
     * @param lobbyManager 会话管理器，不能为 null
     */
    public AuthDispatcher(LobbyManager lobbyManager) {
        this.lobbyManager = java.util.Objects.requireNonNull(lobbyManager, "lobbyManager");
    }

    /** 返回关联的会话管理器（测试 / S-05 接线使用）。 */
    public LobbyManager getLobbyManager() {
        return lobbyManager;
    }

    @Override
    public void onLine(ClientConnection conn, String rawLine) {
        Message.DecodeResult result = Message.decode(rawLine);
        if (!result.success()) {
            // 解码失败已由 Message.decode 记录 WARNING 日志；S-05 将在此处回 ERROR|400||<说明> 并做畸形计数
            return;
        }
        Message msg = result.message();
        switch (msg.getType()) {
            case PING -> handlePing(conn, msg);
            case LOGIN -> handleLogin(conn, msg);
            default -> handleOther(conn, msg);
        }
    }

    @Override
    public void onDisconnected(ClientConnection conn) {
        Session session = conn.getSession();
        if (session != null) {
            lobbyManager.logout(session);
            LOGGER.info(() -> "连接 #" + conn.getId() + " 断开，已释放会话 " + session
                    + "（当前在线 " + lobbyManager.onlineCount() + " 人）");
        } else {
            LOGGER.info(() -> "连接 #" + conn.getId() + " 断开（未登录）");
        }
    }

    // ==================== 消息处理 ====================

    /** PING：任意状态允许；回显第 0 个字段为 PONG。缺少字段按 400 处理。 */
    private void handlePing(ClientConnection conn, Message msg) {
        if (msg.getFieldCount() < 1) {
            sendError(conn, RequestException.BAD_REQUEST, MessageType.PING, "请求格式错误：PING 缺少字段 t");
            return;
        }
        conn.send(new Message(MessageType.PONG, msg.getField(0)));
    }

    /** LOGIN：字段缺失 400；其余交给 LobbyManager（成功发送 LOGIN_OK，失败按异常错误码回 ERROR）。 */
    private void handleLogin(ClientConnection conn, Message msg) {
        if (msg.getFieldCount() < 1) {
            sendError(conn, RequestException.BAD_REQUEST, MessageType.LOGIN, "请求格式错误：LOGIN 缺少字段 name");
            return;
        }
        try {
            lobbyManager.login(conn, msg.getField(0));
        } catch (RequestException e) {
            sendError(conn, e.getCode(), MessageType.LOGIN, e.getMessage());
        }
    }

    /** 其他消息：未登录 → 401；已登录 → 暂不处理（S-04 / S-05 / S-06 实现）。 */
    private void handleOther(ClientConnection conn, Message msg) {
        if (conn.getSession() == null) {
            sendError(conn, RequestException.NOT_LOGGED_IN, msg.getType(), "请先登录");
            return;
        }
        LOGGER.info(() -> "连接 #" + conn.getId() + "（" + conn.getSession().getName() + "）消息 "
                + msg.getType() + " 暂未处理（S-02 仅实现登录链路，房间/大厅/对局由 S-04 ~ S-06 实现）");
    }

    /** 发送 {@code ERROR|code|req|message}。 */
    private static void sendError(ClientConnection conn, int code, MessageType req, String message) {
        conn.send(new Message(MessageType.ERROR, String.valueOf(code), req.name(), message));
    }
}
