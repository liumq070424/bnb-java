package bnb.client.state;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.ItemType;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.Timer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * 客户端对局状态与快照渲染模型（C-08，接口约定 §8.3）。
 *
 * <p>负责：
 * <ul>
 *   <li>处理 {@code GAME_START}/{@code STATE}/{@code GAME_OVER} 消息；</li>
 *   <li>{@code STATE} 字段解析（tick/phase/remain/map/pl/bm/bl/it），单条解析失败跳过并记录；</li>
 *   <li>快照缓冲：只接收 tick 大于已收到最大 tick 的快照，最多保留 {@link #MAX_SNAPSHOTS}=16 帧，
 *       每帧记录服务端 tick 与本地到达时间（时钟可注入）；</li>
 *   <li>{@link #sample(long)}：100ms 插值延迟、玩家位置线性插值、属性取 A、地图等取最新帧、
 *       首帧未到返回“同步中”、超过 500ms 无新快照标记“网络延迟”并冻结最后状态；</li>
 *   <li>与上一帧比较生成一次性 {@link Effect} 与事件日志：新水柱格、碎箱、阵亡、道具拾取；</li>
 *   <li>{@link #start()}/{@link #stop()} 管理渲染 {@link Timer}（{@link GameConfig#RENDER_TIMER_MS}），
 *       {@code GAME_OVER} 停表并保留最后状态，{@code GAME_START} 清零全部状态。</li>
 * </ul>
 * 本类只在 EDT 上由 {@code MainFrame}/{@code GamePanel} 访问；所有回调/绘制只读。
 */
public final class ClientGameState {

    private static final Logger LOGGER = Logger.getLogger(ClientGameState.class.getName());

    /** 快照缓冲上限（与接口约定 MAX_SNAPSHOTS 一致）。 */
    public static final int MAX_SNAPSHOTS = GameConfig.MAX_SNAPSHOTS;

    /** 网络延迟阈值（毫秒）：超过该时间未收到新快照标记延迟。 */
    public static final long NETWORK_DELAY_MS = 500L;

    /** 特效数量上限（超出丢弃最旧）。 */
    public static final int MAX_EFFECTS = 256;

    /** 事件日志数量上限（超出丢弃最旧）。 */
    public static final int MAX_EVENT_LOGS = 50;

    /** 事件日志显示时长（毫秒，“数秒后淡出”）。 */
    public static final long LOG_DURATION_MS = 3000L;

    /** 事件日志末尾淡出时长（毫秒）。 */
    public static final long LOG_FADE_MS = 800L;

    /** 左下角玩家信息“获得道具”属性高亮持续时长（毫秒）。 */
    public static final long PICKUP_HIGHLIGHT_MS = 2000L;

    /**
     * 事件日志条目（HUD 角落显示并在末尾淡出）。
     */
    public static final class EventLog {
        private final String text;
        private final long startTimeMs;
        private final long durationMs;

        EventLog(String text, long startTimeMs, long durationMs) {
            this.text = text;
            this.startTimeMs = startTimeMs;
            this.durationMs = durationMs;
        }

        public String getText() {
            return text;
        }

        public long getStartTimeMs() {
            return startTimeMs;
        }

        public long getDurationMs() {
            return durationMs;
        }

        public boolean isExpired(long nowMs) {
            return nowMs - startTimeMs >= durationMs;
        }

        /** 透明度 [0,1]：正常显示，到期前 {@link #LOG_FADE_MS} 内线性淡出。 */
        public float getAlpha(long nowMs) {
            long elapsed = nowMs - startTimeMs;
            if (elapsed < 0) {
                return 1.0f;
            }
            long remain = durationMs - elapsed;
            if (remain <= 0) {
                return 0.0f;
            }
            if (remain >= LOG_FADE_MS) {
                return 1.0f;
            }
            return Math.max(0.0f, Math.min(1.0f, remain / (float) LOG_FADE_MS));
        }
    }

    /**
     * 结构化拾取高亮：玩家 id、属性类型与拾取到达时间；由渲染层按 nowMs 判断 2 秒窗口。
     *
     * @param playerId       获得道具的玩家编号
     * @param itemType       属性类型（POWER=威力 / BOMB=水泡 / SPEED=速度）
     * @param arrivalTimeMs  拾取事件到达时间（毫秒）
     */
    public record PickupHighlight(int playerId, ItemType itemType, long arrivalTimeMs) {

        /**
         * 当前时刻是否处于显示窗口内：{@code arrivalTimeMs <= nowMs < arrivalTimeMs + 2000}。
         *
         * @param nowMs 当前时间（毫秒）
         * @return 是否高亮
         */
        public boolean isActive(long nowMs) {
            long elapsed = nowMs - arrivalTimeMs;
            return elapsed >= 0L && elapsed < PICKUP_HIGHLIGHT_MS;
        }
    }

    private final LongSupplier clock;
    private Runnable repaintCallback = () -> {
    };
    private Timer renderTimer;

    /** 已接受快照（按到达顺序/tick 递增，最多 MAX_SNAPSHOTS 帧）。 */
    private final List<RenderFrame> snapshots = new ArrayList<>();

    private int maxReceivedTick = 0;
    private int selfId = 0;
    private final Map<Integer, String> idToName = new LinkedHashMap<>();
    private final List<Effect> effects = new ArrayList<>();
    private final List<EventLog> logs = new ArrayList<>();
    private final List<PickupHighlight> pickupHighlights = new ArrayList<>();
    private boolean gameOver = false;
    private long playStartedAtMs = -1L;

    /** 使用系统毫秒时钟创建状态模型（生产）。 */
    public ClientGameState() {
        this(System::currentTimeMillis);
    }

    /**
     * 使用指定时钟创建状态模型（测试可注入到达时间）。
     *
     * @param clock 毫秒时钟（不能为 null）
     */
    public ClientGameState(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    // ==================== 基础配置/只读访问 ====================

    /** 设置渲染 Timer 回调（通常为 GamePanel::repaint）。 */
    public void setRepaintCallback(Runnable repaintCallback) {
        this.repaintCallback = repaintCallback == null ? () -> {
        } : repaintCallback;
    }

    /** 设置本客户端 playerId（用于道具拾取判断与 HUD“(你)”标识）。 */
    public void setSelfId(int selfId) {
        this.selfId = selfId;
    }

    public int getSelfId() {
        return selfId;
    }

    /** 更新玩家昵称映射（主框架 ROOM_JOINED/ROOM_UPDATE 时调用）。 */
    public void setIdToName(Map<Integer, String> names) {
        idToName.clear();
        if (names != null) {
            idToName.putAll(names);
        }
    }

    /** 按 playerId 取昵称；映射缺失返回“玩家#id”。 */
    public String getName(int playerId) {
        String name = idToName.get(playerId);
        return name == null || name.isEmpty() ? "玩家#" + playerId : name;
    }

    /** 返回当前时钟毫秒（供 GamePanel 采样/日志淡出）。 */
    public long nowMs() {
        return clock.getAsLong();
    }

    /** 返回最近接受的最新原始快照；尚无快照返回 null。 */
    public RenderFrame getLatestSnapshot() {
        return snapshots.isEmpty() ? null : snapshots.get(snapshots.size() - 1);
    }

    /** 返回当前快照缓冲的不可变副本（测试观测）。 */
    public List<RenderFrame> getSnapshots() {
        return List.copyOf(snapshots);
    }

    public int getSnapshotCount() {
        return snapshots.size();
    }

    public int getMaxReceivedTick() {
        return maxReceivedTick;
    }

    /** 从倒计时切入 PLAYING 的本地到达时间（未知为 -1）。 */
    public long getPlayStartedAtMs() {
        return playStartedAtMs;
    }

    public boolean isGameOver() {
        return gameOver;
    }

    // ==================== 渲染 Timer ====================

    /** 启动渲染 Timer（幂等）：每 {@link GameConfig#RENDER_TIMER_MS} 调用 repaint 回调。 */
    public void start() {
        if (renderTimer == null) {
            renderTimer = new Timer(GameConfig.RENDER_TIMER_MS, e -> repaintCallback.run());
            renderTimer.setRepeats(true);
        }
        if (!renderTimer.isRunning()) {
            renderTimer.start();
        }
    }

    /** 停止渲染 Timer（幂等）。 */
    public void stop() {
        if (renderTimer != null && renderTimer.isRunning()) {
            renderTimer.stop();
        }
    }

    public boolean isRenderTimerRunning() {
        return renderTimer != null && renderTimer.isRunning();
    }

    // ==================== 消息处理 ====================

    /**
     * 处理消息（使用注入时钟作为到达时间）。
     *
     * @param msg GAME_START / STATE / GAME_OVER
     */
    public void onMessage(Message msg) {
        onMessage(msg, clock.getAsLong());
    }

    /**
     * 处理消息并显式指定到达时间（单测/确定性场景）。
     *
     * @param msg          消息
     * @param arrivalTimeMs 本地到达时间（毫秒）
     */
    public void onMessage(Message msg, long arrivalTimeMs) {
        if (msg == null) {
            return;
        }
        MessageType type = msg.getType();
        if (type == MessageType.GAME_START) {
            reset();
        } else if (type == MessageType.GAME_OVER) {
            stop();
            gameOver = true;
        } else if (type == MessageType.STATE) {
            handleState(msg, arrivalTimeMs);
        }
    }

    /**
     * 清零全部缓冲、特效、日志与对局计时状态（GAME_START 调用）；停止渲染 Timer，保留 selfId 与昵称映射。
     */
    public void reset() {
        stop();
        snapshots.clear();
        effects.clear();
        logs.clear();
        pickupHighlights.clear();
        maxReceivedTick = 0;
        gameOver = false;
        playStartedAtMs = -1L;
    }

    /** 设置 selfId 并重置（测试/主框架便捷入口）。 */
    public void reset(int selfId) {
        this.selfId = selfId;
        reset();
    }

    // ==================== STATE 解析与快照处理 ====================

    private void handleState(Message msg, long arrivalTimeMs) {
        if (gameOver) {
            LOGGER.fine("GAME_OVER 后忽略迟到 STATE");
            return;
        }
        if (msg.getFieldCount() < 8) {
            LOGGER.warning("忽略字段数不足的 STATE（fields=" + msg.getFieldCount() + "）");
            return;
        }
        Integer tick = parseIntSafe(msg.getField(0));
        Integer phase = parseIntSafe(msg.getField(1));
        Integer remain = parseIntSafe(msg.getField(2));
        String map = msg.getField(3);
        if (tick == null || phase == null || remain == null || map == null) {
            LOGGER.warning("忽略字段非法的 STATE 头部");
            return;
        }
        if (tick <= maxReceivedTick) {
            LOGGER.fine("丢弃重复/乱序 STATE：tick=" + tick + "，已收到最大 tick=" + maxReceivedTick);
            return;
        }
        List<RenderFrame.Player> players = parsePlayers(msg.getField(4));
        List<RenderFrame.Bomb> bombs = parseBombs(msg.getField(5));
        List<RenderFrame.Blast> blasts = parseBlasts(msg.getField(6));
        List<RenderFrame.Item> items = parseItems(msg.getField(7));
        RenderFrame frame = new RenderFrame(tick, phase, remain, map, players, bombs, blasts, items,
                arrivalTimeMs, false, false, playStartedAtMs);

        RenderFrame previous = getLatestSnapshot();
        if (previous != null) {
            detectChanges(previous, frame, arrivalTimeMs);
        }
        if (phase == RenderFrame.PHASE_PLAYING && (previous == null || previous.getPhase() != RenderFrame.PHASE_PLAYING)) {
            playStartedAtMs = arrivalTimeMs;
            // 重新构造帧以携带更新后的开始时间
            frame = new RenderFrame(tick, phase, remain, map, players, bombs, blasts, items,
                    arrivalTimeMs, false, false, playStartedAtMs);
        }
        prune(arrivalTimeMs);
        snapshots.add(frame);
        maxReceivedTick = tick;
        while (snapshots.size() > MAX_SNAPSHOTS) {
            snapshots.remove(0);
        }
    }

    /** 解析 pl 列表；单条非法跳过并记录。 */
    private static List<RenderFrame.Player> parsePlayers(String raw) {
        List<RenderFrame.Player> result = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String item : raw.split(";")) {
            if (item.isEmpty()) {
                continue;
            }
            String[] p = item.split(",", -1);
            if (p.length < 9) {
                LOGGER.warning("跳过格式非法的 pl 项：" + item);
                continue;
            }
            try {
                int id = Integer.parseInt(p[0].trim());
                int fx = Integer.parseInt(p[1].trim());
                int fy = Integer.parseInt(p[2].trim());
                Direction dir = p[3].trim().length() == 1 ? Direction.fromCode(p[3].trim().charAt(0)) : null;
                String aliveRaw = p[4].trim();
                boolean alive;
                if ("1".equals(aliveRaw)) {
                    alive = true;
                } else if ("0".equals(aliveRaw)) {
                    alive = false;
                } else {
                    LOGGER.warning("跳过 alive 非法的 pl 项：" + item);
                    continue;
                }
                int power = Integer.parseInt(p[5].trim());
                int maxBombs = Integer.parseInt(p[6].trim());
                int speed = Integer.parseInt(p[7].trim());
                int kills = Integer.parseInt(p[8].trim());
                if (dir == null) {
                    LOGGER.warning("跳过朝向非法的 pl 项：" + item);
                    continue;
                }
                result.add(new RenderFrame.Player(id, fx, fy, dir, alive, power, maxBombs, speed, kills));
            } catch (NumberFormatException e) {
                LOGGER.warning("跳过数字非法的 pl 项：" + item);
            }
        }
        return result;
    }

    /** 解析 bm 列表。 */
    private static List<RenderFrame.Bomb> parseBombs(String raw) {
        List<RenderFrame.Bomb> result = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String item : raw.split(";")) {
            if (item.isEmpty()) {
                continue;
            }
            String[] p = item.split(",", -1);
            if (p.length < 6) {
                LOGGER.warning("跳过格式非法的 bm 项：" + item);
                continue;
            }
            try {
                result.add(new RenderFrame.Bomb(
                        Integer.parseInt(p[0].trim()),
                        Integer.parseInt(p[1].trim()),
                        Integer.parseInt(p[2].trim()),
                        Integer.parseInt(p[3].trim()),
                        Integer.parseInt(p[4].trim()),
                        Integer.parseInt(p[5].trim())));
            } catch (NumberFormatException e) {
                LOGGER.warning("跳过数字非法的 bm 项：" + item);
            }
        }
        return result;
    }

    /** 解析 bl 列表。 */
    private static List<RenderFrame.Blast> parseBlasts(String raw) {
        List<RenderFrame.Blast> result = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String item : raw.split(";")) {
            if (item.isEmpty()) {
                continue;
            }
            String[] p = item.split(",", -1);
            if (p.length < 2) {
                LOGGER.warning("跳过格式非法的 bl 项：" + item);
                continue;
            }
            try {
                result.add(new RenderFrame.Blast(
                        Integer.parseInt(p[0].trim()),
                        Integer.parseInt(p[1].trim())));
            } catch (NumberFormatException e) {
                LOGGER.warning("跳过数字非法的 bl 项：" + item);
            }
        }
        return result;
    }

    /** 解析 it 列表。 */
    private static List<RenderFrame.Item> parseItems(String raw) {
        List<RenderFrame.Item> result = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String item : raw.split(";")) {
            if (item.isEmpty()) {
                continue;
            }
            String[] p = item.split(",", -1);
            if (p.length < 3) {
                LOGGER.warning("跳过格式非法的 it 项：" + item);
                continue;
            }
            try {
                int cx = Integer.parseInt(p[0].trim());
                int cy = Integer.parseInt(p[1].trim());
                String code = p[2].trim();
                ItemType type = code.length() == 1 ? ItemType.fromCode(code.charAt(0)) : null;
                if (type == null) {
                    LOGGER.warning("跳过类型非法的 it 项：" + item);
                    continue;
                }
                result.add(new RenderFrame.Item(cx, cy, type));
            } catch (NumberFormatException e) {
                LOGGER.warning("跳过数字非法的 it 项：" + item);
            }
        }
        return result;
    }

    private static Integer parseIntSafe(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ==================== 差异检测：特效与事件日志 ====================

    private void detectChanges(RenderFrame prev, RenderFrame next, long timeMs) {
        // 1. 新出现的水柱格 → 爆炸特效 300ms
        Set<Integer> prevBlastIdx = new HashSet<>();
        for (RenderFrame.Blast b : prev.getBlasts()) {
            prevBlastIdx.add(b.idx());
        }
        Set<Integer> addedBlastIdx = new HashSet<>();
        for (RenderFrame.Blast b : next.getBlasts()) {
            if (!prevBlastIdx.contains(b.idx()) && addedBlastIdx.add(b.idx())) {
                addEffect(Effect.blast(b.idx(), timeMs));
            }
        }

        // 2. 地图 '2'→'0' → 碎箱粒子 400ms
        String prevMap = prev.getMap();
        String nextMap = next.getMap();
        int minLen = Math.min(prevMap.length(), nextMap.length());
        for (int i = 0; i < minLen; i++) {
            if (prevMap.charAt(i) == '2' && nextMap.charAt(i) == '0') {
                addEffect(Effect.boxBreak(i % GameConfig.MAP_COLS, i / GameConfig.MAP_COLS, timeMs));
            }
        }

        // 3. 玩家 alive 1→0 → 阵亡特效 400ms + 日志“[昵称] 被淘汰”
        Map<Integer, RenderFrame.Player> prevPlayers = new HashMap<>();
        for (RenderFrame.Player p : prev.getPlayers()) {
            prevPlayers.put(p.id(), p);
        }
        Map<Integer, RenderFrame.Player> nextPlayers = new HashMap<>();
        for (RenderFrame.Player p : next.getPlayers()) {
            nextPlayers.put(p.id(), p);
        }
        for (RenderFrame.Player np : next.getPlayers()) {
            RenderFrame.Player pp = prevPlayers.get(np.id());
            if (pp != null && pp.alive() && !np.alive()) {
                addEffect(Effect.death(np.fx(), np.fy(), timeMs));
                addLog("[" + getName(np.id()) + "] 被淘汰", timeMs);
            }
        }

        // 4. 道具消失且玩家对应属性 +1 → 拾取日志
        detectPickups(prev, next, prevPlayers, nextPlayers, timeMs);
    }

    private void detectPickups(RenderFrame prev, RenderFrame next,
                               Map<Integer, RenderFrame.Player> prevPlayers,
                               Map<Integer, RenderFrame.Player> nextPlayers, long timeMs) {
        Map<Integer, RenderFrame.Item> prevItems = new HashMap<>();
        for (RenderFrame.Item it : prev.getItems()) {
            prevItems.put(cellKey(it.cx(), it.cy()), it);
        }
        Set<Integer> nextItemKeys = new HashSet<>();
        for (RenderFrame.Item it : next.getItems()) {
            nextItemKeys.add(cellKey(it.cx(), it.cy()));
        }
        List<RenderFrame.Item> disappeared = new ArrayList<>();
        for (RenderFrame.Item it : prev.getItems()) {
            if (!nextItemKeys.contains(cellKey(it.cx(), it.cy()))) {
                disappeared.add(it);
            }
        }
        if (disappeared.isEmpty()) {
            return;
        }
        // 各玩家三类属性增量 [power, maxBombs, speed]
        Map<Integer, int[]> gains = new HashMap<>();
        for (Map.Entry<Integer, RenderFrame.Player> e : nextPlayers.entrySet()) {
            RenderFrame.Player np = e.getValue();
            RenderFrame.Player pp = prevPlayers.get(e.getKey());
            if (pp == null) {
                continue;
            }
            gains.put(e.getKey(), new int[]{
                    Math.max(0, np.power() - pp.power()),
                    Math.max(0, np.maxBombs() - pp.maxBombs()),
                    Math.max(0, np.speed() - pp.speed())
            });
        }
        for (RenderFrame.Item item : disappeared) {
            int statIndex = switch (item.type()) {
                case POWER -> 0;
                case BOMB -> 1;
                case SPEED -> 2;
            };
            int[] selfGain = gains.get(selfId);
            if (selfGain != null && selfGain[statIndex] > 0) {
                selfGain[statIndex]--;
                addLog("获得 " + itemTypeName(item.type()) + " +1", timeMs);
                addPickupHighlight(selfId, item.type(), timeMs);
                continue;
            }
            for (RenderFrame.Player np : next.getPlayers()) {
                if (np.id() == selfId) {
                    continue;
                }
                int[] g = gains.get(np.id());
                if (g != null && g[statIndex] > 0) {
                    g[statIndex]--;
                    addLog("[" + getName(np.id()) + "] 拾取了道具", timeMs);
                    addPickupHighlight(np.id(), item.type(), timeMs);
                    break;
                }
            }
        }
    }

    private static String itemTypeName(ItemType type) {
        return switch (type) {
            case POWER -> "威力";
            case BOMB -> "水泡";
            case SPEED -> "速度";
        };
    }

    private static int cellKey(int x, int y) {
        return y * GameConfig.MAP_COLS + x;
    }

    private void addEffect(Effect effect) {
        effects.add(effect);
        while (effects.size() > MAX_EFFECTS) {
            effects.remove(0);
        }
    }

    private void addLog(String text, long startTimeMs) {
        logs.add(new EventLog(text, startTimeMs, LOG_DURATION_MS));
        while (logs.size() > MAX_EVENT_LOGS) {
            logs.remove(0);
        }
    }

    private void addPickupHighlight(int playerId, ItemType itemType, long arrivalTimeMs) {
        // 重复获得同一属性道具：覆盖旧记录，从最新一次获得重新计时 2 秒
        pickupHighlights.removeIf(h -> h.playerId() == playerId && h.itemType() == itemType);
        pickupHighlights.add(new PickupHighlight(playerId, itemType, arrivalTimeMs));
    }

    private void prune(long nowMs) {
        effects.removeIf(e -> e.isExpired(nowMs));
        logs.removeIf(l -> l.isExpired(nowMs));
        pickupHighlights.removeIf(h -> !h.isActive(nowMs));
    }

    /** 返回当前未过期特效（清理到期项后返回不可变副本）。 */
    public List<Effect> getEffects(long nowMs) {
        prune(nowMs);
        return List.copyOf(effects);
    }

    /** 返回当前未过期事件日志（清理到期项后返回不可变副本）。 */
    public List<EventLog> getLogs(long nowMs) {
        prune(nowMs);
        return List.copyOf(logs);
    }

    /** 返回结构化拾取高亮列表（不可变副本；渲染层按 {@link PickupHighlight#isActive(long)} 判断 2 秒窗口）。 */
    public List<PickupHighlight> getPickupHighlights() {
        return List.copyOf(pickupHighlights);
    }

    /** 清理到期项后返回当前仍有效的拾取高亮列表。 */
    public List<PickupHighlight> getPickupHighlights(long nowMs) {
        prune(nowMs);
        return List.copyOf(pickupHighlights);
    }

    // ==================== 插值采样 ====================

    /**
     * 采样渲染帧：renderTime = nowMs - {@link GameConfig#INTERP_DELAY_MS}；
     * 取 arrivalTime ≤ renderTime 的最近帧 A 与其后帧 B，对同时存在的玩家位置线性插值，
     * 朝向/存活/属性/击杀取 A；地图/bm/bl/it/phase/remain 取最新帧。
     * 首帧未到（尚无满足 arrivalTime ≤ renderTime 的快照）返回“同步中”帧；
     * 超过 {@link #NETWORK_DELAY_MS}=500ms 未收到新快照标记“网络延迟”并冻结最后状态。
     *
     * @param nowMs 当前时间（毫秒，注入时钟/测试显式传入）
     * @return 渲染帧（不可变）
     */
    public RenderFrame sample(long nowMs) {
        prune(nowMs);
        if (snapshots.isEmpty()) {
            return RenderFrame.syncing();
        }
        RenderFrame latest = snapshots.get(snapshots.size() - 1);
        if (gameOver) {
            return copyLatest(latest, false);
        }
        if (nowMs - latest.getArrivalTimeMs() > NETWORK_DELAY_MS) {
            return copyLatest(latest, true);
        }
        long renderTime = nowMs - GameConfig.INTERP_DELAY_MS;
        int aIndex = -1;
        for (int i = snapshots.size() - 1; i >= 0; i--) {
            if (snapshots.get(i).getArrivalTimeMs() <= renderTime) {
                aIndex = i;
                break;
            }
        }
        if (aIndex < 0) {
            return RenderFrame.syncing();
        }
        RenderFrame a = snapshots.get(aIndex);
        RenderFrame b = aIndex + 1 < snapshots.size() ? snapshots.get(aIndex + 1) : null;
        double alpha = 0.0;
        if (b != null) {
            if (renderTime >= b.getArrivalTimeMs()) {
                // 不超调：renderTime 已到达/超过 B 时直接取 B（通常 A 选择已保证）
                a = b;
                b = null;
            } else {
                long interval = b.getArrivalTimeMs() - a.getArrivalTimeMs();
                if (interval <= 0) {
                    b = null;
                } else {
                    alpha = (renderTime - a.getArrivalTimeMs()) / (double) interval;
                    alpha = Math.max(0.0, Math.min(1.0, alpha));
                }
            }
        }
        List<RenderFrame.Player> players = interpolatePlayers(a, b, alpha);
        return new RenderFrame(latest.getTick(), latest.getPhase(), latest.getRemainMs(), latest.getMap(),
                players, latest.getBombs(), latest.getBlasts(), latest.getItems(),
                latest.getArrivalTimeMs(), false, false, playStartedAtMs);
    }

    /** 使用注入时钟当前值采样。 */
    public RenderFrame sampleCurrent() {
        return sample(clock.getAsLong());
    }

    private RenderFrame copyLatest(RenderFrame latest, boolean networkDelay) {
        return new RenderFrame(latest.getTick(), latest.getPhase(), latest.getRemainMs(), latest.getMap(),
                latest.getPlayers(), latest.getBombs(), latest.getBlasts(), latest.getItems(),
                latest.getArrivalTimeMs(), false, networkDelay, playStartedAtMs);
    }

    private static List<RenderFrame.Player> interpolatePlayers(RenderFrame a, RenderFrame b, double alpha) {
        List<RenderFrame.Player> result = new ArrayList<>(a.getPlayers().size());
        Map<Integer, RenderFrame.Player> bPlayers = new HashMap<>();
        if (b != null) {
            for (RenderFrame.Player p : b.getPlayers()) {
                bPlayers.put(p.id(), p);
            }
        }
        for (RenderFrame.Player pa : a.getPlayers()) {
            RenderFrame.Player pb = bPlayers.get(pa.id());
            int fx = pa.fx();
            int fy = pa.fy();
            if (pb != null) {
                fx = (int) Math.round(pa.fx() + (pb.fx() - pa.fx()) * alpha);
                fy = (int) Math.round(pa.fy() + (pb.fy() - pa.fy()) * alpha);
            }
            result.add(new RenderFrame.Player(pa.id(), fx, fy, pa.dir(), pa.alive(),
                    pa.power(), pa.maxBombs(), pa.speed(), pa.kills()));
        }
        return result;
    }
}
