package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.TileType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 爆炸传播与连锁引爆系统（S-09）。
 *
 * <p>每局创建一个独立实例：爆炸序号 {@code seq} 从 1 开始跨 tick 单调递增，水柱状态随对局重置。
 * 每 tick（{@link GameRoom} ④ 阶段）调用 {@link #process(List, GameMap, BombManager)}：
 * <ol>
 *   <li>先把已有水柱的剩余时间减少 {@link GameConfig#TICK_MS} = 20ms，移除剩余时间 ≤ 0 的水柱；</li>
 *   <li>再处理本 tick {@link BombManager#advance(int)} 返回的到期水泡（按 id 升序），
 *       依次展开十字水柱并处理连锁引爆；新水柱持续 {@link GameConfig#EXPLOSION_DURATION_MS} = 400ms，
 *       当次快照记为 400ms，20 个 tick 后消失。</li>
 * </ol>
 *
 * <p>传播规则（设计说明 §5.3）：
 * <ul>
 *   <li>每取出一个水泡分配一个 {@code seq}（从 1 起全局单调递增，跨 tick 不重置），
 *       先覆盖自身格，再按上、下、左、右四个方向逐格展开；</li>
 *   <li>越界或 {@link TileType#WALL}：不覆盖，该方向停止；</li>
 *   <li>{@link TileType#BOX}：覆盖该格，调用 {@link GameMap#destroyBox(int, int)} 销毁并记录/回调，该方向停止；</li>
 *   <li>遇到其他活跃水泡：覆盖该格，调用 {@link BombManager#explodeNow(Bomb)} 立即移除并加入队列尾部，该方向停止；</li>
 *   <li>空地：覆盖后继续；水柱不阻挡移动。</li>
 * </ul>
 *
 * <p>同一个水泡在一次连锁中只处理一次（按水泡 id 记录已入队集合，不以 {@code isExploded} 判断是否跳过）。
 * 同一格被多次覆盖时 {@code expireAt} 取最大值，{@code ownerId}/{@code seq} 取 {@code seq} 最小的来源。
 *
 * <p>本类不做死亡判定、击杀、{@code DEAD}/{@code GAME_OVER}、道具掉落与道具销毁（S-10/S-11）。
 * 本类不是线程安全的，应由对局线程串行访问。
 */
public final class ExplosionSystem {

    /** 展开方向顺序：上、下、左、右。 */
    private static final Direction[] DIRECTIONS = {
            Direction.UP, Direction.DOWN, Direction.LEFT, Direction.RIGHT
    };

    /** 当前活跃水柱：{@code idx -> BlastCell}，按 idx 升序维护。 */
    private final Map<Integer, BlastCell> blasts = new TreeMap<>();

    /** 模拟时间轴当前时刻（毫秒）；每次 process 前进一个 TICK_MS。 */
    private int nowMs = 0;

    /** 已分配的最大爆炸序号（每局从 1 开始，每次处理一枚水泡 +1）。 */
    private int lastSeq = 0;

    /** 爆炸批次：每次 process 调用递增（同一 tick 连锁水柱同批次；S-10 道具保护判定使用）。 */
    private int currentBatch = 0;

    /** 软箱被摧毁回调（供 S-10 接入；默认空实现）。 */
    private BoxDestroyedListener boxDestroyedListener = BoxDestroyedListener.NONE;

    /**
     * 设置软箱被摧毁回调（S-10 接入；对局开始前设置）。
     *
     * @param listener 回调（null 视为空实现）
     */
    public void setBoxDestroyedListener(BoxDestroyedListener listener) {
        this.boxDestroyedListener = listener == null ? BoxDestroyedListener.NONE : listener;
    }

    /**
     * 推进一个爆炸阶段（每个 PLAYING tick 调用一次，即使没有新的到期水泡）。
     *
     * @param newlyExpired 本 tick 到期水泡（来自 {@link BombManager#advance(int)}；可为空或 null）
     * @param map          本局地图
     * @param bombs        本局水泡管理器（占用查询与连锁 {@code explodeNow}）
     * @return 本 tick 爆炸结算结果（被摧毁软箱格与当前活跃水柱）
     */
    public ExplosionResult process(List<Bomb> newlyExpired, GameMap map, BombManager bombs) {
        Objects.requireNonNull(map, "map");
        Objects.requireNonNull(bombs, "bombs");

        // 1. 推进已有水柱并移除到期项（新水柱在本 tick 末尾按 400ms 加入）
        nowMs += GameConfig.TICK_MS;
        currentBatch++;
        blasts.entrySet().removeIf(entry -> entry.getValue().isExpiredAt(nowMs));

        // 2. 初始队列：到期水泡按 id 升序；已处理/已入队集合保证同一水泡只处理一次
        List<int[]> destroyedBoxes = new ArrayList<>();
        List<Bomb> queue = new ArrayList<>();
        Set<Integer> seenIds = new HashSet<>();
        if (newlyExpired != null) {
            List<Bomb> sorted = new ArrayList<>(newlyExpired);
            sorted.sort(Comparator.comparingInt(Bomb::getId));
            for (Bomb bomb : sorted) {
                if (bomb != null && seenIds.add(bomb.getId())) {
                    queue.add(bomb);
                }
            }
        }
        int newExpireAt = nowMs + GameConfig.EXPLOSION_DURATION_MS;

        // 3. 广度优先展开连锁（队列尾部追加，按出队顺序分配 seq）
        int head = 0;
        while (head < queue.size()) {
            Bomb bomb = queue.get(head++);
            int seq = ++lastSeq;
            int ownerId = bomb.getOwnerId();
            // 先覆盖自身所在格
            cover(bomb.getCx(), bomb.getCy(), ownerId, seq, newExpireAt, currentBatch);
            // 再按上、下、左、右展开
            for (Direction dir : DIRECTIONS) {
                for (int i = 1; i <= bomb.getPower(); i++) {
                    int x = bomb.getCx() + dir.getDx() * i;
                    int y = bomb.getCy() + dir.getDy() * i;
                    if (!map.inBounds(x, y)) {
                        break;
                    }
                    TileType tile = map.tileAt(x, y);
                    if (tile == TileType.WALL) {
                        break;
                    }
                    cover(x, y, ownerId, seq, newExpireAt, currentBatch);
                    if (tile == TileType.BOX) {
                        map.destroyBox(x, y);
                        destroyedBoxes.add(new int[]{x, y});
                        boxDestroyedListener.onBoxDestroyed(x, y);
                        break;
                    }
                    Optional<Bomb> otherOpt = bombs.bombAt(x, y);
                    if (otherOpt.isPresent()) {
                        Bomb other = otherOpt.get();
                        bombs.explodeNow(other);
                        if (seenIds.add(other.getId())) {
                            queue.add(other);
                        }
                        break;
                    }
                }
            }
        }

        return new ExplosionResult(blasts, destroyedBoxes, currentBatch);
    }

    /**
     * 覆盖单格并合并水柱来源。
     *
     * <p>已有水柱时：{@code expireAt} 取最大值；{@code ownerId}/{@code seq} 取 {@code seq} 最小的来源；
     * {@code batch} 取最新覆盖批次（最大值）。
     */
    private void cover(int x, int y, int ownerId, int seq, int expireAt, int batch) {
        int idx = y * GameConfig.MAP_COLS + x;
        BlastCell old = blasts.get(idx);
        if (old == null) {
            blasts.put(idx, new BlastCell(ownerId, seq, expireAt, batch));
            return;
        }
        int mergedExpireAt = Math.max(old.expireAt(), expireAt);
        int mergedBatch = Math.max(old.batch(), batch);
        if (seq < old.seq()) {
            blasts.put(idx, new BlastCell(ownerId, seq, mergedExpireAt, mergedBatch));
        } else {
            blasts.put(idx, new BlastCell(old.ownerId(), old.seq(), mergedExpireAt, mergedBatch));
        }
    }

    /**
     * 返回当前全部活跃水柱格（按 idx 升序的不可变映射），供 STATE {@code bl} 与 S-11 死亡判定使用。
     *
     * @return {@code idx -> BlastCell}
     */
    public Map<Integer, BlastCell> activeBlasts() {
        return Collections.unmodifiableMap(new TreeMap<>(blasts));
    }

    /**
     * 查询指定格的活跃水柱。
     *
     * @param x 格列坐标
     * @param y 格行坐标
     * @return 该格活跃水柱（含 ownerId、seq、expireAt）；无则返回空
     */
    public Optional<BlastCell> blastAt(int x, int y) {
        if (x < 0 || x >= GameConfig.MAP_COLS || y < 0 || y >= GameConfig.MAP_ROWS) {
            return Optional.empty();
        }
        return Optional.ofNullable(blasts.get(y * GameConfig.MAP_COLS + x));
    }

    /** 指定格是否存在活跃水柱。 */
    public boolean hasBlastAt(int x, int y) {
        return blastAt(x, y).isPresent();
    }

    /** 返回模拟时间轴当前时刻（毫秒）。 */
    public int getNowMs() {
        return nowMs;
    }

    /** 返回本局已分配的最大爆炸序号（测试观测；未爆炸过为 0）。 */
    public int getLastSeq() {
        return lastSeq;
    }

    /** 返回最近一次 process 的爆炸批次（测试观测）。 */
    public int getCurrentBatch() {
        return currentBatch;
    }
}
