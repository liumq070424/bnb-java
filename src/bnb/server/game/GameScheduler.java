package bnb.server.game;

import bnb.common.GameConfig;
import bnb.server.net.ConnectionRegistry;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 对局与连接超时共享调度器（S-06，接口约定 §7.6）。
 *
 * <p>每个 {@code ServerMain} 只创建一个实例：
 * <ul>
 *   <li>单线程 {@code ScheduledExecutorService}（线程名 {@code game-scheduler}），按固定频率
 *       {@link GameConfig#TICK_MS}（20ms）调用 {@link #tick()}；</li>
 *   <li>所有房间的 {@link GameRoom} 共用本调度器：{@link #register(GameRoom)} / {@link #unregister(GameRoom)}；</li>
 *   <li>逐房间调用 {@link GameRoom#tick()}，单个房间抛出的 {@link RuntimeException} 只记录日志，不影响其他房间；</li>
 *   <li>每次调度同时调用 {@link ConnectionRegistry#checkTimeouts(long)}（S-01 的登录超时 / 心跳超时检查收口至此，
 *       替代原来的 {@code server-timeout-checker} 定时器）；{@code RETURN_TIMEOUT_MS} 结算返回超时留给 S-12；</li>
 *   <li>调度线程只做计算与消息入队（经 {@link RoundListener} 回调），不做阻塞 IO。</li>
 * </ul>
 *
 * <p>{@link #tick()} 可手动调用（测试无真实等待地推进所有房间）；{@link #start()} 启动真实定时线程。
 * 所有对局计时只由 {@link GameRoom} 按 tick 累计毫秒推导，不使用系统墙钟；仅连接超时检查使用注入的
 * {@code clock}（与 S-01 约定一致）。
 */
public final class GameScheduler {

    private static final Logger LOGGER = Logger.getLogger(GameScheduler.class.getName());

    /** 连接超时检查使用的毫秒时钟（可注入）。 */
    private final LongSupplier clock;

    /** 连接登记表（可为 null，仅纯对局调度测试时使用）。 */
    private final ConnectionRegistry registry;

    /** 当前注册的进行中对局（线程安全集合；迭代使用快照）。 */
    private final Set<GameRoom> rooms = ConcurrentHashMap.newKeySet();

    /** 登记在共享调度器上的延时任务（S-12 结算返回超时等；线程安全集合，由 tick 按注入时钟检查）。 */
    private final Set<ScheduledTimeout> timeouts = ConcurrentHashMap.newKeySet();

    /** 启动幂等保护。 */
    private final AtomicBoolean started = new AtomicBoolean(false);

    /** 停止幂等保护。 */
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private volatile ScheduledExecutorService executor;

    private volatile Thread schedulerThread;

    /**
     * @param clock    连接超时检查时钟（不能为 null）
     * @param registry 连接登记表（可为 null）
     */
    public GameScheduler(LongSupplier clock, ConnectionRegistry registry) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.registry = registry;
    }

    /** 仅调度房间、不做连接超时检查（测试用）。 */
    public GameScheduler(LongSupplier clock) {
        this(clock, null);
    }

    /** 使用系统时钟、不做连接超时检查（仅测试/手动 tick 使用）。 */
    public GameScheduler() {
        this(System::currentTimeMillis, null);
    }

    /**
     * 启动单线程调度器，按 {@link GameConfig#TICK_MS} 固定频率运行；重复调用为空操作。
     */
    public void start() {
        if (stopped.get()) {
            throw new IllegalStateException("调度器已停止");
        }
        if (!started.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "game-scheduler");
            t.setDaemon(true);
            schedulerThread = t;
            return t;
        });
        executor = ex;
        ex.scheduleAtFixedRate(this::tickSafely,
                GameConfig.TICK_MS, GameConfig.TICK_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * 停止调度器（幂等）：取消后续调度、等待调度线程退出，并取消所有已注册对局。
     */
    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService ex = executor;
        if (ex != null) {
            ex.shutdownNow();
            if (Thread.currentThread() != schedulerThread) {
                try {
                    ex.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        for (GameRoom room : rooms.toArray(new GameRoom[0])) {
            room.cancel();
        }
        rooms.clear();
        for (ScheduledTimeout timeout : timeouts) {
            timeout.cancelled.set(true);
        }
        timeouts.clear();
    }

    /** 调度器是否处于运行状态。 */
    public boolean isRunning() {
        return started.get() && !stopped.get();
    }

    /**
     * 注册一个进行中对局；之后每次调度都会调用其 {@link GameRoom#tick()}。
     *
     * @param room 对局实例
     */
    public void register(GameRoom room) {
        Objects.requireNonNull(room, "room");
        if (stopped.get()) {
            room.cancel();
            return;
        }
        if (room.isFinished()) {
            return;
        }
        rooms.add(room);
        room.attachScheduler(this);
    }

    /**
     * 注销对局（不取消对局本身，仅停止后续调度）。
     *
     * @param room 对局实例
     */
    public void unregister(GameRoom room) {
        if (room != null) {
            rooms.remove(room);
        }
    }

    /** 当前已注册（未结束/未取消）的对局数量。 */
    public int activeRoomCount() {
        return rooms.size();
    }

    // ==================== 共享延时任务（S-12 结算返回超时等） ====================

    /**
     * 延时任务句柄：用于取消由 {@link #scheduleTimeout(Runnable, long)} 登记的任务。
     */
    public final class TimeoutHandle {

        private final ScheduledTimeout timeout;

        private TimeoutHandle(ScheduledTimeout timeout) {
            this.timeout = timeout;
        }

        /** 取消任务（幂等）；取消后不会再执行。 */
        public void cancel() {
            timeout.cancelled.set(true);
            timeouts.remove(timeout);
        }

        /** 任务是否已取消或已执行完毕（测试/观测用）。 */
        public boolean isCancelled() {
            return timeout.cancelled.get();
        }
    }

    /**
     * 在共享调度器上登记一个一次性延时任务（不创建新线程）：到期时刻由注入的 {@code clock} 计算，
     * 在后续 {@link #tick()}（真实模式每 20ms 一次）检测到 {@code now >= deadline} 时执行。
     *
     * @param task    到期执行的任务（不能为 null）
     * @param delayMs 延时毫秒（负数按 0 处理）
     * @return 任务句柄（可调用 {@link TimeoutHandle#cancel()} 取消）
     */
    public TimeoutHandle scheduleTimeout(Runnable task, long delayMs) {
        Objects.requireNonNull(task, "task");
        ScheduledTimeout timeout = new ScheduledTimeout(task, clock.getAsLong() + Math.max(0L, delayMs));
        if (stopped.get()) {
            timeout.cancelled.set(true);
            return new TimeoutHandle(timeout);
        }
        timeouts.add(timeout);
        return new TimeoutHandle(timeout);
    }

    /** 当前尚未触发且未取消的延时任务数（测试观测）。 */
    public int pendingTimeoutCount() {
        return timeouts.size();
    }

    /** 处理到期的延时任务（在调度线程中调用；单个任务异常隔离）。 */
    private void runDueTimeouts() {
        if (timeouts.isEmpty()) {
            return;
        }
        long now = clock.getAsLong();
        for (ScheduledTimeout timeout : timeouts.toArray(new ScheduledTimeout[0])) {
            if (timeout.cancelled.get()) {
                timeouts.remove(timeout);
                continue;
            }
            if (now >= timeout.deadlineAt && timeouts.remove(timeout) && !timeout.cancelled.get()) {
                timeout.cancelled.set(true);
                try {
                    timeout.task.run();
                } catch (Throwable t) {
                    LOGGER.log(Level.WARNING, "共享调度器延时任务异常（已隔离）", t);
                }
            }
        }
    }

    /** 延时任务条目。 */
    private static final class ScheduledTimeout {
        final Runnable task;
        final long deadlineAt;
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        ScheduledTimeout(Runnable task, long deadlineAt) {
            this.task = task;
            this.deadlineAt = deadlineAt;
        }
    }

    /**
     * 执行一次调度：按注册顺序依次调用各房间 {@link GameRoom#tick()}（单房间异常隔离），
     * 然后若配置了连接登记表，则用 {@code clock} 调用 {@link ConnectionRegistry#checkTimeouts(long)}。
     *
     * <p>可由定时线程调用，也可由测试手动调用以无真实等待地推进。
     */
    public void tick() {
        for (GameRoom room : rooms.toArray(new GameRoom[0])) {
            if (!rooms.contains(room)) {
                continue;
            }
            try {
                room.tick();
            } catch (RuntimeException e) {
                LOGGER.log(Level.WARNING, "对局 tick 异常（已隔离，不影响其他房间）：seed=" + room.getSeed(), e);
            }
            if (room.isFinished()) {
                rooms.remove(room);
            }
        }
        runDueTimeouts();
        checkConnectionTimeouts();
    }

    /** 定时线程入口：兜底捕获异常，避免周期任务被取消。 */
    private void tickSafely() {
        try {
            tick();
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "对局调度 tick 异常（已忽略，下次继续）", t);
        }
    }

    /** 周期检查连接登录超时与心跳超时（S-01 收口）。 */
    private void checkConnectionTimeouts() {
        if (registry == null) {
            return;
        }
        try {
            registry.checkTimeouts(clock.getAsLong());
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "连接超时检查异常（已忽略，下次继续）", t);
        }
    }
}
