package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.PlayerState;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * 对局内玩家实体（S-06 快照基础状态 + S-07 移动/方向栈/固定点坐标）。
 *
 * <p>初值：威力 {@code GameConfig.DEFAULT_EXPLOSION_RANGE = 1}、水泡上限
 * {@code GameConfig.INITIAL_BOMB_LIMIT = 1}、速度 {@code GameConfig.INITIAL_SPEED = 1}、
 * 状态 {@link PlayerState#ALIVE}（存活）、击杀 0、朝向统一为 {@link Direction#DOWN}（{@code D}）。
 *
 * <p>移动模型（S-07）：
 * <ul>
 *   <li>逐格移动：{@code fromX/fromY} → {@code toX/toY}，{@code moving} 表示正在推进当前一步；
 *       {@code moveElapsedMs} 为本步已用毫秒，本步耗时在起步瞬间锁定为
 *       {@code GameConfig.moveIntervalMs(speed)}，中途速度变化不影响当前步；</li>
 *   <li>{@code progress() = min(1, moveElapsedMs / 本步耗时)}，固定点坐标在 from 到 to 之间线性插值并四舍五入；</li>
 *   <li>{@code x/y} 为己落位的格子（移动中仍是起点格，落位时更新为目标格）；</li>
 *   <li>{@code pressedDirs} 为方向栈，最近按下在栈顶（{@link Deque#peekFirst()}）；</li>
 *   <li>死亡冻结（{@link #markDead()}）：清空方向栈、停止推进，但保留死亡瞬间的
 *       {@code from/to/moveElapsedMs}，固定点仍按进度插值，所在格仍按 {@link #cellOf(int[])} 进度归属。</li>
 * </ul>
 *
 * <p>快照 {@code pl} 子字段顺序见接口约定 §5.3：
 * {@code id,fx,fy,dir,alive,power,maxBombs,speed,kills}，其中 {@code fx,fy} 为固定点坐标。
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

    /** 当前已落位的格子列坐标（移动中仍为起点格，落位后更新）。 */
    private int x;

    /** 当前已落位的格子行坐标。 */
    private int y;

    /** 当前步起点格列坐标（空闲时等于 x）。 */
    private int fromX;

    /** 当前步起点格行坐标（空闲时等于 y）。 */
    private int fromY;

    /** 当前步目标格列坐标（空闲时等于 x）。 */
    private int toX;

    /** 当前步目标格行坐标（空闲时等于 y）。 */
    private int toY;

    /** 是否正在推进当前一步（存活时可推进）。 */
    private boolean moving = false;

    /** 是否因死亡冻结在移动途中（moving=false 但仍保留 from/to/elapsed 并按进度显示）。 */
    private boolean stepFrozen = false;

    /** 当前步已用毫秒。 */
    private int moveElapsedMs = 0;

    /** 当前步锁定的总耗时（毫秒，起步时按速度计算）。 */
    private int moveDurationMs = 0;

    /** 方向栈：最近按下在栈顶。 */
    private final Deque<Direction> pressedDirs = new ArrayDeque<>();

    /** 朝向（初始统一为 D；仅成功起步时更新）。 */
    private Direction facing = Direction.DOWN;

    /** 玩家状态（初始存活）。 */
    private PlayerState state = PlayerState.ALIVE;

    /** 威力（爆炸范围），初始 1。 */
    private int power = GameConfig.DEFAULT_EXPLOSION_RANGE;

    /** 可同时放置的水泡上限，初始 1。 */
    private int maxBombs = GameConfig.INITIAL_BOMB_LIMIT;

    /** 速度等级，初始 1；只能通过 {@link #setSpeed(int)} 修改。 */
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
        this.fromX = x;
        this.fromY = y;
        this.toX = x;
        this.toY = y;
    }

    // ==================== 基础属性 ====================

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

    /** 返回当前已落位的所在格列坐标。 */
    public int getX() {
        return x;
    }

    /** 返回当前已落位的所在格行坐标。 */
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

    /**
     * 受控设置威力（S-10 道具系统 / 测试使用）。
     *
     * <p>只接受 {@code GameConfig.DEFAULT_EXPLOSION_RANGE ~ GameConfig.MAX_EXPLOSION_RANGE}（1..5）；
     * 只影响之后放置的水泡，已放置水泡的威力已在放置时锁定。
     *
     * @param power 新威力
     * @throws IllegalArgumentException 威力超出允许范围
     */
    public void setPower(int power) {
        if (power < GameConfig.DEFAULT_EXPLOSION_RANGE || power > GameConfig.MAX_EXPLOSION_RANGE) {
            throw new IllegalArgumentException(
                    "威力必须在 " + GameConfig.DEFAULT_EXPLOSION_RANGE + " ~ " + GameConfig.MAX_EXPLOSION_RANGE
                            + " 之间，实际为 " + power);
        }
        this.power = power;
    }

    /**
     * 受控设置水泡上限（S-10 道具系统 / 测试使用）。
     *
     * <p>只接受 {@code GameConfig.INITIAL_BOMB_LIMIT ~ GameConfig.MAX_BOMB_LIMIT}（1..5）；
     * 提升后立即可用于后续放置校验。
     *
     * @param maxBombs 新水泡上限
     * @throws IllegalArgumentException 水泡上限超出允许范围
     */
    public void setMaxBombs(int maxBombs) {
        if (maxBombs < GameConfig.INITIAL_BOMB_LIMIT || maxBombs > GameConfig.MAX_BOMB_LIMIT) {
            throw new IllegalArgumentException(
                    "水泡上限必须在 " + GameConfig.INITIAL_BOMB_LIMIT + " ~ " + GameConfig.MAX_BOMB_LIMIT
                            + " 之间，实际为 " + maxBombs);
        }
        this.maxBombs = maxBombs;
    }

    /** 返回速度等级。 */
    public int getSpeed() {
        return speed;
    }

    /**
     * 受控设置速度等级（S-10 道具系统 / 测试使用）。
     *
     * <p>只接受 {@code GameConfig.INITIAL_SPEED ~ GameConfig.MAX_SPEED}（1..5）；
     * 速度变化只影响之后起步的新一步，当前步耗时不变。
     *
     * @param speed 新速度等级
     * @throws IllegalArgumentException 速度超出允许范围
     */
    public void setSpeed(int speed) {
        if (speed < GameConfig.INITIAL_SPEED || speed > GameConfig.MAX_SPEED) {
            throw new IllegalArgumentException(
                    "速度等级必须在 " + GameConfig.INITIAL_SPEED + " ~ " + GameConfig.MAX_SPEED
                            + " 之间，实际为 " + speed);
        }
        this.speed = speed;
    }

    /** 返回击杀数。 */
    public int getKills() {
        return kills;
    }

    /** 返回已存活毫秒数。 */
    public int getSurvivedMs() {
        return survivedMs;
    }

    /**
     * 击杀数 +1（S-11 击杀归属结算；自身死亡同 tick 仍可被调用）。
     */
    public void addKill() {
        kills++;
    }

    /**
     * 设置存活时长（毫秒，S-11 死亡 / 离开 / 回合结束时结算）。
     *
     * @param survivedMs 存活毫秒数（>= 0）
     * @throws IllegalArgumentException 参数为负
     */
    public void setSurvivedMs(int survivedMs) {
        if (survivedMs < 0) {
            throw new IllegalArgumentException("存活时长不能为负：" + survivedMs);
        }
        this.survivedMs = survivedMs;
    }

    // ==================== 移动状态（S-07） ====================

    /** 返回当前步起点格列坐标（空闲时等于 {@link #getX()}）。 */
    public int getFromX() {
        return fromX;
    }

    /** 返回当前步起点格行坐标（空闲时等于 {@link #getY()}）。 */
    public int getFromY() {
        return fromY;
    }

    /** 返回当前步目标格列坐标（空闲时等于 {@link #getX()}）。 */
    public int getToX() {
        return toX;
    }

    /** 返回当前步目标格行坐标（空闲时等于 {@link #getY()}）。 */
    public int getToY() {
        return toY;
    }

    /** 是否正在推进当前一步。 */
    public boolean isMoving() {
        return moving;
    }

    /** 返回当前步已用毫秒数。 */
    public int getMoveElapsedMs() {
        return moveElapsedMs;
    }

    /** 返回当前步锁定的总耗时（毫秒；空闲时为 0）。 */
    public int getMoveDurationMs() {
        return moveDurationMs;
    }

    /**
     * 返回当前步进度：{@code min(1, moveElapsedMs / 本步耗时)}；空闲时为 1.0。
     */
    public double progress() {
        if (!moving && !stepFrozen) {
            return 1.0;
        }
        if (moveDurationMs <= 0) {
            return 1.0;
        }
        return Math.min(1.0, (double) moveElapsedMs / moveDurationMs);
    }

    /** 返回方向栈快照（栈顶在前；最近按下在栈顶；返回副本，修改不影响内部状态）。 */
    public Deque<Direction> getPressedDirs() {
        return new ArrayDeque<>(pressedDirs);
    }

    /** 返回栈顶期望方向；栈空返回 {@code null}。 */
    public Direction peekDirection() {
        return pressedDirs.peekFirst();
    }

    /**
     * 按下方向（{@code MOVE|dir|1}）：先去重再压到栈顶；重复按下不产生副作用。
     *
     * @param dir 方向
     */
    public void pressDirection(Direction dir) {
        if (dir == null) {
            return;
        }
        pressedDirs.remove(dir);
        pressedDirs.addFirst(dir);
    }

    /**
     * 松开方向（{@code MOVE|dir|0}）：从栈中移除；未按下时重复松开不报错。
     *
     * @param dir 方向
     */
    public void releaseDirection(Direction dir) {
        if (dir == null) {
            return;
        }
        pressedDirs.remove(dir);
    }

    /**
     * 受控死亡入口（S-11 判定 / 测试模拟）：清空方向栈并停止继续推进。
     *
     * <p>若死亡瞬间正在移动，保留 {@code from/to/moveElapsedMs/moveDurationMs}，
     * 固定点坐标继续按死亡瞬间进度插值，{@link #cellOf(int[])} 仍按进度归属，
     * 不会跳回起点或直接跳到目标格。幂等。
     */
    public void markDead() {
        if (state == PlayerState.DEAD) {
            return;
        }
        state = PlayerState.DEAD;
        pressedDirs.clear();
        if (moving) {
            moving = false;
            stepFrozen = true;
        }
    }

    // ==================== 位置与固定点 ====================

    /** 快照固定点 x 坐标：静止时为 x×1000，移动中在 from→to 间线性插值四舍五入。 */
    public int fixedX() {
        if (!moving && !stepFrozen) {
            return x * FIXED_POINT_SCALE;
        }
        return interpolate(fromX, toX);
    }

    /** 快照固定点 y 坐标：静止时为 y×1000，移动中在 from→to 间线性插值四舍五入。 */
    public int fixedY() {
        if (!moving && !stepFrozen) {
            return y * FIXED_POINT_SCALE;
        }
        return interpolate(fromY, toY);
    }

    /** 线性插值并四舍五入到固定点整数。 */
    private int interpolate(int from, int to) {
        return (int) Math.round((from + (to - from) * progress()) * FIXED_POINT_SCALE);
    }

    /**
     * 所在格（接口约定 §5.3 / §7.7）：静止时为当前格；移动中（含死亡冻结）进度
     * {@code >= 0.5} 记目标格，否则记起点格。
     *
     * @param out 输出数组，至少 2 个元素：{@code out[0] = x}、{@code out[1] = y}
     */
    public void cellOf(int[] out) {
        Objects.requireNonNull(out, "out");
        if (out.length < 2) {
            throw new IllegalArgumentException("out 长度至少为 2");
        }
        if (!moving && !stepFrozen) {
            out[0] = x;
            out[1] = y;
            return;
        }
        if (progress() >= 0.5) {
            out[0] = toX;
            out[1] = toY;
        } else {
            out[0] = fromX;
            out[1] = fromY;
        }
    }

    // ==================== 移动推进内部接口（仅 GameRoom 调用） ====================

    /**
     * 开始一步移动：锁定本步耗时并更新朝向。
     *
     * @param dir     移动方向
     * @param targetX 目标格列坐标
     * @param targetY 目标格行坐标
     */
    void startStep(Direction dir, int targetX, int targetY) {
        this.fromX = x;
        this.fromY = y;
        this.toX = targetX;
        this.toY = targetY;
        this.moving = true;
        this.stepFrozen = false;
        this.moveElapsedMs = 0;
        this.moveDurationMs = GameConfig.moveIntervalMs(speed);
        this.facing = dir;
    }

    /** 推进当前步已用时间（仅移动中有效）。 */
    void advanceElapsed(int deltaMs) {
        if (moving) {
            moveElapsedMs += deltaMs;
        }
    }

    /** 设置当前步已用时间（用于落位后结转剩余时间到下一步，仅移动中有效）。 */
    void setElapsed(int elapsedMs) {
        if (moving) {
            moveElapsedMs = elapsedMs;
        }
    }

    /** 当前步是否已完成（{@code moveElapsedMs >= 本步耗时}）。 */
    boolean isStepComplete() {
        return moving && moveElapsedMs >= moveDurationMs;
    }

    /**
     * 完成当前步：落位到目标格并返回超出本步耗时的剩余毫秒。
     *
     * @return {@code moveElapsedMs - 本步耗时}（>= 0）
     */
    int finishStep() {
        int leftover = moveElapsedMs - moveDurationMs;
        x = toX;
        y = toY;
        fromX = x;
        fromY = y;
        toX = x;
        toY = y;
        moving = false;
        stepFrozen = false;
        moveElapsedMs = 0;
        moveDurationMs = 0;
        return leftover;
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
