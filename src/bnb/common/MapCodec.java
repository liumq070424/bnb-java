package bnb.common;

/**
 * 地图字符串编解码器（G-04）。
 *
 * <p>把 {@code TileType[][]} 二维数组与字符串互转，并校验行列数与字符合法性：
 * <ul>
 *   <li>地图字符集固定为 {@code 0 / 1 / 2}（空地 / 墙 / 箱子，见 {@link TileType#getCode()}），不可扩展；</li>
 *   <li>字符串为行优先扁平编码：第 {@code (row, col)} 格位于下标 {@code row * cols + col}，
 *       长度必须等于 {@code rows * cols}；</li>
 *   <li>默认行列取 {@link GameConfig#MAP_ROWS} × {@link GameConfig#MAP_COLS}（13 × 15 = 195 个字符）；</li>
 *   <li><b>校验失败不抛异常</b>，返回结果对象（{@link EncodeResult} / {@link DecodeResult}），
 *       失败时 {@code success=false} 且 {@code error} 为明确的中文错误说明。</li>
 * </ul>
 */
public final class MapCodec {

    private MapCodec() {
        // 工具类，禁止实例化
    }

    /**
     * 编码结果对象。
     *
     * @param success 是否编码成功
     * @param text    编码后的地图字符串（失败时为 null）
     * @param error   错误说明（成功时为 null）
     */
    public record EncodeResult(boolean success, String text, String error) {

        /** 构造成功结果。 */
        public static EncodeResult ok(String text) {
            return new EncodeResult(true, text, null);
        }

        /** 构造失败结果。 */
        public static EncodeResult fail(String error) {
            return new EncodeResult(false, null, error);
        }
    }

    /**
     * 解码结果对象。
     *
     * @param success 是否解码成功
     * @param map     解码得到的二维数组 {@code map[row][col]}（失败时为 null）
     * @param error   错误说明（成功时为 null）
     */
    public record DecodeResult(boolean success, TileType[][] map, String error) {

        /** 构造成功结果。 */
        public static DecodeResult ok(TileType[][] map) {
            return new DecodeResult(true, map, null);
        }

        /** 构造失败结果。 */
        public static DecodeResult fail(String error) {
            return new DecodeResult(false, null, error);
        }
    }

    /**
     * 按默认行列（{@code GameConfig.MAP_ROWS × GameConfig.MAP_COLS}）校验并编码地图。
     *
     * @param map 地图二维数组 {@code map[row][col]}，行数须为 13、每行列数须为 15
     * @return 编码结果；数组为空、行列不匹配或含 null 元素时返回失败结果（不抛异常）
     */
    public static EncodeResult encode(TileType[][] map) {
        return encode(map, GameConfig.MAP_ROWS, GameConfig.MAP_COLS);
    }

    /**
     * 按指定行列校验并编码地图。
     *
     * @param map  地图二维数组 {@code map[row][col]}
     * @param rows 期望行数（必须为正数）
     * @param cols 期望列数（必须为正数）
     * @return 编码结果；校验失败时返回带中文说明的失败结果（不抛异常）
     */
    public static EncodeResult encode(TileType[][] map, int rows, int cols) {
        if (rows <= 0 || cols <= 0) {
            return EncodeResult.fail("期望行列数非法：rows=" + rows + ", cols=" + cols);
        }
        if (map == null) {
            return EncodeResult.fail("地图数组不能为空");
        }
        if (map.length != rows) {
            return EncodeResult.fail("行数不匹配：期望 " + rows + " 行，实际 " + map.length + " 行");
        }
        StringBuilder sb = new StringBuilder(rows * cols);
        for (int r = 0; r < rows; r++) {
            TileType[] row = map[r];
            if (row == null) {
                return EncodeResult.fail("第 " + r + " 行为 null");
            }
            if (row.length != cols) {
                return EncodeResult.fail("列数不匹配：第 " + r + " 行期望 " + cols + " 列，实际 " + row.length + " 列");
            }
            for (int c = 0; c < cols; c++) {
                TileType tile = row[c];
                if (tile == null) {
                    return EncodeResult.fail("第 " + r + " 行第 " + c + " 列为 null");
                }
                sb.append(tile.getCode());
            }
        }
        return EncodeResult.ok(sb.toString());
    }

    /**
     * 按默认行列（{@code GameConfig.MAP_ROWS × GameConfig.MAP_COLS}）校验并解码地图字符串。
     *
     * @param text 地图字符串（仅允许字符 '0'、'1'、'2'）
     * @return 解码结果；为 null、长度与行列不匹配或含非法字符时返回失败结果（不抛异常）
     */
    public static DecodeResult decode(String text) {
        return decode(text, GameConfig.MAP_ROWS, GameConfig.MAP_COLS);
    }

