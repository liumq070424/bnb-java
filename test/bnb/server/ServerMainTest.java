package bnb.server;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.lobby.Session;
import bnb.server.ServerTestSupport.MutableClock;
import bnb.server.ServerTestSupport.RecordingListener;
import bnb.server.net.ClientConnection;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * S-01 {@link ServerMain} 启动参数、端口错误、关闭广播与共享 GameScheduler 超时检查测试（纯 Java main 断言，自动运行）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.ServerMainTest}。
 * 覆盖：端口参数解析（默认端口 / 非法参数）、端口被占用返回 1 与可读错误、非法参数 run 返回 1、
 * 子进程实际退出码非 0、启动/停止向所有连接广播 KICKED|SERVER_SHUTDOWN、默认监听器 PING→PONG、
 * stop 幂等、单连接异常断开不影响其他连接、共享 GameScheduler 按注入时钟触发登录/心跳超时。
 */
public final class ServerMainTest {

    private static int passed = 0;
    private static int failed = 0;

    private ServerMainTest() {
    }

    public static void main(String[] args) throws Exception {
        testParsePort();
        testRunInvalidArguments();
        testRunPortInUse();
        testStartStopBroadcastsKickedToAllConnections();
        testDefaultListenerEchoesPing();
        testSingleClientAbortDoesNotAffectOthers();
        testGameSchedulerLoginTimeoutWithInjectedClock();
        testGameSchedulerHeartbeatTimeoutWithInjectedClock();
        testCliProcessInvalidPortExitsNonZero();

        System.out.println("========================================");
        System.out.println("ServerMainTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 端口参数解析：默认端口、合法端口、各类非法参数。 */
    private static void testParsePort() {
        assertEquals("无参数使用默认端口", GameConfig.DEFAULT_PORT, ServerMain.parsePort(new String[0]));
        assertEquals("null 参数使用默认端口", GameConfig.DEFAULT_PORT, ServerMain.parsePort(null));
        assertEquals("指定端口 9600", 9600, ServerMain.parsePort(new String[]{"9600"}));
        assertEquals("前后空白被忽略", 9600, ServerMain.parsePort(new String[]{" 9600 "}));
        assertEquals("边界端口 1", 1, ServerMain.parsePort(new String[]{"1"}));
        assertEquals("边界端口 65535", 65535, ServerMain.parsePort(new String[]{"65535"}));
        assertIllegal("非数字", "abc");
        assertIllegal("小数", "9527.0");
        assertIllegal("空字符串", "");
        assertIllegal("空白", "   ");
        assertIllegal("端口 0", "0");
        assertIllegal("端口 65536", "65536");
        assertIllegal("负数", "-1");
        assertIllegal("超出 int 范围", "99999999999");
        assertIllegal("参数过多", "9527", "9600");
    }

    private static void assertIllegal(String name, String... args) {
        boolean thrown = false;
        try {
            ServerMain.parsePort(args);
        } catch (IllegalArgumentException e) {
            thrown = true;
        }
        check("非法端口[" + name + "]抛 IllegalArgumentException", thrown, "应抛出异常");
    }

    /** run() 对非法端口参数：返回 1，stderr 有可读错误，stdout 无“已启动”。 */
    private static void testRunInvalidArguments() throws Exception {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

        int code = ServerMain.run(new String[]{"abc"}, out, err);
        String errText = errBuf.toString(StandardCharsets.UTF_8);
        String outText = outBuf.toString(StandardCharsets.UTF_8);
        assertEquals("非数字端口 run 返回 1", 1, code);
        check("stderr 含可读错误（实际：" + errText.trim() + "）",
                errText.contains("[错误]") && errText.contains("abc"), "err=" + errText);
        check("stdout 未输出已启动", !outText.contains("已启动"), "out=" + outText);

        outBuf.reset();
        errBuf.reset();
        code = ServerMain.run(new String[]{"70000"}, out, err);
        assertEquals("超范围端口 run 返回 1", 1, code);
        errText = errBuf.toString(StandardCharsets.UTF_8);
        check("stderr 含范围提示", errText.contains("超出范围"), "err=" + errText);
    }

    /** 端口被占用：run() 返回 1，stderr 输出“已被占用/不可用”，不抛出未捕获异常。 */
    private static void testRunPortInUse() throws Exception {
        try (ServerSocket holder = new ServerSocket()) {
            holder.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            int busyPort = holder.getLocalPort();

            ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
            ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            PrintStream out = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
            PrintStream err = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

            int code = ServerMain.run(new String[]{String.valueOf(busyPort)}, out, err);
            String errText = errBuf.toString(StandardCharsets.UTF_8);
            assertEquals("端口被占用 run 返回 1（端口 " + busyPort + "）", 1, code);
            check("stderr 说明端口被占用（实际：" + errText.trim() + "）",
                    errText.contains("已被占用") && errText.contains(String.valueOf(busyPort)),
                    "err=" + errText);
        }
    }

    /** 启动后 stop()：向所有连接发送 KICKED|SERVER_SHUTDOWN 后关闭；调用 onDisconnected；stop 幂等。 */
    private static void testStartStopBroadcastsKickedToAllConnections() throws Exception {
        RecordingListener listener = new RecordingListener();
        ServerMain server = new ServerMain(0, listener, System::currentTimeMillis);
        server.start();
        int port = server.getPort();
        check("临时端口有效（端口 " + port + "）", port > 0, "port=" + port);
        try (ClientSocket c1 = new ClientSocket(port);
             ClientSocket c2 = new ClientSocket(port)) {
            c1.send("PING|1\n");
            c2.send("PING|2\n");
            check("两个连接的消息送达", listener.awaitLines(2, 3000), "lines=" + listener.lineCount());
            assertEquals("登记 2 个连接", 2, server.getRegistry().size());

            server.stop();

            assertEquals("连接 1 收到 KICKED|SERVER_SHUTDOWN", "KICKED|SERVER_SHUTDOWN", c1.readLine(3000));
            check("连接 1 随后 EOF", c1.expectEof(3000), "应读到 EOF");
            assertEquals("连接 2 收到 KICKED|SERVER_SHUTDOWN", "KICKED|SERVER_SHUTDOWN", c2.readLine(3000));
            check("连接 2 随后 EOF", c2.expectEof(3000), "应读到 EOF");
        } finally {
            server.stop();
        }
        check("两个连接都收到 onDisconnected", listener.awaitDisconnects(2, 3000),
                "disconnects=" + listener.totalDisconnects());
        check("登记表清空", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 0, 2000),
                "size=" + server.getRegistry().size());
        assertEquals("每个连接 onDisconnected 只一次（连接 1）", 1, listener.disconnectCount(listener.disconnectedIds().get(0)));
        assertEquals("每个连接 onDisconnected 只一次（连接 2）", 1, listener.disconnectCount(listener.disconnectedIds().get(1)));

        server.stop();       // 幂等
        server.awaitTermination(); // 已停止：立即返回
        check("重复 stop 不抛异常且登记表仍为空", server.getRegistry().size() == 0, "size=" + server.getRegistry().size());
    }

    /** 默认 MessageRouter 监听器：应答 PING（回显 PONG），且不会把连接标记为已登录。 */
    private static void testDefaultListenerEchoesPing() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            check("连接登记", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 1, 3000), "未登记");
            client.send("PING|777\n");
            assertEquals("默认监听器回显 PONG|777", "PONG|777", client.readLine(3000));
            ClientConnection conn = server.getRegistry().snapshot().get(0);
            check("PING 不会建立会话：连接仍为未登录", !conn.isLoggedIn() && conn.getSession() == null,
                    "session 应为 null");
        } finally {
            server.stop();
        }
    }

    /** 单个客户端异常断开（RST）不影响其他连接继续收发。 */
    private static void testSingleClientAbortDoesNotAffectOthers() throws Exception {
        RecordingListener listener = new RecordingListener();
        ServerMain server = new ServerMain(0, listener, System::currentTimeMillis);
        server.start();
        int port = server.getPort();
        try (ClientSocket healthy = new ClientSocket(port)) {
            ClientSocket broken = new ClientSocket(port);
            check("两个连接登记", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 2, 3000),
                    "size=" + server.getRegistry().size());
            broken.abort();
            check("异常断开触发 onDisconnected", listener.awaitDisconnects(1, 3000), "无回调");

            healthy.send("PING|alive\n");
            check("健康连接继续收行", listener.awaitLines(1, 3000), "未收到行");
            assertEquals("健康连接行内容", "PING|alive", listener.line(0));
            ClientConnection healthyConn = server.getRegistry().snapshot().get(0);
            healthyConn.send(new Message(MessageType.PONG, "alive"));
            assertEquals("健康连接继续发消息", "PONG|alive", healthy.readLine(3000));
            check("健康连接未被关闭", !healthyConn.isClosed(), "healthy closed");
        } finally {
            server.stop();
        }
    }

    /** 共享 GameScheduler 使用注入时钟周期调用 checkTimeouts：未登录连接到期被关闭（不发 KICKED）。 */
    private static void testGameSchedulerLoginTimeoutWithInjectedClock() throws Exception {
        MutableClock clock = new MutableClock(1_000_000L);
        RecordingListener listener = new RecordingListener();
        ServerMain server = new ServerMain(0, listener, clock);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            check("连接登记", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 1, 3000), "未登记");
            clock.advance(GameConfig.LOGIN_TIMEOUT_MS);
            check("调度器触发登录超时关闭", listener.awaitDisconnects(1, 5000), "5 秒内未关闭");
            ClientConnection conn = listener.disconnectedConn(0);
            assertEquals("关闭原因 LOGIN_TIMEOUT", "LOGIN_TIMEOUT", conn.getCloseReason());
            check("未发送 KICKED，直接 EOF", client.expectEof(2000), "应读到 EOF");
        } finally {
            server.stop();
        }
    }

    /** 共享 GameScheduler：已标记登录的连接心跳超时收到 KICKED|HEARTBEAT_TIMEOUT 并被关闭。 */
    private static void testGameSchedulerHeartbeatTimeoutWithInjectedClock() throws Exception {
        MutableClock clock = new MutableClock(2_000_000L);
        RecordingListener listener = new RecordingListener();
        ServerMain server = new ServerMain(0, listener, clock);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            check("连接登记", ServerTestSupport.waitUntil(() -> server.getRegistry().size() == 1, 3000), "未登记");
            ClientConnection conn = server.getRegistry().snapshot().get(0);
            conn.setSession(new Session(1, "tester", conn)); // 模拟 S-02 登录成功后的会话绑定
            clock.advance(GameConfig.HEARTBEAT_TIMEOUT_MS);
            check("调度器触发心跳超时关闭", listener.awaitDisconnects(1, 5000), "5 秒内未关闭");
            assertEquals("关闭原因 HEARTBEAT_TIMEOUT", "HEARTBEAT_TIMEOUT", conn.getCloseReason());
            assertEquals("客户端收到 KICKED|HEARTBEAT_TIMEOUT", "KICKED|HEARTBEAT_TIMEOUT", client.readLine(3000));
            check("随后 EOF", client.expectEof(3000), "应读到 EOF");
        } finally {
            server.stop();
        }
    }

    /** 真实子进程：非法端口参数时进程以非 0 退出码结束（验证 main 的退出码路径）。 */
    private static void testCliProcessInvalidPortExitsNonZero() throws Exception {
        String javaBin = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        ProcessBuilder pb = new ProcessBuilder(javaBin, "-Dfile.encoding=UTF-8",
                "-cp", System.getProperty("java.class.path"),
                "bnb.server.ServerMain", "not-a-port");
        pb.redirectErrorStream(true);
        Process process = pb.start();
        boolean finished = process.waitFor(15, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        check("子进程 15 秒内退出", finished, "未退出");
        if (finished) {
            int exit = process.exitValue();
            check("非法端口子进程退出码非 0（实际 " + exit + "）", exit != 0, "exit=" + exit);
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            check("子进程输出了错误信息", output.trim().length() > 0, "无输出");
        }
    }

    // ---------------- 断言工具 ----------------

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
