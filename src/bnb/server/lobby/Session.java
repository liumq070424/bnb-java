package bnb.server.lobby;

import bnb.server.net.ClientConnection;

import java.util.Objects;

/**
 * 已登录玩家的会话（S-02，接口约定 §7.4）。
 *
 * <p>会话持有玩家身份（全局唯一 {@code playerId}）、昵称与所属连接；由
 * {@link LobbyManager#login(ClientConnection, String)} 在登录成功后创建并绑定到
 * {@link ClientConnection#setSession(Session)}（登录态唯一真源）。
 *
 * <p>S-04 起会话持有当前所在房间引用 {@code Room room}：由 {@link LobbyManager} / {@link Room}
 * 在加入、离开、断线清理时维护（同一时刻至多属于一个房间，未加入任何房间时为 {@code null}）。
 */
public final class Session {

    /** 全局唯一玩家编号（服务端生命周期内自增、不复用；仅登录成功时分配）。 */
    private final int playerId;

    /** 昵称（已 trim，匹配 NAME_REGEX；在线期间唯一，区分大小写）。 */
    private final String name;

    /** 所属连接。 */
    private final ClientConnection connection;

    /** 当前所在房间；未加入任何房间时为 null（由 LobbyManager / Room 在锁内维护）。 */
    private volatile Room room;

    /**
     * 创建会话（由 {@link LobbyManager#login} 调用）。
     *
     * @param playerId   玩家编号
     * @param name       昵称（已规范化）
     * @param connection 所属连接
     */
    public Session(int playerId, String name, ClientConnection connection) {
        this.playerId = playerId;
        this.name = Objects.requireNonNull(name, "name");
        this.connection = Objects.requireNonNull(connection, "connection");
    }

    /** 返回全局唯一玩家编号。 */
    public int getPlayerId() {
        return playerId;
    }

    /** 返回昵称（已 trim）。 */
    public String getName() {
        return name;
    }

    /** 返回所属连接。 */
    public ClientConnection getConnection() {
        return connection;
    }

    /** 返回当前所在房间；未加入任何房间时返回 {@code null}。 */
    public Room getRoom() {
        return room;
    }

    /** 设置当前所在房间（由 LobbyManager / Room 在持有相应锁时调用；传入 {@code null} 表示离开房间）。 */
    void setRoom(Room room) {
        this.room = room;
    }

    @Override
    public String toString() {
        return "Session{playerId=" + playerId + ", name='" + name + "', remote=" + connection.getRemoteAddress() + "}";
    }
}
