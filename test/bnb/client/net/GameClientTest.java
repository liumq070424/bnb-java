package bnb.client.net;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * C-01 {@link GameClient} 测试：使用本地测试桩服务端，不依赖真实服务端进程与真实显示。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.net.GameClientTest}。
 * 覆盖：正常连接/收发与 EDT 回调、畸形行忽略、心跳 PING、注入时钟超时、EOF 断线、KICKED 顺序、
 * close 幂等与只回调一次、并发 send 不交错、连接失败可读异常。
 */
public final class GameClientTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameClientTest() {
    }

    public static void main(String[] args) throws Exception {
        testConnectSendReceiveAndEdtCallbacks();
        testMalformedLinesIgnored();
        testHeartbeatPingsAndResponseKeepsAlive();
        testTimeoutWithInjectedClockClosesWithTimeout();
        testEofNotifiesServerClosed();
        testKickedOrderOnMessageThenDisconnected();
        testCloseIdempotentAndCallbackOnce();
        testConcurrentSendNoInterleaving();
        testConnectFailureReadableIOException();

        System.out.println("========================================");
        System.out.println("GameClientTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 正常连接、onConnected/onMessage/onDisconnected 均在 EDT、收发内容正确。 */
    private static void testConnectSendReceiveAndEdtCallbacks() throws Exception {
        try (StubServer server = new StubServer()) {
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener);
            client.connect("127.0.0.1", server.port());
            check("服务端接受连接", server.awaitClient(3000), "");
            check("onConnected 回调到达", listener.connected.await(3, TimeUnit.SECONDS), "");
            check("连接后 isConnected=true", client.isConnected(), "");
            check("连接后 isConnectedTo 目标地址一致",
                    client.isConnectedTo("127.0.0.1", server.port()), "");
            check("连接后 isConnectedTo 不同端口为 false",
                    !client.isConnectedTo("127.0.0.1", server.port() + 1), "");
            assertEquals("记录已连接主机", "127.0.0.1", client.getConnectedHost());
            assertEquals("记录已连接端口", server.port(), client.getConnectedPort());

            client.send(new Message(MessageType.PING, "123"));
            check("服务端收到客户端消息", server.awaitLines(1, 3000), "");
            assertEquals("客户端发送内容", "PING|123", server.line(0));

            server.send(new Message(MessageType.PONG, "123"));
            check("客户端收到消息回调", waitUntil(() -> listener.messages.size() >= 1, 3000), "");
            Message got = listener.messages.get(0);
            assertEquals("收到的消息类型", MessageType.PONG, got.getType());
            assertEquals("收到的 PONG 字段", "123", got.getField(0));
            check("所有回调都在 EDT", listener.allEdt.get(), "");

            client.close("TEST_END");
            check("onDisconnected 回调到达", listener.disconnected.await(3, TimeUnit.SECONDS), "");
            assertEquals("断开原因", "TEST_END", listener.reasons.get(0));
            check("断开后仍全部回调在 EDT", listener.allEdt.get(), "");
            check("断开后 isConnected=false", !client.isConnected(), "");
            check("断开后 isConnectedTo 为 false", !client.isConnectedTo("127.0.0.1", server.port()), "");
        }
    }

    /** 服务端推送畸形行/空行：记录并忽略，不影响后续合法消息。 */
    private static void testMalformedLinesIgnored() throws Exception {
        try (StubServer server = new StubServer()) {
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener);
            client.connect("127.0.0.1", server.port());
            check("连接成功", server.awaitClient(3000) && listener.connected.await(3, TimeUnit.SECONDS), "");

            server.sendRaw("NOT_A_TYPE|x\n");
            server.sendRaw("garbage-line\n");
            server.sendRaw("\n");
            server.send(new Message(MessageType.PONG, "ok"));
            check("合法消息仍正常回调", waitUntil(() -> listener.messages.size() >= 1, 3000), "");
            Thread.sleep(120);
            assertEquals("畸形行不产生消息回调", 1, listener.messages.size());
            assertEquals("仅收到合法 PONG", MessageType.PONG, listener.messages.get(0).getType());
            assertEquals("PONG 字段", "ok", listener.messages.get(0).getField(0));
            check("连接仍存活", client.isConnected() && listener.disconnected.getCount() == 1, "");
            check("回调仍在 EDT", listener.allEdt.get(), "");
            client.close("DONE");
        }
    }

    /** 短心跳间隔下周期性发送 PING|当前毫秒，收到合法报文刷新超时计时保持连接。 */
    private static void testHeartbeatPingsAndResponseKeepsAlive() throws Exception {
        try (StubServer server = new StubServer()) {
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener, System::currentTimeMillis, 60L, 600L, 10L);
            client.connect("127.0.0.1", server.port());
            check("连接成功", server.awaitClient(3000) && listener.connected.await(3, TimeUnit.SECONDS), "");

            check("收到首次 PING", server.awaitLines(1, 3000), "");
            String first = server.line(0);
            check("PING 格式 PING|毫秒", first.startsWith("PING|") && first.substring(5).matches("\\d+"), "line=" + first);
            server.send(new Message(MessageType.PONG, first.substring(5)));

            check("收到第二次 PING（间隔后再次发送）", server.awaitLines(2, 3000), "");
            String second = server.line(1);
            check("第二条也是 PING|毫秒", second.startsWith("PING|") && second.substring(5).matches("\\d+"),
                    "line=" + second);
            server.send(new Message(MessageType.PONG, second.substring(5)));
            check("收到 PONG 回调", waitUntil(() -> listener.messages.size() >= 2, 3000), "");
            check("心跳未误判超时", !listener.disconnectedCalled.get(), "");
            check("回调都在 EDT", listener.allEdt.get(), "");
            client.close("DONE");
        }
    }

    /** 使用注入时钟推进超过 15 秒：不真实等待，客户端以 TIMEOUT 关闭并回调一次。 */
    private static void testTimeoutWithInjectedClockClosesWithTimeout() throws Exception {
        try (StubServer server = new StubServer()) {
            AtomicLong now = new AtomicLong(1_000L);
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener, now::get, 60_000L, 15_000L, 10L);
            client.connect("127.0.0.1", server.port());
            check("连接成功", server.awaitClient(3000) && listener.connected.await(3, TimeUnit.SECONDS), "");

            now.addAndGet(15_001L);
            check("注入时钟超时后回调 onDisconnected", listener.disconnected.await(3, TimeUnit.SECONDS), "");
            assertEquals("超时断开原因 TIMEOUT", "TIMEOUT", listener.reasons.get(0));
            check("仅回调一次断开", listener.reasons.size() == 1, "");
            check("超时回调在 EDT", listener.allEdt.get(), "");
            check("超时后 isConnected=false", !client.isConnected(), "");
            // 已断开后 send 静默忽略
            client.send(new Message(MessageType.PING, "after-timeout"));
            check("断开后 send 不抛异常且不发包", noThrow(() -> client.send(new Message(MessageType.PING, "x"))), "");
        }
    }

    /** 服务端关闭连接（EOF）：回调 onDisconnected("SERVER_CLOSED") 且只一次。 */
    private static void testEofNotifiesServerClosed() throws Exception {
        try (StubServer server = new StubServer()) {
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener);
            client.connect("127.0.0.1", server.port());
            check("连接成功", server.awaitClient(3000) && listener.connected.await(3, TimeUnit.SECONDS), "");

            server.closeClientSocket();
            check("EOF 后回调 onDisconnected", listener.disconnected.await(3, TimeUnit.SECONDS), "");
            assertEquals("EOF 原因 SERVER_CLOSED", "SERVER_CLOSED", listener.reasons.get(0));
            Thread.sleep(120);
            assertEquals("断开只回调一次", 1, listener.reasons.size());
            check("回调在 EDT", listener.allEdt.get(), "");
            check("断开后 send 静默忽略", noThrow(() -> client.send(new Message(MessageType.PING, "1"))), "");
        }
    }

    /** KICKED：先作为普通消息 onMessage 回调，再 close(reason) 触发 onDisconnected(reason)。 */
    private static void testKickedOrderOnMessageThenDisconnected() throws Exception {
        try (StubServer server = new StubServer()) {
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener);
            client.connect("127.0.0.1", server.port());
            check("连接成功", server.awaitClient(3000) && listener.connected.await(3, TimeUnit.SECONDS), "");

            server.send(new Message(MessageType.KICKED, "HEARTBEAT_TIMEOUT"));
            check("收到断开回调", listener.disconnected.await(3, TimeUnit.SECONDS), "");
            List<String> snapshot = new ArrayList<>(listener.eventOrder);
            int msgIdx = snapshot.indexOf("MSG:KICKED");
            int disconnectIdx = snapshot.indexOf("DISCONNECTED:HEARTBEAT_TIMEOUT");
            check("事件顺序为 onMessage(KICKED) 在 onDisconnected 之前",
                    msgIdx >= 0 && disconnectIdx > msgIdx, "order=" + snapshot);
            assertEquals("KICKED 消息字段", "HEARTBEAT_TIMEOUT", listener.messages.get(0).getField(0));
            assertEquals("断开原因使用 KICKED reason", "HEARTBEAT_TIMEOUT", listener.reasons.get(0));
            check("回调都在 EDT", listener.allEdt.get(), "");

            // 再次 close/服务端关闭不产生第二次 onDisconnected
            client.close("AGAIN");
            server.closeClientSocket();
            Thread.sleep(150);
            assertEquals("onDisconnected 仍只一次", 1, listener.reasons.size());
        }
    }

    /** close 幂等：多次 close 只关闭一次、只回调一次 onDisconnected。 */
    private static void testCloseIdempotentAndCallbackOnce() throws Exception {
        try (StubServer server = new StubServer()) {
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener);
            client.connect("127.0.0.1", server.port());
            check("连接成功", server.awaitClient(3000) && listener.connected.await(3, TimeUnit.SECONDS), "");

            client.close("WINDOW_CLOSED");
            client.close("SECOND_REASON");
            check("断开回调到达", listener.disconnected.await(3, TimeUnit.SECONDS), "");
            assertEquals("第一次 close 的 reason 生效", "WINDOW_CLOSED", listener.reasons.get(0));
            Thread.sleep(120);
            assertEquals("多次 close 只回调一次", 1, listener.reasons.size());
            check("回调在 EDT", listener.allEdt.get(), "");
            check("未连接时 close 不抛异常", noThrow(() -> {
                GameClient unconnected = new GameClient(new RecordingClient());
                unconnected.close("NOOP");
                unconnected.close("NOOP2");
            }), "");
        }
    }

    /** 多线程并发 send：服务端收到的每一行都完整可解码，无报文交错/丢失。 */
    private static void testConcurrentSendNoInterleaving() throws Exception {
        try (StubServer server = new StubServer()) {
            RecordingClient listener = new RecordingClient();
            GameClient client = new GameClient(listener);
            client.connect("127.0.0.1", server.port());
            check("连接成功", server.awaitClient(3000) && listener.connected.await(3, TimeUnit.SECONDS), "");

            int threads = 6;
            int perThread = 40;
            int total = threads * perThread;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads);
            Set<String> expected = new HashSet<>();
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                for (int i = 0; i < perThread; i++) {
                    expected.add("PING|" + tid + "-" + i);
                }
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < perThread; i++) {
                            client.send(new Message(MessageType.PING, tid + "-" + i));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            check("发送线程全部完成", done.await(5, TimeUnit.SECONDS), "");
            pool.shutdownNow();
            check("服务端收到全部 " + total + " 条", server.awaitLines(total, 5000), "got=" + server.lineCount());
            Set<String> actual = new HashSet<>();
            int malformed = 0;
            for (int i = 0; i < server.lineCount(); i++) {
                String line = server.line(i);
                Message.DecodeResult decoded = Message.decode(line);
                if (!decoded.success() || decoded.message().getType() != MessageType.PING) {
                    malformed++;
                }
                actual.add(line);
            }
            assertEquals("无损坏/交错报文", 0, malformed);
            assertEquals("报文集合完整且无重复丢失", expected, actual);
            check("回调仍在 EDT", listener.allEdt.get(), "");
            client.close("DONE");
        }
    }

    /** 连接失败：抛出可读 IOException，不产生未捕获异常，也不触发连接/断开回调。 */
    private static void testConnectFailureReadableIOException() throws Exception {
        int freePort;
        try (ServerSocket s = new ServerSocket()) {
            s.bind(new InetSocketAddress("127.0.0.1", 0));
            freePort = s.getLocalPort();
        }
        RecordingClient listener = new RecordingClient();
        GameClient client = new GameClient(listener);
        IOException error = null;
        try {
            client.connect("127.0.0.1", freePort);
        } catch (IOException e) {
            error = e;
        }
        check("连接未监听端口抛 IOException", error != null, "");
        check("异常信息可读且包含无法连接服务器",
                error != null && error.getMessage() != null && error.getMessage().contains("无法连接服务器"),
                "msg=" + (error == null ? "null" : error.getMessage()));
        Thread.sleep(120);
        check("连接失败不回调 onConnected", listener.connected.getCount() == 1, "");
        check("连接失败不回调 onDisconnected", listener.reasons.isEmpty(), "");
        check("主机为空抛 IOException", throwsIOException(() -> client.connect("  ", freePort)), "");
        check("端口越界抛 IOException", throwsIOException(() -> client.connect("127.0.0.1", 0)), "");
        check("连接失败后 close 不抛异常", noThrow(() -> client.close("NOOP")), "");
    }

    // ---------------- 测试辅助 ----------------

    /** 记录回调并断言所有回调都在 EDT 的监听器。 */
    private static final class RecordingClient implements ClientListener {
        final List<Message> messages = Collections.synchronizedList(new ArrayList<>());
        final List<String> reasons = Collections.synchronizedList(new ArrayList<>());
        final List<String> eventOrder = Collections.synchronizedList(new ArrayList<>());
        final AtomicBoolean allEdt = new AtomicBoolean(true);
        final AtomicBoolean disconnectedCalled = new AtomicBoolean(false);
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch disconnected = new CountDownLatch(1);

        private void checkEdt() {
            if (!SwingUtilities.isEventDispatchThread()) {
                allEdt.set(false);
            }
        }

        @Override
        public void onConnected() {
            checkEdt();
            eventOrder.add("CONNECTED");
            connected.countDown();
        }

        @Override
        public void onMessage(Message msg) {
            checkEdt();
            messages.add(msg);
            eventOrder.add("MSG:" + msg.getType());
        }

        @Override
        public void onDisconnected(String reason) {
            checkEdt();
            disconnectedCalled.set(true);
            reasons.add(reason);
            eventOrder.add("DISCONNECTED:" + reason);
            disconnected.countDown();
        }
    }

    /** 本地测试桩服务端：accept 一个连接，后台读线程收集客户端发来的每一行，可主动推送原始行/关闭连接。 */
    private static final class StubServer implements Closeable {
        final ServerSocket serverSocket;
        final List<String> received = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch accepted = new CountDownLatch(1);
        final Thread acceptThread;
        volatile Socket clientSocket;
        volatile OutputStream clientOut;

        StubServer() throws IOException {
            serverSocket = new ServerSocket();
            serverSocket.bind(new InetSocketAddress("127.0.0.1", 0));
            acceptThread = new Thread(this::acceptLoop, "stub-server");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        private void acceptLoop() {
            try {
                Socket s = serverSocket.accept();
                clientSocket = s;
                clientOut = s.getOutputStream();
                accepted.countDown();
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while ((line = in.readLine()) != null) {
                    received.add(line);
                }
            } catch (IOException ignored) {
                // 服务端关闭/连接关闭
            }
        }

        boolean awaitClient(long timeoutMs) {
            try {
                return accepted.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        void sendRaw(String raw) throws IOException {
            synchronized (this) {
                OutputStream out = clientOut;
                if (out != null) {
                    out.write(raw.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            }
        }

        void send(Message msg) throws IOException {
            sendRaw(msg.encode());
        }

        boolean awaitLines(int count, long timeoutMs) {
            return waitUntil(() -> received.size() >= count, timeoutMs);
        }

        int lineCount() {
            return received.size();
        }

        String line(int index) {
            return received.get(index);
        }

        void closeClientSocket() {
            Socket s = clientSocket;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // 忽略
                }
            }
        }

        @Override
        public void close() {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // 忽略
            }
            closeClientSocket();
        }
    }

    private static boolean waitUntil(BooleanSupplier condition, long timeoutMs) {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(5L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return condition.getAsBoolean();
            }
        }
        return condition.getAsBoolean();
    }

    private static boolean noThrow(Runnable action) {
        try {
            action.run();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean throwsIOException(ThrowingRunnable action) {
        try {
            action.run();
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws IOException;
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
            System.out.println("[FAIL] " + name + "  ->  " + detail);
        }
    }
}
