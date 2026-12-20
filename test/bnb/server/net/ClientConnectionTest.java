package bnb.server.net;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.ServerTestSupport;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.ServerTestSupport.MutableClock;
import bnb.server.ServerTestSupport.RecordingListener;
import bnb.server.ServerTestSupport.TestServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * S-01 {@link ClientConnection} 连接层测试（纯 Java main 断言，自动运行）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.net.ClientConnectionTest}。
 * 覆盖：线程命名与消息收发、半包/粘包/CRLF、空行与 lastActivityAt、8192 字节允许 / 8193 字节拒绝、
 * UTF-8 多字节边界、超长行不影响其他连接、close 幂等与 onDisconnected 只回调一次、
 * 直接关闭不发送 KICKED、对端异常断开、慢消费者队列满、关闭后发送忽略。
 */
public final class ClientConnectionTest {

    private static int passed = 0;
    private static int failed = 0;

    private ClientConnectionTest() {
    }

    public static void main(String[] args) throws Exception {
        testSendReceiveThreadNamingAndSingleNewline();
        testHalfPacketAndStickyPacket();
        testCrlfEmptyLinesAndLastActivity();
        testLineOf8192BytesAccepted();
        testLineOf8193BytesRejected();
        testUtf8ByteLengthBoundary();
        testTooLongLineDoesNotAffectOtherConnections();
        testCloseIdempotentAndCallbackOnce();
        testDirectCloseWithoutKicked();
        testClientAbruptClose();
        testSendAfterCloseIgnored();
        testSlowConsumerQueueFull();
        testPeerResetTriggersUnifiedClose();

        System.out.println("========================================");
        System.out.println("ClientConnectionTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 线程命名、基本收发、Message.encode() 恰好一个换行符（不能多写一个空行）。 */
    private static void testSendReceiveThreadNamingAndSingleNewline() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            if (conn == null) {
                return;
            }
            assertTrue("读线程名称为 conn-" + conn.getId() + "-read",
                    ServerTestSupport.waitUntil(() -> hasLiveThread("conn-" + conn.getId() + "-read"), 2000));
            assertTrue("写线程名称为 conn-" + conn.getId() + "-write",
                    ServerTestSupport.waitUntil(() -> hasLiveThread("conn-" + conn.getId() + "-write"), 2000));
            client.send("PING|123\n");
            assertTrue("服务端收到非空行", server.listener().awaitLines(1, 3000));
            assertEquals("行内容", "PING|123", server.listener().line(0));
            assertEquals("onLine 在读线程 conn-<id>-read 中回调",
                    "conn-" + conn.getId() + "-read", server.listener().lineThreadName(0));
            assertEquals("onLine 关联连接 id", conn.getId(), server.listener().lineConnId(0));

            conn.send(new Message(MessageType.PONG, "123"));
            assertEquals("客户端收到 PONG|123", "PONG|123", client.readLine(3000));
            conn.send(new Message(MessageType.PONG, "456"));
            // 若写出时多追加了一个换行符，这里会先读到空行 "" 而不是 PONG|456
            assertEquals("第二条消息前没有多余空行（encode 已含且仅含一个换行）",
                    "PONG|456", client.readLine(3000));
            assertEquals("发送队列已清空", 0, conn.getPendingSendCount());
        }
    }

    /** 半包（拆成两次到达）与粘包（一次到达多行）都能正确按行交付。 */
    private static void testHalfPacketAndStickyPacket() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            RecordingListener listener = server.listener();

            client.send("PING|");
            Thread.sleep(120);
            assertEquals("半包未收到换行前不交付", 0, listener.lineCount());

            client.send("42\n");
            assertTrue("补全后半包成行", listener.awaitLines(1, 3000));
            assertEquals("半包拼接结果", "PING|42", listener.line(0));

