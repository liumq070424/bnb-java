package bnb.server.game;

/**
 * 活跃水柱格（S-09，S-10 增补 {@code batch}）。
 *
 * <p>同一格被多枚水泡水柱覆盖时（接口约定 §5.3 / 设计说明 §5.3）：
 * {@code expireAt} 取所有覆盖中的最大值；{@code ownerId} 与 {@code seq} 取 {@code seq} 最小的来源；
 * {@code batch} 取所有覆盖中最新一次爆炸批次的较大值（S-10 道具保护判定使用）。
 *
 * @param ownerId  来源水泡的放置者玩家编号（击杀归属依据，S-11 使用）
 * @param seq      来源水泡的爆炸序号（每局从 1 开始单调递增，跨 tick 不重置）
 * @param expireAt 水柱到期时刻（毫秒，相对 {@link ExplosionSystem} 的模拟时间轴 {@code nowMs}）
 * @param batch    最新覆盖该格的爆炸批次（每次 {@link ExplosionSystem#process} 递增；同一 tick 连锁同批次）
 */
public record BlastCell(int ownerId, int seq, int expireAt, int batch) {

    /**
     * 相对指定当前时间返回剩余持续时间（毫秒，最小 0）。
     *
     * @param nowMs 当前模拟时刻（{@link ExplosionSystem#getNowMs()}）
     * @return 剩余毫秒
     */
    public int remainingMs(int nowMs) {
        return Math.max(0, expireAt - nowMs);
    }

    /** 水柱在指定时刻是否已到期。 */
    public boolean isExpiredAt(int nowMs) {
        return expireAt <= nowMs;
    }
}
