package bnb.common;

/**
 * 全局配置常量（服务端与客户端共享的唯一数值来源）。
 *
 * <p>说明：
 * <ul>
 *   <li>本类只存放常量和简单静态工具方法，不包含任何业务逻辑，也不读取配置文件；</li>
 *   <li>端口、地图行列数、炸弹倒计时、爆炸范围、对局节奏、心跳与超时等参数均只在本类定义一次，修改配置只需改这里；</li>
 *   <li>命名约定：时间类常量以 {@code _MS} 结尾（单位：毫秒），数量/上限类常量以 {@code _LIMIT}、{@code _CAPACITY}、
 *       {@code _TICKS} 等结尾，长度类常量以 {@code _BYTES}、{@code _LENGTH} 结尾。</li>
 * </ul>
 */
public final class GameConfig {

    private GameConfig() {
        // 工具类，禁止实例化
    }

    // ==================== 网络配置 ====================

    /** 服务端默认监听端口（客户端未指定端口时也使用此值）。 */
    public static final int DEFAULT_PORT = 9527;

    /** 客户端默认连接的主机地址（本机回环地址，用于本地联调）。 */
    public static final String DEFAULT_HOST = "127.0.0.1";

    /** 单条协议消息的最大长度（UTF-8 字节数，不含行结束符）。 */
    public static final int MAX_MESSAGE_BYTES = 8192;

    /** 连接建立后必须完成登录的时限（毫秒），超时服务端直接关闭连接。 */
    public static final long LOGIN_TIMEOUT_MS = 10000L;

    /** 客户端发送心跳报文 PING 的间隔（毫秒）。 */
    public static final long HEARTBEAT_INTERVAL_MS = 5000L;

    /** 心跳超时时间（毫秒）：服务端超过该时间未收到报文判定断线；客户端超过该时间未收到服务端报文判定失联。 */
    public static final long HEARTBEAT_TIMEOUT_MS = 15000L;

    /** 客户端建立 TCP 连接的超时时间（毫秒）。 */
    public static final int CONNECT_TIMEOUT_MS = 5000;

    /** 服务端每个连接的发送队列容量（消息条数），队列满视为慢消费者并断开。 */
    public static final int SEND_QUEUE_CAPACITY = 256;

    /** 单个连接累计畸形报文上限（条），达到后服务端发送 KICKED 并断开。 */
    public static final int MAX_BAD_LINES = 5;

    // ==================== 地图配置 ====================

    /** 地图行数（纵向格数，y 方向，取值 0 ~ MAP_ROWS-1）。 */
    public static final int MAP_ROWS = 13;

    /** 地图列数（横向格数，x 方向，取值 0 ~ MAP_COLS-1）。 */
    public static final int MAP_COLS = 15;

    /** 客户端渲染时每个地图格的像素边长。 */
    public static final int TILE_SIZE = 40;

    /** 地图生成时软箱（箱子）占可放置区域的比例（0.60 表示 60%）。 */
    public static final double SOFT_BOX_RATIO = 0.60;

    // ==================== 炸弹与爆炸配置 ====================

    /** 炸弹倒计时（毫秒）：炸弹放置后到爆炸的延迟时间。 */
    public static final int BOMB_DELAY_MS = 3000;

    /** 炸弹默认爆炸范围（格）：爆炸向上下左右各延伸的格数。 */
    public static final int DEFAULT_EXPLOSION_RANGE = 1;

    /** 爆炸范围上限（格）：通过道具强化后最多可达到的范围。 */
    public static final int MAX_EXPLOSION_RANGE = 5;

    /** 爆炸持续时长（毫秒）：水柱存在的时间，期间碰到水柱的玩家会被淘汰。 */
    public static final int EXPLOSION_DURATION_MS = 400;

    /** 玩家初始可同时放置的炸弹数量上限。 */
    public static final int INITIAL_BOMB_LIMIT = 1;

    /** 玩家可同时放置的炸弹数量上限（道具强化后的最大值）。 */
    public static final int MAX_BOMB_LIMIT = 5;

    // ==================== 移动配置 ====================

    /** 速度等级为 1 时，移动一格所需的时间（毫秒）。 */
    public static final int MOVE_BASE_MS = 200;

    /** 速度等级每提升 1 级，移动一格所需时间减少的毫秒数。 */
    public static final int MOVE_STEP_MS = 20;

    /** 玩家初始移动速度等级。 */
    public static final int INITIAL_SPEED = 1;

