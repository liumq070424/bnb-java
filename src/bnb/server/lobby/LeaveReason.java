package bnb.server.lobby;

/**
 * 离开房间的原因（S-04，接口约定 §7.5）。
 *
 * <p>用于区分主动离开与断线：主动离开者会收到 {@code ROOM_LEFT|<roomId>}，断线者跳过该报文。
 */
public enum LeaveReason {

    /** 玩家主动离开（LEAVE_ROOM / 结算界面离开）。 */
    VOLUNTARY,

    /** 玩家断线（连接断开时由 {@link LobbyManager#logout(Session)} 触发）。 */
    DISCONNECTED
}
