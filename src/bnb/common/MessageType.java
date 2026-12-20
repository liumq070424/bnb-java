package bnb.common;

/**
 * 协议消息类型常量（G-03）。
 *
 * <p>所有消息类型集中在本枚举中管理，协议编解码与业务代码不得散落消息类型字符串。
 * 协议帧格式为 {@code TYPE|field1|field2\n}，其中 {@code TYPE} 即本枚举的常量名（{@link #name()}）。
 *
 * <p>各类型当前的字段约定见 {@code docs/05-接口约定.md} 第 4.4 节。
 */
public enum MessageType {

    /** 登录：{@code LOGIN|name}。 */
    LOGIN,

    /** 加入对局：{@code JOIN|roomId}。 */
    JOIN,

    /** 移动：{@code MOVE|playerId|direction}。 */
    MOVE,

    /** 放置炸弹：{@code BOMB|playerId}。 */
    BOMB,

    /** 对局状态同步快照（服务端 → 客户端）：{@code STATE|...}。 */
    STATE,

    /** 玩家阵亡通知：{@code DEAD|playerId|killerId}。 */
    DEAD,

    /** 对局结束：{@code GAME_OVER|winnerId|reason}。 */
    GAME_OVER,

    /** 错误应答：{@code ERROR|code|message}。 */
    ERROR;

    /**
     * 按名称精确查找消息类型（简单静态工具）。
     *
     * @param name 消息类型名称（区分大小写），如 {@code "LOGIN"}
     * @return 对应的消息类型；{@code name} 为 {@code null} 或未知名称时返回 {@code null}
     */
    public static MessageType fromName(String name) {
        if (name == null) {
            return null;
        }
        for (MessageType type : values()) {
            if (type.name().equals(name)) {
                return type;
            }
        }
        return null;
    }
}
