package bnb.server.game;

import bnb.common.GameConfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 水泡管理器（S-08）：水泡放置校验、占用查询、引信倒计时、到期输出与 {@code explodeNow} 预留。
 *
 * <p>职责边界：只管理水泡本身；水柱展开、连锁爆炸、软箱摧毁、道具掉落、死亡判定与
 * {@code GAME_OVER} 由 S-09 ~ S-11 实现。{@link #advance(int)} 返回本 tick 到期水泡，
 * 由后续 {@code ExplosionSystem} 消费，本任务不做爆炸处理。
 *
 * <p>本类不是线程安全的，应由对局线程串行访问（与 {@link GameRoom} 约束一致）。
 */
public final class BombManager implements BombOccupancy {

    /** 当前活跃水泡，按编号升序维护（编号单调递增，追加即有序，移除保持顺序）。 */
    private final List<Bomb> activeBombs = new ArrayList<>();

    /** 格子占用索引：{@code cellKey -> 活跃水泡}。 */
    private final Map<Integer, Bomb> occupied = new HashMap<>();

    /** 下一枚水泡编号（每局从 1 开始自增）。 */
    private int nextBombId = 1;

    /**
     * 尝试放置水泡（放置条件全部满足才成功，否则静默返回 {@code false}）。
     *
     * <p>条件：玩家非 null 且存活；未在移动（格子对齐的空闲状态）；
     * 该玩家当前活跃水泡数小于其 {@code maxBombs}；玩家所在格没有活跃水泡。
     * 阶段须为 PLAYING 由调用方（{@link GameRoom} 的输入消费时机）保证。
     *
     * <p>放置成功时生成新水泡：编号每局从 1 自增，所在格为玩家当前逻辑格，
     * {@code power} 锁定为玩家当前威力，{@code fuseRemainMs = BOMB_DELAY_MS (3000)}。
     *
     * @param player 放置者
     * @return 成功放置返回 {@code true}
     */
    public boolean tryPlace(PlayerEntity player) {
        if (player == null || !player.isAlive() || player.isMoving()) {
            return false;
        }
        if (activeCountOf(player.getId()) >= player.getMaxBombs()) {
            return false;
        }
        int cx = player.getX();
        int cy = player.getY();
        int key = cellKey(cx, cy);
        if (occupied.containsKey(key)) {
            return false;
        }
        Bomb bomb = new Bomb(nextBombId++, cx, cy, player.getId(), player.getPower(), GameConfig.BOMB_DELAY_MS);
        activeBombs.add(bomb);
        occupied.put(key, bomb);
        return true;
    }

    /**
     * 查询指定格上的活跃水泡（接口约定 §7.7）。
     *
     * @param x 格列坐标
     * @param y 格行坐标
     * @return 该格的活跃水泡；无则返回 {@link Optional#empty()}
     */
    public Optional<Bomb> bombAt(int x, int y) {
        return Optional.ofNullable(occupied.get(cellKey(x, y)));
    }

    /**
     * 指定格是否存在活跃水泡（{@link BombOccupancy} 实现，供 S-07 移动碰撞判定使用）。
     *
     * @param x 格列坐标
     * @param y 格行坐标
     * @return 存在活跃水泡返回 {@code true}
     */
    @Override
    public boolean hasBombAt(int x, int y) {
        return occupied.containsKey(cellKey(x, y));
    }

    /**
     * 推进一 tick：所有活跃水泡引信减少 {@link GameConfig#TICK_MS} = 20ms；
     * {@code fuseRemainMs <= 0} 的水泡移出活跃列表与占用索引，并按编号升序返回。
     *
     * <p>到期水泡的爆炸结算由后续 {@code ExplosionSystem} 负责，本方法不生成水柱。
     *
     * @param tickIndex 当前 tick 序号（预留用于后续系统对齐时间轴，本方法不依赖它计时）
     * @return 本 tick 到期（已移出活跃列表）的水泡列表，按编号升序
     */
    public List<Bomb> advance(int tickIndex) {
        List<Bomb> expired = new ArrayList<>();
        Iterator<Bomb> it = activeBombs.iterator();
        while (it.hasNext()) {
            Bomb bomb = it.next();
            bomb.decrementFuse(GameConfig.TICK_MS);
            if (bomb.getFuseRemainMs() <= 0) {
                it.remove();
                removeOccupancy(bomb);
                expired.add(bomb);
            }
        }
        return expired;
    }

    /**
     * 返回当前全部活跃水泡（按编号升序的不可变快照）。
     *
     * @return 活跃水泡列表
     */
    public List<Bomb> active() {
        return List.copyOf(activeBombs);
    }

    /**
     * 返回指定玩家当前活跃水泡数量（用于上限判断；已爆炸/已到期水泡不计入）。
     *
     * @param ownerId 玩家编号
     * @return 活跃水泡数
     */
    public int activeCountOf(int ownerId) {
        int count = 0;
        for (Bomb bomb : activeBombs) {
            if (bomb.getOwnerId() == ownerId) {
                count++;
            }
        }
        return count;
    }

    /**
     * 立即标记指定活跃水泡为已爆炸，并从活跃列表与占用查询中移除（幂等）。
     *
     * <p>用于后续连锁引爆预留：调用后该水泡不再出现在 {@link #active()}、{@link #bombAt(int, int)}、
     * {@link #hasBombAt(int, int)}，且后续 {@link #advance(int)} 不会再次返回它，其主人
     * {@link #activeCountOf(int)} 减 1。非活跃/已处理水泡调用为空操作。
     *
     * @param bomb 待立即引爆的水泡（可为 null）
     */
    public void explodeNow(Bomb bomb) {
        if (bomb == null || bomb.isExploded()) {
            return;
        }
        if (activeBombs.remove(bomb)) {
            bomb.markExploded();
            removeOccupancy(bomb);
        }
    }

    /** 若占用索引中该格仍是此水泡则移除。 */
    private void removeOccupancy(Bomb bomb) {
        int key = cellKey(bomb.getCx(), bomb.getCy());
        if (occupied.get(key) == bomb) {
            occupied.remove(key);
        }
    }

    /** 格坐标编码为占用索引键。 */
    private static int cellKey(int x, int y) {
        return y * GameConfig.MAP_COLS + x;
    }
}
