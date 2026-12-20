package bnb.common;

/**
 * 协议消息类型常量（G-03，协议 v3 共 24 个类型）。
 *
 * <p>所有消息类型集中在本枚举中管理，协议编解码与业务代码不得散落消息类型字符串。
 * 协议帧格式为 {@code TYPE|field1|field2\n}，其中 {@code TYPE} 即本枚举的常量名（{@link #name()}）。
 *
 * <p>字段均为位置字段，详细约定见 {@code docs/05-接口约定.md} 第 5 节。
 * 客户端 → 服务端的消息一律不携带 {@code playerId}，操作者身份由服务端根据连接会话确定。
 */
public enum MessageType {

    // ==================== 客户端 → 服务端 ====================

    /** 登录：{@code LOGIN|name}。 */
    LOGIN,

    /** 请求房间列表：{@code LIST_ROOMS}（无字段）。 */
    LIST_ROOMS,

    /** 创建并加入房间：{@code CREATE_ROOM|roomName}。 */
    CREATE_ROOM,

    /** 加入指定房间：{@code JOIN|roomId}。 */
    JOIN,

    /** 离开当前房间：{@code LEAVE_ROOM}（无字段）。 */
    LEAVE_ROOM,

    /** 设置准备状态：{@code READY|ready}（0 未准备 / 1 已准备；仅非房主）。 */
    READY,

    /** 房主请求开始游戏：{@code START_GAME}（无字段）。 */
    START_GAME,

    /** 移动按键状态：{@code MOVE|dir|down}；dir 为方向码 U/D/L/R，down 为 1 按下 / 0 松开；不含 playerId。 */
    MOVE,

    /** 放置炸弹请求：{@code BOMB}（无字段；按下沿触发一次）。 */
    BOMB,

    /** 聊天：客户端 → 服务端为 {@code CHAT|text}；服务端 → 客户端为 {@code CHAT|from|name|text}。 */
    CHAT,

    /** 结算后返回房间：{@code BACK_TO_ROOM}（无字段）。 */
    BACK_TO_ROOM,

    /** 心跳：{@code PING|t}。 */
    PING,

    // ==================== 服务端 → 客户端 ====================

    /** 登录成功：{@code LOGIN_OK|id}。 */
    LOGIN_OK,

    /** 房间列表：{@code ROOM_LIST|rooms}（rooms 为 roomId,roomName,cur,max,state,hostId 以分号分隔，可为空）。 */
    ROOM_LIST,

    /** 已加入房间（发给本人）：{@code ROOM_JOINED|roomId|roomName|hostId|players}。 */
    ROOM_JOINED,

    /** 房间状态更新（广播）：{@code ROOM_UPDATE|roomId|roomName|hostId|players}。 */
    ROOM_UPDATE,

    /** 已离开房间（发给本人）：{@code ROOM_LEFT|roomId}。 */
    ROOM_LEFT,

    /** 开局广播：{@code GAME_START|countdown|limit}。 */
    GAME_START,

    /** 对局状态快照：{@code STATE|tick|phase|remain|map|pl|bm|bl|it}。 */
    STATE,

    /** 玩家阵亡通知：{@code DEAD|playerId|killerId}。 */
    DEAD,

    /** 回合结束与结算：{@code GAME_OVER|reason|winner|stats}。 */
    GAME_OVER,

    /** 错误应答：{@code ERROR|code|req|message}。 */
    ERROR,

    /** 服务端断开连接通知：{@code KICKED|reason}。 */
    KICKED,

    /** 心跳应答：{@code PONG|t}。 */
    PONG;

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
