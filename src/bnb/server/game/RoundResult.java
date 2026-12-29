package bnb.server.game;

import java.util.Objects;

/**
 * 回合结算结果（S-11，接口约定 §5.4 / §7.7）。
 *
 * <p>由 {@link RoundJudge#checkEnd(java.util.List, int, java.util.Set)} 产出，
 * {@link GameRoom} 在回合结束时通过 {@link RoundListener#onRoundOver(RoundResult)} 交给
 * {@code Room} 广播 {@code GAME_OVER|reason|winner|stats}。
 *
 * @param reason   结束原因：{@link #LAST_SURVIVOR} / {@link #ALL_DEAD} / {@link #TIMEOUT} /
 *                 {@link #OPPONENTS_LEFT}
 * @param winnerId 胜者玩家编号；平局（或全部淘汰、超时、剩余者已死）为 0
 * @param stats    结算统计：全部开局玩家按 {@code playerId} 升序的
 *                 {@code id,kills,survivedMs,alive;...}
 */
public record RoundResult(String reason, int winnerId, String stats) {

    /** 最后存活者获胜。 */
    public static final String LAST_SURVIVOR = "LAST_SURVIVOR";

    /** 全部玩家淘汰（平局）。 */
    public static final String ALL_DEAD = "ALL_DEAD";

    /** 回合限时耗尽（平局）。 */
    public static final String TIMEOUT = "TIMEOUT";

    /** 其余对局玩家全部离开/断线。 */
    public static final String OPPONENTS_LEFT = "OPPONENTS_LEFT";

    public RoundResult {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(stats, "stats");
    }
}
