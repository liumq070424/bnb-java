package bnb.common;

/**
 * 道具类型枚举。
 *
 * <p>软箱被炸毁后可能掉落以下三类道具之一，玩家拾取后获得对应强化。
 */
public enum ItemType {

    /** 威力：爆炸范围 +1（上限见 {@link GameConfig#MAX_EXPLOSION_RANGE}）。 */
    POWER('P', "威力"),

    /** 炸弹数：可同时放置的炸弹数量上限 +1（上限见 {@link GameConfig#MAX_BOMB_LIMIT}）。 */
    BOMB('B', "炸弹数"),

    /** 速度：移动速度等级 +1（上限见 {@link GameConfig#MAX_SPEED}）。 */
    SPEED('S', "速度");

    /** 协议传输用的单字符编码：P / B / S。 */
    private final char code;

    /** 中文显示名称。 */
    private final String label;

    ItemType(char code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 返回协议码（P / B / S）。 */
    public char getCode() {
        return code;
    }

    /** 返回中文名称（威力 / 炸弹数 / 速度）。 */
    public String getLabel() {
        return label;
    }

    /**
     * 按协议码反查道具类型（简单静态工具）。
     *
     * @param code 协议码字符，如 {@code 'P'}
     * @return 对应的道具类型；无法识别时返回 {@code null}
     */
    public static ItemType fromCode(char code) {
        for (ItemType t : values()) {
            if (t.code == code) {
                return t;
            }
        }
        return null;
    }
}
