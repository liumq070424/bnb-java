package bnb.server.net;

/**
 * 服务端业务请求异常（接口约定 §7.3）：携带错误码与中文说明，由路由 / 分发层捕获后统一转为
 * {@code ERROR|<code>|<req>|<message>} 回包，不关闭连接。
 *
 * <p>错误码取值见接口约定 §6。
 */
public class RequestException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 400 BAD_REQUEST：报文格式错误、字段缺失或取值非法。 */
    public static final int BAD_REQUEST = 400;

    /** 401 NOT_LOGGED_IN：未登录时发送受保护消息。 */
    public static final int NOT_LOGGED_IN = 401;

    /** 402 NAME_INVALID：昵称不合规（trim 后不匹配 NAME_REGEX）。 */
    public static final int NAME_INVALID = 402;

    /** 403 NAME_TAKEN：昵称已被在线玩家使用。 */
    public static final int NAME_TAKEN = 403;

    /** 404 ALREADY_LOGGED_IN：已登录状态下再次发送 LOGIN。 */
    public static final int ALREADY_LOGGED_IN = 404;

    /** 405 MESSAGE_TOO_LONG：聊天文本为空、超长或包含非法字符。 */
    public static final int MESSAGE_TOO_LONG = 405;

    /** 410 ALREADY_IN_ROOM：已在房间中时发送 CREATE_ROOM / JOIN。 */
    public static final int ALREADY_IN_ROOM = 410;

    /** 411 ROOM_NOT_FOUND：房间不存在或已解散。 */
    public static final int ROOM_NOT_FOUND = 411;

    /** 412 ROOM_FULL：房间人数已达上限。 */
    public static final int ROOM_FULL = 412;

    /** 413 ROOM_PLAYING：房间处于 PLAYING 或 RESULT，不可加入。 */
    public static final int ROOM_PLAYING = 413;

    /** 414 NOT_IN_ROOM：不在任何房间中时发送房间内消息。 */
    public static final int NOT_IN_ROOM = 414;

    /** 415 NOT_HOST：非房主尝试开始游戏。 */
    public static final int NOT_HOST = 415;

    /** 416 CANNOT_START：开局条件不满足（人数不足或存在未准备的非房主）。 */
    public static final int CANNOT_START = 416;

    /** 417 INVALID_STATE：当前房间状态不允许该操作。 */
    public static final int INVALID_STATE = 417;

    /** 500 INTERNAL：服务端未预期异常。 */
    public static final int INTERNAL = 500;

    /** 错误码（接口约定 §6）。 */
    private final int code;

    /**
     * @param code    错误码（如 402、403、404）
     * @param message 中文错误说明（将作为 {@code ERROR} 的 message 字段发送给客户端）
     */
    public RequestException(int code, String message) {
        super(message);
        this.code = code;
    }

    /** 返回错误码。 */
    public int getCode() {
        return code;
    }
}
