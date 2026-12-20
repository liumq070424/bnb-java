package bnb.common;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * 文本协议消息模型（G-03）。
 *
 * <p>协议格式（位置字段）：
 * <pre>
 *     TYPE|field1|field2|...|fieldN\n
 * </pre>
 * <ul>
 *   <li>{@code TYPE} 为 {@link MessageType} 枚举名；</li>
 *   <li>字段按位置顺序排列，分隔符为 {@code '|'}，消息结束符为 {@code '\n'}；</li>
 *   <li>无字段消息编码为 {@code TYPE\n}；空字段合法并原样保留（如 {@code MOVE||UP} 的字段为 {@code ["", "UP"]}）；</li>
 *   <li>不使用 Java 对象序列化、不使用 JSON；字段内容不允许包含 {@code '|'}、{@code '\r'}、{@code '\n'}；</li>
 *   <li>单条消息去掉行结束符后的 <b>UTF-8 字节数</b> 不得超过 {@link GameConfig#MAX_MESSAGE_BYTES}（不是字符数）。</li>
 * </ul>
 *
 * <p>编码：{@link #encode()} 始终以 {@code '\n'} 结尾。
 * 解码：{@link #decode(String)} 不会抛出异常；失败时返回 {@link DecodeResult}（含可识别的 {@link DecodeError}
 * 与中文说明），并通过 {@code java.util.logging} 记录 WARNING 日志。
 */
public final class Message {

    /** 字段分隔符：{@code '|'}。 */
    public static final char FIELD_SEPARATOR = '|';

    /** 消息结束符：{@code '\n'}。 */
    public static final char LINE_END = '\n';

    /** 日志中原始输入预览的最大长度。 */
    private static final int LOG_PREVIEW_LENGTH = 100;

    private static final Logger LOGGER = Logger.getLogger(Message.class.getName());

    /**
     * 解码错误类型（可识别错误码）。
     */
    public enum DecodeError {
        /** 消息为 null、空串或仅含换行符。 */
        EMPTY_MESSAGE,
        /** 消息的 UTF-8 字节数超过 {@link GameConfig#MAX_MESSAGE_BYTES}（按字节计算，而非字符数）。 */
        TOO_LONG,
        /** 消息中含有多余的换行符（一次只能解码一条消息）或非法字符。 */
        ILLEGAL_CHAR,
        /** 缺少消息类型（首个 '|' 之前为空）。 */
        MISSING_TYPE,
        /** 消息类型不在 {@link MessageType} 中。 */
        UNKNOWN_TYPE
    }

    /**
     * 解码结果对象：成功时 {@code success=true} 且 {@code message} 非空；
     * 失败时 {@code success=false}，携带可识别的 {@code error} 与中文 {@code errorMessage}。
     *
     * @param success      是否解码成功
     * @param message      解码得到的消息（失败时为 null）
     * @param error        错误类型（成功时为 null）
     * @param errorMessage 错误说明（成功时为 null）
     */
    public record DecodeResult(boolean success, Message message, DecodeError error, String errorMessage) {

        /** 构造成功结果。 */
        public static DecodeResult ok(Message message) {
            return new DecodeResult(true, Objects.requireNonNull(message, "message"), null, null);
        }

        /** 构造失败结果。 */
        public static DecodeResult fail(DecodeError error, String errorMessage) {
            return new DecodeResult(false, null, Objects.requireNonNull(error, "error"), errorMessage);
        }
    }

    /** 消息类型。 */
    private final MessageType type;

    /** 位置字段列表（不可变）。 */
    private final List<String> fields;

    /**
     * 构造无字段或可变参数字段的消息。
     *
     * @param type   消息类型，不能为 null
     * @param fields 按位置排列的字段；任一字段为 null 或包含 {@code '|'}、{@code '\r'}、{@code '\n'} 时抛出 {@link IllegalArgumentException}
     * @throws IllegalArgumentException 字段非法时（属于调用方编程错误）
     */
    public Message(MessageType type, String... fields) {
        this(type, fields == null ? null : Arrays.asList(fields));
    }

    /**
     * 构造消息。
     *
     * @param type   消息类型，不能为 null
     * @param fields 按位置排列的字段列表；内部复制为不可变列表
     * @throws IllegalArgumentException 消息类型或字段列表为 null、字段元素为 null 或包含非法字符时
     */
    public Message(MessageType type, List<String> fields) {
        if (type == null) {
            throw new IllegalArgumentException("消息类型不能为空");
        }
        if (fields == null) {
            throw new IllegalArgumentException("字段列表不能为空");
        }
        this.type = type;
        List<String> copy = new ArrayList<>(fields.size());
        for (int i = 0; i < fields.size(); i++) {
            String field = fields.get(i);
            if (field == null) {
                throw new IllegalArgumentException("字段[" + i + "] 不能为 null");
            }
            if (field.indexOf(FIELD_SEPARATOR) >= 0) {
                throw new IllegalArgumentException("字段[" + i + "] 不能包含字段分隔符 '|'");
            }
            if (field.indexOf('\n') >= 0 || field.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("字段[" + i + "] 不能包含换行符");
            }
            copy.add(field);
        }
        this.fields = Collections.unmodifiableList(copy);
    }

    /** 返回消息类型。 */
    public MessageType getType() {
        return type;
    }

    /** 返回按位置排列的不可变字段列表。 */
    public List<String> getFields() {
        return fields;
    }

    /** 返回字段个数。 */
    public int getFieldCount() {
        return fields.size();
    }

    /**
     * 按位置取字段。
     *
     * @param index 字段下标（从 0 开始）
     * @return 字段内容
     * @throws IndexOutOfBoundsException 下标越界时
     */
    public String getField(int index) {
        return fields.get(index);
    }

    /**
     * 编码为协议文本：{@code TYPE|field1|field2\n}（始终以 {@code '\n'} 结尾）。
     *
     * @return 编码后的单行消息文本
     */
    public String encode() {
        StringBuilder sb = new StringBuilder();
        sb.append(type.name());
        for (String field : fields) {
            sb.append(FIELD_SEPARATOR).append(field);
        }
        sb.append(LINE_END);
        return sb.toString();
    }

    /**
     * 解码一条协议文本。
     *
     * <p>本方法<b>不抛出异常</b>：任何非法输入都返回 {@link DecodeResult}（{@code success=false}），
     * 包含可识别的 {@link DecodeError} 与中文错误说明，同时写入一条 WARNING 日志。
     * 输入可带或不带结尾的 {@code '\n'}（兼容 {@code '\r\n'} 与按行读取的结果）。
     *
     * @param raw 协议文本，可为 null
     * @return 解码结果（永不为 null）
     */
    public static DecodeResult decode(String raw) {
        if (raw == null) {
            return fail(raw, DecodeError.EMPTY_MESSAGE, "消息为 null");
        }
        String text = raw;
        if (text.endsWith("\n")) {
            text = text.substring(0, text.length() - 1);
        }
        if (text.endsWith("\r")) {
            text = text.substring(0, text.length() - 1);
        }
        if (text.isEmpty()) {
            return fail(raw, DecodeError.EMPTY_MESSAGE, "消息为空");
        }
        int byteLength = text.getBytes(StandardCharsets.UTF_8).length;
        if (byteLength > GameConfig.MAX_MESSAGE_BYTES) {
            return fail(raw, DecodeError.TOO_LONG,
                    "消息长度 " + byteLength + " 字节超过上限 " + GameConfig.MAX_MESSAGE_BYTES + " 字节");
        }
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            return fail(raw, DecodeError.ILLEGAL_CHAR, "消息中包含多余换行符（一次只能解码一条消息）");
        }

        int firstSeparator = text.indexOf(FIELD_SEPARATOR);
        String typeName = firstSeparator < 0 ? text : text.substring(0, firstSeparator);
        if (typeName.isEmpty()) {
            return fail(raw, DecodeError.MISSING_TYPE, "缺少消息类型");
        }
        MessageType type = MessageType.fromName(typeName);
        if (type == null) {
            return fail(raw, DecodeError.UNKNOWN_TYPE, "未知消息类型：" + preview(typeName, 32));
        }

        List<String> fields = new ArrayList<>();
        if (firstSeparator >= 0) {
            String rest = text.substring(firstSeparator + 1);
            int start = 0;
            while (true) {
                int idx = rest.indexOf(FIELD_SEPARATOR, start);
                if (idx < 0) {
                    fields.add(rest.substring(start));
                    break;
                }
                fields.add(rest.substring(start, idx));
                start = idx + 1;
            }
        }
        try {
            return DecodeResult.ok(new Message(type, fields));
        } catch (IllegalArgumentException e) {
            // 理论上不会到达（换行与分隔符已在前面排除），作为兜底保证不抛出异常
            return fail(raw, DecodeError.ILLEGAL_CHAR, "字段内容非法：" + e.getMessage());
        }
    }

    /** 统一构造失败结果并打 WARNING 日志。 */
    private static DecodeResult fail(String raw, DecodeError error, String errorMessage) {
        LOGGER.warning(() -> "消息解码失败[" + error + "]：" + errorMessage + "；原始输入=\"" + preview(raw, LOG_PREVIEW_LENGTH) + "\"");
        return DecodeResult.fail(error, errorMessage);
    }

    /** 生成用于日志 / 错误消息的原始输入预览（截断并转义换行）。 */
    private static String preview(String raw, int maxLength) {
        if (raw == null) {
            return "null";
        }
        String s = raw.length() > maxLength ? raw.substring(0, maxLength) + "…" : raw;
        return s.replace("\r", "\\r").replace("\n", "\\n");
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Message other)) {
            return false;
        }
        return type == other.type && fields.equals(other.fields);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, fields);
    }

    @Override
    public String toString() {
        return "Message{type=" + type + ", fields=" + fields + "}";
    }

    // ==================== 自测入口（G-03 验收） ====================

    /**
     * 自测：打印多种消息的编解码往返结果与若干非法输入（含按 UTF-8 字节计的超长消息）的错误结果。
     * 全部符合预期时退出码为 0，否则为 1。
     */
    public static void main(String[] args) {
        List<Message> samples = List.of(
                new Message(MessageType.LOGIN, "alice"),
                new Message(MessageType.LIST_ROOMS),
                new Message(MessageType.CREATE_ROOM, "好友房"),
                new Message(MessageType.JOIN, "1"),
                new Message(MessageType.READY, "1"),
                new Message(MessageType.START_GAME),
                new Message(MessageType.MOVE, "U", "1"),
                new Message(MessageType.BOMB),
                new Message(MessageType.STATE, "12", "1", "179760", "0102010002",
                        "1,1000,1000,D,1,1,1,1,0;2,13000,1000,D,1,1,1,1,0", "1,3,1,2860,1", "", "5,3,S"),
                new Message(MessageType.DEAD, "2", "1"),
                new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "1", "1,2,120500,1;2,0,118300,0"),
                new Message(MessageType.ERROR, "412", "JOIN", "房间已满"),
                new Message(MessageType.KICKED, "HEARTBEAT_TIMEOUT"),
                new Message(MessageType.PONG, "1729400000000")
        );

        int passed = 0;
        int failed = 0;

        System.out.println("=== 合法消息编解码往返（encode -> decode） ===");
        for (Message original : samples) {
            String encoded = original.encode();
            DecodeResult result = decode(encoded);
            boolean ok = result.success()
                    && result.message().getType() == original.getType()
                    && result.message().getFields().equals(original.getFields())
                    && result.message().encode().equals(encoded);
            if (ok) {
                passed++;
                System.out.println("[PASS] " + original.getType()
                        + "  编码=" + escape(encoded)
                        + "  解码type=" + result.message().getType()
                        + "  解码fields=" + result.message().getFields());
            } else {
                failed++;
                System.out.println("[FAIL] " + original.getType() + "  编码=" + escape(encoded)
                        + "  解码结果=" + result);
            }
        }

        System.out.println("=== 非法输入（应返回可识别错误且不抛异常） ===");
        List<String> badInputs = Arrays.asList(
                null,
                "",
                "\n",
                "FOO|a|b",
                "|a",
                "LOGIN|a\nLOGIN|b",
                "LOGIN|" + "x".repeat(GameConfig.MAX_MESSAGE_BYTES),
                "LOGIN|" + "张".repeat(3000)
        );
        for (String bad : badInputs) {
            DecodeResult result = decode(bad);
            boolean ok = !result.success() && result.message() == null && result.error() != null
                    && result.errorMessage() != null;
            if (ok) {
                passed++;
                System.out.println("[PASS] 非法输入=" + escape(bad) + "  错误码=" + result.error()
                        + "  说明=" + result.errorMessage());
            } else {
                failed++;
                System.out.println("[FAIL] 非法输入=" + escape(bad) + "  解码结果=" + result);
            }
        }

        System.out.println("=== 自测汇总：通过 " + passed + " 项，失败 " + failed + " 项 ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 将换行等转义为可见文本，便于打印。 */
    private static String escape(String s) {
        if (s == null) {
            return "null";
        }
        String out = s.length() > 60 ? s.substring(0, 60) + "…(共" + s.length() + "字符)" : s;
        return out.replace("\r", "\\r").replace("\n", "\\n");
    }
}
