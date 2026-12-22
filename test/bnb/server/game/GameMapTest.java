package bnb.server.game;

import bnb.common.GameConfig;
import bnb.common.MapCodec;
import bnb.common.TileType;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * S-03 {@link GameMap} 单元测试（纯 Java main 断言）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.GameMapTest}。
 * 覆盖：同种子两次生成一致、不同种子分布有差异、墙/空/箱数量 82/53/60、硬墙与立柱布局、
 * 12 个保护格均为空地、越界查询与越界破坏、{@code destroyBox} 对其他地块的行为、
 * {@code isWalkable} 语义、编码长度 195 且可被 {@link MapCodec#decode(String)} 还原。
 */
public final class GameMapTest {

    private static int passed = 0;
    private static int failed = 0;

    /** 12 个出生点保护格：四个出生点及各自朝中心方向相邻两格。 */
    private static final int[][] PROTECTED_CELLS = {
            {1, 1}, {2, 1}, {1, 2},
            {13, 1}, {12, 1}, {13, 2},
            {1, 11}, {2, 11}, {1, 10},
            {13, 11}, {12, 11}, {13, 10}
    };

    private GameMapTest() {
    }

    public static void main(String[] args) {
        testSameSeedDeterministic();
        testDifferentSeedsDiffer();
        testTileCounts();
        testWallLayout();
        testProtectedCellsAreEmpty();
        testOutOfBoundsQueries();
        testDestroyBoxBehavior();
        testIsWalkable();
        testEncodeAndDecodeRoundTrip();

        System.out.println("========================================");
        System.out.println("GameMapTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 同一个种子两次生成结果逐字符一致（含多个边界种子）。 */
    private static void testSameSeedDeterministic() {
        long[] seeds = {0L, 1L, 42L, 123456789L, -1L, Long.MIN_VALUE, Long.MAX_VALUE};
        for (long seed : seeds) {
            GameMap first = GameMap.createDefault(seed);
            GameMap second = GameMap.createDefault(seed);
            assertEquals("seed=" + seed + " 两次生成 encode() 相同", first.encode(), second.encode());
            assertEquals("seed=" + seed + " 两次生成长度均为 195", 195, first.encode().length());
        }
    }

    /** 不同种子的软箱分布存在差异（取默认种子集合抽样）。 */
    private static void testDifferentSeedsDiffer() {
        Set<String> encodings = new LinkedHashSet<>();
        for (long seed = 0; seed < 10; seed++) {
            encodings.add(GameMap.createDefault(seed).encode());
        }
        check("种子 0~9 生成的编码不全相同（不同结果数=" + encodings.size() + "）", encodings.size() > 1,
                "distinct=" + encodings.size());

        String map0 = GameMap.createDefault(0L).encode();
        String map1 = GameMap.createDefault(1L).encode();
        check("seed=0 与 seed=1 的软箱分布不同", !map0.equals(map1), "");
    }

    /** 墙 82 / 空地 53 / 箱子 60，合计 195。 */
    private static void testTileCounts() {
        long[] seeds = {0L, 1L, 42L, 2026L, -99L};
        for (long seed : seeds) {
            GameMap map = GameMap.createDefault(seed);
            int wall = 0;
            int empty = 0;
            int box = 0;
            for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
                for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                    switch (map.tileAt(x, y)) {
                        case WALL -> wall++;
                        case EMPTY -> empty++;
                        case BOX -> box++;
                        default -> throw new AssertionError("未知地块类型");
                    }
                }
            }
            assertEquals("seed=" + seed + " 墙数量=82", 82, wall);
            assertEquals("seed=" + seed + " 空地数量=53", 53, empty);
            assertEquals("seed=" + seed + " 箱子数量=60", 60, box);
            assertEquals("seed=" + seed + " 总数=195", 195, wall + empty + box);
        }
    }

    /** 外圈 52 格与内部 30 格立柱全部为 WALL（结合墙总数 82 可确认无多余墙）。 */
    private static void testWallLayout() {
        GameMap map = GameMap.createDefault(7L);
        int expectedWalls = 0;
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                boolean border = (x == 0 || x == GameConfig.MAP_COLS - 1
                        || y == 0 || y == GameConfig.MAP_ROWS - 1);
                boolean pillar = (x % 2 == 0 && y % 2 == 0);
                if (border || pillar) {
                    expectedWalls++;
                    assertEquals("墙格 (" + x + "," + y + ") 为 WALL", TileType.WALL, map.tileAt(x, y));
                }
            }
        }
        assertEquals("外圈与立柱合计 82 格", 82, expectedWalls);

        // 再抽样一个种子确认布局固定
        GameMap another = GameMap.createDefault(123456L);
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                boolean border = (x == 0 || x == GameConfig.MAP_COLS - 1
                        || y == 0 || y == GameConfig.MAP_ROWS - 1);
                boolean pillar = (x % 2 == 0 && y % 2 == 0);
                if (border || pillar) {
                    assertEquals("另一种子墙格 (" + x + "," + y + ") 为 WALL", TileType.WALL, another.tileAt(x, y));
                }
            }
        }
    }

    /** 12 个保护格在多种种子下均为空地且可通行。 */
    private static void testProtectedCellsAreEmpty() {
        assertEquals("保护格列表共 12 个", 12, PROTECTED_CELLS.length);
        Set<String> unique = new HashSet<>();
        for (int[] cell : PROTECTED_CELLS) {
            unique.add(cell[0] + "," + cell[1]);
        }
        assertEquals("保护格坐标互不重复", 12, unique.size());

        long[] seeds = {0L, 1L, 42L, 2026L, -99L};
        for (long seed : seeds) {
            GameMap map = GameMap.createDefault(seed);
            for (int[] cell : PROTECTED_CELLS) {
                int x = cell[0];
                int y = cell[1];
                assertEquals("seed=" + seed + " 保护格 (" + x + "," + y + ") 为 EMPTY",
                        TileType.EMPTY, map.tileAt(x, y));
                check("seed=" + seed + " 保护格 (" + x + "," + y + ") 可通行", map.isWalkable(x, y), "");
            }
        }
    }

    /** 越界查询：inBounds/isWalkable/destroyBox 返回 false，tileAt 抛 IndexOutOfBoundsException。 */
    private static void testOutOfBoundsQueries() {
        GameMap map = GameMap.createDefault(42L);
        String before = map.encode();

        check("四角界内：(0,0)", map.inBounds(0, 0), "");
        check("四角界内：(14,0)", map.inBounds(14, 0), "");
        check("四角界内：(0,12)", map.inBounds(0, 12), "");
        check("四角界内：(14,12)", map.inBounds(14, 12), "");
        check("中心界内：(7,6)", map.inBounds(7, 6), "");

        int[][] outside = {
                {-1, 0}, {0, -1}, {15, 0}, {0, 13},
                {-1, -1}, {15, 13}, {Integer.MIN_VALUE, 0}, {0, Integer.MAX_VALUE}
        };
        for (int[] p : outside) {
            int x = p[0];
            int y = p[1];
            String label = "(" + x + "," + y + ")";
            check("越界 " + label + " inBounds=false", !map.inBounds(x, y), "");
            check("越界 " + label + " isWalkable=false", !map.isWalkable(x, y), "");
            check("越界 " + label + " destroyBox=false", !map.destroyBox(x, y), "");
            boolean threw = false;
            try {
                map.tileAt(x, y);
            } catch (IndexOutOfBoundsException e) {
                threw = true;
            } catch (RuntimeException e) {
                check("越界 " + label + " tileAt 抛出 IndexOutOfBoundsException", false,
                        "实际抛出 " + e.getClass().getName());
                continue;
            }
            check("越界 " + label + " tileAt 抛出 IndexOutOfBoundsException", threw, "未抛出异常");
        }
        assertEquals("越界操作后地图未改变", before, map.encode());
    }

    /** destroyBox：仅对 BOX 成功并改为 EMPTY；对 EMPTY/WALL/越界返回 false 且不修改。 */
    private static void testDestroyBoxBehavior() {
        GameMap map = GameMap.createDefault(42L);
        int[] box = findFirst(map, TileType.BOX);
        check("地图中存在箱子", box != null, "");
        if (box == null) {
            return;
        }
        int bx = box[0];
        int by = box[1];

        check("destroyBox 对 BOX (" + bx + "," + by + ") 返回 true", map.destroyBox(bx, by), "");
        assertEquals("被摧毁的箱子格变为 EMPTY", TileType.EMPTY, map.tileAt(bx, by));
        check("被摧毁后的格子可通行", map.isWalkable(bx, by), "");
        assertEquals("箱子数变为 59", 59, count(map, TileType.BOX));
        assertEquals("空地数变为 54", 54, count(map, TileType.EMPTY));
        check("再次 destroyBox 同一格返回 false", !map.destroyBox(bx, by), "");
        assertEquals("重复摧毁后仍为 EMPTY", TileType.EMPTY, map.tileAt(bx, by));

        String afterFirst = map.encode();
        int[] empty = findFirstEmptyNotProtected(map);
        check("地图中存在普通空地", empty != null, "");
        if (empty != null) {
            check("destroyBox 对 EMPTY 返回 false", !map.destroyBox(empty[0], empty[1]), "");
            assertEquals("对 EMPTY 调用后地图不变", afterFirst, map.encode());
        }

        // 保护格也是 EMPTY
        check("destroyBox 对保护格 (1,1) 返回 false", !map.destroyBox(1, 1), "");
        assertEquals("对保护格调用后仍为 EMPTY", TileType.EMPTY, map.tileAt(1, 1));

        // 外墙与内部立柱均为 WALL
        check("destroyBox 对外墙 (0,0) 返回 false", !map.destroyBox(0, 0), "");
        assertEquals("外墙仍为 WALL", TileType.WALL, map.tileAt(0, 0));
        check("destroyBox 对内部立柱 (2,2) 返回 false", !map.destroyBox(2, 2), "");
        assertEquals("内部立柱仍为 WALL", TileType.WALL, map.tileAt(2, 2));
        assertEquals("对 WALL 调用后地图不变", afterFirst, map.encode());

        // 逐一摧毁全部剩余箱子：全部成功，最终无箱子且空地数 = 195 - 82 = 113
        GameMap full = GameMap.createDefault(99L);
        int destroyed = 0;
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                if (full.tileAt(x, y) == TileType.BOX) {
                    if (full.destroyBox(x, y)) {
                        destroyed++;
                    }
                }
            }
        }
        assertEquals("逐一摧毁全部 60 个箱子均返回 true", 60, destroyed);
        assertEquals("全部摧毁后箱子数为 0", 0, count(full, TileType.BOX));
        assertEquals("全部摧毁后空地数为 113", 113, count(full, TileType.EMPTY));
        assertEquals("全部摧毁后墙仍为 82", 82, count(full, TileType.WALL));
    }

    /** isWalkable：仅界内 EMPTY 为 true；WALL、BOX、越界均为 false。 */
    private static void testIsWalkable() {
        GameMap map = GameMap.createDefault(2026L);
        int emptyChecked = 0;
        int boxChecked = 0;
        int wallChecked = 0;
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                TileType tile = map.tileAt(x, y);
                boolean expected = (tile == TileType.EMPTY);
                boolean actual = map.isWalkable(x, y);
                if (expected != actual) {
                    check("isWalkable(" + x + "," + y + ") 与地块 " + tile + " 一致", false,
                            "expected=" + expected + " actual=" + actual);
                } else {
                    passed++;
                }
                if (tile == TileType.EMPTY) {
                    emptyChecked++;
                } else if (tile == TileType.BOX) {
                    boxChecked++;
                } else {
                    wallChecked++;
                }
            }
        }
        assertEquals("已校验 53 个空地", 53, emptyChecked);
        assertEquals("已校验 60 个箱子", 60, boxChecked);
        assertEquals("已校验 82 堵墙", 82, wallChecked);

        check("外墙 (0,0) 不可通行", !map.isWalkable(0, 0), "");
        check("内部立柱 (4,4) 不可通行", !map.isWalkable(4, 4), "");
        int[] box = findFirst(map, TileType.BOX);
        if (box != null) {
            check("箱子 (" + box[0] + "," + box[1] + ") 不可通行", !map.isWalkable(box[0], box[1]), "");
        }
        check("越界 (-1,0) 不可通行", !map.isWalkable(-1, 0), "");
        check("越界 (15,6) 不可通行", !map.isWalkable(15, 6), "");
        check("越界 (7,13) 不可通行", !map.isWalkable(7, 13), "");
    }

    /** encode：长度 195、仅含 0/1/2、可被 MapCodec.decode 还原；摧毁箱子后编码仍同步可还原。 */
    private static void testEncodeAndDecodeRoundTrip() {
        long[] seeds = {0L, 1L, 42L, -99L};
        for (long seed : seeds) {
            GameMap map = GameMap.createDefault(seed);
            String text = map.encode();
            assertEquals("seed=" + seed + " encode 长度=195", 195, text.length());

            boolean charsetOk = true;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch != '0' && ch != '1' && ch != '2') {
                    charsetOk = false;
                    break;
                }
            }
            check("seed=" + seed + " 编码仅含字符 0/1/2", charsetOk, "");

            MapCodec.DecodeResult decoded = MapCodec.decode(text);
            check("seed=" + seed + " encode 可被 MapCodec.decode 成功还原",
                    decoded.success() && decoded.map() != null, decoded.error() == null ? "" : decoded.error());
            if (!decoded.success() || decoded.map() == null) {
                continue;
            }
            TileType[][] grid = decoded.map();
            boolean same = true;
            for (int y = 0; y < GameConfig.MAP_ROWS && same; y++) {
                for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                    if (grid[y][x] != map.tileAt(x, y)) {
                        same = false;
                        break;
                    }
                }
            }
            check("seed=" + seed + " 解码结果与 tileAt 逐格一致", same, "");
            MapCodec.EncodeResult reEncoded = MapCodec.encode(grid);
            check("seed=" + seed + " 解码后再编码与原编码一致",
                    reEncoded.success() && text.equals(reEncoded.text()), "");
        }

        // 摧毁一个箱子后编码同步反映且仍可解码还原
        GameMap mutable = GameMap.createDefault(42L);
        int[] box = findFirst(mutable, TileType.BOX);
        if (box != null) {
            mutable.destroyBox(box[0], box[1]);
            String after = mutable.encode();
            assertEquals("摧毁箱子后编码长度仍为 195", 195, after.length());
            int idx = box[1] * GameConfig.MAP_COLS + box[0];
            check("摧毁箱子后编码对应位置变为 '0'", after.charAt(idx) == '0', "char=" + after.charAt(idx));
            MapCodec.DecodeResult decoded = MapCodec.decode(after);
            check("摧毁箱子后编码仍可解码", decoded.success() && decoded.map() != null,
                    decoded.error() == null ? "" : decoded.error());
            if (decoded.success() && decoded.map() != null) {
                assertEquals("解码后该格为 EMPTY", TileType.EMPTY, decoded.map()[box[1]][box[0]]);
                boolean same = true;
                for (int y = 0; y < GameConfig.MAP_ROWS && same; y++) {
                    for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                        if (decoded.map()[y][x] != mutable.tileAt(x, y)) {
                            same = false;
                            break;
                        }
                    }
                }
                check("摧毁箱子后解码结果与地图逐格一致", same, "");
            }
        } else {
            check("地图中存在箱子用于破坏后编码测试", false, "未找到箱子");
        }
    }

    // ---------------- 辅助方法 ----------------

    /** 查找地图中第一个指定类型格子，返回 {x, y}；不存在返回 null。 */
    private static int[] findFirst(GameMap map, TileType type) {
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                if (map.tileAt(x, y) == type) {
                    return new int[]{x, y};
                }
            }
        }
        return null;
    }

    /** 查找地图中第一个非保护格的空地，返回 {x, y}；不存在返回 null。 */
    private static int[] findFirstEmptyNotProtected(GameMap map) {
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                if (map.tileAt(x, y) == TileType.EMPTY && !isProtected(x, y)) {
                    return new int[]{x, y};
                }
            }
        }
        return null;
    }

    /** 判断坐标是否属于测试中列出的 12 个保护格。 */
    private static boolean isProtected(int x, int y) {
        for (int[] cell : PROTECTED_CELLS) {
            if (cell[0] == x && cell[1] == y) {
                return true;
            }
        }
        return false;
    }

    /** 统计地图中指定地块类型数量。 */
    private static int count(GameMap map, TileType type) {
        int n = 0;
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                if (map.tileAt(x, y) == type) {
                    n++;
                }
            }
        }
        return n;
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + (detail.isEmpty() ? "" : "  ->  " + detail));
        }
    }
}
