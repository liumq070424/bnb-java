package bnb.common;

import java.util.Arrays;

/**
 * MapCodec 的断言测试（G-04 验收项）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.common.MapCodecTest}。
 * 全部通过退出码为 0，存在失败时退出码为 1。
 */
public final class MapCodecTest {

    private static int passed = 0;
    private static int failed = 0;

    private MapCodecTest() {
    }

    public static void main(String[] args) {
        // ---------- 正常地图往返 ----------
        TileType[][] map = sampleMap(GameConfig.MAP_ROWS, GameConfig.MAP_COLS);
        map[1][2] = TileType.BOX;
        map[4][5] = TileType.BOX;
        MapCodec.EncodeResult er = MapCodec.encode(map);
        assertTrue("默认地图编码成功", er.success());
        assertTrue("编码无错误信息", er.error() == null);
        assertEquals("编码长度=13×15", 195, er.text().length());
        assertTrue("编码结果只含 0/1/2", er.text().matches("[012]+"));
        assertEquals("行优先下标 (0,0) 为墙", '1', er.text().charAt(0));
        assertEquals("行优先下标 (14,0) 为墙", '1', er.text().charAt(14));
        assertEquals("行优先下标 (0,12) 为墙", '1', er.text().charAt(12 * 15));
        assertEquals("行优先下标 (1,2) 为箱子", '2', er.text().charAt(1 * 15 + 2));
        assertEquals("行优先下标 (4,5) 为箱子", '2', er.text().charAt(4 * 15 + 5));
        assertEquals("行优先下标 (7,7) 为空地", '0', er.text().charAt(7 * 15 + 7));

        MapCodec.DecodeResult dr = MapCodec.decode(er.text());
        assertTrue("默认地图解码成功", dr.success());
        assertTrue("解码无错误信息", dr.error() == null);
        assertTrue("解码二维数组与原始数组相同", deepEquals(map, dr.map()));
        assertEquals("解码行列数", 13, dr.map().length);
        assertEquals("解码列数", 15, dr.map()[0].length);
        assertEquals("再次编码一致", er.text(), MapCodec.encode(dr.map()).text());

        // 全 0/1/2 合法字符
        String all = "0".repeat(195);
        MapCodec.DecodeResult allEmpty = MapCodec.decode(all);
        assertTrue("全 0 可解码", allEmpty.success());
        assertEquals("全 0 格为 EMPTY", TileType.EMPTY, allEmpty.map()[12][14]);
        MapCodec.DecodeResult allBox = MapCodec.decode("2".repeat(195));
        assertTrue("全 2 可解码", allBox.success());
        assertEquals("全 2 格为 BOX", TileType.BOX, allBox.map()[0][0]);
        assertTrue("全 1 可解码", MapCodec.decode("1".repeat(195)).success());

        // 解码每次返回新数组（互不影响）
        TileType[][] first = MapCodec.decode(er.text()).map();
        first[1][2] = TileType.EMPTY;
        assertTrue("修改返回值不影响下一次解码", deepEquals(map, MapCodec.decode(er.text()).map()));

        // ---------- 显式行列重载 ----------
        TileType[][] small = {{TileType.WALL, TileType.EMPTY, TileType.BOX}, {TileType.EMPTY, TileType.BOX, TileType.WALL}};
        MapCodec.EncodeResult smallEr = MapCodec.encode(small, 2, 3);
        assertTrue("2×3 地图编码成功", smallEr.success());
        assertEquals("2×3 编码结果", "102021", smallEr.text());
        MapCodec.DecodeResult smallDr = MapCodec.decode("102021", 2, 3);
        assertTrue("2×3 解码成功", smallDr.success());
        assertTrue("2×3 往返一致", deepEquals(small, smallDr.map()));

        // ---------- 非法输入：decode ----------
        assertDecodeFail("null 字符串", null, "地图字符串不能为空");
        assertDecodeFail("空字符串（长度 0 ≠ 195）", "", "行列数不匹配");
        assertDecodeFail("长度 194", er.text().substring(0, 194), "行列数不匹配");
        assertDecodeFail("长度 196", er.text() + "0", "行列数不匹配");
        assertDecodeFail("自定义行列不匹配 2×2 给定 5 字符", "01201", "行列数不匹配", 2, 2);
        assertDecodeFail("非法字符 '3' 在第 0 行第 2 列", replaceChar(er.text(), 2, '3'), "'3'");
        assertDecodeFail("非法字符定位 第 1 行第 5 列", replaceChar(er.text(), 1 * 15 + 5, 'X'), "第 1 行第 5 列");
        assertDecodeFail("非法字符 全角 '１'", replaceChar(er.text(), 0, '１'), "非法字符");
        assertDecodeFail("非法字符 换行符", "0\n" + er.text().substring(2), "U+000A");
        assertDecodeFail("非法字符 空格", replaceChar(er.text(), 10, ' '), "非法字符");
        assertDecodeFail("非法行列 rows=0", er.text(), "期望行列数非法", 0, 15);
        assertDecodeFail("非法行列 cols=-1", er.text(), "期望行列数非法", 13, -1);

        // ---------- 非法输入：encode ----------
        assertEncodeFail("null 数组", null, "地图数组不能为空");
        assertEncodeFail("行数不匹配：12 行", sampleMap(12, 15), "行数不匹配：期望 13 行，实际 12 行");
        assertEncodeFail("行数不匹配：14 行", sampleMap(14, 15), "行数不匹配：期望 13 行，实际 14 行");

        TileType[][] jagged = sampleMap(13, 15);
        jagged[4] = new TileType[14];
        Arrays.fill(jagged[4], TileType.EMPTY);
        assertEncodeFail("列数不匹配：第 4 行 14 列", jagged, "列数不匹配：第 4 行期望 15 列，实际 14 列");

        TileType[][] nullRow = sampleMap(13, 15);
        nullRow[6] = null;
        assertEncodeFail("某行为 null", nullRow, "第 6 行为 null");

        TileType[][] nullCell = sampleMap(13, 15);
        nullCell[2][3] = null;
        assertEncodeFail("某格为 null", nullCell, "第 2 行第 3 列为 null");

        assertEncodeFail("非法行列 rows=0", sampleMap(13, 15), "期望行列数非法", 0, 15);

        // ---------- 校验失败不抛异常 ----------
        boolean noThrow = true;
        try {
            MapCodec.decode("abc");
            MapCodec.decode(null);
            MapCodec.encode(null);
            MapCodec.encode(new TileType[0][0]);
            MapCodec.decode("0102", -1, -1);
        } catch (RuntimeException e) {
            noThrow = false;
        }
        assertTrue("各种非法输入均不抛出异常", noThrow);

        System.out.println("========================================");
        System.out.println("MapCodecTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 辅助 ----------------

    private static TileType[][] sampleMap(int rows, int cols) {
        TileType[][] map = new TileType[rows][cols];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                boolean border = (r == 0 || r == rows - 1 || c == 0 || c == cols - 1);
                map[r][c] = border ? TileType.WALL : TileType.EMPTY;
            }
        }
        return map;
    }

