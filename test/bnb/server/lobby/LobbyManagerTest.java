package bnb.server.lobby;

import bnb.common.GameConfig;
import bnb.server.ServerMain;
import bnb.server.ServerTestSupport;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.net.ClientConnection;
import bnb.server.net.RequestException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

/**
 * S-02 {@link LobbyManager} / {@link Session} 直接 API 测试（真实 TCP 连接承载 {@link ClientConnection}，纯 Java main 断言）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.lobby.LobbyManagerTest}。
 * 覆盖：任务卡列出的全部非法昵称（含无法经协议字段传输的 {@code |} {@code ;} {@code =} {@code :} {@code ,}）→ 402、
 * 失败不占号、合法边界昵称、已登录再次登录 → 404 且原会话不变、logout 幂等、旧会话 logout 不误删同名新会话、
 * 断线经 AuthDispatcher 清理会话并释放昵称、并发同名直接调用只有一个成功。
 */
public final class LobbyManagerTest {

    private static int passed = 0;
    private static int failed = 0;

    private LobbyManagerTest() {
    }

    public static void main(String[] args) throws Exception {
        testIllegalRawNamesRejected402AndDoNotConsumeIds();
        testValidBoundaryNames();
        testAlreadyLoggedInReturns404AndKeepsOriginalSession();
        testLogoutIdempotentAndOldSessionCannotRemoveNewMapping();
        testDisconnectCleansSessionAndReleasesName();
        testConcurrentDirectLoginSameNameOnlyOneSucceeds();

        System.out.println("========================================");
        System.out.println("LobbyManagerTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 任务卡列出的全部非法昵称（直接传原始字符串）→ 402；连接保持未登录；失败不消耗 playerId。 */
    private static void testIllegalRawNamesRejected402AndDoNotConsumeIds() throws Exception {
        LobbyManager lobby = new LobbyManager();
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            Set<Long> seen = new HashSet<>();
            ClientConnection conn = awaitNewConnection(server, seen);

            List<String> illegal = new ArrayList<>();
            illegal.add(null);
            illegal.add("");
            illegal.add("   ");
            illegal.add("abcdefghijklm");                       // 13 个字符
            illegal.add("a b");                                 // 含空格
            illegal.add("a|b");                                 // 含 |
            illegal.add("a;b");                                 // 含 ;
            illegal.add("a=b");                                 // 含 =
            illegal.add("a:b");                                 // 含 :
            illegal.add("a,b");                                 // 含 ,
            illegal.add("a\uD83D\uDE00");                       // 含 emoji
            illegal.add("\uFF41\uFF42\uFF43");                  // 全角字母 ａｂｃ
            illegal.add("张三!");                               // 含非法标点
            illegal.add("a\nb");                                // 含换行
            illegal.add("a\tb");                                // 含制表符

            for (String raw : illegal) {
                assertLoginRejected402("非法昵称[" + describe(raw) + "]", lobby, conn, raw);
            }
            assertEquals("全部非法昵称失败后在线人数为 0", 0, lobby.onlineCount());
            check("失败后连接仍未登录（session == null）", conn.getSession() == null && !conn.isLoggedIn(), "");
            check("未收到任何 LOGIN_OK 报文", client.readLine(200) == null, "不应有回包");

            // 失败的尝试不占号：首个成功登录应得到 playerId = 1
            Session session = lobby.login(conn, " alice ");
            assertEquals("首次成功登录 playerId=1（失败不占号）", 1, session.getPlayerId());
            assertEquals("昵称已 trim", "alice", session.getName());
            check("Session 绑定到连接", conn.getSession() == session && conn.isLoggedIn(), "");
            assertEquals("客户端收到 LOGIN_OK|1", "LOGIN_OK|1", client.readLine(3000));
        } finally {
            server.stop();
        }
    }

    private static void assertLoginRejected402(String name, LobbyManager lobby, ClientConnection conn, String raw) {
        try {
            lobby.login(conn, raw);
            check(name + " → 402", false, "应抛出 RequestException(402)，实际登录成功");
        } catch (RequestException e) {
            check(name + " → 402", e.getCode() == 402 && e.getMessage() != null && !e.getMessage().isEmpty(),
                    "code=" + e.getCode() + " msg=" + e.getMessage());
        }
    }

    /** 合法边界昵称：1 个汉字、12 个汉字、字母数字下划线混合、1 个字母、下划线。 */
    private static void testValidBoundaryNames() throws Exception {
        LobbyManager lobby = new LobbyManager();
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        Set<Long> seen = new HashSet<>();
        ClientSocket c1 = new ClientSocket(server.getPort());
        ClientConnection conn1 = awaitNewConnection(server, seen);
        ClientSocket c2 = new ClientSocket(server.getPort());
        ClientConnection conn2 = awaitNewConnection(server, seen);
        ClientSocket c3 = new ClientSocket(server.getPort());
        ClientConnection conn3 = awaitNewConnection(server, seen);
        ClientSocket c4 = new ClientSocket(server.getPort());
        ClientConnection conn4 = awaitNewConnection(server, seen);
        try {

            String oneHan = "张";
            String twelveHan = "一二三四五六七八九十甲乙";
            assertEquals("12 个汉字长度", 12, twelveHan.length());
            Session s1 = lobby.login(conn1, oneHan);
            Session s2 = lobby.login(conn2, twelveHan);
            Session s3 = lobby.login(conn3, "Abc_123");
            Session s4 = lobby.login(conn4, "_");
            assertEquals("1 个汉字合法且 id=1", 1, s1.getPlayerId());
            assertEquals("12 个汉字合法且 id=2", 2, s2.getPlayerId());
            assertEquals("字母数字下划线混合合法且 id=3", 3, s3.getPlayerId());
            assertEquals("下划线合法且 id=4", 4, s4.getPlayerId());
            assertEquals("在线人数 4", 4, lobby.onlineCount());
            assertEquals("conn1 收到 LOGIN_OK|1", "LOGIN_OK|1", c1.readLine(3000));
            assertEquals("conn2 收到 LOGIN_OK|2", "LOGIN_OK|2", c2.readLine(3000));
            assertEquals("conn3 收到 LOGIN_OK|3", "LOGIN_OK|3", c3.readLine(3000));
            assertEquals("conn4 收到 LOGIN_OK|4", "LOGIN_OK|4", c4.readLine(3000));
            assertEquals("NAME_REGEX 与 GameConfig 一致", GameConfig.NAME_REGEX, "^[\\p{IsHan}A-Za-z0-9_]{1," + GameConfig.MAX_NAME_LENGTH + "}$");
        } finally {
            c1.close();
            c2.close();
            c3.close();
            c4.close();
            server.stop();
        }
    }

    /** 已登录再次 login → 404，原会话与昵称映射保持不变，也不占号。 */
    private static void testAlreadyLoggedInReturns404AndKeepsOriginalSession() throws Exception {
        LobbyManager lobby = new LobbyManager();
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            Set<Long> seen = new HashSet<>();
            ClientConnection conn = awaitNewConnection(server, seen);
            Session original = lobby.login(conn, "alice");
            assertEquals("首次登录 LOGIN_OK|1", "LOGIN_OK|1", client.readLine(3000));

            try {
                lobby.login(conn, "bob");
                check("已登录再次 login → 404", false, "应抛出 404");
            } catch (RequestException e) {
                assertEquals("已登录再次 login 错误码 404", 404, e.getCode());
            }
            check("原会话保持不变", conn.getSession() == original && original.getPlayerId() == 1
                    && "alice".equals(original.getName()), "");
            assertEquals("在线人数仍为 1", 1, lobby.onlineCount());
            check("bob 未被注册", lobby.findByName("bob") == null && !lobby.isNameOnline("bob"), "");
            check("alice 仍在线", lobby.findByName("alice") == original, "");
            check("未发送任何额外报文", client.readLine(200) == null, "");

            // 随后的新登录仍得到连续编号 2（失败/404 未占号）
            try (ClientSocket other = new ClientSocket(server.getPort())) {
                ClientConnection conn2 = awaitNewConnection(server, seen);
                Session second = lobby.login(conn2, "bob");
                assertEquals("下一成功登录 id=2", 2, second.getPlayerId());
                assertEquals("conn2 收到 LOGIN_OK|2", "LOGIN_OK|2", other.readLine(3000));
            }
        } finally {
            server.stop();
        }
    }

