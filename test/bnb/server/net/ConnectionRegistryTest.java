package bnb.server.net;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.lobby.Session;
import bnb.server.ServerTestSupport;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.ServerTestSupport.MutableClock;
import bnb.server.ServerTestSupport.RecordingListener;
import bnb.server.ServerTestSupport.TestServer;

/**
 * S-01 {@link ConnectionRegistry} 超时检查测试（纯 Java main 断言，自动运行）。
 *
 * <p>使用可手动拨动的 {@link MutableClock} 与 {@code checkTimeouts(now)} 推进时间，**不真实等待** 10 秒 / 15 秒。
 * 覆盖：登录超时（不发送 KICKED）、未登录消息不延长登录时限、心跳超时（KICKED|HEARTBEAT_TIMEOUT）、
 * 非空报文刷新心跳截止时间、每 5 秒 PING 持续存活超过 30 秒、无参 checkTimeouts() 使用注入时钟、多连接分时超时计数。
 */
public final class ConnectionRegistryTest {

    private static int passed = 0;
    private static int failed = 0;

    private ConnectionRegistryTest() {
    }

    public static void main(String[] args) throws Exception {
        testLoginTimeoutClosesWithoutKicked();
        testUnloggedActivityDoesNotExtendLoginDeadline();
        testLoggedInConnectionUsesHeartbeatNotLoginDeadline();
        testHeartbeatTimeoutSendsKicked();
        testActivityRefreshesHeartbeatDeadline();
        testPingEvery5SecondsKeepsAliveBeyond30Seconds();
        testCheckTimeoutsNoArgUsesInjectedClock();
        testMultipleConnectionsTimeoutIndependently();

        System.out.println("========================================");
        System.out.println("ConnectionRegistryTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 未登录连接：到达 LOGIN_TIMEOUT_MS 直接关闭，不发送 KICKED；未到时限不关闭。 */
    private static void testLoginTimeoutClosesWithoutKicked() throws Exception {
        long t0 = 1_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();
            assertEquals("建立时刻=注入时钟", t0, conn.getCreatedAt());
            assertTrue("默认未登录", !conn.isLoggedIn());

            assertEquals("登录时限前 1ms 不关闭", 0,
                    server.registry().checkTimeouts(t0 + GameConfig.LOGIN_TIMEOUT_MS - 1));
            assertTrue("仍未关闭", !conn.isClosed());

            assertEquals("到达登录时限关闭 1 个连接", 1,
                    server.registry().checkTimeouts(t0 + GameConfig.LOGIN_TIMEOUT_MS));
            assertTrue("连接已关闭", conn.isClosed());
            assertEquals("关闭原因 LOGIN_TIMEOUT", "LOGIN_TIMEOUT", conn.getCloseReason());

            String line = client.readLine(2000);
            assertTrue("未收到 KICKED（直接关闭后为 EOF），实际读到=" + line, line == null);
            assertTrue("客户端读到 EOF", client.expectEof(2000));
            assertTrue("收到 onDisconnected", listener.awaitDisconnectOf(conn.getId(), 3000));
            Thread.sleep(100);
            assertEquals("onDisconnected 只一次", 1, listener.disconnectCount(conn.getId()));
            assertTrue("已移出登记表", ServerTestSupport.waitUntil(() -> server.registry().size() == 0, 2000));
            assertEquals("已关闭连接不重复计数", 0,
                    server.registry().checkTimeouts(t0 + GameConfig.LOGIN_TIMEOUT_MS + 1));
        }
    }

    /** 未登录状态收到非空报文：刷新 lastActivityAt，但不延长 LOGIN_TIMEOUT_MS 的登录时限。 */
    private static void testUnloggedActivityDoesNotExtendLoginDeadline() throws Exception {
        long t0 = 2_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);

            clock.set(t0 + 9_000L);
            client.send("LOGIN|alice\n"); // S-01 尚未实现登录处理，连接仍未登录
            assertTrue("服务端收到行", server.listener().awaitLines(1, 3000));
            assertEquals("非空行刷新 lastActivityAt", t0 + 9_000L, conn.getLastActivityAt());
            assertTrue("仍未登录", !conn.isLoggedIn());

            assertEquals("登录时限仍按建立时刻计算（第 10 秒关闭）", 1,
                    server.registry().checkTimeouts(t0 + GameConfig.LOGIN_TIMEOUT_MS));
            assertTrue("连接已关闭", conn.isClosed());
            assertEquals("关闭原因 LOGIN_TIMEOUT", "LOGIN_TIMEOUT", conn.getCloseReason());
        }
    }

    /** 已标记登录的连接不再受登录时限约束（改由心跳超时约束）。 */
    private static void testLoggedInConnectionUsesHeartbeatNotLoginDeadline() throws Exception {
        long t0 = 3_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            bindTestSession(conn);
            assertTrue("isLoggedIn", conn.isLoggedIn());

            client.send("PING|0\n");
            assertTrue("模拟登录后活动送达", server.listener().awaitLines(1, 3000));

            assertEquals("已登录连接在建立后 10 秒不因登录超时关闭", 0,
                    server.registry().checkTimeouts(t0 + GameConfig.LOGIN_TIMEOUT_MS));
            assertTrue("仍存活（10s < 15s 心跳超时）", !conn.isClosed());
            assertEquals("到达心跳超时（建立后 15 秒无报文）关闭", 1,
                    server.registry().checkTimeouts(t0 + GameConfig.HEARTBEAT_TIMEOUT_MS));
            assertTrue("已关闭", conn.isClosed());
        }
    }

    /** 已登录连接心跳超时：发送 KICKED|HEARTBEAT_TIMEOUT 后关闭，回调一次。 */
    private static void testHeartbeatTimeoutSendsKicked() throws Exception {
        long t0 = 4_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();
            bindTestSession(conn);

            clock.set(t0 + 1_000L);
            client.send("PING|1\n");
            assertTrue("服务端收到 PING", listener.awaitLines(1, 3000));
            long lastActivity = t0 + 1_000L;
            assertEquals("lastActivityAt 刷新", lastActivity, conn.getLastActivityAt());

            assertEquals("心跳超时前 1ms 不关闭", 0,
                    server.registry().checkTimeouts(lastActivity + GameConfig.HEARTBEAT_TIMEOUT_MS - 1));
            assertTrue("仍未关闭", !conn.isClosed());

            assertEquals("到达心跳超时关闭 1 个连接", 1,
                    server.registry().checkTimeouts(lastActivity + GameConfig.HEARTBEAT_TIMEOUT_MS));
            assertTrue("连接已关闭", conn.isClosed());
            assertEquals("客户端收到 KICKED|HEARTBEAT_TIMEOUT", "KICKED|HEARTBEAT_TIMEOUT", client.readLine(3000));
            assertTrue("随后 EOF", client.expectEof(3000));
            assertTrue("收到 onDisconnected", listener.awaitDisconnectOf(conn.getId(), 3000));
            assertEquals("关闭原因 HEARTBEAT_TIMEOUT", "HEARTBEAT_TIMEOUT", conn.getCloseReason());
            Thread.sleep(100);
            assertEquals("onDisconnected 只一次", 1, listener.disconnectCount(conn.getId()));
        }
    }

    /** 已登录连接每次收到非空报文都会刷新心跳截止时间（而不是固定按建立时刻计算）。 */
    private static void testActivityRefreshesHeartbeatDeadline() throws Exception {
        long t0 = 5_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();
            bindTestSession(conn);

            // 第 2 秒收到一次非空报文
            clock.set(t0 + 2_000L);
            client.send("PING|a\n");
            assertTrue("第 2 秒报文送达", listener.awaitLines(1, 3000));

            // 若仍按建立时刻计算，第 15 秒就该超时；实际应从第 2 秒起算，第 15 秒（差 13 秒）仍存活
            assertEquals("建立后 15 秒（距最后活动 13 秒）不关闭", 0,
                    server.registry().checkTimeouts(t0 + GameConfig.HEARTBEAT_TIMEOUT_MS));
            assertTrue("仍存活", !conn.isClosed());

            // 第 17 秒（距最后活动 15 秒）超时
            assertEquals("距最后活动 15 秒关闭", 1,
                    server.registry().checkTimeouts(t0 + 2_000L + GameConfig.HEARTBEAT_TIMEOUT_MS));
            assertTrue("已关闭", conn.isClosed());
        }
    }

    /**
     * 每 5 秒发送一次 PING 的已登录连接，在模拟的 35 秒内持续存活（不真实等待），
     * 最后一次活动后再过 HEARTBEAT_TIMEOUT_MS 才超时。
     */
    private static void testPingEvery5SecondsKeepsAliveBeyond30Seconds() throws Exception {
        long t0 = 6_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);
            RecordingListener listener = server.listener();
            bindTestSession(conn);

            // 每 5 秒一个周期：发送 PING → 收到 PONG → 立即做一次超时检查（模拟最小调度器每秒调用）
            for (int step = 1; step <= 7; step++) {
                long now = t0 + step * GameConfig.HEARTBEAT_INTERVAL_MS; // 5s, 10s, ..., 35s
                clock.set(now);
                client.send("PING|" + step + "\n");
                assertTrue("第 " + step + " 次 PING 送达", listener.awaitLines(step, 3000));
                conn.send(new Message(MessageType.PONG, String.valueOf(step)));
                assertEquals("第 " + step + " 次 PONG", "PONG|" + step, client.readLine(3000));

                assertEquals("第 " + (step * 5) + " 秒检查：不超时", 0, server.registry().checkTimeouts(now));
                // 模拟每个 5 秒周期内调度器每秒检查一次也都不会超时
                for (int sub = 1; sub <= 4; sub++) {
                    assertEquals("第 " + (step * 5 + sub) + " 秒检查：不超时", 0,
                            server.registry().checkTimeouts(now + sub * 1000L));
                }
                assertTrue("第 " + (step * 5) + " 秒连接仍存活", !conn.isClosed());
            }
            assertTrue("已存活超过 30 秒（模拟 35 秒）", 35_000L > 30_000L && !conn.isClosed());

            long lastActivity = t0 + 7 * GameConfig.HEARTBEAT_INTERVAL_MS;
            assertEquals("最后活动 + 14999ms 不超时", 0,
                    server.registry().checkTimeouts(lastActivity + GameConfig.HEARTBEAT_TIMEOUT_MS - 1));
            assertEquals("最后活动 + 15000ms 超时关闭", 1,
                    server.registry().checkTimeouts(lastActivity + GameConfig.HEARTBEAT_TIMEOUT_MS));
            assertEquals("客户端收到 KICKED|HEARTBEAT_TIMEOUT", "KICKED|HEARTBEAT_TIMEOUT", client.readLine(3000));
            assertTrue("随后 EOF", client.expectEof(3000));
        }
    }

    /** 无参 checkTimeouts() 使用注册表注入的时钟。 */
    private static void testCheckTimeoutsNoArgUsesInjectedClock() throws Exception {
        long t0 = 7_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client = server.connect()) {
            assertTrue("连接登记", server.awaitConnections(1, 3000));
            ClientConnection conn = server.registry().snapshot().get(0);

            clock.set(t0 + GameConfig.LOGIN_TIMEOUT_MS - 1);
            assertEquals("时钟未到时限：不关闭", 0, server.registry().checkTimeouts());
            assertTrue("仍存活", !conn.isClosed());

            clock.set(t0 + GameConfig.LOGIN_TIMEOUT_MS);
            assertEquals("时钟到达时限：无参 checkTimeouts() 关闭 1 个连接", 1, server.registry().checkTimeouts());
            assertTrue("已关闭", conn.isClosed());
            assertTrue("客户端直接 EOF（未发送 KICKED）", client.expectEof(2000));
        }
    }

    /** 不同时刻建立的多个连接独立计算超时，返回值只统计本次触发关闭的连接数。 */
    private static void testMultipleConnectionsTimeoutIndependently() throws Exception {
        long t0 = 8_000_000L;
        MutableClock clock = new MutableClock(t0);
        try (TestServer server = new TestServer(clock);
             ClientSocket client1 = server.connect()) {
            assertTrue("连接 1 登记", server.awaitConnections(1, 3000));
            ClientConnection conn1 = server.registry().snapshot().get(0);

            clock.set(t0 + 5_000L);
            ClientSocket client2 = server.connect();
            assertTrue("连接 2 登记", server.awaitConnections(2, 3000));
            ClientConnection conn2 = null;
            for (ClientConnection c : server.registry().snapshot()) {
                if (c.getId() != conn1.getId()) {
                    conn2 = c;
                }
            }
            assertTrue("识别到连接 2", conn2 != null);
            assertEquals("连接 2 建立时刻", t0 + 5_000L, conn2.getCreatedAt());
            RecordingListener listener = server.listener();

            // t0 + 10s：连接 1 到达登录时限，连接 2 才建立 5 秒
            assertEquals("仅连接 1 超时", 1, server.registry().checkTimeouts(t0 + GameConfig.LOGIN_TIMEOUT_MS));
            assertTrue("连接 1 已关闭", conn1.isClosed());
            assertTrue("连接 2 仍存活", !conn2.isClosed());
            assertTrue("连接 1 断线回调", listener.awaitDisconnectOf(conn1.getId(), 3000));
            assertTrue("连接 1 客户端直接 EOF（未发送 KICKED）", client1.expectEof(2000));

            // 连接 2 在 t0 + 15s 到达登录时限
            assertEquals("连接 2 到达时限前不关闭", 0,
                    server.registry().checkTimeouts(t0 + 5_000L + GameConfig.LOGIN_TIMEOUT_MS - 1));
            assertEquals("连接 2 到达时限关闭", 1,
                    server.registry().checkTimeouts(t0 + 5_000L + GameConfig.LOGIN_TIMEOUT_MS));
            assertTrue("连接 2 已关闭", conn2.isClosed());
            assertTrue("连接 2 断线回调", listener.awaitDisconnectOf(conn2.getId(), 3000));

            client2.close();
        }
    }

    /** 为连接绑定测试会话（登录态唯一真源为 ClientConnection.session）。 */
    private static void bindTestSession(ClientConnection conn) {
        conn.setSession(new Session(1, "tester", conn));
    }

    // ---------------- 断言工具 ----------------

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
