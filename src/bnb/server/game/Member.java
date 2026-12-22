package bnb.server.game;

/**
 * 对局成员快照（S-06，传给 {@link GameRoom} 的成员信息）。
 *
 * <p>成员列表顺序即槽位顺序（加入房间顺序），槽位 0..3 依次对应四个出生点。
 *
 * @param playerId 玩家编号（全局唯一）
 * @param name     昵称
 */
public record Member(int playerId, String name) {
}
