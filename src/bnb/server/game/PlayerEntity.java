package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.PlayerState;

/**
 * 对局内玩家实体（S-06 快照所需的最小状态；移动/水泡/道具等玩法字段的推进由 S-07 ~ S-11 实现）。
 *
 * <p>初值：威力 {@code GameConfig.DEFAULT_EXPLOSION_RANGE = 1}、水泡上限
 * {@code GameConfig.INITIAL_BOMB_LIMIT = 1}、速度 {@code GameConfig.INITIAL_SPEED = 1}、
 * 状态 {@link PlayerState#ALIVE}（存活）、击杀 0、朝向统一为 {@link Direction#DOWN}（{@code D}）。
 *
 * <p>快照 {@code pl} 子字段顺序见接口约定 §5.3：
 * {@code id,fx,fy,dir,alive,power,maxBombs,speed,kills}，其中 {@code fx = x * 1000}、{@code fy = y * 1000}。
 */
public final class PlayerEntity {

    /** 固定点坐标倍率：格坐标 × 1000。 */
    public static final int FIXED_POINT_SCALE = 1000;

    /** 玩家编号（全局唯一）。 */
    private final int id;

    /** 昵称。 */
    private final String name;

    /** 槽位下标（0 起，等于房间中的加入顺序）。 */
    private final int slot;

    /** 当前所在格列坐标（静止时即逻辑位置）。 */
    private int x;

    /** 当前所在格行坐标。 */
    private int y;

    /** 朝向（初始统一为 D）。 */
    private Direction facing = Direction.DOWN;

    /** 玩家状态（初始存活）。 */
    private PlayerState state = PlayerState.ALIVE;

    /** 威力（爆炸范围），初始 1。 */
    private int power = GameConfig.DEFAULT_EXPLOSION_RANGE;

    /** 可同时放置的水泡上限，初始 1。 */
    private int maxBombs = GameConfig.INITIAL_BOMB_LIMIT;

    /** 速度等级，初始 1。 */
    private int speed = GameConfig.INITIAL_SPEED;

    /** 击杀数，初始 0。 */
    private int kills = 0;

    /** 存活时长（毫秒，按 tick 累计；S-11 使用）。 */
    private int survivedMs = 0;

    /**
     * 创建玩家实体（由 {@link GameRoom} 构造时按槽位出生点初始化）。
     *
     * @param id   玩家编号
     * @param name 昵称
     * @param slot 槽位下标
     * @param x    出生格列坐标
     * @param y    出生格行坐标
     */
    public PlayerEntity(int id, String name, int slot, int x, int y) {
        this.id = id;
        this.name = name;
        this.slot = slot;
        this.x = x;
        this.y = y;
    }

    /** 返回玩家编号。 */
    public int getId() {
        return id;
    }

    /** 返回昵称。 */
    public String getName() {
        return name;
    }

    /** 返回槽位下标（0 起）。 */
    public int getSlot() {
        return slot;
    }

    /** 返回当前所在格列坐标。 */
    public int getX() {
        return x;
    }

    /** 返回当前所在格行坐标。 */
    public int getY() {
        return y;
    }

    /** 返回朝向。 */
    public Direction getFacing() {
        return facing;
    }

    /** 返回玩家状态。 */
    public PlayerState getState() {
        return state;
    }

    /** 当前是否存活。 */
    public boolean isAlive() {
        return state == PlayerState.ALIVE;
    }

    /** 返回威力。 */
    public int getPower() {
        return power;
    }

    /** 返回水泡上限。 */
    public int getMaxBombs() {
        return maxBombs;
    }

    /** 返回速度等级。 */
    public int getSpeed() {
        return speed;
    }

    /** 返回击杀数。 */
    public int getKills() {
        return kills;
    }

    /** 返回已存活毫秒数。 */
    public int getSurvivedMs() {
        return survivedMs;
    }

    /** 快照固定点 x 坐标（格坐标 × 1000；静止时）。 */
    public int fixedX() {
        return x * FIXED_POINT_SCALE;
    }

    /** 快照固定点 y 坐标（格坐标 × 1000；静止时）。 */
    public int fixedY() {
        return y * FIXED_POINT_SCALE;
    }

    /**
     * 编码为快照 {@code pl} 列表项：{@code id,fx,fy,dir,alive,power,maxBombs,speed,kills}。
     *
     * @return 玩家快照子串
     */
    public String encodeSnapshot() {
        return id + ","
                + fixedX() + ","
                + fixedY() + ","
                + facing.getCode() + ","
                + (isAlive() ? 1 : 0) + ","
                + power + ","
                + maxBombs + ","
                + speed + ","
                + kills;
    }
}
