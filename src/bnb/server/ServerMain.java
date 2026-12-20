package bnb.server;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.net.ClientConnection;
import bnb.server.net.ConnectionListener;
import bnb.server.net.ConnectionRegistry;

import java.io.IOException;
import java.io.PrintStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * 服务端入口（S-01，接口约定 §7.1）：监听 TCP 端口、接受连接、启动最小超时检查调度、优雅关闭。
 *
 * <p>本类只负责连接层（S-01）：
 * <ul>
 *   <li>参数：{@code args[0]} 可选端口，默认 {@link GameConfig#DEFAULT_PORT}；参数非法、端口被占用时向 stderr
 *       输出可读错误并以退出码 1 退出（{@link #main(String[])}）；</li>
 *   <li>接受连接后交由 {@link ConnectionRegistry#register(Socket, ConnectionListener)} 启动收发线程；</li>
 *   <li><b>最小超时调度</b>：单线程调度器 {@code server-timeout-checker}，每 1000ms 调用
 *       {@link ConnectionRegistry#checkTimeouts(long)}（登录超时 / 心跳超时）。它不是对局调度器：
 *       对局 tick（{@code TICK_MS}）与结算返回超时由 S-06 的 {@code GameScheduler} 实现并复用
 *       {@code ConnectionRegistry.checkTimeouts(now)}；</li>
 *   <li>关闭（关闭钩子或 {@link #stop()}）：停止接受新连接 → 停止超时调度 → 向全部连接发送
 *       {@code KICKED|SERVER_SHUTDOWN} 并等待写线程尽量发出 → 超时兜底强制关闭 → 结束。</li>
 * </ul>
 *
 * <p><b>消息处理</b>：S-02（登录）与 S-05（消息路由）尚未实现，默认监听器只做两件事：
 * 应答 {@code PING}（回显 {@code PONG}）与记录其他消息类型；<b>不会</b>将会话标记为已登录
 * （{@link ClientConnection#markLoggedIn()} 留给 S-02 的登录处理器调用，测试可注入）。
 */
public final class ServerMain {

    private static final Logger LOGGER = Logger.getLogger(ServerMain.class.getName());

    /**
     * S-01 最小超时检查调度周期（毫秒）。仅驱动 {@link ConnectionRegistry#checkTimeouts(long)}，
     * 不承担对局 tick；S-06 实现后由 {@code GameScheduler} 复用同一检查方法。
     */
    static final long TIMEOUT_CHECK_INTERVAL_MS = 1000L;

    /** 关闭时等待连接写线程发出剩余消息（含 KICKED|SERVER_SHUTDOWN）的最长时间（毫秒）。 */
    static final long SHUTDOWN_FLUSH_TIMEOUT_MS = 3000L;

    /** 期望监听端口（构造时传入；0 表示由系统分配临时端口，仅测试/内部使用）。 */
    private final int requestedPort;

    /** 上层连接监听器（默认是最小占位监听器；测试可注入）。 */
    private final ConnectionListener listener;

    /** 毫秒时钟（可注入，默认系统时钟）。 */
    private final LongSupplier clock;

    /** stop() 执行完毕（含连接关闭）后归零。 */
    private final CountDownLatch terminated = new CountDownLatch(1);

    /** stop() 幂等保护。 */
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private volatile boolean running;

    private volatile ServerSocket serverSocket;

    private volatile ConnectionRegistry registry;

    private volatile ScheduledExecutorService timeoutScheduler;

    private volatile Thread acceptThread;

    /**
     * 使用指定端口、默认最小监听器与系统时钟创建服务端（不启动，需调用 {@link #start()}）。
     *
     * @param port 监听端口（0–65535；0 表示系统分配临时端口）
     */
    public ServerMain(int port) {
        this(port, defaultListener(), System::currentTimeMillis);
    }

    /**
     * 使用指定端口、自定义监听器与可注入时钟创建服务端（供测试注入与后续 S-05 接线）。
     *
     * @param port     监听端口（0–65535；0 表示系统分配临时端口）
     * @param listener 连接监听器
     * @param clock    毫秒时钟
     */
    public ServerMain(int port, ConnectionListener listener, LongSupplier clock) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("端口超出范围（0–65535）：" + port);
        }
        this.requestedPort = port;
        this.listener = Objects.requireNonNull(listener, "listener");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    // ==================== 启动入口 ====================

    public static void main(String[] args) {
        int exitCode = run(args, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    /**
     * 运行服务端（可测试入口）：解析参数 → 绑定端口 → 注册关闭钩子 → 阻塞直到服务端停止。
     *
     * @param args 命令行参数（{@code args[0]} 可选端口）
     * @param out  标准输出（启动/停止提示）
     * @param err  错误输出（参数非法、端口绑定失败）
     * @return 0 表示正常停止；1 表示参数非法或端口绑定失败
     */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        int port;
        try {
            port = parsePort(args);
        } catch (IllegalArgumentException e) {
            err.println("[错误] 端口参数非法：" + e.getMessage());
            err.println("用法：java -Dfile.encoding=UTF-8 -cp out bnb.server.ServerMain [port]（默认 "
                    + GameConfig.DEFAULT_PORT + "）");
            err.flush();
            return 1;
        }
        ServerMain server = new ServerMain(port);
        try {
            server.start();
        } catch (IOException e) {
            String reason = e instanceof BindException
                    ? "端口 " + port + " 已被占用或不可用"
                    : String.valueOf(e.getMessage());
            err.println("[错误] 无法监听端口 " + port + "：" + reason);
            err.flush();
            return 1;
        }
        Thread hook = new Thread(server::stop, "server-shutdown-hook");
        Runtime.getRuntime().addShutdownHook(hook);
        out.println("服务端已启动，监听端口: " + server.getPort());
        out.flush();
        server.awaitTermination();
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
            // JVM 正在关闭（关闭钩子触发了 stop），无需移除
        }
        out.println("服务端已停止");
        out.flush();
        return 0;
    }

    /**
     * 解析命令行端口参数（简单静态工具）。
     *
     * @param args 命令行参数；空数组或 null 返回默认端口
     * @return 端口号（1–65535）
     * @throws IllegalArgumentException 参数个数超过 1、为空、非数字或超出范围
     */
    public static int parsePort(String[] args) {
        if (args == null || args.length == 0) {
            return GameConfig.DEFAULT_PORT;
        }
        if (args.length > 1) {
            throw new IllegalArgumentException("参数过多，仅接受一个端口参数（实际 " + args.length + " 个）");
        }
        String raw = args[0];
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("端口参数不能为空");
        }
        int port;
        try {
            port = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("端口必须是 1–65535 的整数：\"" + raw + "\"");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("端口超出范围（1–65535）：" + port);
        }
        return port;
    }

    // ==================== 生命周期 ====================

    /**
     * 绑定端口并开始接受连接（不阻塞）。
     *
     * @throws IOException 端口被占用或其他绑定错误
     * @throws IllegalStateException 已经启动过
     */
    public synchronized void start() throws IOException {
        if (running || serverSocket != null) {
            throw new IllegalStateException("服务端已启动");
        }
        ConnectionRegistry newRegistry = new ConnectionRegistry(clock);
        ServerSocket ss = new ServerSocket();
        try {
            // 不设置 SO_REUSEADDR：保证端口已被占用时能可靠地抛出 BindException（Windows 下该选项会允许重复绑定）
            ss.bind(new InetSocketAddress(requestedPort));
        } catch (IOException e) {
            try {
                ss.close();
            } catch (IOException ignored) {
                // 忽略
            }
            throw e;
        }
        this.registry = newRegistry;
        this.serverSocket = ss;
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "server-timeout-checker");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(this::runTimeoutCheckSafely,
                TIMEOUT_CHECK_INTERVAL_MS, TIMEOUT_CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS);
        this.timeoutScheduler = scheduler;
        this.running = true;
        Thread accept = new Thread(this::acceptLoop, "server-accept");
        accept.setDaemon(true);
        this.acceptThread = accept;
        accept.start();
        LOGGER.info(() -> "服务端启动，监听端口 " + getPort());
    }

    /** 返回实际监听端口（启动后为真实端口；启动前为期望端口）。 */
    public int getPort() {
        ServerSocket ss = serverSocket;
        return ss == null ? requestedPort : ss.getLocalPort();
    }

    /** 返回连接登记表（未启动时为 null；测试与后续模块使用）。 */
    public ConnectionRegistry getRegistry() {
        return registry;
    }

    /**
     * 优雅关闭（幂等，可由关闭钩子或测试调用）：停止接受新连接 → 停止超时调度 → 向全部连接发送
     * {@code KICKED|SERVER_SHUTDOWN} 并等待写线程尽量发出 → 超时兜底强制关闭 → 唤醒 {@link #awaitTermination()}。
     */
    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        running = false;
        ServerSocket ss = serverSocket;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
                // 忽略
            }
        }
        ScheduledExecutorService scheduler = timeoutScheduler;
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        ConnectionRegistry reg = registry;
        if (reg != null) {
            reg.closeAll("SERVER_SHUTDOWN");
            boolean flushed = reg.awaitAllClosed(SHUTDOWN_FLUSH_TIMEOUT_MS);
            if (!flushed) {
                LOGGER.warning("部分连接未能在 " + SHUTDOWN_FLUSH_TIMEOUT_MS + "ms 内完成关闭，强制关闭 socket");
                reg.forceCloseAll();
                reg.awaitAllClosed(500L);
            }
        }
        Thread accept = acceptThread;
        if (accept != null && accept != Thread.currentThread()) {
            try {
                accept.join(1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        terminated.countDown();
        LOGGER.info("服务端已停止");
    }

    /** 阻塞直到服务端通过 {@link #stop()} 完成关闭。 */
    public void awaitTermination() {
        try {
            terminated.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ==================== 内部实现 ====================

    private void acceptLoop() {
        ServerSocket ss = serverSocket;
        while (running) {
            try {
                Socket socket = ss.accept();
                if (!running) {
                    closeQuietly(socket);
                    break;
                }
                socket.setTcpNoDelay(true);
                ClientConnection conn = registry.register(socket, listener);
                LOGGER.info(() -> "接受连接 #" + conn.getId() + " 来自 " + conn.getRemoteAddress());
                if (!running) {
                    // 与 stop() 竞争：stop 已开始关闭流程，立即关闭这个刚登记的连接
                    conn.close("SERVER_SHUTDOWN");
                }
            } catch (SocketException e) {
                if (running) {
                    LOGGER.warning("接受连接失败（SocketException）：" + e.getMessage());
                }
                // serverSocket 被关闭（正常停止）→ running 已为 false，循环退出
            } catch (IOException e) {
                if (running) {
                    LOGGER.warning("接受连接失败：" + e.getMessage());
                }
            }
        }
    }

    private void runTimeoutCheckSafely() {
        try {
            ConnectionRegistry reg = registry;
            if (reg != null) {
                reg.checkTimeouts(clock.getAsLong());
            }
        } catch (Throwable t) {
            LOGGER.warning("超时检查异常（已忽略，下次继续）：" + t);
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 忽略
        }
    }

    /**
     * S-01 默认的最小连接监听器（占位）：
     * 解码文本并应答 PING（回显 PONG），其他类型只记录日志。
     * 不实现登录校验、会话分配、房间与对局路由（由 S-02、S-04、S-05、S-06 等实现，届时由 MessageRouter 替换）。
     */
    private static ConnectionListener defaultListener() {
        return new ConnectionListener() {
            @Override
            public void onLine(ClientConnection conn, String rawLine) {
                Message.DecodeResult result = Message.decode(rawLine);
                if (!result.success()) {
                    // 解码失败已由 Message.decode 写入 WARNING 日志；S-05 路由实现后将改为回 ERROR|400||...
                    return;
                }
                Message msg = result.message();
                if (msg.getType() == MessageType.PING && msg.getFieldCount() >= 1) {
                    conn.send(new Message(MessageType.PONG, msg.getField(0)));
                } else {
                    LOGGER.info(() -> "连接 #" + conn.getId() + " 消息 " + msg.getType()
                            + " 暂未处理（S-01 仅提供连接层，登录/大厅/对局由后续任务实现）");
                }
            }

            @Override
            public void onDisconnected(ClientConnection conn) {
                LOGGER.info(() -> "连接 #" + conn.getId() + " 已断开（" + conn.getRemoteAddress()
                        + "，原因 " + conn.getCloseReason() + "）");
            }
        };
    }
}
