package bnb.client.state;

import bnb.common.GameConfig;

/**
 * 客户端一次性特效（C-08）：固定生命周期，到期由 {@link ClientGameState} 清理。
 *
 * <p>类型与时长：
 * <ul>
 *   <li>{@link Type#BLAST}：新出现的水柱格爆炸特效，300ms；</li>
 *   <li>{@link Type#BOX_BREAK}：地图 {@code '2'→'0'} 碎箱粒子，400ms；</li>
 *   <li>{@link Type#DEATH}：玩家 {@code alive 1→0} 阵亡特效，400ms（位置用固定点坐标）。</li>
 * </ul>
 */
public final class Effect {

    /** 效果类型。 */
    public enum Type {
        BLAST, BOX_BREAK, DEATH
    }

    /** 爆炸特效持续时间（毫秒）。 */
    public static final long BLAST_DURATION_MS = 300L;
    /** 碎箱特效持续时间（毫秒）。 */
    public static final long BOX_BREAK_DURATION_MS = 400L;
    /** 阵亡特效持续时间（毫秒）。 */
    public static final long DEATH_DURATION_MS = 400L;

    private final Type type;
    private final int x;
    private final int y;
    private final int fixedX;
    private final int fixedY;
    private final long startTimeMs;
    private final long durationMs;

    private Effect(Type type, int x, int y, int fixedX, int fixedY, long startTimeMs, long durationMs) {
        this.type = type;
        this.x = x;
        this.y = y;
        this.fixedX = fixedX;
        this.fixedY = fixedY;
        this.startTimeMs = startTimeMs;
        this.durationMs = durationMs;
    }

    /** 创建新出现水柱格的爆炸特效（300ms）。 */
    public static Effect blast(int idx, long startTimeMs) {
        int x = idx % GameConfig.MAP_COLS;
        int y = idx / GameConfig.MAP_COLS;
        return new Effect(Type.BLAST, x, y, x * 1000 + 500, y * 1000 + 500,
                startTimeMs, BLAST_DURATION_MS);
    }

    /** 创建软箱碎裂特效（400ms）。 */
    public static Effect boxBreak(int x, int y, long startTimeMs) {
        return new Effect(Type.BOX_BREAK, x, y, x * 1000 + 500, y * 1000 + 500,
                startTimeMs, BOX_BREAK_DURATION_MS);
    }

    /** 创建阵亡特效（400ms，按死亡玩家固定点位置）。 */
    public static Effect death(int fixedX, int fixedY, long startTimeMs) {
        int x = Math.floorDiv(fixedX, 1000);
        int y = Math.floorDiv(fixedY, 1000);
        return new Effect(Type.DEATH, x, y, fixedX, fixedY, startTimeMs, DEATH_DURATION_MS);
    }

    public Type getType() {
        return type;
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public int getFixedX() {
        return fixedX;
    }

    public int getFixedY() {
        return fixedY;
    }

    public long getStartTimeMs() {
        return startTimeMs;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public long getEndTimeMs() {
        return startTimeMs + durationMs;
    }

    /** 在指定时刻是否已过期。 */
    public boolean isExpired(long nowMs) {
        return nowMs - startTimeMs >= durationMs;
    }

    /** 剩余时间（毫秒，最小 0）。 */
    public long getRemainingMs(long nowMs) {
        return Math.max(0L, durationMs - (nowMs - startTimeMs));
    }

    /** 播放进度 [0, 1]（用于渲染淡出/扩散）。 */
    public double getProgress(long nowMs) {
        if (durationMs <= 0) {
            return 1.0;
        }
        double p = (nowMs - startTimeMs) / (double) durationMs;
        return Math.max(0.0, Math.min(1.0, p));
    }
}
