package bnb.server.game;

import bnb.common.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * S-06 {@link GameScheduler} 测试：多房间共享、单房间异常隔离、取消后不再广播、真实定时器下的多房间周期/间隔。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.GameSchedulerTest}。
 * 手动调用 {@link GameScheduler#tick()} 推进的用例不依赖真实等待；真实调度器用例只等待若干个快照（约几百毫秒），
 * 不等待 180 秒回合超时。
 */
public final class GameSchedulerTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameSchedulerTest() {
    }

    public static void main(String[] args) throws Exception {
        testSharedSchedulerManualTickMultipleRooms();
        testSingleRoomExceptionIsolation();
        testCancelUnregistersAndStopsBroadcast();
        testSharedTimeoutUsesInjectedClockAndTick();
        testRealSchedulerMultipleRoomsCadenceAndInterval();

        System.out.println("========================================");
        System.out.println("GameSchedulerTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 多个房间共用同一调度器：一次 tick 同步推进所有房间，注销只影响目标房间。 */
    private static void testSharedSchedulerManualTickMultipleRooms() {
        GameScheduler scheduler = new GameScheduler(() -> 0L);
        RecordingListener l1 = new RecordingListener();
        RecordingListener l2 = new RecordingListener();
        GameRoom r1 = new GameRoom(List.of(new Member(1, "a"), new Member(2, "b")), 11L, l1);
        GameRoom r2 = new GameRoom(List.of(new Member(3, "c"), new Member(4, "d")), 22L, l2);
        scheduler.register(r1);
        scheduler.register(r2);
        assertEquals("注册 2 个房间", 2, scheduler.activeRoomCount());

        scheduler.tick();
        assertEquals("共享调度第 1 tick：r1 tickCounter=1", 1, r1.getTickCounter());
        assertEquals("共享调度第 1 tick：r2 tickCounter=1", 1, r2.getTickCounter());
        assertEquals("第 1 tick 均无快照（r1）", 0, l1.messages.size());
        assertEquals("第 1 tick 均无快照（r2）", 0, l2.messages.size());

        scheduler.tick();
        assertEquals("共享调度第 2 tick：r1 快照 tick=1", "1", l1.messages.get(0).getField(0));
        assertEquals("共享调度第 2 tick：r2 快照 tick=1", "1", l2.messages.get(0).getField(0));
        assertEquals("两房间各自独立地图（seed 11）",
                GameMap.createDefault(11L).encode(), l1.messages.get(0).getField(3));
        assertEquals("两房间各自独立地图（seed 22）",
                GameMap.createDefault(22L).encode(), l2.messages.get(0).getField(3));

        scheduler.unregister(r1);
        assertEquals("注销 r1 后活动房间 1", 1, scheduler.activeRoomCount());
        scheduler.tick();
        assertEquals("注销后 r1 不再推进", 2, r1.getTickCounter());
        assertEquals("注销后 r1 不再广播", 1, l1.messages.size());
        assertEquals("注销后 r2 继续推进", 3, r2.getTickCounter());
        assertEquals("注销后 r2 第 3 tick 无快照", 1, l2.messages.size());
        scheduler.tick();
        assertEquals("r2 第 4 tick 广播第 2 个快照", 2, l2.messages.size());
        assertEquals("r2 第 2 个快照 tick=2", "2", l2.messages.get(1).getField(0));
    }

    /** 单个房间 tick 抛 RuntimeException 只记录日志，不影响其他房间继续 tick/广播。 */
    private static void testSingleRoomExceptionIsolation() {
        GameScheduler scheduler = new GameScheduler(() -> 0L);
        GameRoom bad = new ThrowingRoom();
        RecordingListener goodListener = new RecordingListener();
        GameRoom good = new GameRoom(List.of(new Member(1, "a"), new Member(2, "b")), 33L, goodListener);
        scheduler.register(bad);
        scheduler.register(good);

        scheduler.tick();
        scheduler.tick();
        assertEquals("异常房间不阻止同 tick 其他房间推进", 2, good.getTickCounter());
        assertEquals("正常房间在异常隔离下仍广播快照", 1, goodListener.messages.size());
        assertEquals("正常房间快照 tick=1", "1", goodListener.messages.get(0).getField(0));
        assertEquals("异常房间自身状态未推进", 0, bad.getTickCounter());
        assertEquals("异常隔离后调度器仍保留两个活动房间", 2, scheduler.activeRoomCount());
        scheduler.tick();
        assertEquals("后续 tick 正常房间继续推进", 3, good.getTickCounter());
    }

    /** cancel 后立即从调度器注销且不再广播任何快照。 */
    private static void testCancelUnregistersAndStopsBroadcast() {
        GameScheduler scheduler = new GameScheduler(() -> 0L);
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "a"), new Member(2, "b")), 44L, listener);
        scheduler.register(room);
        scheduler.tick();
        scheduler.tick();
        assertEquals("取消前广播 1 个快照", 1, listener.messages.size());
        assertEquals("取消前活动房间 1", 1, scheduler.activeRoomCount());

        room.cancel();
        assertEquals("cancel 后立即从调度器注销", 0, scheduler.activeRoomCount());
        for (int i = 0; i < 30; i++) {
            scheduler.tick();
        }
        assertEquals("取消后调度器不再产生该房间快照", 1, listener.messages.size());
        assertEquals("取消后 tickCounter 停止", 2, room.getTickCounter());
    }

    /** S-12 共享延时任务：按注入时钟在 tick 中到期执行、一次性、可取消、stop 清理。 */
    private static void testSharedTimeoutUsesInjectedClockAndTick() {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1000L);
        GameScheduler scheduler = new GameScheduler(now::get);
        java.util.concurrent.atomic.AtomicInteger ran = new java.util.concurrent.atomic.AtomicInteger();
        GameScheduler.TimeoutHandle handle = scheduler.scheduleTimeout(ran::incrementAndGet, 15000L);
        assertEquals("登记后待处理延时任务 1 个", 1, scheduler.pendingTimeoutCount());
        scheduler.tick();
        assertEquals("未到时刻不执行", 0, ran.get());
        now.addAndGet(14999L);
        scheduler.tick();
        assertEquals("差 1ms 不执行", 0, ran.get());
        now.addAndGet(1L);
        scheduler.tick();
        assertEquals("到期在 tick 中执行一次", 1, ran.get());
        scheduler.tick();
        assertEquals("一次性任务不重复执行", 1, ran.get());
        check("执行后句柄标记已结束", handle.isCancelled(), "");
        assertEquals("执行后无待处理任务", 0, scheduler.pendingTimeoutCount());

        GameScheduler.TimeoutHandle cancelled = scheduler.scheduleTimeout(() -> ran.incrementAndGet(), 10L);
        cancelled.cancel();
        now.addAndGet(100L);
        scheduler.tick();
        assertEquals("取消后的任务不执行", 1, ran.get());
        check("取消后句柄 isCancelled", cancelled.isCancelled(), "");

        scheduler.scheduleTimeout(() -> ran.incrementAndGet(), 10L);
        scheduler.stop();
        assertEquals("stop 清理待处理延时任务", 0, scheduler.pendingTimeoutCount());
        now.addAndGet(100L);
        scheduler.tick();
        assertEquals("stop 后不再执行", 1, ran.get());
    }

    /** 真实单线程定时器：两个房间共用调度器，周期约 40ms 广播快照、tick 严格递增且相互独立。 */
    private static void testRealSchedulerMultipleRoomsCadenceAndInterval() throws Exception {
        GameScheduler scheduler = new GameScheduler(() -> 0L);
        TimedListener l1 = new TimedListener();
        TimedListener l2 = new TimedListener();
        GameRoom r1 = new GameRoom(List.of(new Member(1, "a"), new Member(2, "b")), 55L, l1);
        GameRoom r2 = new GameRoom(List.of(new Member(3, "c"), new Member(4, "d")), 66L, l2);
        scheduler.register(r1);
        scheduler.register(r2);
        scheduler.start();
        try {
            boolean got = waitUntil(() -> l1.size() >= 8 && l2.size() >= 8, 4000);
            check("真实调度器下两个房间均收到至少 8 个快照", got,
                    "l1=" + l1.size() + " l2=" + l2.size());
            if (!got) {
                return;
            }
            verifyFirstSnapshots("房间1", l1);
            verifyFirstSnapshots("房间2", l2);

            double avg1 = averageIntervalMs(l1);
            double avg2 = averageIntervalMs(l2);
            check("房间1 快照平均间隔约 40ms（实际 " + String.format("%.2f", avg1) + "ms）",
                    avg1 >= 30.0 && avg1 <= 55.0, "avg=" + avg1);
            check("房间2 快照平均间隔约 40ms（实际 " + String.format("%.2f", avg2) + "ms）",
                    avg2 >= 30.0 && avg2 <= 55.0, "avg=" + avg2);
            check("两个房间由同一调度器并行推进（快照数量接近）",
                    Math.abs(l1.size() - l2.size()) <= 1, "l1=" + l1.size() + " l2=" + l2.size());
        } finally {
            scheduler.stop();
        }
        assertEquals("stop 后活动房间清空", 0, scheduler.activeRoomCount());
        check("stop 后房间被取消", r1.isCancelled() && r2.isCancelled(), "");
        check("stop 后调度器不再运行", !scheduler.isRunning(), "");
    }

    private static void verifyFirstSnapshots(String label, TimedListener listener) {
        List<Message> snapshot;
        synchronized (listener) {
            snapshot = new ArrayList<>(listener.messages);
        }
        for (int k = 0; k < 8; k++) {
            Message m = snapshot.get(k);
            assertEquals(label + " 第 " + (k + 1) + " 个快照 tick=" + (k + 1),
                    String.valueOf(k + 1), m.getField(0));
            assertEquals(label + " 第 " + (k + 1) + " 个快照 phase=0", "0", m.getField(1));
            assertEquals(label + " 第 " + (k + 1) + " 个快照 remain=" + (3000 - 40 * (k + 1)),
                    String.valueOf(3000 - 40 * (k + 1)), m.getField(2));
            assertEquals(label + " 第 " + (k + 1) + " 个快照 map 长度 195", 195, m.getField(3).length());
        }
    }

    private static double averageIntervalMs(TimedListener listener) {
        List<Long> times;
        synchronized (listener) {
            times = new ArrayList<>(listener.times);
        }
        int n = Math.min(times.size(), 8);
        return (times.get(n - 1) - times.get(0)) / 1_000_000.0 / (n - 1);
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

    // ---------------- 辅助类 ----------------

    private static final class RecordingListener implements RoundListener {
        final List<Message> messages = new ArrayList<>();

        @Override
        public void broadcast(Message message) {
            messages.add(message);
        }
    }

    private static final class TimedListener implements RoundListener {
        final List<Message> messages = new ArrayList<>();
        final List<Long> times = new ArrayList<>();

        @Override
        public synchronized void broadcast(Message message) {
            times.add(System.nanoTime());
            messages.add(message);
        }

        synchronized int size() {
            return messages.size();
        }
    }

    /** 测试用异常房间：tick 必抛 RuntimeException。 */
    private static final class ThrowingRoom extends GameRoom {
        ThrowingRoom() {
            super(List.of(new Member(1, "x"), new Member(2, "y")), 1L, msg -> {
            });
        }

        @Override
        public void tick() {
            throw new IllegalStateException("测试注入的房间 tick 异常");
        }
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
