package bnb.common;

/**
 * 玩家移动方向（四方向）。
 *
 * <p>网格坐标约定：x 向右递增（列），y 向下递增（行）。
 * 每个方向带有协议码（单字符）与中文名称，便于协议传输和界面显示。
 */
public enum Direction {

    /** 上：行坐标减 1。 */
    UP('U', "上", 0, -1),

    /** 下：行坐标加 1。 */
    DOWN('D', "下", 0, 1),

    /** 左：列坐标减 1。 */
    LEFT('L', "左", -1, 0),

    /** 右：列坐标加 1。 */
    RIGHT('R', "右", 1, 0);

    /** 协议传输用的单字符编码：U / D / L / R。 */
    private final char code;

    /** 中文显示名称。 */
    private final String label;

    /** 列方向位移（-1、0 或 1）。 */
    private final int dx;

    /** 行方向位移（-1、0 或 1）。 */
    private final int dy;

    Direction(char code, String label, int dx, int dy) {
        this.code = code;
        this.label = label;
        this.dx = dx;
        this.dy = dy;
    }

    /** 返回协议码（U / D / L / R）。 */
    public char getCode() {
        return code;
    }

    /** 返回中文名称（上 / 下 / 左 / 右）。 */
    public String getLabel() {
        return label;
    }

    /** 返回列方向位移：右为 1，左为 -1，上下为 0。 */
    public int getDx() {
        return dx;
    }

    /** 返回行方向位移：下为 1，上为 -1，左右为 0。 */
    public int getDy() {
        return dy;
    }

    /**
     * 按协议码反查方向（简单静态工具）。
     *
     * @param code 协议码字符，如 {@code 'U'}
     * @return 对应的方向；无法识别时返回 {@code null}
     */
    public static Direction fromCode(char code) {
        for (Direction d : values()) {
            if (d.code == code) {
                return d;
            }
        }
        return null;
    }
}
