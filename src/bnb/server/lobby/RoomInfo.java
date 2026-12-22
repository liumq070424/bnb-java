package bnb.server.lobby;

/**
 * 房间列表项快照（S-04，接口约定 §5.3 / §7.4）。
 *
 * <p>用于 {@code ROOM_LIST} 的 {@code rooms} 字段，格式为
 * {@code roomId,roomName,cur,max,state,hostId}，多项以 {@code ';'} 分隔，房间按 {@code roomId} 升序排列。
 *
 * @param roomId   房间号（从 1 自增，不复用）
 * @param roomName 房间名（已 trim）
 * @param cur      当前人数
 * @param max      人数上限（固定 {@code GameConfig.MAX_PLAYERS_PER_ROOM}）
 * @param state    房间状态
 * @param hostId   房主 {@code playerId}
 */
public record RoomInfo(int roomId, String roomName, int cur, int max, RoomState state, int hostId) {

    /**
     * 编码为协议字段格式：{@code roomId,roomName,cur,max,state,hostId}。
     *
     * @return 房间列表项字符串
     */
    public String encode() {
        return roomId + "," + roomName + "," + cur + "," + max + "," + state.name() + "," + hostId;
    }
}
