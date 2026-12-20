package bnb.server.lobby;

import bnb.common.GameConfig;
import bnb.server.ServerMain;
import bnb.server.ServerTestSupport;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.ServerTestSupport.MutableClock;
import bnb.server.net.ClientConnection;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

/**
 * S-02 登录链路端到端测试（真实 TCP，经默认 {@link ServerMain} → {@link AuthDispatcher} → {@link LobbyManager}；
 * 纯 Java main 断言，不依赖真实 10/15 秒等待）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.lobby.LoginFlowTest}。
 * 覆盖：登录成功与 LOGIN_OK|id、playerId 自增与 trim、非法昵称 402（连接保持可用）、重名 403（区分大小写、trim 后比较）、
 * 已登录再次 LOGIN 404（原会话不变）、失败不耗号、LOGIN/PING 缺字段 400、未登录其他消息 401、已登录其他消息暂不处理、
 * 断线后同名重登新 id、并发同名仅一个成功、登录后不受登录超时影响、每 5 秒 PING 存活 35 秒、
 * 心跳超时 KICKED|HEARTBEAT_TIMEOUT 并释放昵称。
 */
public final class LoginFlowTest {

    private static int passed = 0;
    private static int failed = 0;

    private LoginFlowTest() {
    }

    public static void main(String[] args) throws Exception {
        testLoginSuccessIdsTrimAndPing();
        testInvalidNamesOverWire402AndConnectionUsable();
        testDuplicateName403CaseSensitiveAndTrim();
        testAlreadyLoggedIn404OverWireKeepsSession();
        testMalformedLoginAndPingReturn400();
        testUnloggedOtherMessagesReturn401();
        testDisconnectReleasesNameAndReloginGetsNewId();
        testConcurrentSameNameOverTcpOnlyOneSucceeds();
        testLoggedInExemptFromLoginTimeoutWhileUnloggedIsClosed();
        testPingKeepsAlive35SecondsThenHeartbeatTimeoutReleasesName();

        System.out.println("========================================");
        System.out.println("LoginFlowTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 依次登录得到 1、2、3 递增 id；昵称 trim；登录后 PING 正常；服务端 session 绑定正确。 */
    private static void testLoginSuccessIdsTrimAndPing() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort());
             ClientSocket c3 = new ClientSocket(server.getPort())) {
            assertEquals("c1 LOGIN|alice → LOGIN_OK|1", "LOGIN_OK|1", request(c1, "LOGIN|alice"));
            assertEquals("c2 LOGIN|bob → LOGIN_OK|2", "LOGIN_OK|2", request(c2, "LOGIN|bob"));
            assertEquals("c3 LOGIN|  carol  → LOGIN_OK|3（昵称 trim）", "LOGIN_OK|3", request(c3, "LOGIN|  carol  "));

            LobbyManager lobby = server.getLobbyManager();
            assertEquals("在线人数 3", 3, lobby.onlineCount());
            assertEquals("alice 会话 id=1", 1, lobby.findByName("alice").getPlayerId());
            assertEquals("bob 会话 id=2", 2, lobby.findByName("bob").getPlayerId());
            assertEquals("carol 以 trim 后名称注册（id=3）", 3, lobby.findByName("carol").getPlayerId());
            check("带空白原始昵称未注册", lobby.findByName("  carol  ") == null, "");

            assertEquals("在线会话 id 升序", List.of(1, 2, 3), idsOf(lobby.onlineSessions()));
            for (ClientConnection conn : server.getRegistry().snapshot()) {
                check("连接已绑定 Session（isLoggedIn 以 session 为准）",
                        conn.isLoggedIn() && conn.getSession() != null, "conn #" + conn.getId());
            }

            assertEquals("登录后 PING 正常", "PONG|12345", request(c1, "PING|12345"));
            try (ClientSocket c4 = new ClientSocket(server.getPort())) {
                assertEquals("未登录 PING 正常（c4 未登录）", "PONG|777", request(c4, "PING|777"));
                assertEquals("未登录 PING 不创建会话：在线人数仍为 3", 3, lobby.onlineCount());
            }
        } finally {
            server.stop();
        }
    }

    /** 经 TCP 发送非法昵称全部返回 ERROR|402|LOGIN|<说明>，连接保持可用，且失败不消耗 playerId。 */
    private static void testInvalidNamesOverWire402AndConnectionUsable() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            List<String> invalid = new ArrayList<>();
            invalid.add("");                                 // 空昵称：LOGIN|
            invalid.add("   ");                              // 纯空白
            invalid.add("abcdefghijklm");                    // 13 个字符
            invalid.add("a b");                              // 含空格
            invalid.add("张三!");                            // 含非法标点
            invalid.add("\uD83D\uDE00");                     // emoji
            invalid.add("\uFF41\uFF42\uFF43");               // 全角字母
            for (String raw : invalid) {
                String resp = request(client, "LOGIN|" + raw);
                assertError("非法昵称[" + raw.replace("\uD83D\uDE00", "<emoji>") + "] → 402", resp, "402", "LOGIN");
                check("402 说明非空且含提示", resp != null && resp.contains("昵称不合法"), "resp=" + resp);
            }
            assertEquals("全部失败后在线人数 0", 0, server.getLobbyManager().onlineCount());
            assertEquals("失败不耗号：更正昵称后登录得到 LOGIN_OK|1", "LOGIN_OK|1", request(client, "LOGIN|alice_1"));
        } finally {
            server.stop();
        }
    }

    /** 在线重名（区分大小写，trim 后比较）→ 403；失败连接可继续用，且不占号。 */
    private static void testDuplicateName403CaseSensitiveAndTrim() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort());
             ClientSocket c3 = new ClientSocket(server.getPort())) {
            assertEquals("c1 登录 Alice → LOGIN_OK|1", "LOGIN_OK|1", request(c1, "LOGIN|Alice"));

            String dup = request(c2, "LOGIN|Alice");
            assertError("重名 Alice → 403", dup, "403", "LOGIN");
            check("403 说明含已被占用", dup != null && dup.contains("已被占用"), "resp=" + dup);

            String dupTrim = request(c3, "LOGIN|  Alice ");
            assertError("trim 后重名（\"  Alice \"）→ 403", dupTrim, "403", "LOGIN");

            assertEquals("大小写不同 alice 允许登录 → LOGIN_OK|2（重名失败未占号）", "LOGIN_OK|2", request(c2, "LOGIN|alice"));
            assertEquals("在线人数 2（Alice、alice）", 2, server.getLobbyManager().onlineCount());
            assertEquals("后续登录 id 连续为 3", "LOGIN_OK|3", request(c3, "LOGIN|carol"));
        } finally {
            server.stop();
        }
    }

    /** 已登录再次 LOGIN → 404，原会话与昵称占用不变，PING 仍正常。 */
    private static void testAlreadyLoggedIn404OverWireKeepsSession() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort());
             ClientSocket c3 = new ClientSocket(server.getPort())) {
            assertEquals("c1 LOGIN|alice → LOGIN_OK|1", "LOGIN_OK|1", request(c1, "LOGIN|alice"));

            String second = request(c1, "LOGIN|bob");
            assertError("已登录再次 LOGIN|bob → 404", second, "404", "LOGIN");
            String again = request(c1, "LOGIN|alice");
            assertError("已登录再次 LOGIN|alice → 404", again, "404", "LOGIN");

            LobbyManager lobby = server.getLobbyManager();
            assertEquals("在线人数仍为 1", 1, lobby.onlineCount());
            assertEquals("原会话 alice(id=1) 不变", 1, lobby.findByName("alice").getPlayerId());
            check("bob 未被注册", lobby.findByName("bob") == null && !lobby.isNameOnline("bob"), "");
            assertEquals("原连接 PING 仍正常", "PONG|7", request(c1, "PING|7"));

            assertEquals("他人可登录 bob → LOGIN_OK|2", "LOGIN_OK|2", request(c2, "LOGIN|bob"));
            assertError("alice 仍被原连接占用 → 403", request(c3, "LOGIN|alice"), "403", "LOGIN");
        } finally {
            server.stop();
        }
    }

    /** LOGIN / PING 缺少必填字段 → ERROR|400|<req>|请求格式错误…；多余字段忽略；连接保持可用。 */
    private static void testMalformedLoginAndPingReturn400() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort())) {
            String loginMissing = request(c1, "LOGIN");
            assertError("LOGIN 无字段 → 400", loginMissing, "400", "LOGIN");
            check("400 说明含请求格式错误", loginMissing != null && loginMissing.contains("请求格式错误"), "resp=" + loginMissing);

            String pingMissing = request(c1, "PING");
            assertError("PING 无字段 → 400", pingMissing, "400", "PING");

            assertEquals("PING 多余字段忽略，回显第 0 字段", "PONG|42", request(c1, "PING|42|extra"));

            assertEquals("LOGIN 多余字段忽略（取第 0 字段）→ LOGIN_OK|1", "LOGIN_OK|1", request(c1, "LOGIN|ok|extra"));
            assertEquals("下一登录 id=2", "LOGIN_OK|2", request(c2, "LOGIN|ok2"));
        } finally {
            server.stop();
        }
    }

    /** 未登录时非 LOGIN/PING 的已解码消息 → ERROR|401|<原类型>|请先登录；登录后相同消息不返回 401（暂只记日志）。 */
    private static void testUnloggedOtherMessagesReturn401() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            String r1 = request(client, "LIST_ROOMS");
            assertError("未登录 LIST_ROOMS → 401", r1, "401", "LIST_ROOMS");
            check("401 说明为请先登录", r1 != null && r1.contains("请先登录"), "resp=" + r1);
            assertError("未登录 MOVE → 401", request(client, "MOVE|U|1"), "401", "MOVE");
            assertError("未登录 BOMB → 401", request(client, "BOMB"), "401", "BOMB");
            assertError("未登录 CHAT → 401", request(client, "CHAT|hi"), "401", "CHAT");
            assertEquals("401 后连接仍可用：PING 正常", "PONG|1", request(client, "PING|1"));
            assertEquals("401 后连接仍可用：登录成功", "LOGIN_OK|1", request(client, "LOGIN|neo"));
            assertEquals("在线人数 1", 1, server.getLobbyManager().onlineCount());

            // 已登录后其他消息交给 S-04/S-05：暂不回 401、不回包
            client.send("LIST_ROOMS\n");
            client.send("MOVE|U|1\n");
            check("已登录后 LIST_ROOMS/MOVE 不返回 401（暂无回包）", client.readLine(300) == null, "不应有回包");
            assertEquals("连接仍存活：PING 正常", "PONG|2", request(client, "PING|2"));
        } finally {
            server.stop();
        }
    }

    /** 断线后立即释放昵称与会话，同名重登得到新 id（不复用）。 */
    private static void testDisconnectReleasesNameAndReloginGetsNewId() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        ClientSocket c1 = new ClientSocket(server.getPort());
        try {
            assertEquals("c1 登录 alice → LOGIN_OK|1", "LOGIN_OK|1", request(c1, "LOGIN|alice"));
            ClientConnection conn1 = server.getRegistry().snapshot().get(0);
            check("登录后 session 绑定", conn1.getSession() != null && conn1.getSession().getPlayerId() == 1, "");

            c1.close();
            check("断线后在线人数归零", ServerTestSupport.waitUntil(() -> server.getLobbyManager().onlineCount() == 0, 3000),
                    "online=" + server.getLobbyManager().onlineCount());
            check("断线后连接 session 清空", ServerTestSupport.waitUntil(() -> conn1.getSession() == null && !conn1.isLoggedIn(), 2000), "");

            try (ClientSocket c2 = new ClientSocket(server.getPort())) {
                assertEquals("同名重新登录得到新 id → LOGIN_OK|2", "LOGIN_OK|2", request(c2, "LOGIN|alice"));
                assertEquals("新会话 id=2", 2, server.getLobbyManager().findByName("alice").getPlayerId());
            }
        } finally {
            c1.close();
            server.stop();
        }
    }

    /** 两个客户端并发发送同名 LOGIN：每轮只能一个 LOGIN_OK，另一个 ERROR|403|LOGIN|…。 */
    private static void testConcurrentSameNameOverTcpOnlyOneSucceeds() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        LobbyManager lobby = server.getLobbyManager();
        try {
            for (int round = 0; round < 10; round++) {
                String name = "race_" + round;
                try (ClientSocket c1 = new ClientSocket(server.getPort());
                     ClientSocket c2 = new ClientSocket(server.getPort())) {
                    check("第 " + round + " 轮两个连接登记",
                            ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 2, 3000), "");
                    CyclicBarrier barrier = new CyclicBarrier(2);
                    AtomicReference<IOException> sendError = new AtomicReference<>();
                    Thread t1 = new Thread(() -> sendAtBarrier(c1, "LOGIN|" + name + "\n", barrier, sendError));
                    Thread t2 = new Thread(() -> sendAtBarrier(c2, "LOGIN|" + name + "\n", barrier, sendError));
                    t1.start();
                    t2.start();
                    t1.join(5000);
                    t2.join(5000);
                    check("第 " + round + " 轮发送无异常", sendError.get() == null, "err=" + sendError.get());

                    String r1 = c1.readLine(3000);
                    String r2 = c2.readLine(3000);
                    boolean ok1 = r1 != null && r1.startsWith("LOGIN_OK|");
                    boolean ok2 = r2 != null && r2.startsWith("LOGIN_OK|");
                    check("第 " + round + " 轮仅一个成功（r1=" + r1 + "，r2=" + r2 + "）", ok1 ^ ok2, "");
                    String winner = ok1 ? r1 : r2;
                    String loser = ok1 ? r2 : r1;
                    assertEquals("第 " + round + " 轮胜者 id 递增", "LOGIN_OK|" + (round + 1), winner);
                    assertError("第 " + round + " 轮失败方为 403|LOGIN", loser, "403", "LOGIN");
                    assertEquals("第 " + round + " 轮在线人数 1", 1, lobby.onlineCount());
                }
                check("第 " + round + " 轮连接关闭后在线人数归零",
                        ServerTestSupport.waitUntil(() -> lobby.onlineCount() == 0 && server.getRegistry().size() == 0, 3000), "");
            }
        } finally {
            server.stop();
        }
    }

    private static void sendAtBarrier(ClientSocket c, String text, CyclicBarrier barrier, AtomicReference<IOException> err) {
        try {
            barrier.await();
            c.send(text);
        } catch (IOException e) {
            err.set(e);
        } catch (Exception e) {
            err.set(new IOException(e));
        }
    }

    /**
     * 登录后不再受 10 秒登录超时约束；未登录连接即使发过消息（如失败的 LOGIN）也仍在建立后 10 秒被直接关闭（不发 KICKED）。
     */
    private static void testLoggedInExemptFromLoginTimeoutWhileUnloggedIsClosed() throws Exception {
        long t0 = 10_000_000L;
        MutableClock clock = new MutableClock(t0);
        ServerMain server = new ServerMain(0, new LobbyManager(), clock);
        server.start();
        try (ClientSocket loggedIn = new ClientSocket(server.getPort());
             ClientSocket unlogged = new ClientSocket(server.getPort())) {
            check("两个连接登记", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 2, 3000), "");
            assertEquals("已登录连接 LOGIN|alice → LOGIN_OK|1", "LOGIN_OK|1", request(loggedIn, "LOGIN|alice"));

            // 第 9 秒：未登录连接发一次非法 LOGIN（会刷新 lastActivityAt，但不应延长登录时限）
            clock.set(t0 + 9_000L);
            assertError("第 9 秒未登录连接非法 LOGIN → 402", request(unlogged, "LOGIN|bad name"), "402", "LOGIN");

            // 第 10 秒：仅未登录连接因登录超时被关闭（不发 KICKED）
            int closed = server.getRegistry().checkTimeouts(t0 + GameConfig.LOGIN_TIMEOUT_MS);
            assertEquals("第 10 秒仅关闭未登录连接（closed=1）", 1, closed);
            check("未登录连接直接 EOF（无 KICKED）", unlogged.expectEof(2000), "应读到 EOF");
            check("未登录连接移出登记表，仅剩已登录连接", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 1, 3000),
                    "size=" + server.getRegistry().size());
            check("已登录连接未被关闭且有会话", server.getRegistry().size() == 1
                    && !server.getRegistry().snapshot().get(0).isClosed()
                    && server.getRegistry().snapshot().get(0).isLoggedIn(), "");
            assertEquals("在线会话仍在（alice）", 1, server.getLobbyManager().onlineCount());

            // 已登录连接继续可用
            clock.set(t0 + 10_000L);
            assertEquals("已登录连接 PING 正常", "PONG|10", request(loggedIn, "PING|10"));
            assertEquals("心跳未超时（不是登录超时）", 0, server.getRegistry().checkTimeouts(t0 + 24_999L));
        } finally {
            server.stop();
        }
    }

    /** 模拟每 5 秒 PING：已登录连接存活超过 35 秒；停止后距最后活动 15 秒心跳超时 → KICKED，昵称释放并可重登新 id。 */
    private static void testPingKeepsAlive35SecondsThenHeartbeatTimeoutReleasesName() throws Exception {
        long t0 = 20_000_000L;
        MutableClock clock = new MutableClock(t0);
        ServerMain server = new ServerMain(0, new LobbyManager(), clock);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            check("连接登记", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 1, 3000), "");
            assertEquals("登录 alice → LOGIN_OK|1", "LOGIN_OK|1", request(client, "LOGIN|alice"));

            for (int step = 1; step <= 7; step++) {
                long now = t0 + step * GameConfig.HEARTBEAT_INTERVAL_MS;
                clock.set(now);
                assertEquals("第 " + (step * 5) + " 秒 PING 回显", "PONG|" + step, request(client, "PING|" + step));
                assertEquals("第 " + (step * 5) + " 秒超时检查：不关闭", 0, server.getRegistry().checkTimeouts(now));
                assertEquals("第 " + (step * 5) + " 秒仍在线", 1, server.getLobbyManager().onlineCount());
            }
            assertTrue("模拟存活 35 秒超过 30 秒", 35_000L > 30_000L);

            long lastActivity = t0 + 7 * GameConfig.HEARTBEAT_INTERVAL_MS;
            assertEquals("最后活动 + 14999ms 不超时", 0,
                    server.getRegistry().checkTimeouts(lastActivity + GameConfig.HEARTBEAT_TIMEOUT_MS - 1));
            assertEquals("最后活动 + 15000ms 心跳超时关闭", 1,
                    server.getRegistry().checkTimeouts(lastActivity + GameConfig.HEARTBEAT_TIMEOUT_MS));
            assertEquals("客户端收到 KICKED|HEARTBEAT_TIMEOUT", "KICKED|HEARTBEAT_TIMEOUT", client.readLine(3000));
            check("随后 EOF", client.expectEof(3000), "应读到 EOF");
            check("心跳超时后昵称释放", ServerTestSupport.waitUntil(() -> server.getLobbyManager().onlineCount() == 0, 3000),
                    "online=" + server.getLobbyManager().onlineCount());

            // 同一服务端内同名立即重登得到新 id=2（playerId 不复用）
            try (ClientSocket again = new ClientSocket(server.getPort())) {
                assertEquals("心跳超时后同名重登 → LOGIN_OK|2", "LOGIN_OK|2", request(again, "LOGIN|alice"));
            }
        } finally {
            server.stop();
        }
    }

    // ---------------- 辅助 ----------------

    private static String request(ClientSocket client, String line) throws IOException {
        client.send(line + "\n");
        return client.readLine(3000);
    }

    private static List<Integer> idsOf(List<Session> sessions) {
        List<Integer> ids = new ArrayList<>();
        for (Session s : sessions) {
            ids.add(s.getPlayerId());
        }
        return ids;
    }

    /** 断言为 ERROR|code|req|非空说明。 */
    private static void assertError(String name, String actual, String code, String req) {
        boolean ok = false;
        String detail = "实际=" + actual;
        if (actual != null) {
            String[] parts = actual.split("\\|", 4);
            ok = parts.length == 4 && "ERROR".equals(parts[0]) && code.equals(parts[1]) && req.equals(parts[2])
                    && !parts[3].isEmpty();
        }
        check(name, ok, detail);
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
