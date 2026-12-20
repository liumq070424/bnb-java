package bnb.server;

import bnb.server.net.ClientConnection;
import bnb.server.net.ConnectionListener;
import bnb.server.net.ConnectionRegistry;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * S-01 服务端连接层测试的公共辅助（仅测试使用，不进入 src/）。
 */
public final class ServerTestSupport {

    private ServerTestSupport() {
    }

    /** 轮询等待条件成立（每 5ms 检查一次），用于替代固定长睡眠。 */
    public static boolean waitUntil(BooleanSupplier condition, long timeoutMs) {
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

    /** 可手动拨动的毫秒时钟（测试注入，避免真实等待 10s / 15s）。 */
    public static final class MutableClock implements LongSupplier {
        private final AtomicLong now;

        public MutableClock(long initial) {
            this.now = new AtomicLong(initial);
        }

        @Override
        public long getAsLong() {
            return now.get();
        }

        public void set(long value) {
            now.set(value);
        }

        public void advance(long deltaMs) {
            now.addAndGet(deltaMs);
        }
    }

    /** 记录所有回调的监听器。 */
    public static final class RecordingListener implements ConnectionListener {
        private final List<String> lines = new ArrayList<>();
        private final List<Long> lineConnIds = new ArrayList<>();
        private final List<String> lineThreadNames = new ArrayList<>();
        private final Map<Long, Integer> disconnectCounts = new HashMap<>();
        private final List<Long> disconnectedIds = new ArrayList<>();
        private final List<ClientConnection> disconnectedConns = new ArrayList<>();
        private int totalDisconnects;

        @Override
        public synchronized void onLine(ClientConnection conn, String rawLine) {
            lines.add(rawLine);
            lineConnIds.add(conn.getId());
            lineThreadNames.add(Thread.currentThread().getName());
        }

        @Override
        public synchronized void onDisconnected(ClientConnection conn) {
            totalDisconnects++;
            disconnectCounts.merge(conn.getId(), 1, Integer::sum);
            disconnectedIds.add(conn.getId());
            disconnectedConns.add(conn);
        }

        public synchronized int lineCount() {
            return lines.size();
        }

        public synchronized String line(int index) {
            return lines.get(index);
        }

        public synchronized List<String> lines() {
            return new ArrayList<>(lines);
        }

        public synchronized long lineConnId(int index) {
            return lineConnIds.get(index);
        }

        public synchronized String lineThreadName(int index) {
            return lineThreadNames.get(index);
        }

        public synchronized int totalDisconnects() {
            return totalDisconnects;
        }

        public synchronized int disconnectCount(long connId) {
            return disconnectCounts.getOrDefault(connId, 0);
        }

        public synchronized List<Long> disconnectedIds() {
            return new ArrayList<>(disconnectedIds);
        }

        public synchronized ClientConnection disconnectedConn(int index) {
            return disconnectedConns.get(index);
        }

        public boolean awaitLines(int count, long timeoutMs) {
            return waitUntil(() -> lineCount() >= count, timeoutMs);
        }

        public boolean awaitDisconnects(int count, long timeoutMs) {
            return waitUntil(() -> totalDisconnects() >= count, timeoutMs);
        }

        public boolean awaitDisconnectOf(long connId, long timeoutMs) {
            return waitUntil(() -> disconnectCount(connId) >= 1, timeoutMs);
        }
    }

    /** 测试用最小服务端：监听回环临时端口，接受连接并登记到 ConnectionRegistry。 */
    public static final class TestServer implements Closeable {
        private final ServerSocket serverSocket;
        private final ConnectionRegistry registry;
        private final RecordingListener listener;
        private final Thread acceptThread;

        public TestServer(LongSupplier clock) throws IOException {
            this.serverSocket = new ServerSocket();
            this.serverSocket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            this.registry = new ConnectionRegistry(clock);
            this.listener = new RecordingListener();
            this.acceptThread = new Thread(() -> {
                while (!serverSocket.isClosed()) {
                    try {
                        Socket socket = serverSocket.accept();
                        socket.setTcpNoDelay(true);
                        registry.register(socket, listener);
                    } catch (IOException e) {
                        break; // serverSocket 被关闭
                    }
                }
            }, "test-accept");
            this.acceptThread.setDaemon(true);
            this.acceptThread.start();
        }

        public int port() {
            return serverSocket.getLocalPort();
        }

        public ConnectionRegistry registry() {
            return registry;
        }

        public RecordingListener listener() {
            return listener;
        }

        public ClientSocket connect() throws IOException {
            return new ClientSocket(port());
        }

        public ClientSocket connect(int receiveBufferSize) throws IOException {
            return new ClientSocket(port(), receiveBufferSize);
        }

        public boolean awaitConnections(int count, long timeoutMs) {
            return waitUntil(() -> registry.size() >= count, timeoutMs);
        }

        @Override
        public void close() {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // 忽略
            }
            registry.closeAll(null);
            registry.awaitAllClosed(2000L);
            registry.forceCloseAll();
        }
    }

