package bnb.common;

import java.util.List;

/**
 * Message / MessageType 的断言测试（G-03 验收项）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.common.MessageTest}。
 * 全部通过退出码为 0，存在失败时退出码为 1。
 */
public final class MessageTest {

    private static int passed = 0;
    private static int failed = 0;

    private MessageTest() {
    }

    public static void main(String[] args) {
        // ---------- 类型常量 ----------
        assertInt("MessageType 数量", 8, MessageType.values().length);
        for (String name : List.of("LOGIN", "JOIN", "MOVE", "BOMB", "STATE", "DEAD", "GAME_OVER", "ERROR")) {
            assertTrue("MessageType.fromName(" + name + ")", MessageType.fromName(name) == MessageType.valueOf(name));
        }
        assertTrue("fromName 未知返回 null", MessageType.fromName("FOO") == null);
        assertTrue("fromName 小写不匹配", MessageType.fromName("login") == null);
        assertTrue("fromName null 返回 null", MessageType.fromName(null) == null);

        // ---------- 编码格式 ----------
        assertEquals("LOGIN 编码", "LOGIN|alice\n", new Message(MessageType.LOGIN, "alice").encode());
        assertEquals("MOVE 编码", "MOVE|1|UP\n", new Message(MessageType.MOVE, "1", "UP").encode());
        assertEquals("GAME_OVER 编码", "GAME_OVER|1|LAST_SURVIVOR\n",
                new Message(MessageType.GAME_OVER, "1", "LAST_SURVIVOR").encode());
        assertEquals("无字段编码", "STATE\n", new Message(MessageType.STATE).encode());
        assertEquals("空字段编码", "MOVE||UP|\n", new Message(MessageType.MOVE, "", "UP", "").encode());
        assertEquals("含 '=' 的字段", "ERROR|403|a=b\n", new Message(MessageType.ERROR, "403", "a=b").encode());

        // ---------- 8 种消息往返 ----------
        Message[] samples = {
                new Message(MessageType.LOGIN, "张三_01"),
                new Message(MessageType.JOIN, "1"),
                new Message(MessageType.MOVE, "1", "UP"),
                new Message(MessageType.BOMB, "1"),
                new Message(MessageType.STATE, "12", "1", "0102010002", "1,1000,1000,R,1", "2,13000,1000,L,1"),
                new Message(MessageType.DEAD, "2", "1"),
                new Message(MessageType.GAME_OVER, "1", "LAST_SURVIVOR"),
                new Message(MessageType.ERROR, "403", "昵称已被占用"),
        };
        for (Message m : samples) {
            Message.DecodeResult r = Message.decode(m.encode());
            assertTrue("往返成功 " + m.getType(), r.success());
            assertEquals("往返 type " + m.getType(), m.getType(), r.message().getType());
            assertEquals("往返 fields " + m.getType(), m.getFields(), r.message().getFields());
            assertEquals("往返再编码一致 " + m.getType(), m.encode(), r.message().encode());
            assertTrue("Message.equals " + m.getType(), m.equals(r.message()));
        }

        // ---------- 解码兼容性 ----------
        assertEquals("不带结尾换行可解码", "alice", Message.decode("LOGIN|alice").message().getField(0));
        assertEquals("CRLF 可解码", "alice", Message.decode("LOGIN|alice\r\n").message().getField(0));
        Message emptyField = Message.decode("MOVE||UP|").message();
        assertEquals("空字段保留个数", 3, emptyField.getFieldCount());
        assertEquals("空字段[0]", "", emptyField.getField(0));
        assertEquals("空字段[1]", "UP", emptyField.getField(1));
        assertEquals("空字段[2]", "", emptyField.getField(2));
        assertEquals("无字段消息解码", MessageType.STATE, Message.decode("STATE\n").message().getType());
        assertEquals("无字段消息字段数为 0", 0, Message.decode("STATE\n").message().getFieldCount());

        // ---------- 非法输入：不抛异常，返回可识别错误 ----------
        assertDecodeError("null 输入", null, Message.DecodeError.EMPTY_MESSAGE);
        assertDecodeError("空串", "", Message.DecodeError.EMPTY_MESSAGE);
        assertDecodeError("仅换行", "\n", Message.DecodeError.EMPTY_MESSAGE);
        assertDecodeError("仅 CRLF", "\r\n", Message.DecodeError.EMPTY_MESSAGE);
        assertDecodeError("多余换行", "LOGIN|a\nLOGIN|b", Message.DecodeError.ILLEGAL_CHAR);
        assertDecodeError("多余换行(末尾)", "LOGIN|a\n\n", Message.DecodeError.ILLEGAL_CHAR);
        assertDecodeError("嵌入回车", "LOGIN|a\rb", Message.DecodeError.ILLEGAL_CHAR);
        assertDecodeError("缺少类型(以|开头)", "|a|b", Message.DecodeError.MISSING_TYPE);
        assertDecodeError("未知类型", "FOO|a", Message.DecodeError.UNKNOWN_TYPE);
        assertDecodeError("未知类型(小写)", "login|a", Message.DecodeError.UNKNOWN_TYPE);
        assertDecodeError("超长消息", "LOGIN|" + "x".repeat(GameConfig.MAX_MESSAGE_LENGTH - 5) + "yyyyyy",
                Message.DecodeError.TOO_LONG);
        assertTrue("恰好等于上限可解码",
                Message.decode("LOGIN|" + "x".repeat(GameConfig.MAX_MESSAGE_LENGTH - 6)).success());

        // ---------- 构造校验（编程错误抛 IllegalArgumentException） ----------
        assertThrowsIae("字段含分隔符", () -> new Message(MessageType.LOGIN, "a|b"));
        assertThrowsIae("字段含换行", () -> new Message(MessageType.LOGIN, "a\nb"));
        assertThrowsIae("字段为 null", () -> new Message(MessageType.LOGIN, (String) null));
        assertThrowsIae("类型为 null", () -> new Message(null, "a"));

        System.out.println("========================================");
        System.out.println("MessageTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 简单断言工具 ----------------

    private static void assertDecodeError(String name, String raw, Message.DecodeError expected) {
        Message.DecodeResult r = Message.decode(raw);
        boolean ok = !r.success() && r.message() == null && r.error() == expected
                && r.errorMessage() != null && !r.errorMessage().isEmpty();
        check(name, ok, "期望错误=" + expected + "，实际=" + r);
    }

    private static void assertThrowsIae(String name, Runnable action) {
        boolean thrown = false;
        try {
            action.run();
        } catch (IllegalArgumentException e) {
            thrown = true;
        }
        check(name, thrown, "应抛出 IllegalArgumentException");
    }

    private static void assertInt(String name, int expected, int actual) {
        check(name, expected == actual, "期望=" + expected + "，实际=" + actual);
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }

    private static void assertTrue(String name, boolean condition) {
        check(name, condition, "条件应为 true");
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + " —— " + detail);
        }
    }
}