    /**
     * 按指定行列校验并解码地图字符串。
     *
     * @param text 地图字符串（行优先扁平编码，仅允许字符 '0'、'1'、'2'）
     * @param rows 期望行数（必须为正数）
     * @param cols 期望列数（必须为正数）
     * @return 解码结果：成功时 {@code map[row][col]} 为新创建的二维数组；校验失败时返回带中文说明的失败结果（不抛异常）
     */
    public static DecodeResult decode(String text, int rows, int cols) {
        if (rows <= 0 || cols <= 0) {
            return DecodeResult.fail("期望行列数非法：rows=" + rows + ", cols=" + cols);
        }
        if (text == null) {
            return DecodeResult.fail("地图字符串不能为空");
        }
        int expected = rows * cols;
        if (text.length() != expected) {
            return DecodeResult.fail("行列数不匹配：期望 " + rows + " 行 × " + cols + " 列（共 " + expected
                    + " 个字符），实际 " + text.length() + " 个字符");
        }
        TileType[][] map = new TileType[rows][cols];
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int r = i / cols;
            int c = i % cols;
            TileType tile = TileType.fromCode(ch);
            if (tile == null) {
                return DecodeResult.fail("非法字符：第 " + r + " 行第 " + c + " 列为 " + describeChar(ch)
                        + "，仅允许 0（空地）/1（墙）/2（箱子）");
            }
            map[r][c] = tile;
        }
        return DecodeResult.ok(map);
    }

    /** 把字符写成可读形式：可见字符用单引号包裹，控制字符写成 U+XXXX。 */
    private static String describeChar(char ch) {
        if (ch >= 0x20 && ch != 0x7f) {
            return "'" + ch + "'";
        }
        return String.format("U+%04X", (int) ch);
    }

    // ==================== 自测入口（G-04 验收） ====================

    /** 自测通过计数。 */
    private static int passed;
    /** 自测失败计数。 */
    private static int failed;

    /**
     * 自测：覆盖正常地图的编码 → 解码往返，以及非法字符、行列不匹配、null 等非法输入。
     * 全部符合预期时退出码为 0，否则为 1。
     */
    public static void main(String[] args) {
        passed = 0;
        failed = 0;

        System.out.println("=== 正常地图：encode -> decode 往返 ===");
        TileType[][] original = sampleMap();
        EncodeResult encodeResult = encode(original);
        if (encodeResult.success()) {
            System.out.println("[编码] 成功，长度=" + encodeResult.text().length()
                    + "（默认 " + GameConfig.MAP_ROWS + "×" + GameConfig.MAP_COLS + "）");
            System.out.println("[编码结果] " + encodeResult.text());
        } else {
            System.out.println("[编码] 失败：" + encodeResult.error());
        }
        DecodeResult decodeResult = encodeResult.success() ? decode(encodeResult.text()) : null;
        boolean roundTripOk = encodeResult.success() && decodeResult != null && decodeResult.success()
                && deepEquals(original, decodeResult.map());
        check(roundTripOk, "正常地图 encode -> decode 得到相同二维数组", "");

        System.out.println("=== 非法输入（应返回明确错误，不抛异常） ===");
        String good = encodeResult.success() ? encodeResult.text() : "";

        // 非法 1：非法字符 '3'
        DecodeResult r1 = decode(replaceChar(good, 2, '3'));
        check(!r1.success() && r1.error() != null && r1.error().contains("'3'"),
                "非法字符 '3'（第 0 行第 2 列）", r1.error());

        // 非法 2：长度不足（行列数不匹配）
        DecodeResult r2 = decode(good.substring(0, good.length() - 1));
        check(!r2.success() && r2.error() != null && r2.error().contains("行列数不匹配"),
                "长度少 1（194 字符）", r2.error());

        // 非法 3：长度超出（行列数不匹配）
        DecodeResult r3 = decode(good + "0");
        check(!r3.success() && r3.error() != null && r3.error().contains("行列数不匹配"),
                "长度多 1（196 字符）", r3.error());

        // 非法 4：null 字符串
        DecodeResult r4 = decode(null);
        check(!r4.success() && r4.error() != null, "地图字符串为 null", r4.error());

        // 非法 5：编码时行数不匹配（少一行）
        TileType[][] wrongRows = new TileType[GameConfig.MAP_ROWS - 1][GameConfig.MAP_COLS];
        for (int r = 0; r < wrongRows.length; r++) {
            for (int c = 0; c < GameConfig.MAP_COLS; c++) {
                wrongRows[r][c] = TileType.EMPTY;
            }
        }
        EncodeResult r5 = encode(wrongRows);
        check(!r5.success() && r5.error() != null && r5.error().contains("行数不匹配"),
                "编码时行数不匹配（12 行）", r5.error());

        // 非法 6：编码时某行列数不匹配（锯齿数组）
        TileType[][] jagged = sampleMap();
        jagged[4] = new TileType[GameConfig.MAP_COLS - 1];
        for (int c = 0; c < jagged[4].length; c++) {
            jagged[4][c] = TileType.EMPTY;
        }
        EncodeResult r6 = encode(jagged);
        check(!r6.success() && r6.error() != null && r6.error().contains("列数不匹配"),
                "编码时列数不匹配（第 4 行 14 列）", r6.error());

        System.out.println("=== 自测汇总：通过 " + passed + " 项，失败 " + failed + " 项 ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 打印一项自测结果并计数。 */
    private static void check(boolean ok, String name, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name + (detail.isEmpty() ? "" : "  ->  " + detail));
        } else {
            failed++;
            System.out.println("[FAIL] " + name + (detail.isEmpty() ? "" : "  ->  " + detail));
        }
    }

    /** 构造一张默认尺寸的示例地图：外圈为墙，内部为空格并放少量箱子。 */
    private static TileType[][] sampleMap() {
        int rows = GameConfig.MAP_ROWS;
        int cols = GameConfig.MAP_COLS;
        TileType[][] map = new TileType[rows][cols];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                boolean border = (r == 0 || r == rows - 1 || c == 0 || c == cols - 1);
                map[r][c] = border ? TileType.WALL : TileType.EMPTY;
            }
        }
        map[1][2] = TileType.BOX;
        map[1][3] = TileType.BOX;
        map[4][5] = TileType.BOX;
        map[10][12] = TileType.BOX;
        return map;
    }

    private static String replaceChar(String s, int index, char ch) {
        if (index < 0 || index >= s.length()) {
            return s;
        }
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
            if (!java.util.Arrays.equals(a[r], b[r])) {
                return false;
            }
        }
        return true;
    }
}