    /** 测试用原始 socket 客户端：可发送任意字节（半包 / 粘包 / CRLF / 超长行）并按行读取。 */
    public static final class ClientSocket implements Closeable {
        private final Socket socket;
        private final BufferedInputStream in;
        private final OutputStream out;

        public ClientSocket(int port) throws IOException {
            this.socket = new Socket();
            this.socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 3000);
            this.socket.setTcpNoDelay(true);
            this.socket.setSoTimeout(3000);
            this.in = new BufferedInputStream(socket.getInputStream(), 4096);
            this.out = socket.getOutputStream();
        }

        public ClientSocket(int port, int receiveBufferSize) throws IOException {
            this.socket = new Socket();
            this.socket.setReceiveBufferSize(receiveBufferSize);
            this.socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 3000);
            this.socket.setTcpNoDelay(true);
            this.socket.setSoTimeout(3000);
            this.in = new BufferedInputStream(socket.getInputStream(), 4096);
            this.out = socket.getOutputStream();
        }

        public Socket socket() {
            return socket;
        }

        /** 以 UTF-8 发送文本（不自动追加换行，由测试自行控制帧边界）。 */
        public void send(String text) throws IOException {
            sendBytes(text.getBytes(StandardCharsets.UTF_8));
        }

        public void sendBytes(byte[] bytes) throws IOException {
            out.write(bytes);
            out.flush();
        }

        /**
         * 读取一行（去掉结尾的 {@code \n} / {@code \r\n}）。
         *
         * @return 行内容；超时或对端关闭（EOF）返回 null
         */
        public String readLine(long timeoutMs) {
            try {
                socket.setSoTimeout((int) Math.max(1L, timeoutMs));
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                while (true) {
                    int b = in.read();
                    if (b == -1) {
                        return buf.size() == 0 ? null : finishLine(buf.toByteArray());
                    }
                    if (b == '\n') {
                        return finishLine(buf.toByteArray());
                    }
                    buf.write(b);
                }
            } catch (SocketTimeoutException e) {
                return null;
            } catch (IOException e) {
                return null;
            }
        }

        private static String finishLine(byte[] data) {
            int len = data.length;
            if (len > 0 && data[len - 1] == '\r') {
                len--;
            }
            return new String(data, 0, len, StandardCharsets.UTF_8);
        }

        /** 在超时时间内等待对端关闭连接（读到 EOF 返回 true；读到数据或超时返回 false）。 */
        public boolean expectEof(long timeoutMs) {
            try {
                socket.setSoTimeout((int) Math.max(1L, timeoutMs));
                int b = in.read();
                return b == -1;
            } catch (SocketTimeoutException e) {
                return false;
            } catch (IOException e) {
                // 对端 RST 等也视为连接已断开
                return true;
            }
        }

        /** 异常中止（RST）：设置 SO_LINGER=0 后关闭，用于模拟客户端被强制杀掉。 */
        public void abort() {
            try {
                socket.setSoLinger(true, 0);
            } catch (IOException ignored) {
                // 忽略
            }
            close();
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 忽略
            }
        }
    }
}
