package bnb.common;

/**
 * GameConfig 及公共枚举的断言测试（G-02 验收项）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.common.GameConfigTest}
 * （需先编译 src 与 test）。全部通过退出码为 0，存在失败时退出码为 1。
 */
public final class GameConfigTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameConfigTest() {
    }

    public static void main(String[] args) {
        // ---------- 网络配置 ----------
        assertInt("默认端口 DEFAULT_PORT", 9527, GameConfig.DEFAULT_PORT);
        assertStr("默认主机 DEFAULT_HOST", "127.0.0.1", GameConfig.DEFAULT_HOST);
        assertInt("最大消息字节 MAX_MESSAGE_BYTES", 8192, GameConfig.MAX_MESSAGE_BYTES);
        assertLong("登录超时 LOGIN_TIMEOUT_MS", 10000L, GameConfig.LOGIN_TIMEOUT_MS);
        assertLong("心跳间隔 HEARTBEAT_INTERVAL_MS", 5000L, GameConfig.HEARTBEAT_INTERVAL_MS);
        assertLong("心跳超时 HEARTBEAT_TIMEOUT_MS", 15000L, GameConfig.HEARTBEAT_TIMEOUT_MS);
        assertInt("连接超时 CONNECT_TIMEOUT_MS", 5000, GameConfig.CONNECT_TIMEOUT_MS);
        assertInt("发送队列容量 SEND_QUEUE_CAPACITY", 256, GameConfig.SEND_QUEUE_CAPACITY);
        assertInt("畸形报文上限 MAX_BAD_LINES", 5, GameConfig.MAX_BAD_LINES);

        // ---------- 地图配置 ----------
        assertInt("地图行数 MAP_ROWS", 13, GameConfig.MAP_ROWS);
        assertInt("地图列数 MAP_COLS", 15, GameConfig.MAP_COLS);
        assertInt("格子像素 TILE_SIZE", 40, GameConfig.TILE_SIZE);
        assertDouble("软箱比例 SOFT_BOX_RATIO", 0.60, GameConfig.SOFT_BOX_RATIO);

        // ---------- 炸弹与爆炸配置 ----------
        assertInt("炸弹倒计时 BOMB_DELAY_MS", 3000, GameConfig.BOMB_DELAY_MS);
        assertInt("默认爆炸范围 DEFAULT_EXPLOSION_RANGE", 1, GameConfig.DEFAULT_EXPLOSION_RANGE);
        assertInt("最大爆炸范围 MAX_EXPLOSION_RANGE", 5, GameConfig.MAX_EXPLOSION_RANGE);
        assertInt("爆炸持续时长 EXPLOSION_DURATION_MS", 400, GameConfig.EXPLOSION_DURATION_MS);
        assertInt("初始炸弹上限 INITIAL_BOMB_LIMIT", 1, GameConfig.INITIAL_BOMB_LIMIT);
        assertInt("最大炸弹上限 MAX_BOMB_LIMIT", 5, GameConfig.MAX_BOMB_LIMIT);

        // ---------- 移动配置 ----------
        assertInt("基础移动耗时 MOVE_BASE_MS", 200, GameConfig.MOVE_BASE_MS);
        assertInt("每级加速步长 MOVE_STEP_MS", 20, GameConfig.MOVE_STEP_MS);
        assertInt("初始速度 INITIAL_SPEED", 1, GameConfig.INITIAL_SPEED);
        assertInt("最大速度 MAX_SPEED", 5, GameConfig.MAX_SPEED);
        assertInt("速度1移动间隔", 200, GameConfig.moveIntervalMs(1));
        assertInt("速度2移动间隔", 180, GameConfig.moveIntervalMs(2));
        assertInt("速度5移动间隔", 120, GameConfig.moveIntervalMs(5));
        assertThrowsIllegalArgument("速度0越界", () -> GameConfig.moveIntervalMs(0));
        assertThrowsIllegalArgument("速度6越界", () -> GameConfig.moveIntervalMs(6));

        // ---------- 道具配置 ----------
        assertDouble("道具掉落率 ITEM_DROP_RATE", 0.30, GameConfig.ITEM_DROP_RATE);
        assertInt("威力权重 ITEM_WEIGHT_POWER", 40, GameConfig.ITEM_WEIGHT_POWER);
        assertInt("炸弹权重 ITEM_WEIGHT_BOMB", 40, GameConfig.ITEM_WEIGHT_BOMB);
        assertInt("速度权重 ITEM_WEIGHT_SPEED", 20, GameConfig.ITEM_WEIGHT_SPEED);
        assertInt("道具权重合计为 100",
                100,
                GameConfig.ITEM_WEIGHT_POWER + GameConfig.ITEM_WEIGHT_BOMB + GameConfig.ITEM_WEIGHT_SPEED);

        // ---------- 对局配置 ----------
        assertInt("房间最大人数 MAX_PLAYERS_PER_ROOM", 4, GameConfig.MAX_PLAYERS_PER_ROOM);
        assertInt("开局最少人数 MIN_PLAYERS_TO_START", 2, GameConfig.MIN_PLAYERS_TO_START);
        assertInt("开局倒计时 COUNTDOWN_MS", 3000, GameConfig.COUNTDOWN_MS);
        assertInt("单局时间上限 ROUND_TIME_LIMIT_MS", 180000, GameConfig.ROUND_TIME_LIMIT_MS);
        assertLong("结算返回超时 RETURN_TIMEOUT_MS", 15000L, GameConfig.RETURN_TIMEOUT_MS);
        assertInt("模拟步长 TICK_MS", 20, GameConfig.TICK_MS);
        assertInt("快照间隔 SNAPSHOT_INTERVAL_TICKS", 2, GameConfig.SNAPSHOT_INTERVAL_TICKS);
        assertInt("快照间隔毫秒 snapshotIntervalMs()", 40, GameConfig.snapshotIntervalMs());

        // ---------- 客户端表现配置 ----------
        assertInt("插值延迟 INTERP_DELAY_MS", 100, GameConfig.INTERP_DELAY_MS);
        assertInt("渲染周期 RENDER_TIMER_MS", 16, GameConfig.RENDER_TIMER_MS);
        assertInt("列表刷新周期 ROOM_LIST_REFRESH_MS", 2000, GameConfig.ROOM_LIST_REFRESH_MS);
        assertInt("快照缓冲上限 MAX_SNAPSHOTS", 16, GameConfig.MAX_SNAPSHOTS);

        // ---------- 输入限制 ----------
        assertInt("昵称最大长度 MAX_NAME_LENGTH", 12, GameConfig.MAX_NAME_LENGTH);
        assertInt("聊天最大长度 MAX_CHAT_LENGTH", 100, GameConfig.MAX_CHAT_LENGTH);
        assertTrue("NAME_REGEX 接受合法昵称 alice_01",
                java.util.regex.Pattern.matches(GameConfig.NAME_REGEX, "alice_01"));
        assertTrue("NAME_REGEX 接受中文 张三",
                java.util.regex.Pattern.matches(GameConfig.NAME_REGEX, "张三"));
        assertTrue("NAME_REGEX 拒绝 13 位",
                !java.util.regex.Pattern.matches(GameConfig.NAME_REGEX, "abcdefghijklm"));
        assertTrue("NAME_REGEX 拒绝空格/分隔符",
                !java.util.regex.Pattern.matches(GameConfig.NAME_REGEX, "a b|c"));

        // ---------- 公共枚举 ----------
        assertInt("方向枚举数量", 4, Direction.values().length);
        assertTrue("UP 位移 (0,-1)", Direction.UP.getDx() == 0 && Direction.UP.getDy() == -1);
        assertTrue("DOWN 位移 (0,1)", Direction.DOWN.getDx() == 0 && Direction.DOWN.getDy() == 1);
        assertTrue("LEFT 位移 (-1,0)", Direction.LEFT.getDx() == -1 && Direction.LEFT.getDy() == 0);
        assertTrue("RIGHT 位移 (1,0)", Direction.RIGHT.getDx() == 1 && Direction.RIGHT.getDy() == 0);
        assertTrue("Direction.fromCode('R') == RIGHT", Direction.fromCode('R') == Direction.RIGHT);
        assertTrue("Direction.fromCode('?') == null", Direction.fromCode('?') == null);

        assertInt("格子类型枚举数量", 3, TileType.values().length);
        assertTrue("TileType.EMPTY 编码 '0'", TileType.EMPTY.getCode() == '0');
        assertTrue("TileType.WALL 编码 '1'", TileType.WALL.getCode() == '1');
        assertTrue("TileType.BOX 编码 '2'", TileType.BOX.getCode() == '2');
        assertTrue("TileType.fromCode('2') == BOX", TileType.fromCode('2') == TileType.BOX);
        assertTrue("TileType.fromCode('3') == null", TileType.fromCode('3') == null);

        assertInt("道具类型枚举数量", 3, ItemType.values().length);
        assertTrue("ItemType.POWER 编码 'P'", ItemType.POWER.getCode() == 'P');
        assertTrue("ItemType.BOMB 编码 'B'", ItemType.BOMB.getCode() == 'B');
        assertTrue("ItemType.SPEED 编码 'S'", ItemType.SPEED.getCode() == 'S');
        assertTrue("ItemType.fromCode('S') == SPEED", ItemType.fromCode('S') == ItemType.SPEED);
        assertTrue("ItemType.fromCode('X') == null", ItemType.fromCode('X') == null);

        assertInt("玩家状态枚举数量", 3, PlayerState.values().length);
        assertTrue("PlayerState.WAITING 编码 'W'", PlayerState.WAITING.getCode() == 'W');
        assertTrue("PlayerState.ALIVE 编码 'A'", PlayerState.ALIVE.getCode() == 'A');
        assertTrue("PlayerState.DEAD 编码 'D'", PlayerState.DEAD.getCode() == 'D');
        assertTrue("PlayerState.fromCode('A') == ALIVE", PlayerState.fromCode('A') == PlayerState.ALIVE);
        assertTrue("PlayerState.fromCode('?') == null", PlayerState.fromCode('?') == null);

        System.out.println("========================================");
        System.out.println("GameConfigTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 简单断言工具 ----------------

    private static void assertInt(String name, int expected, int actual) {
        check(name, expected == actual, "期望=" + expected + "，实际=" + actual);
    }

    private static void assertLong(String name, long expected, long actual) {
        check(name, expected == actual, "期望=" + expected + "，实际=" + actual);
    }

    private static void assertDouble(String name, double expected, double actual) {
        check(name, Math.abs(expected - actual) < 1e-9, "期望=" + expected + "，实际=" + actual);
    }

    private static void assertStr(String name, String expected, String actual) {
        check(name, expected.equals(actual), "期望=" + expected + "，实际=" + actual);
    }

    private static void assertTrue(String name, boolean condition) {
        check(name, condition, "条件应为 true");
    }

    private static void assertThrowsIllegalArgument(String name, Runnable action) {
        boolean thrown = false;
        try {
            action.run();
        } catch (IllegalArgumentException e) {
            thrown = true;
        }
        check(name, thrown, "应抛出 IllegalArgumentException");
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + " —— " + detail);
        }
    }
}