    /** 玩家移动速度等级上限（道具强化后的最大值）。 */
    public static final int MAX_SPEED = 5;

    // ==================== 道具配置 ====================

    /** 软箱被炸毁后掉落 1 个道具的概率（0.30 表示 30%）。 */
    public static final double ITEM_DROP_RATE = 0.30;

    /** 掉落道具为「威力」（爆炸范围 +1）的权重（百分比）。 */
    public static final int ITEM_WEIGHT_POWER = 40;

    /** 掉落道具为「炸弹数」（炸弹上限 +1）的权重（百分比）。 */
    public static final int ITEM_WEIGHT_BOMB = 40;

    /** 掉落道具为「速度」（速度等级 +1）的权重（百分比）。 */
    public static final int ITEM_WEIGHT_SPEED = 20;

    // ==================== 对局与服务器循环配置 ====================

    /** 单个房间允许的最大玩家数。 */
    public static final int MAX_PLAYERS_PER_ROOM = 4;

    /** 开局所需的最少玩家数。 */
    public static final int MIN_PLAYERS_TO_START = 2;

    /** 开局倒计时（毫秒）：倒计时结束后玩家才可操作。 */
    public static final int COUNTDOWN_MS = 3000;

    /** 单局时间上限（毫秒）：超时后按规则判定平局或存活者获胜。 */
    public static final int ROUND_TIME_LIMIT_MS = 180000;

    /** 结算阶段自动返回房间的时限（毫秒）：超过后服务端自动视为已返回。 */
    public static final long RETURN_TIMEOUT_MS = 15000L;

    /** 服务端对局模拟步长（毫秒，一个 tick 的时长，50 tick/s）。 */
    public static final int TICK_MS = 20;

    /** 每多少个 tick 向房间成员广播一次 STATE 状态快照。 */
    public static final int SNAPSHOT_INTERVAL_TICKS = 2;

    // ==================== 客户端表现配置 ====================

    /** 客户端插值延迟（毫秒）：按"当前时间 - 该值"在相邻快照间插值显示。 */
    public static final int INTERP_DELAY_MS = 100;

    /** 客户端游戏画面渲染定时器周期（毫秒，约 60 FPS）。 */
    public static final int RENDER_TIMER_MS = 16;

    /** 大厅房间列表自动刷新周期（毫秒）。 */
    public static final int ROOM_LIST_REFRESH_MS = 2000;

    /** 客户端保存的快照缓冲上限（帧数）。 */
    public static final int MAX_SNAPSHOTS = 16;

    // ==================== 输入限制 ====================

    /** 玩家昵称 / 房间名的最大长度（字符数）。 */
    public static final int MAX_NAME_LENGTH = 12;

    /** 聊天消息的最大长度（字符数）。 */
    public static final int MAX_CHAT_LENGTH = 100;

    /** 昵称 / 房间名校验正则：1–12 位中文、字母、数字或下划线。 */
    public static final String NAME_REGEX = "^[\\p{IsHan}A-Za-z0-9_]{1," + MAX_NAME_LENGTH + "}$";

    // ==================== 简单静态工具 ====================

    /**
     * 计算指定速度等级下移动一格所需的时间（毫秒）。
     *
     * <p>公式：{@code MOVE_BASE_MS - MOVE_STEP_MS * (speed - 1)}。
     * 例如速度 1 返回 200ms，速度 5 返回 120ms。
     *
     * @param speed 速度等级，取值范围 {@code INITIAL_SPEED ~ MAX_SPEED}
     * @return 移动一格所需毫秒数
     * @throws IllegalArgumentException 当速度等级超出允许范围时
     */
    public static int moveIntervalMs(int speed) {
        if (speed < INITIAL_SPEED || speed > MAX_SPEED) {
            throw new IllegalArgumentException(
                    "速度等级必须在 " + INITIAL_SPEED + " ~ " + MAX_SPEED + " 之间，实际为 " + speed);
        }
        return MOVE_BASE_MS - MOVE_STEP_MS * (speed - 1);
    }

    /**
     * 服务端广播 STATE 快照的时间间隔（毫秒）。
     *
     * <p>公式：{@code TICK_MS * SNAPSHOT_INTERVAL_TICKS}，默认 20 × 2 = 40ms（25Hz）。
     *
     * @return 快照广播间隔毫秒数
     */
    public static int snapshotIntervalMs() {
        return TICK_MS * SNAPSHOT_INTERVAL_TICKS;
    }
}
