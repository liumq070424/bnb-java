package bnb.server.game;

import bnb.common.GameConfig;

/**
 * 水泡实体（S-08）。
 *
 * <p>字段：编号 {@code id}（每局从 1 自增）、所在格 {@code (cx, cy)}、放置者 {@code ownerId}、
 * 放置瞬间锁定的威力 {@code power}、引信剩余毫秒 {@code fuseRemainMs}
 * （初始 {@link GameConfig#BOMB_DELAY_MS} = 3000，每 tick 按 {@link GameConfig#TICK_MS} 递减）。
 *
 * <p>快照 {@code bm} 列表项格式见接口约定 §5.3：{@code id,cx,cy,remainMs,power,ownerId}。
 * 由 {@link BombManager} 创建与管理；水泡的放置校验、占用查询、引信推进与爆炸标记均不在本类实现。
 */
public final class Bomb {

    /** 水泡编号（每局从 1 自增，全局唯一）。 */
    private final int id;

    /** 所在格列坐标。 */
    private final int cx;

    /** 所在格行坐标。 */
    private final int cy;

    /** 放置者玩家编号。 */
    private final int ownerId;

    /** 放置瞬间锁定的威力（爆炸范围，之后不随玩家变化）。 */
    private final int power;

    /** 引信剩余毫秒。 */
    private int fuseRemainMs;

    /** 是否已被 {@link BombManager#explodeNow(Bomb)} 标记为已爆炸。 */
    private boolean exploded = false;

    /**
     * 创建水泡（仅由 {@link BombManager} 调用）。
     *
     * @param id           水泡编号
     * @param cx           所在格列坐标
     * @param cy           所在格行坐标
     * @param ownerId      放置者玩家编号
     * @param power        锁定威力
     * @param fuseRemainMs 初始引信毫秒
     */
    Bomb(int id, int cx, int cy, int ownerId, int power, int fuseRemainMs) {
        this.id = id;
        this.cx = cx;
        this.cy = cy;
        this.ownerId = ownerId;
        this.power = power;
        this.fuseRemainMs = fuseRemainMs;
    }

    /** 返回水泡编号。 */
    public int getId() {
        return id;
    }

    /** 返回所在格列坐标。 */
    public int getCx() {
        return cx;
    }

    /** 返回所在格行坐标。 */
    public int getCy() {
        return cy;
    }

    /** 返回放置者玩家编号。 */
    public int getOwnerId() {
        return ownerId;
    }

    /** 返回放置时锁定的威力。 */
    public int getPower() {
        return power;
    }

    /** 返回引信剩余毫秒（最小 0）。 */
    public int getFuseRemainMs() {
        return fuseRemainMs;
    }

    /** 是否已被 {@link BombManager#explodeNow(Bomb)} 标记为已爆炸。 */
    public boolean isExploded() {
        return exploded;
    }

    /**
     * 推进引信：扣除指定毫秒，结果不小于 0。
     *
     * @param deltaMs 扣除毫秒数
     */
    void decrementFuse(int deltaMs) {
        fuseRemainMs = Math.max(0, fuseRemainMs - deltaMs);
    }

    /** 标记为已爆炸（由 {@link BombManager#explodeNow(Bomb)} 调用）。 */
    void markExploded() {
        exploded = true;
    }

    /**
     * 编码为快照 {@code bm} 列表项：{@code id,cx,cy,remainMs,power,ownerId}。
     *
     * @return 水泡快照子串
     */
    public String encodeSnapshot() {
        return id + "," + cx + "," + cy + "," + fuseRemainMs + "," + power + "," + ownerId;
    }

    @Override
    public String toString() {
        return "Bomb{id=" + id + ", cx=" + cx + ", cy=" + cy + ", ownerId=" + ownerId
                + ", power=" + power + ", fuseRemainMs=" + fuseRemainMs + ", exploded=" + exploded + "}";
    }
}
