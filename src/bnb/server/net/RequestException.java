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
