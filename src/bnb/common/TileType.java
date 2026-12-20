package bnb.common;

/**
 * 地图格子类型枚举。
 *
 * <p>地图字符集固定为 {@code 0 / 1 / 2}（不可扩展），与 {@link MapCodec} 的编码一一对应。
 */
public enum TileType {

    /** 空地（编码 '0'）：可以通行。 */
    EMPTY('0', "空地"),

    /** 墙（编码 '1'）：不可通行、不可破坏，阻挡爆炸传播。 */
    WALL('1', "墙"),

    /** 箱子 / 软箱（编码 '2'）：不可通行，可被爆炸摧毁，摧毁后概率掉落道具。 */
    BOX('2', "箱子");

    /** 地图字符串中的编码字符。 */
    private final char code;

    /** 中文显示名称。 */
    private final String label;

    TileType(char code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 返回地图字符串中的编码字符（'0' / '1' / '2'）。 */
    public char getCode() {
        return code;
    }

    /** 返回中文名称（空地 / 墙 / 箱子）。 */
    public String getLabel() {
        return label;
    }

    /**
     * 按编码字符反查格子类型（简单静态工具）。
     *
     * @param code 编码字符，仅接受 {@code '0'}、{@code '1'}、{@code '2'}
     * @return 对应的格子类型；非法字符返回 {@code null}
     */
    public static TileType fromCode(char code) {
        for (TileType t : values()) {
            if (t.code == code) {
                return t;
            }
        }
        return null;
    }
}
