package bnb.server.net;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.lobby.Session;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 单个客户端连接的收发通道（S-01，接口约定 §7.2）。
 *
 * <p>结构：
 * <ul>
 *   <li><b>读线程</b> {@code conn-<id>-read}：从 socket 按 UTF-8 字节流读取文本行。以 {@code \n} 为行结束符，
 *       兼容 {@code \r\n}（行结束符不计入长度）；空行忽略且不刷新 {@link #getLastActivityAt()}；
 *       非空行先刷新 {@code lastActivityAt}，再回调 {@link ConnectionListener#onLine}；
 *       单行内容（不含行结束符）的 UTF-8 字节数超过 {@link GameConfig#MAX_MESSAGE_BYTES} 即拒收：
 *       发送 {@code KICKED|PROTOCOL_ERROR} 后关闭连接。</li>
 *   <li><b>写线程</b> {@code conn-<id>-write}：从容量 {@link GameConfig#SEND_QUEUE_CAPACITY}（256）的有界队列取
 *       {@link Message}，写出 {@link Message#encode()} 的结果（已恰好包含一个 {@code '\n'}，不再追加）；
 *       写出失败、队列满等统一走 {@link #close(String)} 关闭连接。</li>
 *   <li><b>关闭</b>：{@link #close(String)} 幂等；{@code kickReason} 非空时尽力把 {@code KICKED|<reason>} 入队，
 *       由写线程排空队列并 flush 后关闭 socket；{@code kickReason} 为空时直接关闭 socket 不发送 {@code KICKED}；
 *       无论何种方式，{@link ConnectionListener#onDisconnected} 都只回调一次（在读线程退出时）。</li>
 * </ul>
 *
 * <p><b>登录态</b>：以本连接的 {@link #getSession()} 为唯一真源（接口约定 §7.2）——
 * {@link #isLoggedIn()} 即 {@code getSession() != null}；{@link Session} 由
 * {@code bnb.server.lobby.LobbyManager.login(...)} 在登录成功后通过 {@link #setSession(Session)} 绑定，
 * 登出 / 断线清理时解绑为 {@code null}。未登录连接受登录时限约束（自 {@link #getCreatedAt()} 起
 * {@link GameConfig#LOGIN_TIMEOUT_MS}），已登录连接受心跳超时约束（自 {@link #getLastActivityAt()} 起
 * {@link GameConfig#HEARTBEAT_TIMEOUT_MS}）。超时判定本身由 {@link ConnectionRegistry#checkTimeouts(long)}
 * 完成，本类不启动任何计时线程。
 *
 * <p>实例由 {@link ConnectionRegistry#register(Socket, ConnectionListener)} 创建并启动线程。
 */
public final class ClientConnection {

    private static final Logger LOGGER = Logger.getLogger(ClientConnection.class.getName());

    /** 连接编号（注册表内自增，从 1 开始）。 */
    private final long id;

    /** 底层 TCP socket。 */
    private final Socket socket;

    /** 上层回调（由注册表包装：先清理登记表再回调业务监听器）。 */
    private final ConnectionListener listener;

    /** 毫秒时钟（可注入，默认 {@code System::currentTimeMillis}），用于 createdAt / lastActivityAt。 */
    private final LongSupplier clock;

    /** 有界发送队列：send() 非阻塞入队，写线程阻塞取出。 */
    private final BlockingQueue<Message> sendQueue;

    private final Thread readerThread;
    private final Thread writerThread;

    /** 关闭标志：close() 的幂等依据；置位后 send() 直接忽略新消息。 */
    private final AtomicBoolean closing = new AtomicBoolean(false);

    /** onDisconnected 只回调一次的保护。 */
    private final AtomicBoolean disconnectedNotified = new AtomicBoolean(false);

    /** 读线程与写线程都结束时归零。 */
    private final CountDownLatch threadsDone = new CountDownLatch(2);

    /** 连接建立时刻（毫秒），登录时限的起算点。 */
    private final long createdAt;

    /** 最近一次收到非空文本行的时刻（毫秒）；建立时为 createdAt。 */
    private volatile long lastActivityAt;

    /** 已登录会话（登录态唯一真源）：未登录为 null；由 LobbyManager 在登录成功时绑定、登出/断线时解绑。 */
    private volatile Session session;

    /** 关闭原因（日志 / 测试观测用）：如 CLOSED、PROTOCOL_ERROR、HEARTBEAT_TIMEOUT、LOGIN_TIMEOUT、SEND_QUEUE_FULL 等。 */
    private volatile String closeReason = "";

    ClientConnection(long id, Socket socket, ConnectionListener listener, LongSupplier clock) {
        this.id = id;
        this.socket = Objects.requireNonNull(socket, "socket");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sendQueue = new ArrayBlockingQueue<>(GameConfig.SEND_QUEUE_CAPACITY);
        this.createdAt = clock.getAsLong();
        this.lastActivityAt = createdAt;
        this.readerThread = new Thread(this::readerLoop, "conn-" + id + "-read");
        this.writerThread = new Thread(this::writerLoop, "conn-" + id + "-write");
        // 守护线程：服务端正常关闭由 ServerMain.stop() 等待线程结束后再退出；守护属性避免异常路径挂住 JVM
        this.readerThread.setDaemon(true);
        this.writerThread.setDaemon(true);
    }

    /** 启动读线程与写线程（由注册表调用，调用后即可收发）。 */
    void start() {
        readerThread.start();
        writerThread.start();
    }

    // ==================== 对外成员（接口约定 §7.2） ====================

    /**
     * 发送一条消息：线程安全、非阻塞（入队）。
     *
     * <p>队列容量为 {@link GameConfig#SEND_QUEUE_CAPACITY}（256）；队列满视为慢消费者，立即走统一关闭路径
     * （直接关闭，不发送 {@code KICKED}）。连接已关闭时静默忽略。
     *
     * @param msg 待发送消息，不能为 null
     */
    public void send(Message msg) {
        Objects.requireNonNull(msg, "msg");
        if (closing.get()) {
            return;
        }
        if (!sendQueue.offer(msg)) {
            LOGGER.warning(() -> "连接 #" + id + " 发送队列已满（容量 " + GameConfig.SEND_QUEUE_CAPACITY
                    + "），判定为慢消费者并关闭连接");
            closeInternal(null, "SEND_QUEUE_FULL");
        }
    }

    /**
     * 关闭连接（幂等）。
     *
     * <p>{@code kickReason} 非空时：尽力把 {@code KICKED|<reason>} 入队（队列满则放弃），唤醒写线程排空队列并
     * flush 后关闭 socket，同时 {@code shutdownInput()} 让读线程退出；{@code kickReason} 为空时：不发送
     * {@code KICKED}，立即关闭 socket，解除读写阻塞。所有关闭原因最终都通过本方法完成，
     * {@link ConnectionListener#onDisconnected} 只回调一次。
     *
     * @param kickReason 发送给客户端的踢出原因（PROTOCOL_ERROR / HEARTBEAT_TIMEOUT / SERVER_SHUTDOWN），
     *                   为 null 表示直接关闭不发送 {@code KICKED}
     */
    public void close(String kickReason) {
        closeInternal(kickReason, kickReason == null ? "CLOSED" : kickReason);
    }

    /**
     * 最近一次收到非空报文的时刻（毫秒，取自注入时钟）；连接建立时等于 {@link #getCreatedAt()}。
     * 空行不刷新该值。
     */
    public long getLastActivityAt() {
        return lastActivityAt;
    }

    // ==================== 登录态（S-02：Session 为唯一真源，接口约定 §7.2） ====================

    /**
     * 返回当前绑定的登录会话；未登录返回 {@code null}。
     */
    public Session getSession() {
        return session;
    }

    /**
     * 绑定 / 解绑登录会话（登录态唯一真源）。
     *
     * <p>由 {@code bnb.server.lobby.LobbyManager} 调用：{@link #login} 成功时绑定新会话；登出或断线清理时传入
     * {@code null} 解绑。{@code isLoggedIn()} 直接以 {@code session != null} 判定。
     *
     * @param session 登录会话；{@code null} 表示未登录
     */
    public void setSession(Session session) {
        this.session = session;
    }

    /** 连接当前是否已登录：等价于 {@code getSession() != null}。 */
    public boolean isLoggedIn() {
        return session != null;
    }

    // ==================== 只读状态（日志 / 测试 / 注册表使用） ====================

    /** 连接编号（从 1 开始自增）。 */
    public long getId() {
        return id;
    }

    /** 对端地址的字符串形式（如 {@code /127.0.0.1:54321}）；不可用时返回 {@code "unknown"}。 */
    public String getRemoteAddress() {
        SocketAddress address = socket.getRemoteSocketAddress();
        return address == null ? "unknown" : address.toString();
    }

    /** 连接建立时刻（毫秒，取自注入时钟）。 */
    public long getCreatedAt() {
        return createdAt;
    }

    /** 连接是否已进入关闭流程（close 已生效）。 */
    public boolean isClosed() {
        return closing.get();
    }

    /** 关闭原因（日志 / 测试观测用）：CLOSED、PROTOCOL_ERROR、HEARTBEAT_TIMEOUT、LOGIN_TIMEOUT、SEND_QUEUE_FULL 等。 */
    public String getCloseReason() {
        return closeReason;
    }

    /** 当前发送队列中待发送的消息数（测试 / 监控用）。 */
    public int getPendingSendCount() {
        return sendQueue.size();
    }

    /**
     * 等待读线程与写线程都结束。
     *
     * @param timeoutMs 最长等待毫秒数
     * @return 两个线程都在超时前结束返回 true
     */
    public boolean awaitClosed(long timeoutMs) {
        try {
            return threadsDone.await(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return threadsDone.getCount() == 0;
        }
    }

    // ==================== 关闭实现 ====================

    /**
     * 带日志原因的关闭（包内使用）：{@code kickReason} 非空则尽力发送 KICKED。
     */
    void closeWithLogReason(String kickReason, String logReason) {
        closeInternal(kickReason, logReason);
    }

    private void closeInternal(String kickReason, String logReason) {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        this.closeReason = logReason == null ? "CLOSED" : logReason;
        if (kickReason != null) {
            // 尽力发送 KICKED：队列满（慢消费者）时放弃，绝不阻塞调用线程
            sendQueue.offer(new Message(MessageType.KICKED, kickReason));
            // 唤醒写线程：先在 InterruptedException 分支排空队列（含 KICKED）并 flush，再关闭 socket；
            // socket 关闭后读线程解除阻塞并退出（读线程负责唯一一次 onDisconnected 回调）
            writerThread.interrupt();
        } else {
            // 直接关闭：不发送 KICKED，立即关闭 socket 以解除读写阻塞
            writerThread.interrupt();
            forceCloseSocket();
        }
    }

    /** 强制关闭底层 socket（幂等；用于直接关闭路径与关闭超时后的兜底）。 */
    void forceCloseSocket() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 忽略关闭异常
        }
    }

    /** 在读线程中回调 onDisconnected，保证只回调一次，并吞掉回调异常。 */
    private void notifyDisconnectedOnce() {
        if (!disconnectedNotified.compareAndSet(false, true)) {
            return;
        }
        try {
            listener.onDisconnected(this);
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "连接 #" + id + " 的 onDisconnected 回调抛出异常（已忽略）", e);
        }
    }

    // ==================== 读线程 ====================

    private void readerLoop() {
        try {
            InputStream in = new BufferedInputStream(socket.getInputStream(), 4096);
            readLines(in);
        } catch (IOException e) {
            if (!closing.get()) {
                LOGGER.log(Level.FINE, "连接 #" + id + " 读取异常/对端断开: " + e.getMessage());
            }
            closeInternal(null, "READ_FAILED");
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "连接 #" + id + " 读线程未预期异常", e);
            closeInternal(null, "READ_FAILED");
        } finally {
            closeInternal(null, "CLOSED");
            notifyDisconnectedOnce();
            threadsDone.countDown();
        }
    }

    /**
     * 按行读取并交付非空行；半包 / 粘包 / CRLF / 空行 / 超长行均在此处理。
     * 正常结束时由本方法负责触发关闭（EOF → 直接关闭；超长行 → KICKED|PROTOCOL_ERROR）。
     */
    private void readLines(InputStream in) throws IOException {
        final int max = GameConfig.MAX_MESSAGE_BYTES;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(128);
        while (!closing.get()) {
            int b = in.read();
            if (b == -1) {
                // 对端关闭：残留的未换行数据在长度合法且非空时也按一行交付（与 BufferedReader.readLine 行为一致）
                if (buffer.size() > 0) {
                    if (buffer.size() > max) {
                        handleTooLong(buffer.size());
                    } else {
                        deliverLine(buffer.toByteArray(), buffer.size());
                    }
                }
                closeInternal(null, "CLIENT_CLOSED");
                return;
            }
            if (b == '\n') {
                byte[] data = buffer.toByteArray();
                buffer.reset();
                int len = data.length;
                if (len > 0 && data[len - 1] == '\r') {
                    len--; // 兼容 CRLF：行结束符 '\r\n' 不计入长度、不进入行内容
                }
                if (len == 0) {
                    continue; // 空行（"\n" 或 "\r\n"）：忽略，不刷新 lastActivityAt
                }
                deliverLine(data, len);
                continue;
            }
            if (buffer.size() == max + 1) {
                // 上一字节是超限暂存的单个 '\r'，本字节又不是 '\n' → 确认内容超过上限
                handleTooLong(buffer.size() + 1);
                return;
            }
            buffer.write(b);
            if (buffer.size() > max && b != '\r') {
                // 超过上限且不可能是 CRLF 的 '\r' 结尾
                handleTooLong(buffer.size());
                return;
            }
            // 若 buffer.size() == max + 1 且 b == '\r'：暂存，等待下一字节判定是否为 CRLF 的行结束符
        }
    }

    /** 超长行：写入关闭原因并用 KICKED|PROTOCOL_ERROR 走统一关闭。 */
    private void handleTooLong(int byteCount) {
        LOGGER.warning(() -> "连接 #" + id + " 单行长度超过上限 " + GameConfig.MAX_MESSAGE_BYTES
                + " 字节（已接收 " + byteCount + " 字节），发送 KICKED|PROTOCOL_ERROR 并关闭");
        closeInternal("PROTOCOL_ERROR", "PROTOCOL_ERROR");
    }

    /** 刷新 lastActivityAt 并回调上层 onLine（空行不会走到这里）。 */
    private void deliverLine(byte[] data, int len) {
        if (closing.get()) {
            return;
        }
        lastActivityAt = clock.getAsLong();
        String line = new String(data, 0, len, StandardCharsets.UTF_8);
        try {
            listener.onLine(this, line);
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "连接 #" + id + " 的 onLine 回调抛出异常（已忽略，连接保持）", e);
        }
    }

    // ==================== 写线程 ====================

    private void writerLoop() {
        try {
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 4096);
            while (true) {
                Message msg = sendQueue.take();
                writeFrame(out, msg);
            }
        } catch (InterruptedException e) {
            // close() 唤醒：排空队列中剩余消息（含 KICKED）并 flush，然后退出
            drainAndFlush();
        } catch (IOException e) {
            if (!closing.get()) {
                LOGGER.log(Level.FINE, "连接 #" + id + " 写出失败: " + e.getMessage());
            }
            closeInternal(null, "WRITE_FAILED");
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "连接 #" + id + " 写线程未预期异常", e);
            closeInternal(null, "WRITE_FAILED");
        } finally {
            // 写线程退出即代表关闭流程完成：关闭底层 socket，解除读线程阻塞
            forceCloseSocket();
            threadsDone.countDown();
        }
    }

    private void drainAndFlush() {
        try {
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 4096);
            Message msg;
            while ((msg = sendQueue.poll()) != null) {
                writeFrame(out, msg);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.FINE, "连接 #" + id + " 关闭前写出剩余消息失败: " + e.getMessage());
        }
    }

    /** 写出一帧：Message.encode() 已恰好以一个 '\n' 结尾，禁止再追加换行符。 */
    private void writeFrame(OutputStream out, Message msg) throws IOException {
        String encoded = msg.encode();
        out.write(encoded.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
