package bnb.server.lobby;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.net.ClientConnection;
import bnb.server.net.RequestException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 大厅 / 会话管理器（S-02，接口约定 §7.4）：负责登录、昵称唯一性、{@code playerId} 分配与登出清理。
 *
 * <p>本任务（S-02）只实现登录链路：
 * <ul>
 *   <li>{@link #login(ClientConnection, String)}：已登录 → 404（原会话不变）；昵称 trim 后匹配
 *       {@link GameConfig#NAME_REGEX}，空/非法 → 402；在线重名（精确匹配、区分大小写）→ 403；
 *       校验全部通过后才分配 {@code playerId}（从 1 自增，服务端生命周期内不复用，失败不占号），
 *       创建 {@link Session} 并绑定到 {@link ClientConnection#setSession(Session)}，
 *       随后发送 {@code LOGIN_OK|<playerId>}。</li>
 *   <li>{@link #logout(Session)}：释放昵称映射并解绑连接会话（幂等）；断线时由认证分发器调用。
 *       房间相关清理（离开房间等）留给 S-04。</li>
 * </ul>
 *
 * <p>线程安全：所有公开方法均以 {@code synchronized(this)} 保护，保证并发同名登录只有一个成功。
 */
public final class LobbyManager {

    /** 昵称 / 房间名校验正则（来自 GameConfig，预编译一次）。 */
    private static final Pattern NAME_PATTERN = Pattern.compile(GameConfig.NAME_REGEX);

    /** 在线昵称 → 会话（精确匹配、区分大小写；键为 trim 后的昵称）。 */
    private final Map<String, Session> sessionsByName = new HashMap<>();

    /** 下一个待分配的 playerId（从 1 开始；仅在登录成功时自增，失败不占号，永不复用）。 */
    private int nextPlayerId = 1;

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
     * 登出 / 断线清理（幂等）：若该会话仍是昵称映射的当前持有者则移除昵称映射；若连接仍绑定该会话则解绑
     * （{@code setSession(null)}）。不会关闭连接（断线场景连接已处于关闭流程）。
     *
     * <p>重复调用、或对已被同名新会话取代的旧会话调用，均不会影响当前在线会话。
     *
     * @param session 待清理的会话，可为 null（忽略）
     */
    public synchronized void logout(Session session) {
        if (session == null) {
            return;
        }
        if (sessionsByName.get(session.getName()) == session) {
            sessionsByName.remove(session.getName());
        }
        ClientConnection conn = session.getConnection();
        if (conn.getSession() == session) {
            conn.setSession(null);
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
