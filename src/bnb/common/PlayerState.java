package bnb.common;

/**
 * 玩家在对局中的状态枚举。
 *
 * <p>描述玩家从进入房间到对局结束的生命周期状态，供服务端判定与客户端显示使用。
 */
public enum PlayerState {

    /** 等待中：已进入房间但尚未开局，或回合结束后等待下一局。 */
    WAITING('W', "等待中"),

    /** 存活：正常对战中，可以移动、放置炸弹与拾取道具。 */
    ALIVE('A', "存活"),

    /** 阵亡：已被淘汰（可继续观战），不能再操作角色。 */
    DEAD('D', "阵亡");

    /** 协议 / 日志中使用的单字符编码。 */
    private final char code;

    /** 中文显示名称。 */
    private final String label;

    PlayerState(char code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 返回单字符编码（W / A / D）。 */
    public char getCode() {
        return code;
    }

    /** 返回中文名称（等待中 / 存活 / 阵亡）。 */
    public String getLabel() {
        return label;
    }

    /**
     * 按编码字符反查玩家状态（简单静态工具）。
     *
     * @param code 编码字符，如 {@code 'A'}
     * @return 对应的玩家状态；无法识别时返回 {@code null}
     */
    public static PlayerState fromCode(char code) {
        for (PlayerState s : values()) {
            if (s.code == code) {
                return s;
            }
        }
        return null;
    }
}
