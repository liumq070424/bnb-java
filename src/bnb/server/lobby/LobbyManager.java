package bnb.server.lobby;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.game.GameScheduler;
import bnb.server.net.ClientConnection;
import bnb.server.net.RequestException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * 大厅 / 会话管理器（S-02、S-04，接口约定 §7.4）：负责登录、昵称唯一性、{@code playerId} 分配、登出清理，
 * 以及大厅房间表（创建、加入、离开、房间列表）。
 *
 * <p>登录链路（S-02）：
 * <ul>
 *   <li>{@link #login(ClientConnection, String)}：已登录 → 404（原会话不变）；昵称 trim 后匹配
 *       {@link GameConfig#NAME_REGEX}，空/非法 → 402；在线重名（精确匹配、区分大小写）→ 403；
 *       校验全部通过后才分配 {@code playerId}（从 1 自增，服务端生命周期内不复用，失败不占号），
 *       创建 {@link Session} 并绑定到 {@link ClientConnection#setSession(Session)}，
 *       随后发送 {@code LOGIN_OK|<playerId>}。</li>
 *   <li>{@link #logout(Session)}：先清理所在房间（按断线离开，房间为空则从房间表移除），
 *       再释放昵称映射并解绑连接会话（幂等）；断线时由认证分发器调用。</li>
 * </ul>
 *
 * <p>房间表（S-04）：
 * <ul>
 *   <li>{@link #listRooms()}：按 {@code roomId} 升序返回房间列表快照；</li>
 *   <li>{@link #createRoom(Session, String)}：房间号从 1 自增且不复用，房间名 trim 后校验 {@code NAME_REGEX}，
 *       不要求唯一，非法 → 400；创建者成为房主并立即加入；</li>
 *   <li>{@link #joinRoom(Session, int)}：不在房间（410）、房间存在（411）、状态与人数（413/412）；</li>
 *   <li>{@link #leaveRoom(Session)}：委托 {@link Room#leave(Session, LeaveReason)}（主动离开）。</li>
 * </ul>
 *
 * <p>线程安全：所有公开方法均以 {@code synchronized(this)} 保护；锁顺序固定为
 * {@code LobbyManager → Room}，持锁期间只做状态变更与 {@code ClientConnection.send} 入队（不阻塞 IO）。
 */
public final class LobbyManager {

    /** 昵称 / 房间名校验正则（来自 GameConfig，预编译一次）。 */
    private static final Pattern NAME_PATTERN = Pattern.compile(GameConfig.NAME_REGEX);

    /** 在线昵称 → 会话（精确匹配、区分大小写；键为 trim 后的昵称）。 */
    private final Map<String, Session> sessionsByName = new HashMap<>();

    /** 下一个待分配的 playerId（从 1 开始；仅在登录成功时自增，失败不占号，永不复用）。 */
    private int nextPlayerId = 1;

    /** 房间号 → 房间（房间号从 1 自增，不复用；空房间在成员全部离开后移除）。 */
    private final Map<Integer, Room> rooms = new HashMap<>();

    /** 下一个待分配的房间号（从 1 开始；仅创建房间时自增，房间销毁后不复用）。 */
    private int nextRoomId = 1;

    /** 共享对局调度器（由 ServerMain 在启动时注入；所有房间的 GameRoom 共用）。 */
    private volatile GameScheduler gameScheduler;

    /** 每局地图随机种子生成器（默认每局生成新随机种子；测试可注入固定序列）。 */
    private volatile LongSupplier gameSeedSupplier = () -> ThreadLocalRandom.current().nextLong();

    /**
     * 设置共享对局调度器（由 {@code ServerMain} 在启动时调用；也可供测试注入手动调度器）。
     *
     * @param gameScheduler 共享调度器，可为 null
     */
    public void setGameScheduler(GameScheduler gameScheduler) {
        this.gameScheduler = gameScheduler;
    }

    /** 返回当前共享对局调度器（未接入时为 null）。 */
    public GameScheduler getGameScheduler() {
        return gameScheduler;
    }

    /**
     * 设置每局地图随机种子生成器（测试注入用）。默认实现每局产生一个新的随机 long。
     *
     * @param supplier 种子生成器，不能为 null
     */
    public void setGameSeedSupplier(LongSupplier supplier) {
        this.gameSeedSupplier = Objects.requireNonNull(supplier, "supplier");
    }

    /** 生成下一局的随机种子（由 {@link Room} 在开局时调用）。 */
    long nextGameSeed() {
        return gameSeedSupplier.getAsLong();
    }

    /**
     * 处理登录（接口约定 §7.4）。
     *
     * <p>处理顺序：已登录检查（404）→ 昵称 trim 与合法性校验（402）→ 在线重名检查（403）→
     * 分配 playerId → 创建 Session → 绑定连接 → 发送 {@code LOGIN_OK|<playerId>}。
     * 任一校验失败抛出 {@link RequestException}（携带错误码与中文说明），不修改任何状态、不占号、不关闭连接。
     *
     * @param conn    发起登录的连接
     * @param rawName 客户端 {@code LOGIN} 消息的第 0 个字段（原始昵称，可能含首尾空白）
     * @return 登录成功后的会话
     * @throws RequestException 404 已登录 / 402 昵称不合法 / 403 昵称已被占用
     */
    public synchronized Session login(ClientConnection conn, String rawName) {
        Objects.requireNonNull(conn, "conn");
        if (conn.getSession() != null) {
            throw new RequestException(RequestException.ALREADY_LOGGED_IN, "你已登录");
        }
        String name = rawName == null ? "" : rawName.trim();
        if (!NAME_PATTERN.matcher(name).matches()) {
            throw new RequestException(RequestException.NAME_INVALID,
                    "昵称不合法：1–12 位中文、字母、数字或下划线");
        }
        if (sessionsByName.containsKey(name)) {
            throw new RequestException(RequestException.NAME_TAKEN, "昵称已被占用，请更换");
        }
        // 校验全部通过后才分配编号：失败的登录不会消耗 playerId
        int playerId = nextPlayerId++;
        Session session = new Session(playerId, name, conn);
        sessionsByName.put(name, session);
        conn.setSession(session);
        conn.send(new Message(MessageType.LOGIN_OK, String.valueOf(playerId)));
        return session;
    }

    /**
     * 登出 / 断线清理（幂等）：若该会话仍在房间中，先按 {@link LeaveReason#DISCONNECTED} 离开房间
     * （不断线者不发 {@code ROOM_LEFT}；房间无人则销毁并从房间表移除）；若该会话仍是昵称映射的当前持有者
     * 则移除昵称映射；若连接仍绑定该会话则解绑（{@code setSession(null)}）。不会关闭连接（断线场景连接已处于关闭流程）。
     *
     * <p>重复调用、或对已被同名新会话取代的旧会话调用，均不会影响当前在线会话。
     *
     * @param session 待清理的会话，可为 null（忽略）
     */
    public synchronized void logout(Session session) {
        if (session == null) {
            return;
        }
        Room room = session.getRoom();
        if (room != null) {
            try {
                room.leave(session, LeaveReason.DISCONNECTED);
            } catch (RequestException e) {
                if (e.getCode() != RequestException.NOT_IN_ROOM) {
                    throw e;
                }
            }
        }
        if (sessionsByName.get(session.getName()) == session) {
            sessionsByName.remove(session.getName());
        }
        ClientConnection conn = session.getConnection();
        if (conn.getSession() == session) {
            conn.setSession(null);
        }
    }

    // ==================== 大厅 / 房间表（S-04） ====================

    /**
     * 返回房间列表快照，按 {@code roomId} 升序排列。
     *
     * @return 房间列表（不可变快照，元素为 {@link RoomInfo}）
     */
    public synchronized List<RoomInfo> listRooms() {
        List<RoomInfo> list = new ArrayList<>(rooms.size());
        for (Room room : rooms.values()) {
            list.add(room.toInfo());
        }
        list.sort((a, b) -> Integer.compare(a.roomId(), b.roomId()));
        return List.copyOf(list);
    }

    /**
     * 创建房间并立即以创建者为房主加入（接口约定 §5.1 / §7.4）。
     *
     * <p>校验顺序：会话已登录（401）→ 不在任何房间（410）→ 房间名 trim 后匹配
     * {@link GameConfig#NAME_REGEX}（非法/空 → 400；房间名不要求唯一）。创建成功后房间号从 1 自增，
     * 创建者收到 {@code ROOM_JOINED}，房间内广播 {@code ROOM_UPDATE}。
     *
     * @param s       创建者会话
     * @param rawName 房间名原始输入（可含首尾空白）
     * @return 新创建的房间
     * @throws RequestException 401 未登录 / 410 已在房间 / 400 房间名不合法
     */
    public synchronized Room createRoom(Session s, String rawName) {
        if (s == null) {
            throw new RequestException(RequestException.NOT_LOGGED_IN, "请先登录");
        }
        if (s.getRoom() != null) {
            throw new RequestException(RequestException.ALREADY_IN_ROOM, "你已在房间中");
        }
        String name = rawName == null ? "" : rawName.trim();
        if (!NAME_PATTERN.matcher(name).matches()) {
            throw new RequestException(RequestException.BAD_REQUEST,
                    "房间名不合法：1–12 位中文、字母、数字或下划线");
        }
        int roomId = nextRoomId++;
        Room room = new Room(this, roomId, name);
        rooms.put(roomId, room);
        try {
            room.join(s);
        } catch (RuntimeException e) {
            rooms.remove(roomId, room);
            throw e;
        }
        return room;
    }

    /**
     * 加入指定房间（接口约定 §5.1 / §7.4）。
     *
     * <p>校验顺序：会话已登录（401）→ 不在任何房间（410）→ 房间存在（411）→
     * 房间状态为 WAITING（413）→ 人数未满（412）。成功后加入者收到 {@code ROOM_JOINED}，
     * 房间内所有成员（含加入者）收到 {@code ROOM_UPDATE}。
     *
     * @param s      要加入的会话
     * @param roomId 目标房间号
     * @return 加入的房间
     * @throws RequestException 401 未登录 / 410 已在房间 / 411 房间不存在 / 413 非等待阶段 / 412 满员
     */
    public synchronized Room joinRoom(Session s, int roomId) {
        if (s == null) {
            throw new RequestException(RequestException.NOT_LOGGED_IN, "请先登录");
        }
        if (s.getRoom() != null) {
            throw new RequestException(RequestException.ALREADY_IN_ROOM, "你已在房间中");
        }
        Room room = rooms.get(roomId);
        if (room == null) {
            throw new RequestException(RequestException.ROOM_NOT_FOUND, "房间不存在或已解散");
        }
        room.join(s);
        return room;
    }

    /**
     * 离开当前房间（主动离开，接口约定 §7.4 / §7.5）。
     *
     * <p>调用 {@link Room#leave(Session, LeaveReason)}（{@link LeaveReason#VOLUNTARY}）；
     * 若离开后房间无人，由 {@link Room} 回调 {@link #onRoomEmpty(Room)} 从房间表移除。
     *
     * @param s 要离开的会话
     * @throws RequestException 401 未登录 / 414 不在任何房间
     */
    public synchronized void leaveRoom(Session s) {
        if (s == null) {
            throw new RequestException(RequestException.NOT_LOGGED_IN, "请先登录");
        }
        Room room = s.getRoom();
        if (room == null) {
            throw new RequestException(RequestException.NOT_IN_ROOM, "你不在任何房间中");
        }
        room.leave(s, LeaveReason.VOLUNTARY);
    }

    /**
     * 房间变空后的清理回调（由 {@link Room#leave} 在释放 Room 锁之后调用；持锁顺序 LobbyManager → Room）。
     *
     * @param room 可能已变空的房间
     */
    synchronized void onRoomEmpty(Room room) {
        if (room == null) {
            return;
        }
        synchronized (room) {
            if (room.isEmpty() && rooms.get(room.getRoomId()) == room) {
                rooms.remove(room.getRoomId());
            }
        }
    }

    /** 当前在线（已登录）人数。 */
    public synchronized int onlineCount() {
        return sessionsByName.size();
    }

    /** 昵称当前是否在线（精确匹配、区分大小写；调用方负责已 trim）。 */
    public synchronized boolean isNameOnline(String name) {
        return sessionsByName.containsKey(name);
    }

    /** 按昵称查找在线会话（精确匹配）；不存在返回 null。 */
    public synchronized Session findByName(String name) {
        return sessionsByName.get(name);
    }

    /** 当前全部在线会话的快照（按 playerId 升序）。 */
    public synchronized List<Session> onlineSessions() {
        List<Session> list = new ArrayList<>(sessionsByName.values());
        list.sort((a, b) -> Integer.compare(a.getPlayerId(), b.getPlayerId()));
        return list;
    }
}