    /** logout 幂等；null 安全；旧会话 logout 不会移除同名新会话的映射，也不会解绑新会话。 */
    private static void testLogoutIdempotentAndOldSessionCannotRemoveNewMapping() throws Exception {
        LobbyManager lobby = new LobbyManager();
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            Set<Long> seen = new HashSet<>();
            ClientConnection conn = awaitNewConnection(server, seen);

            lobby.logout(null); // 不抛异常
            Session s1 = lobby.login(conn, "alice");
            assertEquals("首次登录 id=1", 1, s1.getPlayerId());
            assertEquals("客户端收到 LOGIN_OK|1", "LOGIN_OK|1", client.readLine(3000));

            lobby.logout(s1);
            check("logout 后连接会话解绑", conn.getSession() == null && !conn.isLoggedIn(), "");
            assertEquals("logout 后在线人数 0", 0, lobby.onlineCount());
            check("昵称 alice 已释放", !lobby.isNameOnline("alice"), "");

            lobby.logout(s1);
            lobby.logout(s1);
            assertEquals("重复 logout 后在线人数仍为 0", 0, lobby.onlineCount());

            // 同名重新登录得到新 id
            Session s2 = lobby.login(conn, "alice");
            assertEquals("同名重登得到新 id=2", 2, s2.getPlayerId());
            assertEquals("客户端收到 LOGIN_OK|2", "LOGIN_OK|2", client.readLine(3000));

            // 对旧会话再次 logout：不得影响当前同名新会话
            lobby.logout(s1);
            check("旧会话 logout 不影响同名新会话映射", lobby.findByName("alice") == s2 && lobby.onlineCount() == 1, "");
            check("旧会话 logout 不解绑当前连接的新会话", conn.getSession() == s2, "");

            // 新会话正常 logout 生效
            lobby.logout(s2);
            check("新会话 logout 后解绑并释放昵称", conn.getSession() == null && lobby.onlineCount() == 0, "");
        } finally {
            server.stop();
        }
    }

    /** 断线经 AuthDispatcher 回调清理会话：连接 session 置空、在线人数归零、昵称可立即被他人使用并得到新 id。 */
    private static void testDisconnectCleansSessionAndReleasesName() throws Exception {
        LobbyManager lobby = new LobbyManager();
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        ClientSocket c1 = new ClientSocket(server.getPort());
        try {
            Set<Long> seen = new HashSet<>();
            ClientConnection conn1 = awaitNewConnection(server, seen);
            c1.send("LOGIN|alice\n");
            assertEquals("c1 登录成功 id=1", "LOGIN_OK|1", c1.readLine(3000));
            check("conn1 已绑定会话", conn1.isLoggedIn() && conn1.getSession().getName().equals("alice"), "");

            c1.close();
            check("断线后在线人数归零", ServerTestSupport.waitUntil(() -> lobby.onlineCount() == 0, 3000),
                    "onlineCount=" + lobby.onlineCount());
            check("断线后连接会话已清空", ServerTestSupport.waitUntil(() -> conn1.getSession() == null && !conn1.isLoggedIn(), 2000), "");

            try (ClientSocket c2 = new ClientSocket(server.getPort())) {
                Set<Long> seen2 = new HashSet<>();
                ClientConnection conn2 = awaitNewConnection(server, seen2);
                lobby.login(conn2, "alice");
                assertEquals("同名立即重登得到新 id=2", "LOGIN_OK|2", c2.readLine(3000));
                assertEquals("新会话 playerId=2", 2, conn2.getSession().getPlayerId());
            }
        } finally {
            c1.close();
            server.stop();
        }
    }

    /** 两个线程同时用同一昵称直接调用 LobbyManager.login：只能一个成功，另一个 403；失败连接不绑定会话。 */
    private static void testConcurrentDirectLoginSameNameOnlyOneSucceeds() throws Exception {
        LobbyManager lobby = new LobbyManager();
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        ClientSocket c1 = new ClientSocket(server.getPort());
        ClientSocket c2 = new ClientSocket(server.getPort());
        try {
            Set<Long> seen = new HashSet<>();
            ClientConnection conn1 = awaitNewConnection(server, seen);
            ClientConnection conn2 = awaitNewConnection(server, seen);

            for (int round = 0; round < 10; round++) {
                String name = "dup_" + round;
                CyclicBarrier barrier = new CyclicBarrier(2);
                AtomicReference<Session> ok1 = new AtomicReference<>();
                AtomicReference<Session> ok2 = new AtomicReference<>();
                AtomicReference<RequestException> err1 = new AtomicReference<>();
                AtomicReference<RequestException> err2 = new AtomicReference<>();

                Thread t1 = new Thread(() -> raceLogin(lobby, conn1, name, barrier, ok1, err1), "race-1-" + round);
                Thread t2 = new Thread(() -> raceLogin(lobby, conn2, name, barrier, ok2, err2), "race-2-" + round);
                t1.start();
                t2.start();
                t1.join(5000);
                t2.join(5000);

                boolean firstWon = ok1.get() != null;
                boolean secondWon = ok2.get() != null;
                Session winner = firstWon ? ok1.get() : ok2.get();
                RequestException loserError = firstWon ? err2.get() : err1.get();
                ClientConnection loserConn = firstWon ? conn2 : conn1;
                check("第 " + round + " 轮并发同名仅一个成功", firstWon ^ secondWon,
                        "ok1=" + ok1.get() + " ok2=" + ok2.get());
                check("第 " + round + " 轮失败方为 403", loserError != null && loserError.getCode() == 403,
                        "err=" + loserError);
                check("第 " + round + " 轮胜者会话绑定正确", winner != null && winner.getConnection() == (firstWon ? conn1 : conn2)
                        && winner.getConnection().getSession() == winner, "");
                check("第 " + round + " 轮失败方连接未绑定会话", loserConn.getSession() == null, "");
                assertEquals("第 " + round + " 轮在线人数 1", 1, lobby.onlineCount());
                assertEquals("第 " + round + " 轮 playerId 递增", round + 1, winner.getPlayerId());
                lobby.logout(winner);
                assertEquals("第 " + round + " 轮 logout 后在线人数 0", 0, lobby.onlineCount());
            }
        } finally {
            c1.close();
            c2.close();
            server.stop();
        }
    }

    private static void raceLogin(LobbyManager lobby, ClientConnection conn, String name, CyclicBarrier barrier,
                                  AtomicReference<Session> ok, AtomicReference<RequestException> err) {
        try {
            barrier.await();
            ok.set(lobby.login(conn, name));
        } catch (RequestException e) {
            err.set(e);
        } catch (Exception e) {
            err.set(new RequestException(500, "unexpected: " + e));
        }
    }

    // ---------------- 辅助 ----------------

    private static ClientConnection awaitNewConnection(ServerMain server, Set<Long> seen) {
        boolean ok = ServerTestSupport.waitUntil(() -> {
            for (ClientConnection c : server.getRegistry().snapshot()) {
                if (!seen.contains(c.getId())) {
                    return true;
                }
            }
            return false;
        }, 3000);
        if (!ok) {
            throw new AssertionError("等待新连接登记超时");
        }
        for (ClientConnection c : server.getRegistry().snapshot()) {
            if (!seen.contains(c.getId())) {
                seen.add(c.getId());
                return c;
            }
        }
        throw new AssertionError("未找到新连接");
    }

    private static String describe(String raw) {
        if (raw == null) {
            return "null";
        }
        return raw.replace("\n", "\\n").replace("\t", "\\t");
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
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