    private static String replaceChar(String s, int index, char ch) {
        char[] chars = s.toCharArray();
        chars[index] = ch;
        return new String(chars);
    }

    private static boolean deepEquals(TileType[][] a, TileType[][] b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        for (int r = 0; r < a.length; r++) {
            if (!Arrays.equals(a[r], b[r])) {
                return false;
            }
        }
        return true;
    }

    private static void assertDecodeFail(String name, String text, String errorPart) {
        MapCodec.DecodeResult r = MapCodec.decode(text);
        boolean ok = !r.success() && r.map() == null && r.error() != null && r.error().contains(errorPart);
        check(name, ok, "期望错误包含「" + errorPart + "」，实际=" + (r.success() ? "成功" : r.error()));
    }

    private static void assertDecodeFail(String name, String text, String errorPart, int rows, int cols) {
        MapCodec.DecodeResult r = MapCodec.decode(text, rows, cols);
        boolean ok = !r.success() && r.map() == null && r.error() != null && r.error().contains(errorPart);
        check(name, ok, "期望错误包含「" + errorPart + "」，实际=" + (r.success() ? "成功" : r.error()));
    }

    private static void assertEncodeFail(String name, TileType[][] map, String errorPart) {
        MapCodec.EncodeResult r = MapCodec.encode(map);
        boolean ok = !r.success() && r.text() == null && r.error() != null && r.error().contains(errorPart);
        check(name, ok, "期望错误包含「" + errorPart + "」，实际=" + (r.success() ? "成功" : r.error()));
    }

    private static void assertEncodeFail(String name, TileType[][] map, String errorPart, int rows, int cols) {
        MapCodec.EncodeResult r = MapCodec.encode(map, rows, cols);
        boolean ok = !r.success() && r.text() == null && r.error() != null && r.error().contains(errorPart);
        check(name, ok, "期望错误包含「" + errorPart + "」，实际=" + (r.success() ? "成功" : r.error()));
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual), "期望=" + expected + "，实际=" + actual);
    }

    private static void assertTrue(String name, boolean condition) {
        check(name, condition, "条件应为 true");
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
