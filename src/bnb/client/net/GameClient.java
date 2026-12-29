package bnb.client.net;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 客户端网络连接（C-01，接口约定 §8.1）。
 *
 * <p>职责：
 * <ul>
 *   <li>{@link #connect(String, int)}：TCP 连接（超时 {@link GameConfig#CONNECT_TIMEOUT_MS} = 5000ms），
 *       成功后启动独立 daemon 读线程与心跳定时器，并在 EDT 回调 {@link ClientListener#onConnected()}；
 *       失败抛出带可读原因的 {@link IOException}（不产生未捕获异常）；</li>
 *   <li>读线程：UTF-8 按行读取，{@link Message#decode(String)} 成功则经
 *       {@link SwingUtilities#invokeLater(Runnable)} 回调 {@link ClientListener#onMessage(Message)}；
 *       解码失败记录日志并忽略；读到 EOF 断线原因 {@code SERVER_CLOSED}；</li>
 *   <li>{@code KICKED}：先作为普通消息回调 {@code onMessage}，随后以该 reason 关闭并回调
 *       {@code onDisconnected}；</li>
 *   <li>发送：{@link #send(Message)} 线程安全（同步写缓冲 + flush，不交错），已断开时静默忽略；</li>
 *   <li>心跳：每 {@link GameConfig#HEARTBEAT_INTERVAL_MS}（5000ms）发送 {@code PING|当前毫秒}；
 *       超过 {@link GameConfig#HEARTBEAT_TIMEOUT_MS}（15000ms）未收到任何合法报文则以 {@code TIMEOUT}
 *       主动断开；</li>
 *   <li>{@link #close(String)} 幂等：关闭 socket、停止心跳定时器，{@code onDisconnected(reason)}
 *       每次连接只回调一次（在 EDT）。</li>
 * </ul>
 *
 * <p>时间相关参数可通过构造器注入（时钟与短超时），便于测试而不必真实等待 15 秒。
 * 所有对监听器的回调均投递到 EDT；监听器抛出的运行时异常会被捕获记录，不影响读线程/心跳线程。
 */
public class GameClient {

    private static final Logger LOGGER = Logger.getLogger(GameClient.class.getName());

    /** 事件回调监听器（所有回调在 EDT 上执行）。 */
    private final ClientListener listener;

    /** 毫秒时钟（可注入，默认系统时钟），用于心跳与超时判定。 */
    private final LongSupplier clock;

    /** 心跳发送间隔（毫秒）。 */
    private final long heartbeatIntervalMs;

    /** 心跳超时阈值（毫秒）；{@code now - lastReceivedAt > timeout} 判定超时。 */
    private final long heartbeatTimeoutMs;

    /** 心跳定时器检查周期（毫秒，真实时间驱动；不要在测试里设成 15 秒级）。 */
    private final long checkPeriodMs;

    /** 写锁：保证并发 send/心跳 PING 不会在字节流中交错。 */
    private final Object writeLock = new Object();

    /** 连接序号生成器。 */
    private final AtomicLong connectionSeq = new AtomicLong();

    /** 当前连接（未连接/已断开时可被新 connect 替换）。 */
    private volatile Connection current;

    /**
     * 使用默认参数创建客户端（系统时钟、5000ms 心跳间隔、15000ms 超时）。
     *
     * @param listener 回调监听器（不能为 null）
     */
    public GameClient(ClientListener listener) {
        this(listener, System::currentTimeMillis);
    }

    /**
     * 使用指定时钟与默认心跳/超时参数创建客户端。
     *
     * @param listener 回调监听器（不能为 null）
     * @param clock    毫秒时钟（不能为 null）
     */
    public GameClient(ClientListener listener, LongSupplier clock) {
        this(listener, clock, GameConfig.HEARTBEAT_INTERVAL_MS, GameConfig.HEARTBEAT_TIMEOUT_MS);
    }

    /**
     * 使用指定时钟与心跳/超时参数创建客户端（测试可传短超时）。
     *
     * @param listener           回调监听器
     * @param clock              毫秒时钟
     * @param heartbeatIntervalMs 心跳间隔（毫秒，>=1）
     * @param heartbeatTimeoutMs  心跳超时（毫秒，>=1）
     */
    public GameClient(ClientListener listener, LongSupplier clock,
                      long heartbeatIntervalMs, long heartbeatTimeoutMs) {
        this(listener, clock, heartbeatIntervalMs, heartbeatTimeoutMs, defaultCheckPeriod(heartbeatIntervalMs, heartbeatTimeoutMs));
    }

    /**
     * 使用完整可调参数创建客户端。
     *
     * @param listener           回调监听器
     * @param clock              毫秒时钟
     * @param heartbeatIntervalMs 心跳间隔（毫秒，>=1）
     * @param heartbeatTimeoutMs  心跳超时（毫秒，>=1）
     * @param checkPeriodMs       心跳定时器检查周期（毫秒，>=1）
     */
    public GameClient(ClientListener listener, LongSupplier clock,
                      long heartbeatIntervalMs, long heartbeatTimeoutMs, long checkPeriodMs) {
        this.listener = Objects.requireNonNull(listener, "listener");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (heartbeatIntervalMs <= 0 || heartbeatTimeoutMs <= 0 || checkPeriodMs <= 0) {
            throw new IllegalArgumentException("心跳间隔/超时/检查周期必须为正数");
        }
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.heartbeatTimeoutMs = heartbeatTimeoutMs;
        this.checkPeriodMs = checkPeriodMs;
    }

    private static long defaultCheckPeriod(long heartbeatIntervalMs, long heartbeatTimeoutMs) {
        long base = Math.min(heartbeatIntervalMs, heartbeatTimeoutMs) / 2;
        return Math.max(5L, Math.min(100L, base));
    }

    // ==================== 对外接口（接口约定 §8.1） ====================

    /**
     * 连接服务器。
     *
     * <p>连接超时 {@link GameConfig#CONNECT_TIMEOUT_MS}；成功后启动 daemon 读线程与心跳定时器，
     * 并在 EDT 回调 {@link ClientListener#onConnected()}。连接失败不留下任何线程，抛出带可读原因的
     * {@link IOException}（无法解析主机 / 连接被拒绝 / 超时）。
     *
     * @param host 服务器主机
     * @param port 端口（1–65535）
     * @throws IOException 连接失败（含可读中文原因）
     * @throws IllegalStateException 当前连接仍处于活动状态
     */
    public synchronized void connect(String host, int port) throws IOException {
        if (host == null || host.trim().isEmpty()) {
            throw new IOException("无法连接服务器：主机地址不能为空");
        }
        if (port < 1 || port > 65535) {
            throw new IOException("无法连接服务器：端口超出范围（1–65535）：" + port);
        }
        Connection existing = current;
        if (existing != null && !existing.closing.get()) {
            throw new IllegalStateException("客户端已连接");
        }
        String trimmedHost = host.trim();
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(trimmedHost, port), GameConfig.CONNECT_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 忽略
            }
            throw new IOException("无法连接服务器：" + trimmedHost + ":" + port
                    + "（" + describeConnectFailure(e) + "）", e);
        }

        OutputStream output;
        try {
            output = socket.getOutputStream();
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 忽略
            }
            throw new IOException("无法连接服务器：获取输出流出错（" + describeConnectFailure(e) + "）", e);
        }

        Connection c = new Connection(connectionSeq.incrementAndGet(), trimmedHost, port, socket, output);
        long now = clock.getAsLong();
        c.lastReceivedAt = now;
        c.lastPingAt = now;
        current = c;

        // 先回调 onConnected（投递 EDT），再启动读线程，保证 onConnected 先于首批 onMessage
        postToEdt(() -> listener.onConnected());
        startHeartbeat(c);
        Thread reader = new Thread(() -> readLoop(c), "client-reader-" + c.id);
        reader.setDaemon(true);
        c.readerThread = reader;
        reader.start();
    }

    /**
     * 发送一条消息：线程安全；未连接或已断开时静默忽略。
     *
     * @param msg 待发送消息（不能为 null）
     */
    public void send(Message msg) {
        Objects.requireNonNull(msg, "msg");
        Connection c = current;
        if (c == null || c.closing.get()) {
            return;
        }
        sendOnConnection(c, msg);
    }

    /**
     * 关闭当前连接（幂等）：关闭 socket、停止心跳定时器，并确保 {@code onDisconnected(reason)}
     * 每次连接只在 EDT 回调一次。未连接时为空操作。
     *
     * @param reason 断开原因（如 {@code WINDOW_CLOSED} / {@code TIMEOUT}）；null 视为 {@code CLOSED}
     */
    public void close(String reason) {
        Connection c = current;
        if (c == null) {
            return;
        }
        closeInternal(c, reason == null ? "CLOSED" : reason);
    }

    /** 当前是否处于已连接（未关闭）状态。 */
    public boolean isConnected() {
        Connection c = current;
        return c != null && !c.closing.get();
    }

    /**
     * 当前是否已连接到指定地址（host 忽略大小写与首尾空白）。
     *
     * @param host 目标主机
     * @param port 目标端口
     * @return 已连接且地址一致返回 true
     */
    public boolean isConnectedTo(String host, int port) {
        Connection c = current;
        if (c == null || c.closing.get() || host == null) {
            return false;
        }
        return c.host.equalsIgnoreCase(host.trim()) && c.port == port;
    }

    /** 当前已连接的主机（未连接/已关闭返回 null）。 */
    public String getConnectedHost() {
        Connection c = current;
        return c == null || c.closing.get() ? null : c.host;
    }

    /** 当前已连接的端口（未连接/已关闭返回 0）。 */
    public int getConnectedPort() {
        Connection c = current;
        return c == null || c.closing.get() ? 0 : c.port;
    }

    // ==================== 内部实现 ====================

    /** 单次连接的所有状态（重新 connect 后使用新实例，旧连接迟到的回调互不影响）。 */
    private final class Connection {
        final long id;
        final String host;
        final int port;
        final Socket socket;
        final OutputStream output;
        final AtomicBoolean closing = new AtomicBoolean(false);
        final AtomicBoolean disconnectedNotified = new AtomicBoolean(false);
        volatile Thread readerThread;
        volatile ScheduledExecutorService heartbeatTimer;
        volatile long lastReceivedAt;
        volatile long lastPingAt;
        volatile String closeReason = "";

        Connection(long id, String host, int port, Socket socket, OutputStream output) {
            this.id = id;
            this.host = host;
            this.port = port;
            this.socket = socket;
            this.output = output;
        }

        void write(Message msg) {
            synchronized (writeLock) {
                if (closing.get()) {
                    return;
                }
                try {
                    output.write(msg.encode().getBytes(StandardCharsets.UTF_8));
                    output.flush();
                } catch (IOException e) {
                    LOGGER.log(Level.FINE, "客户端发送失败，关闭连接", e);
                    closeInternal(this, "SEND_FAILED");
                }
            }
        }
    }

    private void sendOnConnection(Connection c, Message msg) {
        c.write(msg);
    }

    private void startHeartbeat(Connection c) {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "client-heartbeat-" + c.id);
            t.setDaemon(true);
            return t;
        });
        c.heartbeatTimer = timer;
        timer.scheduleAtFixedRate(() -> heartbeatTick(c), checkPeriodMs, checkPeriodMs, TimeUnit.MILLISECONDS);
    }

    private void heartbeatTick(Connection c) {
        if (c.closing.get()) {
            return;
        }
        try {
            long now = clock.getAsLong();
            if (now - c.lastReceivedAt > heartbeatTimeoutMs) {
                closeInternal(c, "TIMEOUT");
                return;
            }
            if (now - c.lastPingAt >= heartbeatIntervalMs) {
                c.lastPingAt = now;
                c.write(new Message(MessageType.PING, String.valueOf(now)));
            }
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "客户端心跳检查异常（已忽略）", t);
        }
    }

    private void readLoop(Connection c) {
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(c.socket.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (c.closing.get()) {
                    return;
                }
                if (line.isEmpty()) {
                    continue;
                }
                Message.DecodeResult decoded = Message.decode(line);
                if (!decoded.success()) {
                    LOGGER.warning(() -> "客户端忽略无法解析的报文：" + decoded.error() + " - " + decoded.errorMessage());
                    continue;
                }
                c.lastReceivedAt = clock.getAsLong();
                Message msg = decoded.message();
                if (msg.getType() == MessageType.KICKED) {
                    String reason = msg.getFieldCount() > 0 ? msg.getField(0) : "";
                    postToEdt(() -> listener.onMessage(msg));
                    closeInternal(c, reason.isEmpty() ? "KICKED" : reason);
                    return;
                }
                postToEdt(() -> listener.onMessage(msg));
            }
            if (!c.closing.get()) {
                closeInternal(c, "SERVER_CLOSED");
            }
        } catch (IOException e) {
            if (!c.closing.get()) {
                LOGGER.log(Level.FINE, "客户端读取异常，断开连接", e);
                closeInternal(c, "SERVER_CLOSED");
            }
        } catch (RuntimeException e) {
            if (!c.closing.get()) {
                LOGGER.log(Level.WARNING, "客户端读线程未预期异常，断开连接", e);
                closeInternal(c, "CONNECTION_ERROR");
            }
        }
    }

    private void closeInternal(Connection c, String reason) {
        if (!c.closing.compareAndSet(false, true)) {
            return;
        }
        c.closeReason = reason == null ? "" : reason;
        ScheduledExecutorService timer = c.heartbeatTimer;
        if (timer != null) {
            timer.shutdownNow();
        }
        try {
            c.socket.close();
        } catch (IOException ignored) {
            // 忽略
        }
        Thread reader = c.readerThread;
        if (reader != null && reader != Thread.currentThread() && !SwingUtilities.isEventDispatchThread()) {
            try {
                reader.join(300L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        notifyDisconnectedOnce(c);
    }

    private void notifyDisconnectedOnce(Connection c) {
        if (!c.disconnectedNotified.compareAndSet(false, true)) {
            return;
        }
        String reason = c.closeReason;
        postToEdt(() -> listener.onDisconnected(reason));
    }

    /** 把回调投递到 EDT；监听器异常被捕获记录，不影响网络线程。 */
    private void postToEdt(Runnable action) {
        SwingUtilities.invokeLater(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "客户端回调异常（已捕获）", t);
            }
        });
    }

    private static String describeConnectFailure(IOException e) {
        if (e instanceof SocketTimeoutException) {
            return "连接超时";
        }
        if (e instanceof ConnectException) {
            return "连接被拒绝";
        }
        if (e instanceof UnknownHostException) {
            return "无法解析主机";
        }
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }
}
