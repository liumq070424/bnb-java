package bnb.server.net;

import bnb.common.GameConfig;

import java.net.Socket;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 服务端已建立连接的登记表与超时检查（S-01，接口约定 §7.2、§7.6、§13 v3.1）。
 *
 * <p>职责：
 * <ul>
 *   <li>{@link #register(Socket, ConnectionListener)}：为已接受的 socket 分配连接编号（从 1 自增）、登记并启动
 *       {@link ClientConnection} 的读/写线程；连接断开时自动从登记表移除后再回调上层的
 *       {@link ConnectionListener#onDisconnected(ClientConnection)}；</li>
 *   <li>{@link #checkTimeouts(long now)} / {@link #checkTimeouts()}：连接超时检查（S-01 阶段由 {@code ServerMain}
 *       的最小调度器周期调用；S-06 的 {@code GameScheduler} 实现后直接复用该方法）：
 *       <ul>
 *         <li>未登录连接：自建立时刻起超过 {@link GameConfig#LOGIN_TIMEOUT_MS} → <b>直接关闭，不发送 KICKED</b>；
 *             未登录期间收到任何消息只刷新 {@code lastActivityAt}，不会延长登录时限；</li>
 *         <li>已登录连接（{@link ClientConnection#isLoggedIn()}，即已绑定 {@code Session}）：自最近一次非空报文起超过
 *             {@link GameConfig#HEARTBEAT_TIMEOUT_MS} → 发送 {@code KICKED|HEARTBEAT_TIMEOUT} 后关闭。</li>
 *       </ul></li>
 *   <li>{@link #closeAll(String)} / {@link #awaitAllClosed(long)} / {@link #forceCloseAll()}：关闭钩子与测试使用。</li>
 * </ul>
 *
 * <p>线程安全：连接集合使用并发集合，{@code register / checkTimeouts / closeAll} 均可从任意线程调用。
 */
public final class ConnectionRegistry {

    private static final Logger LOGGER = Logger.getLogger(ConnectionRegistry.class.getName());

    /** 已登记的连接（断开时由注册表包装的监听器在读线程中移除）。 */
    private final Set<ClientConnection> connections = ConcurrentHashMap.newKeySet();

    /** 连接编号生成器（从 1 开始自增）。 */
    private final AtomicLong idGenerator = new AtomicLong(1);

    /** 毫秒时钟（可注入，默认 {@code System::currentTimeMillis}）。 */
    private final LongSupplier clock;

    /** 使用系统时钟的注册表。 */
    public ConnectionRegistry() {
        this(System::currentTimeMillis);
    }

    /**
     * 使用可注入时钟的注册表（测试可注入假时钟）。
     *
     * @param clock 毫秒时钟，不能为 null
     */
    public ConnectionRegistry(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 登记并启动一个新连接。
     *
     * @param socket   已接受的客户端 socket
     * @param listener 上层的连接监听器（onLine / onDisconnected）
     * @return 已启动的连接对象
     */
    public ClientConnection register(Socket socket, ConnectionListener listener) {
        Objects.requireNonNull(socket, "socket");
        Objects.requireNonNull(listener, "listener");
        long id = idGenerator.getAndIncrement();
        // 包装监听器：连接断开时先清理登记表，再回调上层；上层回调异常不影响清理
        ConnectionListener wrapper = new ConnectionListener() {
            @Override
            public void onLine(ClientConnection conn, String rawLine) {
                listener.onLine(conn, rawLine);
            }

            @Override
            public void onDisconnected(ClientConnection conn) {
                connections.remove(conn);
                try {
                    listener.onDisconnected(conn);
                } catch (RuntimeException e) {
                    LOGGER.log(Level.WARNING, "连接 #" + conn.getId() + " 的 onDisconnected 上层回调抛出异常（已忽略）", e);
                }
            }
        };
        ClientConnection conn = new ClientConnection(id, socket, wrapper, clock);
        connections.add(conn);
        conn.start();
        return conn;
    }

    /** 当前仍在登记表中的连接数量（含正在关闭尚未完成断线回调的连接）。 */
    public int size() {
        return connections.size();
    }

    /** 当前登记表的快照（不可变列表）。 */
    public List<ClientConnection> snapshot() {
        return List.copyOf(connections);
    }

    /** 使用注册表内置时钟执行一次超时检查，返回本次因超时触发关闭的连接数。 */
    public int checkTimeouts() {
        return checkTimeouts(clock.getAsLong());
    }

    /**
     * 以给定时刻（毫秒）执行一次超时检查（不依赖真实等待，便于测试与调度器复用）。
     *
     * @param now 当前时刻（毫秒，与注入时钟同一时间基准）
     * @return 本次因超时触发关闭的连接数（已处于关闭流程的连接不重复计数）
     */
    public int checkTimeouts(long now) {
        int closedCount = 0;
        for (ClientConnection conn : connections) {
            if (conn.isClosed()) {
                continue;
            }
            if (!conn.isLoggedIn()) {
                if (now - conn.getCreatedAt() >= GameConfig.LOGIN_TIMEOUT_MS) {
                    LOGGER.info(() -> "连接 #" + conn.getId() + " 在 " + GameConfig.LOGIN_TIMEOUT_MS
                            + "ms 内未完成登录，直接关闭（不发送 KICKED）");
                    conn.closeWithLogReason(null, "LOGIN_TIMEOUT");
                    closedCount++;
                }
            } else {
                if (now - conn.getLastActivityAt() >= GameConfig.HEARTBEAT_TIMEOUT_MS) {
                    LOGGER.info(() -> "连接 #" + conn.getId() + " 心跳超时（" + GameConfig.HEARTBEAT_TIMEOUT_MS
                            + "ms 未收到非空报文），发送 KICKED|HEARTBEAT_TIMEOUT 并关闭");
                    conn.close("HEARTBEAT_TIMEOUT");
                    closedCount++;
                }
            }
        }
        return closedCount;
    }

    /**
     * 以同一原因关闭全部连接（关闭钩子传入 {@code "SERVER_SHUTDOWN"}：向所有连接发送 KICKED 后优雅关闭）。
     *
     * @param kickReason 踢出原因；为 null 表示直接关闭不发送 KICKED
     */
    public void closeAll(String kickReason) {
        for (ClientConnection conn : snapshot()) {
            conn.close(kickReason);
        }
    }

    /**
     * 等待当前登记的全部连接完成关闭（读线程与写线程都结束）。
     *
     * @param timeoutMs 总超时毫秒数
     * @return 全部在超时前结束返回 true；否则 false（调用方可再调用 {@link #forceCloseAll()} 兜底）
     */
    public boolean awaitAllClosed(long timeoutMs) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
        for (ClientConnection conn : snapshot()) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (!conn.awaitClosed(Math.max(0L, remainingMs))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 强制关闭当前登记的全部连接的底层 socket（仅在优雅关闭超时后作为兜底使用）。
     */
    public void forceCloseAll() {
        for (ClientConnection conn : snapshot()) {
            conn.forceCloseSocket();
        }
    }
}
