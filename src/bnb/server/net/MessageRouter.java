package bnb.server.net;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.lobby.LobbyManager;
import bnb.server.lobby.Room;
import bnb.server.lobby.RoomInfo;
import bnb.server.lobby.RoomState;
import bnb.server.lobby.Session;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 服务端消息路由与错误处理（S-05，接口约定 §5.1 / §6 / §7.3）。
 *
 * <p>作为 {@link ConnectionListener} 挂在连接层上，读线程每次收到一条非空文本行时调用 {@link #onLine}：
 * <ol>
 *   <li>先 {@link Message#decode(String)}（不抛异常）：解码失败 → 该连接畸形计数 +1，
 *       回 {@code ERROR|400||<原因>}；达到 {@code MAX_BAD_LINES=5} 时发送 {@code KICKED|PROTOCOL_ERROR} 并关闭连接；</li>
 *   <li>解码成功 → 畸形计数清零；</li>
 *   <li>{@code PING}（任意登录状态）：第 0 字段必须为合法 {@code long}，成功回 {@code PONG|<原值>}；
 *       缺字段或非 {@code long} → {@code ERROR|400|PING|<说明>} 并按畸形计数 +1（达上限同样踢出）；</li>
 *   <li>{@code LOGIN}：至少包含 {@code name} 字段（否则 400），交给 {@link LobbyManager#login}；
 *       成功由 LobbyManager 发送 {@code LOGIN_OK}，失败按其 {@link RequestException} 错误码回 {@code ERROR}；</li>
 *   <li>其余消息要求已登录（否则 401）；登录后按 {@link MessageType} 分发到 {@link LobbyManager} / {@link Room}：</li>
 * </ol>
 *
 * <ul>
 *   <li>{@code LIST_ROOMS} → {@code ROOM_LIST|room1;room2;...}（空列表也回 {@code ROOM_LIST|}）；</li>
 *   <li>{@code CREATE_ROOM} / {@code JOIN} / {@code LEAVE_ROOM} / {@code READY} / {@code START_GAME} /
 *       {@code CHAT} / {@code BACK_TO_ROOM} → 对应大厅/房间方法，消息由这些方法直接发送/广播；</li>
 *   <li>{@code MOVE}（dir ∈ U/D/L/R，down ∈ 0/1）与 {@code BOMB}：字段非法 → 400；
 *       仅当玩家在某房间且房间状态为 {@link RoomState#PLAYING} 时交给 {@link Room#deliverInput}，
 *       否则静默忽略（非 PLAYING 或不在房间不报错）；</li>
 *   <li>客户端发送服务端专用消息类型（如 {@code ROOM_UPDATE}）→ 400。</li>
 * </ul>
 *
 * <p>业务错误由 {@link RequestException} 携带错误码，路由层统一转为 {@code ERROR|<code>|<req>|<message>}
 * （{@code req} 为当前消息类型）；处理器内未预期的 {@link RuntimeException} 记录日志并回
 * {@code ERROR|500|<req>|服务器内部错误}，不关闭连接。单连接的消息在读线程中按到达顺序串行处理。
 *
 * <p>断线回调 {@link #onDisconnected} 清除该连接的畸形计数，并调用 {@link LobbyManager#logout(Session)}
 * 释放昵称、解绑会话并清理房间成员关系。
 */
public final class MessageRouter implements ConnectionListener {

    private static final Logger LOGGER = Logger.getLogger(MessageRouter.class.getName());

    /** 会话与大厅/房间管理器。 */
    private final LobbyManager lobbyManager;

    /** 按连接维护的畸形行计数（键为连接对象身份；断线时清除）。 */
    private final ConcurrentMap<ClientConnection, Integer> badLines = new ConcurrentHashMap<>();

    /** 包内可见测试钩子：在消息分发前调用，供测试注入 RuntimeException 验证 500 兜底；生产环境为 null。 */
    private volatile Consumer<MessageType> testHook;

    /**
     * @param lobbyManager 会话 / 大厅管理器，不能为 null
     */
    public MessageRouter(LobbyManager lobbyManager) {
        this.lobbyManager = Objects.requireNonNull(lobbyManager, "lobbyManager");
    }

    /**
     * 设置测试钩子（包内可见，仅测试使用）：在消息解码成功并进入处理流程时以消息类型回调；
     * 钩子抛出 {@link RuntimeException} 将走与处理器内部异常相同的 500 兜底路径。传 null 清除。
     */
    void setTestHook(Consumer<MessageType> hook) {
        this.testHook = hook;
    }

    // ==================== ConnectionListener ====================

    @Override
    public void onLine(ClientConnection conn, String rawLine) {
        Message.DecodeResult result = Message.decode(rawLine);
        if (!result.success()) {
            handleDecodeFailure(conn, result.errorMessage());
            return;
        }
        resetBadLines(conn);
        Message msg = result.message();
        try {
            Consumer<MessageType> hook = testHook;
            if (hook != null) {
                hook.accept(msg.getType());
            }
            switch (msg.getType()) {
                case PING -> handlePing(conn, msg);
                case LOGIN -> handleLogin(conn, msg);
                default -> handleAuthenticated(conn, msg);
            }
        } catch (RequestException e) {
            sendError(conn, e.getCode(), msg.getType(), e.getMessage());
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "连接 #" + conn.getId() + " 处理消息 " + msg.getType()
                    + " 时发生未预期异常（已回 500，连接保持）", e);
            sendError(conn, RequestException.INTERNAL, msg.getType(), "服务器内部错误");
        }
    }

    @Override
    public void onDisconnected(ClientConnection conn) {
        if (conn == null) {
            return;
        }
        badLines.remove(conn);
        Session session = conn.getSession();
        if (session != null) {
            lobbyManager.logout(session);
            LOGGER.info(() -> "连接 #" + conn.getId() + " 断开，已释放会话 " + session
                    + "（当前在线 " + lobbyManager.onlineCount() + " 人）");
        } else {
            LOGGER.info(() -> "连接 #" + conn.getId() + " 断开（未登录）");
        }
    }

    // ==================== 解码 / PING / LOGIN ====================

    /** 解码失败：畸形计数 +1，回 {@code ERROR|400||<原因>}，达到上限时发送 KICKED 并关闭连接。 */
    private void handleDecodeFailure(ClientConnection conn, String errorMessage) {
        int count = incrementBadLines(conn);
        sendError(conn, RequestException.BAD_REQUEST, null, errorMessage);
        if (count >= GameConfig.MAX_BAD_LINES) {
            conn.close("PROTOCOL_ERROR");
        }
    }

    /** PING：任意登录状态；字段 t 必须为合法 long，原值回显。 */
    private void handlePing(ClientConnection conn, Message msg) {
        if (msg.getFieldCount() < 1) {
            handlePingMalformed(conn, "请求格式错误：PING 缺少字段 t");
            return;
        }
        String rawT = msg.getField(0);
        try {
            Long.parseLong(rawT);
        } catch (NumberFormatException e) {
            handlePingMalformed(conn, "请求格式错误：PING 字段 t 必须为 long");
            return;
        }
        conn.send(new Message(MessageType.PONG, rawT));
    }

    /** PING 格式错误：回 400 并计一次畸形，达到上限时踢出。 */
    private void handlePingMalformed(ClientConnection conn, String errorMessage) {
        int count = incrementBadLines(conn);
        sendError(conn, RequestException.BAD_REQUEST, MessageType.PING, errorMessage);
        if (count >= GameConfig.MAX_BAD_LINES) {
            conn.close("PROTOCOL_ERROR");
        }
    }

    /** LOGIN：至少包含 name 字段，交给 LobbyManager.login（成功/失败消息由其或统一异常捕获发送）。 */
    private void handleLogin(ClientConnection conn, Message msg) {
        requireField(msg, "name");
        lobbyManager.login(conn, msg.getField(0));
    }

    // ==================== 登录后分发 ====================

    /** 校验登录态后按消息类型分发到大厅 / 房间。 */
    private void handleAuthenticated(ClientConnection conn, Message msg) {
        Session session = conn.getSession();
        if (session == null) {
            sendError(conn, RequestException.NOT_LOGGED_IN, msg.getType(), "请先登录");
            return;
        }
        switch (msg.getType()) {
            case LIST_ROOMS -> handleListRooms(conn);
            case CREATE_ROOM -> handleCreateRoom(session, msg);
            case JOIN -> handleJoin(session, msg);
            case LEAVE_ROOM -> lobbyManager.leaveRoom(session);
            case READY -> handleReady(session, msg);
            case START_GAME -> requireRoom(session).requestStart(session);
            case MOVE -> handleMove(session, msg);
            case BOMB -> handleBomb(session, msg);
            case CHAT -> handleChat(session, msg);
            case BACK_TO_ROOM -> requireRoom(session).backToRoom(session);
            // LOGIN / PING 已在上层处理；其余均为服务端 → 客户端专用消息类型
            default -> throw new RequestException(RequestException.BAD_REQUEST,
                    "不支持的客户端消息类型：" + msg.getType().name());
        }
    }

    /** LIST_ROOMS → {@code ROOM_LIST|rooms}，rooms 为各 RoomInfo.encode() 以 ';' 拼接，空列表发送空字段。 */
    private void handleListRooms(ClientConnection conn) {
        List<RoomInfo> rooms = lobbyManager.listRooms();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rooms.size(); i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(rooms.get(i).encode());
        }
        conn.send(new Message(MessageType.ROOM_LIST, sb.toString()));
    }

    /** CREATE_ROOM|roomName：字段缺失 400；其余校验（410/400）由 LobbyManager.createRoom 负责。 */
    private void handleCreateRoom(Session session, Message msg) {
        requireField(msg, "roomName");
        lobbyManager.createRoom(session, msg.getField(0));
    }

    /** JOIN|roomId：字段缺失或非 int 400；其余（410/411/413/412）由 LobbyManager.joinRoom 负责。 */
    private void handleJoin(Session session, Message msg) {
        requireField(msg, "roomId");
        int roomId;
        try {
            roomId = Integer.parseInt(msg.getField(0));
        } catch (NumberFormatException e) {
            throw new RequestException(RequestException.BAD_REQUEST,
                    "请求格式错误：JOIN 字段 roomId 必须为整数");
        }
        lobbyManager.joinRoom(session, roomId);
    }

    /** READY|ready：字段缺失或非 0/1 → 400；不在房间 → 414；其余（房主 417 / 非等待 417）由 Room.setReady 负责。 */
    private void handleReady(Session session, Message msg) {
        requireField(msg, "ready");
        String raw = msg.getField(0);
        if (!"0".equals(raw) && !"1".equals(raw)) {
            throw new RequestException(RequestException.BAD_REQUEST,
                    "请求格式错误：READY 字段 ready 仅接受 0 或 1");
        }
        requireRoom(session).setReady(session, "1".equals(raw));
    }

    /** MOVE|dir|down：字段缺失/非法 400；仅 PLAYING 时转交 Room.deliverInput，否则静默忽略。 */
    private void handleMove(Session session, Message msg) {
        if (msg.getFieldCount() < 2) {
            throw new RequestException(RequestException.BAD_REQUEST,
                    "请求格式错误：MOVE 需要字段 dir 与 down");
        }
        String dirRaw = msg.getField(0);
        Direction dir = dirRaw.length() == 1 ? Direction.fromCode(dirRaw.charAt(0)) : null;
        if (dir == null) {
            throw new RequestException(RequestException.BAD_REQUEST,
                    "请求格式错误：MOVE 字段 dir 仅接受 U/D/L/R");
        }
        String downRaw = msg.getField(1);
        if (!"0".equals(downRaw) && !"1".equals(downRaw)) {
            throw new RequestException(RequestException.BAD_REQUEST,
                    "请求格式错误：MOVE 字段 down 仅接受 0 或 1");
        }
        Room room = session.getRoom();
        if (room != null && room.getState() == RoomState.PLAYING) {
            room.deliverInput(session.getPlayerId(), msg);
        }
    }

    /** BOMB：仅 PLAYING 时转交 Room.deliverInput，否则静默忽略。 */
    private void handleBomb(Session session, Message msg) {
        Room room = session.getRoom();
        if (room != null && room.getState() == RoomState.PLAYING) {
            room.deliverInput(session.getPlayerId(), msg);
        }
    }

    /** CHAT|text：字段缺失 400；文本非法（空/超长/含 '|' 或控制字符）405；不在房间 414；成功后由 Room 广播。 */
    private void handleChat(Session session, Message msg) {
        requireField(msg, "text");
        String text = msg.getField(0);
        // 字段取值（405）优先于成员关系（414），符合接口约定 §6 错误码优先级
        Room.validateChatText(text);
        Room room = session.getRoom();
        if (room == null) {
            throw new RequestException(RequestException.NOT_IN_ROOM, "你不在任何房间中");
        }
        room.broadcastChat(session, text);
    }

    /** 要求第 0 个字段存在，否则抛出 400。 */
    private static void requireField(Message msg, String fieldName) {
        if (msg.getFieldCount() < 1) {
            throw new RequestException(RequestException.BAD_REQUEST,
                    "请求格式错误：" + msg.getType().name() + " 缺少字段 " + fieldName);
        }
    }

    /** 要求会话在某个房间中，否则抛出 414。 */
    private static Room requireRoom(Session session) {
        Room room = session.getRoom();
        if (room == null) {
            throw new RequestException(RequestException.NOT_IN_ROOM, "你不在任何房间中");
        }
        return room;
    }

    // ==================== 畸形计数与错误应答 ====================

    private int incrementBadLines(ClientConnection conn) {
        return badLines.compute(conn, (k, v) -> v == null ? 1 : v + 1);
    }

    private void resetBadLines(ClientConnection conn) {
        badLines.remove(conn);
    }

    /** 发送 {@code ERROR|code|req|message}（{@code req} 为 null 时用空串）。 */
    private static void sendError(ClientConnection conn, int code, MessageType req, String message) {
        conn.send(new Message(MessageType.ERROR,
                String.valueOf(code),
                req == null ? "" : req.name(),
                message == null ? "" : message));
    }
}
