package bnb.server.game;

import bnb.common.GameConfig;
import bnb.common.MapCodec;
import bnb.common.TileType;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 服务端对局地图模型（S-03）。
 *
 * <p>地图采用泡泡堂经典布局：
 * <ul>
 *   <li>尺寸固定为 {@code GameConfig.MAP_ROWS × GameConfig.MAP_COLS}（13 行 × 15 列），
 *       坐标系以左上角为原点，{@code x} 为列（0 ~ 14）、{@code y} 为行（0 ~ 12）；</li>
 *   <li>外圈一格（{@code x == 0 | x == MAP_COLS - 1 | y == 0 | y == MAP_ROWS - 1}）为 {@link TileType#WALL}；</li>
 *   <li>内部 {@code x}、{@code y} 均为偶数的格子（6 × 5 = 30 格）为 {@link TileType#WALL}；</li>
 *   <li>四个出生点 {@code (1,1)}、{@code (13,1)}、{@code (1,11)}、{@code (13,11)} 及其朝地图中心方向的
 *       相邻两格（每个出生点水平、垂直各一步，共 12 格保护格）固定为 {@link TileType#EMPTY}；</li>
 *   <li>其余候选格（非墙且非保护格，共 101 格）按 {@code floor(101 × GameConfig.SOFT_BOX_RATIO) = 60}
 *       的数量随机放置 {@link TileType#BOX}，其余保持 {@link TileType#EMPTY}。</li>
 * </ul>
 *
 * <p>随机源固定为 {@code new Random(seed)}，候选格按行优先（{@code y} 升序、{@code x} 升序）排列后
 * 做部分 Fisher–Yates 洗牌取前 60 个，因此同一 {@code seed} 的生成结果逐格、逐字符完全一致。
 *
 * <p>职责边界：本类只负责地图数据本身，不生成道具（S-10）、不分配出生点（S-06）、
 * 也不保证地图连通性；不依赖任何网络或 Swing 类型。
 *
 * <p>本类不是线程安全的，应由对局线程串行访问。
 */
public final class GameMap {

    /** 四个出生点：左上、右上、左下、右下。 */
    private static final int[][] SPAWN_POINTS = {
            {1, 1}, {13, 1}, {1, 11}, {13, 11}
    };

    /** 地图格子数据，按 {@code tiles[y][x]} 访问，与 {@link MapCodec} 的 {@code map[row][col]} 一致。 */
    private final TileType[][] tiles;

    private GameMap(TileType[][] tiles) {
        this.tiles = tiles;
    }

    /**
     * 按默认布局和指定随机种子生成一张地图。
     *
     * @param seed 随机种子；相同种子生成的地图完全一致
     * @return 新创建的 {@code GameMap} 实例
     */
    public static GameMap createDefault(long seed) {
        int rows = GameConfig.MAP_ROWS;
        int cols = GameConfig.MAP_COLS;
        TileType[][] tiles = new TileType[rows][cols];

        // 1. 初始化为空地，再放置外圈与内部立柱硬墙
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                boolean border = (x == 0 || x == cols - 1 || y == 0 || y == rows - 1);
                boolean pillar = (x % 2 == 0 && y % 2 == 0);
                tiles[y][x] = (border || pillar) ? TileType.WALL : TileType.EMPTY;
            }
        }

        // 2. 收集候选格（非墙且非保护格），行优先顺序固定
        List<int[]> candidates = new ArrayList<>();
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                if (tiles[y][x] == TileType.EMPTY && !isProtectedCell(x, y)) {
                    candidates.add(new int[]{x, y});
                }
            }
        }

        // 3. 按比例向下取整确定软箱数量，用 new Random(seed) 部分洗牌选出
        int boxCount = (int) Math.floor(candidates.size() * GameConfig.SOFT_BOX_RATIO);
        Random random = new Random(seed);
        for (int i = 0; i < boxCount; i++) {
            int j = i + random.nextInt(candidates.size() - i);
            int[] tmp = candidates.get(i);
            candidates.set(i, candidates.get(j));
            candidates.set(j, tmp);
            int[] pos = candidates.get(i);
            tiles[pos[1]][pos[0]] = TileType.BOX;
        }

        return new GameMap(tiles);
    }

    /**
     * 判断坐标是否在地图范围内。
     *
     * @param x 列坐标，合法范围 {@code 0 ~ MAP_COLS - 1}
     * @param y 行坐标，合法范围 {@code 0 ~ MAP_ROWS - 1}
     * @return 界内返回 {@code true}，越界返回 {@code false}
     */
    public boolean inBounds(int x, int y) {
        return x >= 0 && x < GameConfig.MAP_COLS && y >= 0 && y < GameConfig.MAP_ROWS;
    }

    /**
     * 查询指定格子的地块类型。
     *
     * <p><b>越界约定：</b>本方法要求坐标必须在地图范围内，越界时抛出
     * {@link IndexOutOfBoundsException}（不做静默兜底）。调用方在坐标可能越界时必须先用
     * {@link #inBounds(int, int)} 判断；移动与爆炸等系统均应先判定界内再调用本方法。
     *
     * @param x 列坐标，须满足 {@code 0 <= x < MAP_COLS}
     * @param y 行坐标，须满足 {@code 0 <= y < MAP_ROWS}
     * @return 该格的地块类型（非 null）
     * @throws IndexOutOfBoundsException 当 {@code (x, y)} 越界时
     */
    public TileType tileAt(int x, int y) {
        if (!inBounds(x, y)) {
            throw new IndexOutOfBoundsException(
                    "坐标越界：(" + x + ", " + y + ")，合法范围 x∈[0, " + (GameConfig.MAP_COLS - 1)
                            + "]，y∈[0, " + (GameConfig.MAP_ROWS - 1) + "]");
        }
        return tiles[y][x];
    }

    /**
     * 判断指定格子是否可通行（仅看地形）。
     *
     * <p>界内且地块为 {@link TileType#EMPTY} 时返回 {@code true}；墙、箱子以及越界坐标均返回 {@code false}。
     * 水泡等其他阻挡不属于本地图模型职责，由移动系统另行判断。
     *
     * @param x 列坐标
     * @param y 行坐标
     * @return 可通行返回 {@code true}，否则返回 {@code false}
     */
    public boolean isWalkable(int x, int y) {
        if (!inBounds(x, y)) {
            return false;
        }
        return tiles[y][x] == TileType.EMPTY;
    }

    /**
     * 摧毁指定格子的软箱。
     *
     * <p>仅当 {@code (x, y)} 在地图范围内且该格为 {@link TileType#BOX} 时，将该格改为
     * {@link TileType#EMPTY} 并返回 {@code true}；对空地、墙、越界坐标均返回 {@code false} 且不修改地图。
     *
     * @param x 列坐标
     * @param y 行坐标
     * @return 本次调用是否成功摧毁了一个软箱
     */
    public boolean destroyBox(int x, int y) {
        if (!inBounds(x, y)) {
            return false;
        }
        if (tiles[y][x] != TileType.BOX) {
            return false;
        }
        tiles[y][x] = TileType.EMPTY;
        return true;
    }

    /**
     * 将当前地图编码为 195 字符的地图字符串（供 {@code STATE.map} 使用）。
     *
     * <p>委托 {@link MapCodec#encode(TileType[][])} 完成；地图尺寸与内容由本类维护，编码正常情况下不会失败。
     *
     * @return 长度恒为 {@code GameConfig.MAP_ROWS × GameConfig.MAP_COLS}（195）的地图字符串
     * @throws IllegalStateException 当底层 {@link MapCodec} 意外返回失败结果时
     */
    public String encode() {
        MapCodec.EncodeResult result = MapCodec.encode(tiles);
        if (!result.success()) {
            throw new IllegalStateException("地图编码失败：" + result.error());
        }
        return result.text();
    }

    /** 判断 {@code (x, y)} 是否为 12 个出生点保护格之一。 */
    private static boolean isProtectedCell(int x, int y) {
        int centerX = (GameConfig.MAP_COLS - 1) / 2;
        int centerY = (GameConfig.MAP_ROWS - 1) / 2;
        for (int[] spawn : SPAWN_POINTS) {
            int sx = spawn[0];
            int sy = spawn[1];
            if (x == sx && y == sy) {
                return true;
            }
            int stepX = sx < centerX ? 1 : -1;
            int stepY = sy < centerY ? 1 : -1;
            if ((x == sx + stepX && y == sy) || (x == sx && y == sy + stepY)) {
                return true;
            }
        }
        return false;
    }
}