            // 粘包：一次写入三行（含一行 CRLF）
            client.send("A|1\nB|2\r\nC|3\n");
            assertTrue("粘包三行全部交付", listener.awaitLines(4, 3000));
            assertEquals("粘包第 1 行", "A|1", listener.line(1));
            assertEquals("粘包第 2 行（CRLF 去掉 \\r）", "B|2", listener.line(2));
            assertEquals("粘包第 3 行", "C|3", listener.line(3));
            assertEquals("无多余空行交付", 4, listener.lineCount());
        }
    }

    /** 空行（\n、\r\n）忽略且不刷新 lastActivityAt；非空行刷新；CRLF 内容不含 \r。 */
    private static void testCrlfEmptyLinesAndLastActivity() throws Exception {
        MutableClock clock = new MutableClock(1_000L);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            assertEquals("初始 lastActivityAt 等于建立时刻", 1_000L, conn.getLastActivityAt());
            clock.set(5_000L);
            client.send("\n\r\n");
            Thread.sleep(150); // 给读线程处理空行的时间（短等待，非超时等待）
            assertEquals("空行不回调 onLine", 0, listener.lineCount());
            assertEquals("空行不刷新 lastActivityAt", 1_000L, conn.getLastActivityAt());

            clock.set(9_000L);
            client.send("PING|1\r\n");
            assertTrue("CRLF 行交付", listener.awaitLines(1, 3000));
            assertEquals("CRLF 行内容不含 \\r", "PING|1", listener.line(0));
            assertEquals("非空行刷新 lastActivityAt", 9_000L, conn.getLastActivityAt());
        }
    }

    /** 8192 字节（不含行结束符）允许：LF 与 CRLF 两种行结束符都可接受，连接保持可用。 */
    private static void testLineOf8192BytesAccepted() throws Exception {
        String content = "PING|" + "x".repeat(GameConfig.MAX_MESSAGE_BYTES - 5);
        assertEquals("构造 8192 字节行", GameConfig.MAX_MESSAGE_BYTES, content.getBytes(StandardCharsets.UTF_8).length);
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            client.send(content + "\n");
            assertTrue("8192 字节 + LF 被接受", listener.awaitLines(1, 3000));
            assertEquals("LF 行内容完整", content, listener.line(0));

            client.send(content + "\r\n");
            assertTrue("8192 字节 + CRLF 被接受（\\r 不计入长度）", listener.awaitLines(2, 3000));
            assertEquals("CRLF 行内容完整且不含 \\r", content, listener.line(1));

            assertTrue("连接未被关闭", !conn.isClosed());
            conn.send(new Message(MessageType.PONG, "ok"));
            assertEquals("超限检查后连接仍可正常收发", "PONG|ok", client.readLine(3000));
        }
    }

    /** 8193 字节（不含行结束符）拒收：KICKED|PROTOCOL_ERROR、EOF、onDisconnected 恰好一次、不交付 onLine。 */
    private static void testLineOf8193BytesRejected() throws Exception {
        String content = "PING|" + "x".repeat(8193 - 5);
        assertEquals("构造 8193 字节行", 8193, content.getBytes(StandardCharsets.UTF_8).length);
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            client.send(content + "\n");
            assertEquals("超长行收到 KICKED|PROTOCOL_ERROR", "KICKED|PROTOCOL_ERROR", client.readLine(3000));
            assertTrue("随后连接被关闭（EOF）", client.expectEof(3000));
            assertTrue("收到 onDisconnected", listener.awaitDisconnectOf(conn.getId(), 3000));
            assertEquals("超长行不交付 onLine", 0, listener.lineCount());
            assertEquals("关闭原因 PROTOCOL_ERROR", "PROTOCOL_ERROR", conn.getCloseReason());
            assertTrue("从登记表移除", ServerTestSupport.waitUntil(() -> server.registry().size() == 0, 2000));
            Thread.sleep(100);
            assertEquals("onDisconnected 只回调一次", 1, listener.disconnectCount(conn.getId()));
        }
    }

    /** UTF-8 多字节字符按字节计数：2729 个汉字 + 前缀恰好 8192 字节允许；再加 1 字节拒绝。 */
    private static void testUtf8ByteLengthBoundary() throws Exception {
        String prefix = "PING|";
        String accepted = prefix + "张".repeat((GameConfig.MAX_MESSAGE_BYTES - 5) / 3);
        assertEquals("含中文恰好 8192 字节", GameConfig.MAX_MESSAGE_BYTES, accepted.getBytes(StandardCharsets.UTF_8).length);
        String rejected = accepted + "a";
        assertEquals("含中文 8193 字节", GameConfig.MAX_MESSAGE_BYTES + 1, rejected.getBytes(StandardCharsets.UTF_8).length);

        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            RecordingListener listener = server.listener();

            client.send(accepted + "\n");
            assertTrue("8192 字节中文行被接受", listener.awaitLines(1, 3000));
            assertEquals("中文行内容一致", accepted, listener.line(0));

            client.send(rejected + "\n");
            assertEquals("8193 字节中文行被拒绝", "KICKED|PROTOCOL_ERROR", client.readLine(3000));
            assertTrue("随后 EOF", client.expectEof(3000));
            assertEquals("只有合法行交付 onLine", 1, listener.lineCount());
        }
    }

    /** 超长行只断开违规连接，其他连接继续正常收发。 */
    private static void testTooLongLineDoesNotAffectOtherConnections() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket bad = server.connect();
             ClientSocket good = server.connect()) {
            assertTrue("两个连接登记", server.awaitConnections(2, 3000));
            RecordingListener listener = server.listener();
            ClientConnection goodConn = null;
            for (ClientConnection c : server.registry().snapshot()) {
                if (c.getRemoteAddress() != null && !c.isClosed()) {
                    goodConn = c;
                }
            }
            // 通过各自发一行识别好连接 id
            good.send("GOOD\n");
            assertTrue("好连接行已送达", listener.awaitLines(1, 3000));
            long goodId = listener.lineConnId(0);
            ClientConnection badConn = null;
            for (ClientConnection c : server.registry().snapshot()) {
                if (c.getId() != goodId) {
                    badConn = c;
                } else {
                    goodConn = c;
                }
            }
            assertTrue("识别到两个连接", badConn != null && goodConn != null);

            String tooLong = "PING|" + "y".repeat(9000);
            try {
                bad.send(tooLong + "\n");
            } catch (IOException ignored) {
                // 服务端可能在校验失败后立即关闭，客户端写入时可能遇到连接被重置
            }
            assertTrue("违规连接断开", listener.awaitDisconnectOf(badConn.getId(), 3000));
            assertTrue("好连接未被关闭", !goodConn.isClosed());

            good.send("PING|still-alive\n");
            assertTrue("好连接继续收行", listener.awaitLines(2, 3000));
            assertEquals("好连接收到第二行", "PING|still-alive", listener.line(1));
            goodConn.send(new Message(MessageType.PONG, "still-alive"));
            assertEquals("好连接继续发消息", "PONG|still-alive", good.readLine(3000));
        }
    }

    /** close(kickReason) 幂等：客户端收到 KICKED 后 EOF，重复 close 不产生第二次 onDisconnected。 */
    private static void testCloseIdempotentAndCallbackOnce() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            conn.close("SERVER_SHUTDOWN");
            assertEquals("收到 KICKED|SERVER_SHUTDOWN", "KICKED|SERVER_SHUTDOWN", client.readLine(3000));
            assertTrue("随后 EOF", client.expectEof(3000));
            assertTrue("收到 onDisconnected", listener.awaitDisconnectOf(conn.getId(), 3000));

            conn.close("SERVER_SHUTDOWN");
            conn.close(null);
            conn.close("HEARTBEAT_TIMEOUT");
            Thread.sleep(150);
            assertEquals("重复 close 后 onDisconnected 仍只有一次", 1, listener.disconnectCount(conn.getId()));
            assertEquals("关闭原因保持首次值", "SERVER_SHUTDOWN", conn.getCloseReason());
            assertTrue("登记表已移除", ServerTestSupport.waitUntil(() -> server.registry().size() == 0, 2000));
        }
    }

    /** close(null) 直接关闭：不发送 KICKED，客户端立即 EOF。 */
    private static void testDirectCloseWithoutKicked() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            conn.close(null);
            assertTrue("未收到任何报文即 EOF", client.expectEof(3000));
            assertTrue("收到 onDisconnected", listener.awaitDisconnectOf(conn.getId(), 3000));
            assertEquals("直接关闭原因为 CLOSED", "CLOSED", conn.getCloseReason());
            Thread.sleep(100);
            assertEquals("onDisconnected 只一次", 1, listener.disconnectCount(conn.getId()));
        }
    }

    /** 客户端异常断开（直接关 socket）→ 服务端统一关闭并回调一次。 */
    private static void testClientAbruptClose() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis)) {
            ClientSocket client = server.connect();
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            client.abort();
            assertTrue("客户端断开后收到 onDisconnected", listener.awaitDisconnectOf(conn.getId(), 3000));
            assertTrue("连接标记为已关闭", conn.isClosed());
            String reason = conn.getCloseReason();
            assertTrue("关闭原因为读失败/对端关闭/写失败之一，实际=" + reason,
                    "READ_FAILED".equals(reason) || "CLIENT_CLOSED".equals(reason) || "WRITE_FAILED".equals(reason));
            Thread.sleep(150);
            assertEquals("onDisconnected 只一次", 1, listener.disconnectCount(conn.getId()));
        }
    }

    /** 连接关闭后 send() 被静默忽略，不抛异常、不重复触发断线回调。 */
    private static void testSendAfterCloseIgnored() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            conn.close("SERVER_SHUTDOWN");
            client.readLine(3000);
            assertTrue("EOF", client.expectEof(3000));
            assertTrue("断开回调", listener.awaitDisconnectOf(conn.getId(), 3000));

            boolean threw = false;
            try {
                conn.send(new Message(MessageType.PONG, "after-close"));
                conn.send(new Message(MessageType.PONG, "after-close-2"));
            } catch (RuntimeException e) {
                threw = true;
            }
            assertTrue("关闭后 send 不抛异常", !threw);
            assertTrue("关闭后 send 不再写出", client.readLine(200) == null);
            assertEquals("关闭后 send 不影响断线计数", 1, listener.disconnectCount(conn.getId()));
        }
    }

    /** 慢消费者：客户端不读取，发送队列（256）被填满后 send 非阻塞并触发统一关闭；其他连接不受影响。 */
    private static void testSlowConsumerQueueFull() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis)) {
            ClientSocket slow = server.connect(4096);
            assertTrue("慢连接登记", server.awaitConnections(1, 3000));
            ClientConnection slowConn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            Message big = new Message(MessageType.PONG, "x".repeat(4000));
            long start = System.nanoTime();
            int sent = 0;
            for (int i = 0; i < 200_000 && !slowConn.isClosed(); i++) {
                slowConn.send(big);
                sent++;
            }
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertTrue("队列填满后触发关闭（已发送 " + sent + " 条，耗时 " + elapsedMs + "ms）", slowConn.isClosed());
            assertTrue("send 全程非阻塞（耗时 " + elapsedMs + "ms < 10000ms）", elapsedMs < 10_000L);
            assertEquals("慢消费关闭原因", "SEND_QUEUE_FULL", slowConn.getCloseReason());
            assertTrue("慢连接收到 onDisconnected", listener.awaitDisconnectOf(slowConn.getId(), 3000));

            // 其他连接仍然正常
            assertTrue("慢连接已移出登记表", ServerTestSupport.waitUntil(() -> server.registry().size() == 0, 3000));
            ClientSocket ok = server.connect();
            assertTrue("新连接登记", server.awaitConnections(1, 3000));
            ClientConnection okConn = server.registry().snapshot().get(0);
            ok.send("PING|ok\n");
            assertTrue("新连接收行正常", listener.awaitLines(1, 3000));
            assertEquals("新连接行内容", "PING|ok", listener.line(0));
            okConn.send(new Message(MessageType.PONG, "ok"));
            assertEquals("新连接发消息正常", "PONG|ok", ok.readLine(3000));

            Thread.sleep(100);
            assertEquals("慢连接 onDisconnected 只一次", 1, listener.disconnectCount(slowConn.getId()));
            ok.close();
            slow.close();
        }
    }

    /** 对端 RST 之后继续调用 send，写失败走统一关闭并只回调一次。 */
    private static void testPeerResetTriggersUnifiedClose() throws Exception {
        try (TestServer server = new TestServer(System::currentTimeMillis)) {
            ClientSocket client = server.connect();
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();

            client.abort();
            boolean sentAny = false;
            for (int i = 0; i < 200 && !conn.isClosed(); i++) {
                try {
                    conn.send(new Message(MessageType.PONG, "after-reset-" + i));
                    sentAny = true;
                } catch (RuntimeException e) {
                    failed++;
                    System.out.println("[FAIL] send 在异常断开后抛出异常: " + e);
                }
                if (sentAny) {
                    Thread.sleep(10);
                }
            }
            assertTrue("对端 RST 后连接最终关闭", ServerTestSupport.waitUntil(conn::isClosed, 3000));
            assertTrue("收到 onDisconnected", listener.awaitDisconnectOf(conn.getId(), 3000));
            Thread.sleep(150);
            assertEquals("onDisconnected 只一次", 1, listener.disconnectCount(conn.getId()));
        }
    }

    // ---------------- 断言工具 ----------------

    private static boolean hasLiveThread(String name) {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && t.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + brief(expected) + "，实际=" + brief(actual));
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

    private static String brief(Object o) {
        if (o == null) {
            return "null";
        }
        String s = String.valueOf(o);
        return s.length() > 60 ? s.substring(0, 60) + "…(长度 " + s.length() + ")" : s;
    }
}
