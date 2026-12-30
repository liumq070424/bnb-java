package bnb.client.state;

import bnb.common.Direction;
import bnb.common.ItemType;

import java.util.List;

/**
 * 客户端渲染帧/快照数据（C-08，接口约定 §5.3 / §8.3）。
 *
 * <p>既用于保存服务端 {@code STATE} 解析结果（原始快照），也用于 {@link ClientGameState#sample(long)}
 * 返回插值后的渲染帧。为不可变对象，只读访问。
 */
public final class RenderFrame {

    /** phase 编码：倒计时。 */
    public static final int PHASE_COUNTDOWN = 0;
    /** phase 编码：对战。 */
    public static final int PHASE_PLAYING = 1;
    /** phase 编码：结束。 */
    public static final int PHASE_OVER = 2;

    /** 快照序号（服务端 STATE tick）。 */
    private final int tick;

    /** 阶段 0/1/2。 */
    private final int phase;

    /** 剩余毫秒。 */
    private final int remainMs;

    /** 地图编码（195 字符，可能为空）。 */
    private final String map;

    /** 玩家列表（按服务端 pl 顺序，插值帧中位置为插值结果）。 */
    private final List<Player> players;

    /** 炸弹列表（bm）。 */
    private final List<Bomb> bombs;

    /** 水柱列表（bl）。 */
    private final List<Blast> blasts;

    /** 道具列表（it）。 */
    private final List<Item> items;

    /** 本地到达时间（毫秒，注入时钟）。 */
    private final long arrivalTimeMs;

    /** 是否尚无可用帧（“同步中”）。 */
    private final boolean syncing;

    /** 是否超过 500ms 未收到新快照（网络延迟，冻结最后状态）。 */
    private final boolean networkDelay;

    /** 从倒计时切入 PLAYING 的本地到达时间（用于“开始！”提示约 500ms）；未知为 -1。 */
    private final long playStartedAtMs;

    /**
     * 玩家信息。
     *
     * @param id       玩家编号
     * @param fx       固定点 x 坐标（格坐标 × 1000）
     * @param fy       固定点 y 坐标
     * @param dir      朝向
     * @param alive    是否存活
     * @param power    威力
     * @param maxBombs 水泡上限
     * @param speed    速度等级
     * @param kills    击杀数
     */
    public record Player(int id, int fx, int fy, Direction dir, boolean alive,
                         int power, int maxBombs, int speed, int kills) {
    }

    /**
     * 水泡信息。
     *
     * @param id       编号
     * @param cx       格列坐标
     * @param cy       格行坐标
     * @param remainMs 引信剩余毫秒
     * @param power    威力
     * @param ownerId  放置者玩家编号（0 表示未知/无主）
     */
    public record Bomb(int id, int cx, int cy, int remainMs, int power, int ownerId) {
    }

    /**
     * 水柱信息。
     *
     * @param idx      水柱格索引（{@code y * MAP_COLS + x}）
     * @param remainMs 剩余毫秒
     */
    public record Blast(int idx, int remainMs) {
    }

    /**
     * 地面道具。
     *
     * @param cx   格列坐标
     * @param cy   格行坐标
     * @param type 道具类型
     */
    public record Item(int cx, int cy, ItemType type) {
    }

    public RenderFrame(int tick, int phase, int remainMs, String map, List<Player> players,
                       List<Bomb> bombs, List<Blast> blasts, List<Item> items,
                       long arrivalTimeMs, boolean syncing, boolean networkDelay, long playStartedAtMs) {
        this.tick = tick;
        this.phase = phase;
        this.remainMs = remainMs;
        this.map = map == null ? "" : map;
        this.players = players == null ? List.of() : List.copyOf(players);
        this.bombs = bombs == null ? List.of() : List.copyOf(bombs);
        this.blasts = blasts == null ? List.of() : List.copyOf(blasts);
        this.items = items == null ? List.of() : List.copyOf(items);
        this.arrivalTimeMs = arrivalTimeMs;
        this.syncing = syncing;
        this.networkDelay = networkDelay;
        this.playStartedAtMs = playStartedAtMs;
    }

    /** 返回“同步中”帧（无快照/首帧未到）。 */
    public static RenderFrame syncing() {
        return new RenderFrame(0, PHASE_COUNTDOWN, 0, "", List.of(), List.of(), List.of(), List.of(),
                0L, true, false, -1L);
    }

    public int getTick() {
        return tick;
    }

    public int getPhase() {
        return phase;
    }

    public boolean isCountdown() {
        return phase == PHASE_COUNTDOWN;
    }

    public boolean isPlaying() {
        return phase == PHASE_PLAYING;
    }

    public int getRemainMs() {
        return remainMs;
    }

    public String getMap() {
        return map;
    }

    public List<Player> getPlayers() {
        return players;
    }

    public List<Bomb> getBombs() {
        return bombs;
    }

    public List<Blast> getBlasts() {
        return blasts;
    }

    public List<Item> getItems() {
        return items;
    }

    public long getArrivalTimeMs() {
        return arrivalTimeMs;
    }

    public boolean isSyncing() {
        return syncing;
    }

    public boolean isNetworkDelay() {
        return networkDelay;
    }

    public long getPlayStartedAtMs() {
        return playStartedAtMs;
    }

    /** 按玩家编号查找玩家；不存在返回 null。 */
    public Player findPlayer(int id) {
        for (Player p : players) {
            if (p.id() == id) {
                return p;
            }
        }
        return null;
    }
}
