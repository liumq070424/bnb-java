package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.ItemType;
import bnb.common.Message;
import bnb.common.MessageType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 单局对局实例（S-06 主循环骨架与 {@code STATE} 快照；玩法由 S-07 ~ S-11 补充）。
 *
 * <p>构造约定（接口约定 §7.6）：
 * <ul>
 *   <li>{@code members} 按加入顺序（槽位顺序）依次分配到四个出生点
 *       {@code (1,1)}、{@code (13,1)}、{@code (1,11)}、{@code (13,11)}；</li>
 *   <li>地图使用 {@link GameMap#createDefault(long)} 以 {@code seed} 生成；</li>
 *   <li>玩家初始威力 1、水泡上限 1、速度 1、存活、击杀 0、朝向 D；</li>
 *   <li>阶段 {@link Phase#COUNTDOWN}，{@code phaseRemain = GameConfig.COUNTDOWN_MS = 3000}。</li>
 * </ul>
 *
 * <p>单线程约束：除 {@link #enqueueInput(int, Message)}、{@link #onPlayerLeft(int)}、
 * {@link #cancel()} 与只读构造外，所有状态只在调度线程的 {@link #tick()} 中读写。
 *
 * <p>{@link #tick()} 固定顺序（S-06 / S-10 / S-11）：
 * <ol>
 *   <li>① 消费输入队列（{@code MOVE}/{@code BOMB}/{@code PlayerLeft}）；倒计时阶段与结束阶段丢弃不缓存；</li>
 *   <li>② 更新玩家移动（S-07：方向栈驱动逐格移动、碰撞判定、落位事件）；</li>
 *   <li>③ 水泡倒计时（S-08：活跃水泡引信递减、到期移出）；</li>
 *   <li>④ 爆炸与连锁结算（S-09：水柱衰减、十字传播、连锁引爆；软箱摧毁掉落；水柱清理旧道具）；</li>
 *   <li>④后 死亡结算（S-11：收集并统一应用水柱命中，更新存活/击杀/存活时长）；</li>
 *   <li>⑤ 道具拾取（S-10：仅仍存活且本 tick 落位的玩家逐条拾取）；</li>
 *   <li>⑥ 胜负判定（S-11：仅在本 tick 有死亡、到达限时或处理了离开事件时调用）；</li>
 *   <li>⑦ 广播 {@code STATE}/{@code DEAD}；每 {@link GameConfig#SNAPSHOT_INTERVAL_TICKS} 个 tick 一次快照，
 *       有死亡的 tick 额外补发一份含死亡结果的快照（与正常快照点合并），随后发送 {@code DEAD}；
 *       回合结束则先发最终快照与 {@code DEAD}，再回调 {@link RoundListener#onRoundOver(RoundResult)}。</li>
 * </ol>
 *
 * <p>阶段计时：每个 tick 递减 {@code phaseRemain} {@link GameConfig#TICK_MS} 毫秒。
 * {@code COUNTDOWN} 减到 0 的同一个 tick 切到 {@link Phase#PLAYING} 并将 {@code phaseRemain} 置为
 * {@link GameConfig#ROUND_TIME_LIMIT_MS}（180000）；{@code PLAYING} 的 elapsed 全部由 tick 推导
 * （{@code ROUND_TIME_LIMIT_MS - phaseRemainMs}）。到达限时的那个 tick 仍完整执行本 tick 的②~⑥
 * 后再结算（同 tick 死亡与超时冲突时死亡结果优先），纯超时且无死亡不补发额外 {@code STATE}。
 *
 * <p>快照格式严格按接口约定 §5.3：字段顺序为 {@code tick, phase, remain, map, pl, bm, bl, it}，
 * 列表为空时保留空字段；{@code pl} 按玩家 id 升序；{@code bm} 为当前活跃水泡按 id 升序
 * （S-08）；{@code bl} 为当前活跃水柱按 idx 升序（S-09）；{@code it} 为当前地上道具
 * 按 (y,x) 升序（S-10）。
 */
public class GameRoom {

    /** 四个出生点：按槽位 0..3 对应左上、右上、左下、右下。 */
    private static final int[][] SPAWN_POINTS = {
            {1, 1}, {13, 1}, {1, 11}, {13, 11}
    };

    /** 对局阶段（协议 {@code STATE.phase} 编码：0 倒计时 / 1 对战 / 2 结束）。 */
    public enum Phase {
        /** 倒计时阶段。 */
        COUNTDOWN(0),
        /** 对战阶段。 */
        PLAYING(1),
        /** 结束阶段。 */
        OVER(2);

        private final int code;

        Phase(int code) {
            this.code = code;
        }

        /** 返回协议 phase 编码（0 / 1 / 2）。 */
        public int getCode() {
            return code;
        }
    }

    /** 本局地图随机种子。 */
    private final long seed;

    /** 本局地图。 */
    private final GameMap map;

    /** 玩家列表（槽位顺序，不可变列表）。 */
    private final List<PlayerEntity> players;

    /** 广播回调（Room 入队）。 */
    private final RoundListener listener;

    /** 线程安全输入队列：任意线程只能入队，调度线程在 tick 开头消费/丢弃。 */
    private final ConcurrentLinkedQueue<InputEvent> inputQueue = new ConcurrentLinkedQueue<>();

    /** 本局水泡管理器（S-08：放置、占用、引信、到期输出）。 */
    private final BombManager bombManager;

    /** 本局爆炸与连锁系统（S-09：水柱状态与爆炸序号随对局重置）。 */
    private final ExplosionSystem explosionSystem = new ExplosionSystem();

    /** 本局道具管理器（S-10：掉落、销毁与拾取）。 */
    private final ItemManager itemManager;

    /** 本局死亡/胜负判定器（S-11）；无状态纯逻辑，可跨局复用但按实例持有便于测试与语义清晰。 */
    private final RoundJudge roundJudge = new RoundJudge();

    /** 本局已离开/断线的玩家编号集合（累计；用于 OPPONENTS_LEFT 判定；只由调度线程修改）。 */
    private final Set<Integer> leftPlayerIds = new LinkedHashSet<>();

    /** 水泡占用查询（S-07 碰撞判定；默认使用本局 {@link #bombManager}，测试可注入假查询）。 */
    private BombOccupancy bombOccupancy;

    /** 落位事件回调（S-07 兼容保留；正式拾取不依赖它，见 {@link #tickLandings}）。 */
    private LandingListener landingListener = LandingListener.NONE;

    /** 本 tick ② 阶段产生的落位事件（每条 {playerId, x, y}），在 ⑤ 阶段处理拾取后清空。 */
    private final List<int[]> tickLandings = new ArrayList<>();

    /** 所属调度器（由 GameScheduler.register 注入；用于取消/结束时注销）。 */
    private volatile GameScheduler scheduler;

    /** 当前阶段（只由调度线程修改）。 */
    private Phase phase = Phase.COUNTDOWN;

    /** 当前阶段剩余毫秒（按 tick 累计，不读墙钟）。 */
    private int phaseRemainMs = GameConfig.COUNTDOWN_MS;

    /** 已执行 tick 总数（从 1 起；用于每 2 tick 快照节奏）。 */
    private int tickCounter = 0;

    /** 已广播 STATE 的序号（从 1 起严格递增，对应 STATE 的 tick 字段）。 */
    private int snapshotTick = 0;

    /** 已消费处理的输入事件数（测试可观测；倒计时丢弃不计入）。 */
    private int processedInputCount = 0;

    /** 取消标志（任意线程可置位；取消后不再 tick/不再广播）。 */
    private volatile boolean cancelled = false;

    /** 是否已产生回合结算并结束（只由调度线程置位；每局至多一次）。 */
    private boolean roundOver = false;

    /** 本局结算结果（未结束时为 null）。 */
    private RoundResult roundResult;

    /**
     * 创建对局实例。
     *
     * @param members  成员列表（按加入顺序即槽位顺序，1 ~ MAX_PLAYERS_PER_ROOM 人）
     * @param seed     地图随机种子
     * @param listener 广播回调（不能为 null）
     */
    public GameRoom(List<Member> members, long seed, RoundListener listener) {
        this(members, seed, listener, new BombManager(), null, null);
    }

    /**
     * 创建对局实例并注入水泡占用查询（保留给移动测试使用假查询；本局仍创建自己的 {@link BombManager}）。
     *
     * @param members       成员列表（按加入顺序即槽位顺序，1 ~ MAX_PLAYERS_PER_ROOM 人）
     * @param seed          地图随机种子
     * @param listener      广播回调（不能为 null）
     * @param bombOccupancy 水泡占用查询（用于 S-07 移动碰撞判定，不能为 null）
     */
    public GameRoom(List<Member> members, long seed, RoundListener listener, BombOccupancy bombOccupancy) {
        this(members, seed, listener, new BombManager(), Objects.requireNonNull(bombOccupancy, "bombOccupancy"), null);
    }

    /**
     * 创建对局实例并注入道具管理器（测试可注入带固定种子的 {@code Random} 的 {@link ItemManager}）。
     *
     * @param members     成员列表（按加入顺序即槽位顺序，1 ~ MAX_PLAYERS_PER_ROOM 人）
     * @param seed        地图随机种子
     * @param listener    广播回调（不能为 null）
     * @param itemManager 道具管理器（不能为 null；默认使用 {@code new Random(seed)} 创建）
     */
    public GameRoom(List<Member> members, long seed, RoundListener listener, ItemManager itemManager) {
        this(members, seed, listener, new BombManager(), null, Objects.requireNonNull(itemManager, "itemManager"));
    }

    /**
     * 创建对局实例并同时注入水泡占用查询与道具管理器。
     *
     * @param members       成员列表
     * @param seed          地图随机种子
     * @param listener      广播回调
     * @param bombOccupancy 水泡占用查询（不能为 null）
     * @param itemManager   道具管理器（不能为 null）
     */
    public GameRoom(List<Member> members, long seed, RoundListener listener,
                    BombOccupancy bombOccupancy, ItemManager itemManager) {
        this(members, seed, listener, new BombManager(),
                Objects.requireNonNull(bombOccupancy, "bombOccupancy"),
                Objects.requireNonNull(itemManager, "itemManager"));
    }

    /**
     * 统一构造：{@code bombOccupancy} 为 null 时默认使用本局 {@code bombManager}；
     * {@code itemManager} 为 null 时使用 {@code new Random(seed)} 创建。
     */
    private GameRoom(List<Member> members, long seed, RoundListener listener,
                     BombManager bombManager, BombOccupancy bombOccupancy, ItemManager itemManager) {
        Objects.requireNonNull(members, "members");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.bombManager = Objects.requireNonNull(bombManager, "bombManager");
        this.bombOccupancy = bombOccupancy == null ? bombManager : bombOccupancy;
        this.itemManager = itemManager == null ? new ItemManager(new Random(seed)) : itemManager;
        if (members.isEmpty() || members.size() > GameConfig.MAX_PLAYERS_PER_ROOM) {
            throw new IllegalArgumentException("对局成员数必须在 1 ~ " + GameConfig.MAX_PLAYERS_PER_ROOM
                    + " 之间，实际为 " + members.size());
        }
        this.seed = seed;
        this.map = GameMap.createDefault(seed);
        List<PlayerEntity> list = new ArrayList<>(members.size());
        for (int slot = 0; slot < members.size(); slot++) {
            Member m = Objects.requireNonNull(members.get(slot), "members[" + slot + "]");
            int[] spawn = SPAWN_POINTS[slot];
            list.add(new PlayerEntity(m.playerId(), m.name(), slot, spawn[0], spawn[1]));
        }
        this.players = List.copyOf(list);
    }

    // ==================== 只读查询 / 调度器内部接入 ====================

    /** 返回本局地图种子。 */
    public long getSeed() {
        return seed;
    }

    /** 返回本局地图。 */
    public GameMap getMap() {
        return map;
    }

    /** 返回玩家列表（槽位顺序，不可变）。 */
    public List<PlayerEntity> getPlayers() {
        return players;
    }

    /** 返回当前阶段。 */
    public Phase getPhase() {
        return phase;
    }

    /** 返回当前阶段剩余毫秒。 */
    public int getPhaseRemainMs() {
        return phaseRemainMs;
    }

    /** 返回已执行 tick 总数（测试观测）。 */
    public int getTickCounter() {
        return tickCounter;
    }

    /** 返回下一次/最近一次快照序号（已广播的 STATE tick 值）。 */
    public int getSnapshotTick() {
        return snapshotTick;
    }

    /** 已消费处理（非倒计时丢弃）的输入事件数（测试观测）。 */
    public int getProcessedInputCount() {
        return processedInputCount;
    }

    /** 当前输入队列中待处理事件数（测试观测）。 */
    public int getPendingInputCount() {
        return inputQueue.size();
    }

    /** 对局是否已结束（回合已结算或已取消）。 */
    public boolean isFinished() {
        return cancelled || roundOver;
    }

    /** 是否已被取消。 */
    public boolean isCancelled() {
        return cancelled;
    }

    /** 本轮是否已结束（已产生回合结算结果并发出 {@code GAME_OVER} 回调）。 */
    public boolean isRoundOver() {
        return roundOver;
    }

    /** 返回本局结算结果（未结束时为 {@code null}；S-11）。 */
    public RoundResult getRoundResult() {
        return roundResult;
    }

    /** 由调度器注册时注入自身引用。 */
    void attachScheduler(GameScheduler scheduler) {
        this.scheduler = scheduler;
    }

    /**
     * 注入/替换水泡占用查询（用于移动碰撞判定；默认使用本局 {@link #bombManager}）。
     *
     * @param bombOccupancy 水泡占用查询（不能为 null）
     */
    public void setBombOccupancy(BombOccupancy bombOccupancy) {
        this.bombOccupancy = Objects.requireNonNull(bombOccupancy, "bombOccupancy");
    }

    /** 返回本局水泡管理器（S-08；供测试与后续 S-09 爆炸系统使用）。 */
    public BombManager getBombManager() {
        return bombManager;
    }

    /** 返回本局爆炸与连锁系统（S-09；供测试与后续 S-10/S-11 使用）。 */
    public ExplosionSystem getExplosionSystem() {
        return explosionSystem;
    }

    /** 返回本局道具管理器（S-10；供测试与后续系统使用）。 */
    public ItemManager getItemManager() {
        return itemManager;
    }

    /**
     * 设置落位事件回调（S-10 拾取接入；测试可采集落位事件）。
     *
     * @param landingListener 落位回调（不能为 null；传 null 视为忽略）
     */
    public void setLandingListener(LandingListener landingListener) {
        this.landingListener = landingListener == null ? LandingListener.NONE : landingListener;
    }

    // ==================== 输入入口（任意线程，仅入队） ====================

    /**
     * 投递客户端输入消息（{@code MOVE|dir|down} / {@code BOMB}），线程安全、非阻塞。
     *
     * <p>消息格式非法或对局已结束/已取消时直接忽略；倒计时阶段的事件在 tick 开头统一丢弃、不缓存。
     *
     * @param playerId 操作者玩家编号（取自会话）
     * @param msg      输入消息
     */
    public void enqueueInput(int playerId, Message msg) {
        if (msg == null || cancelled || roundOver) {
            return;
        }
        MessageType type = msg.getType();
        if (type == MessageType.MOVE) {
            if (msg.getFieldCount() < 2) {
                return;
            }
            String dirRaw = msg.getField(0);
            Direction dir = dirRaw.length() == 1 ? Direction.fromCode(dirRaw.charAt(0)) : null;
            String downRaw = msg.getField(1);
            if (dir == null || (!"0".equals(downRaw) && !"1".equals(downRaw))) {
                return;
            }
            inputQueue.offer(new InputEvent.Move(playerId, dir, "1".equals(downRaw)));
        } else if (type == MessageType.BOMB) {
            inputQueue.offer(new InputEvent.Bomb(playerId));
        }
    }

    /**
     * 线程安全投递"玩家离开"事件，下一 tick 开头处理（S-12 接入；当前仅入队并在 tick 消费/丢弃）。
     *
     * @param playerId 离开的玩家编号
     */
    public void onPlayerLeft(int playerId) {
        if (cancelled || roundOver) {
            return;
        }
        inputQueue.offer(new InputEvent.PlayerLeft(playerId));
    }

    /**
     * 取消对局（幂等，任意线程可调用）：清空输入队列、从调度器注销，并确保此后再无 tick 与快照广播。
     */
    public void cancel() {
        if (cancelled) {
            return;
        }
        cancelled = true;
        inputQueue.clear();
        GameScheduler s = scheduler;
        if (s != null) {
            s.unregister(this);
        }
    }

    // ==================== 主循环 ====================

    /**
     * 推进一个 tick（仅由 {@link GameScheduler} 调度线程调用；测试可手动连续调用）。
     *
     * <p>阶段计时先按 {@link GameConfig#TICK_MS} 递减（确保首快照在 COUNTDOWN 第 2 tick 的 remain=2960）；
     * 随后按固定顺序执行 ①~⑥，最后在每 {@link GameConfig#SNAPSHOT_INTERVAL_TICKS} 个 tick 广播一次
     * {@code STATE}；有死亡的 tick 额外补发一份含死亡结果的 {@code STATE}（与正常快照点合并不重复），
     * 随后按 {@code playerId} 升序发送 {@code DEAD}；回合结束先发送最终快照与 {@code DEAD}，
     * 再回调 {@link RoundListener#onRoundOver(RoundResult)} 并停表取消调度。
     */
    public void tick() {
        if (cancelled || roundOver) {
            return;
        }
        tickCounter++;
        Phase phaseAtStart = phase;
        boolean timeLimitReached = false;

        // 阶段计时推进（全部由 tick 累计毫秒推导）
        if (phase == Phase.COUNTDOWN) {
            phaseRemainMs -= GameConfig.TICK_MS;
            if (phaseRemainMs <= 0) {
                phase = Phase.PLAYING;
                phaseRemainMs = GameConfig.ROUND_TIME_LIMIT_MS;
            }
        } else if (phase == Phase.PLAYING) {
            phaseRemainMs -= GameConfig.TICK_MS;
            if (phaseRemainMs <= 0) {
                phaseRemainMs = 0;
                // 到达限时的 tick 仍完整执行本 tick 的②~⑥后再结算
                timeLimitReached = true;
            }
        } else {
            return;
        }

        List<RoundJudge.DeathEvent> deaths = List.of();
        Optional<RoundResult> result = Optional.empty();

        // ① 消费输入队列；倒计时阶段（含本 tick 切入 PLAYING 的情况）一律丢弃、不缓存
        if (phaseAtStart == Phase.PLAYING) {
            int playingElapsedMs = playingElapsedMs();
            boolean leftProcessed = consumeInputs(playingElapsedMs);
            // ② 更新玩家移动（S-07）
            updateMovement();
            // ③ 水泡倒计时（S-08）：返回本 tick 到期水泡
            List<Bomb> newlyExpired = updateBombs();
            // ④ 爆炸与连锁结算（S-09）：即使无新到期泡也推进已有水柱
            ExplosionResult explosionResult = updateExplosions(newlyExpired);
            // ④ 后续：按本 tick 被毁软箱顺序逐个判定掉落（正式掉落，不依赖可被外部覆盖的 BoxDestroyedListener）
            for (int[] destroyedBox : explosionResult.getDestroyedBoxes()) {
                itemManager.onBoxDestroyed(destroyedBox[0], destroyedBox[1], explosionResult.getBlastBatch());
            }
            // ④ 收尾：用当前活跃水柱清理旧道具（先于死亡与拾取）
            itemManager.expireUnderBlasts(explosionResult.getActiveBlasts());
            // ④后 死亡结算（S-11）：先收集本 tick 所有死亡再统一应用；早于⑤拾取
            deaths = roundJudge.evaluateDeaths(players, explosionResult.getActiveBlasts(), playingElapsedMs);
            // ⑤ 道具拾取（S-10）：仅仍存活且本 tick 落位的玩家
            processLandings();
            // ⑥ 胜负判定（S-11）：仅在本 tick 有死亡、到达限时或处理了离开事件时调用
            if (!deaths.isEmpty() || timeLimitReached || leftProcessed) {
                result = roundJudge.checkEnd(players, playingElapsedMs, leftPlayerIds);
            }
        } else {
            discardInputs();
        }

        if (cancelled) {
            return;
        }

        // ⑦ 有死亡的 tick：无论是否快照点都先发一份反映死亡结果的 STATE（与正常快照点合并，不重复）
        boolean stateBroadcast = false;
        if (!deaths.isEmpty()) {
            broadcastState();
            stateBroadcast = true;
            for (RoundJudge.DeathEvent death : deaths) {
                listener.broadcast(new Message(MessageType.DEAD,
                        String.valueOf(death.playerId()), String.valueOf(death.killerId())));
            }
        }

        if (result.isPresent()) {
            finishRound(result.get());
            return;
        }
        if (timeLimitReached) {
            // 全部玩家已离开等不产生 GAME_OVER 的情况：静默停表并取消调度
            stopWithoutResult();
            return;
        }
        // ⑦ 无死亡时保持原 40ms 快照节奏；死亡 tick 已发过快照不重复
        if (!stateBroadcast && tickCounter % GameConfig.SNAPSHOT_INTERVAL_TICKS == 0) {
            broadcastState();
        }
    }

    /** 当前 PLAYING 已进行毫秒（全部由 tick 推导：ROUND_TIME_LIMIT_MS - phaseRemainMs）。 */
    private int playingElapsedMs() {
        int elapsed = GameConfig.ROUND_TIME_LIMIT_MS - phaseRemainMs;
        if (elapsed < 0) {
            return 0;
        }
        return Math.min(elapsed, GameConfig.ROUND_TIME_LIMIT_MS);
    }

    /** 回合结束：停表、注销调度并回调监听器（每局一次）。 */
    private void finishRound(RoundResult result) {
        if (roundOver) {
            return;
        }
        roundResult = result;
        roundOver = true;
        phase = Phase.OVER;
        inputQueue.clear();
        GameScheduler s = scheduler;
        if (s != null) {
            s.unregister(this);
        }
        listener.onRoundOver(result);
    }

    /** 到达限时但没有产生结算结果（如全部玩家已离开）：静默停表，不发 GAME_OVER。 */
    private void stopWithoutResult() {
        roundOver = true;
        phase = Phase.OVER;
        inputQueue.clear();
        GameScheduler s = scheduler;
        if (s != null) {
            s.unregister(this);
        }
    }

    /**
     * ① 消费输入队列（PLAYING 阶段），返回本 tick 是否处理了玩家离开事件。
     *
     * @param playingElapsedMs 当前 PLAYING 已进行毫秒（离开者存活时长记录使用）
     */
    private boolean consumeInputs(int playingElapsedMs) {
        boolean leftProcessed = false;
        InputEvent event;
        while ((event = inputQueue.poll()) != null) {
            if (handleInput(event, playingElapsedMs)) {
                leftProcessed = true;
            }
        }
        return leftProcessed;
    }

    /**
     * 单个输入事件处理：S-07 移动方向栈；S-08 放泡；S-11 离开事件。
     *
     * @return 处理了玩家离开事件返回 {@code true}
     */
    private boolean handleInput(InputEvent event, int playingElapsedMs) {
        processedInputCount++;
        if (event instanceof InputEvent.Move move) {
            PlayerEntity player = findPlayer(move.playerId());
            if (player == null || !player.isAlive()) {
                return false;
            }
            if (move.down()) {
                player.pressDirection(move.dir());
            } else {
                player.releaseDirection(move.dir());
            }
        } else if (event instanceof InputEvent.Bomb bomb) {
            PlayerEntity player = findPlayer(bomb.playerId());
            if (player != null) {
                bombManager.tryPlace(player);
            }
        } else if (event instanceof InputEvent.PlayerLeft left) {
            PlayerEntity player = findPlayer(left.playerId());
            if (player != null) {
                // 离开不伪装成水柱死亡：不发 DEAD，但 alive=0 并记录离开时 PLAYING 已进行毫秒
                leftPlayerIds.add(player.getId());
                if (player.isAlive()) {
                    player.setSurvivedMs(playingElapsedMs);
                    player.markDead();
                }
                return true;
            }
        }
        return false;
    }

    /** 按玩家编号查找玩家；不存在返回 {@code null}。 */
    private PlayerEntity findPlayer(int playerId) {
        for (PlayerEntity p : players) {
            if (p.getId() == playerId) {
                return p;
            }
        }
        return null;
    }

    /** 倒计时阶段丢弃全部排队输入，不缓存到 PLAYING。 */
    private void discardInputs() {
        inputQueue.clear();
    }

    /**
     * ② 移动更新（S-07）：存活玩家按方向栈起步、推进、落位并结转剩余时间连续移动。
     *
     * <p>每 tick 对移动中的玩家累加 {@link GameConfig#TICK_MS}（起步的那个 tick 也计入）；
     * 落位后立即按当前栈顶尝试下一步，被阻挡则原地等待（方向栈不清空，下个 tick 继续尝试）。
     */
    private void updateMovement() {
        tickLandings.clear();
        for (PlayerEntity player : players) {
            if (!player.isAlive()) {
                continue;
            }
            if (!player.isMoving()) {
                tryStartStep(player);
            }
            if (!player.isMoving()) {
                continue;
            }
            player.advanceElapsed(GameConfig.TICK_MS);
            while (player.isMoving() && player.isStepComplete()) {
                int leftover = player.finishStep();
                tickLandings.add(new int[]{player.getId(), player.getX(), player.getY()});
                landingListener.onLanded(player.getId(), player.getX(), player.getY());
                if (!player.isAlive() || !tryStartStep(player)) {
                    break;
                }
                player.setElapsed(leftover);
            }
        }
    }

    /**
     * 尝试按当前栈顶方向起步：目标格须界内、非 WALL/BOX 且无活跃水泡；成功才更新朝向。
     *
     * @return 成功起步返回 {@code true}
     */
    private boolean tryStartStep(PlayerEntity player) {
        Direction dir = player.peekDirection();
        if (dir == null) {
            return false;
        }
        int targetX = player.getX() + dir.getDx();
        int targetY = player.getY() + dir.getDy();
        if (!canEnter(targetX, targetY)) {
            return false;
        }
        player.startStep(dir, targetX, targetY);
        return true;
    }

    /** 目标格是否可通行：界内且非 WALL/BOX，且不存在活跃水泡（不检查脚下格，允许离开水泡格）。 */
    private boolean canEnter(int x, int y) {
        return map.isWalkable(x, y) && !bombOccupancy.hasBombAt(x, y);
    }

    /**
     * ③ 水泡倒计时（S-08）：推进全部活跃水泡引信并移出到期水泡。
     *
     * <p>本 tick ① 阶段新放置的水泡也会在此被推进 20ms；返回本 tick 到期水泡按 id 升序列表，
     * 交给 ④ 阶段 {@link ExplosionSystem} 处理爆炸与连锁。
     *
     * @return 本 tick 到期水泡（按 id 升序）
     */
    private List<Bomb> updateBombs() {
        return bombManager.advance(tickCounter);
    }

    /**
     * ④ 爆炸与连锁结算（S-09）：每 tick 调用，先衰减/移除已有水柱，再展开本 tick 到期水泡。
     *
     * @param newlyExpired 本 tick 到期水泡
     * @return 本 tick 爆炸结果（被毁软箱与当前活跃水柱）
     */
    private ExplosionResult updateExplosions(List<Bomb> newlyExpired) {
        return explosionSystem.process(newlyExpired, map, bombManager);
    }

    /**
     * ⑤ 道具拾取（S-10）：对本 tick ② 阶段落位且当前仍存活的玩家逐条处理拾取
     * （不以 {@code isMoving} 过滤，连续移动落位后可能已开始下一步）。
     * 旧道具清理已在 ④ 收尾完成，死亡结算已在本阶段之前完成。
     */
    private void processLandings() {
        for (int[] landing : tickLandings) {
            PlayerEntity player = findPlayer(landing[0]);
            if (player == null || !player.isAlive()) {
                continue;
            }
            itemManager.pickupAt(landing[1], landing[2], player);
        }
        tickLandings.clear();
    }

    /** ⑦ 组装并广播 STATE 快照（字段顺序：tick, phase, remain, map, pl, bm, bl, it）。 */
    private void broadcastState() {
        if (cancelled || roundOver) {
            return;
        }
        snapshotTick++;
        Message state = new Message(MessageType.STATE,
                String.valueOf(snapshotTick),
                String.valueOf(phase.getCode()),
                String.valueOf(phaseRemainMs),
                map.encode(),
                encodePlayers(),
                encodeBombs(),
                encodeBlasts(),
                encodeItems()
        );
        listener.broadcast(state);
    }

    /** 编码快照 it 列表：地上道具按 (y,x) 升序，项为 cx,cy,type，项间以 ';' 分隔；无道具返回空串。 */
    private String encodeItems() {
        Map<Integer, ItemType> items = itemManager.items();
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<Integer, ItemType> entry : items.entrySet()) {
            if (!first) {
                sb.append(';');
            }
            first = false;
            int idx = entry.getKey();
            sb.append(idx % GameConfig.MAP_COLS).append(',')
                    .append(idx / GameConfig.MAP_COLS).append(',')
                    .append(entry.getValue().getCode());
        }
        return sb.toString();
    }

    /** 编码快照 bl 列表：活跃水柱按 idx 升序，项为 idx,remainMs，项间以 ';' 分隔；无水柱返回空串。 */
    private String encodeBlasts() {
        Map<Integer, BlastCell> blasts = explosionSystem.activeBlasts();
        int nowMs = explosionSystem.getNowMs();
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<Integer, BlastCell> entry : blasts.entrySet()) {
            if (!first) {
                sb.append(';');
            }
            first = false;
            sb.append(entry.getKey()).append(',').append(entry.getValue().remainingMs(nowMs));
        }
        return sb.toString();
    }

    /** 编码快照 bm 列表：当前活跃水泡按 id 升序，项间以 ';' 分隔；无泡时返回空串。 */
    private String encodeBombs() {
        List<Bomb> bombs = bombManager.active();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bombs.size(); i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(bombs.get(i).encodeSnapshot());
        }
        return sb.toString();
    }

    /** 编码快照 pl 列表：按玩家 id 升序，项间以 ';' 分隔。 */
    private String encodePlayers() {
        List<PlayerEntity> sorted = new ArrayList<>(players);
        sorted.sort(Comparator.comparingInt(PlayerEntity::getId));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(sorted.get(i).encodeSnapshot());
        }
        return sb.toString();
    }
}
