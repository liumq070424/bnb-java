package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.common.PlayerState;

import java.util.ArrayList;
import java.util.List;

/**
 * S-06 {@link GameRoom} 主循环骨架与 STATE 快照测试（手动 tick 推进，不真实等待）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.GameRoomTest}。
 * 覆盖：初始阶段/初值/出生点/种子地图、首快照（COUNTDOWN 第 2 tick，tick=1, phase=0, remain=2960）、
 * 每 2 tick 快照与 tick 递增、STATE 字段顺序与空字段、pl 按 id 升序、COUNTDOWN 3 秒同 tick 切入 PLAYING、
 * PLAYING 快照 40ms 间隔、倒计时输入丢弃/PLAYING 输入消费、取消后不再广播、PLAYING 超时停表不再快照。
 */
public final class GameRoomTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameRoomTest() {
    }

    public static void main(String[] args) {
        testInitialStatePlayersAndMap();
        testFirstSnapshotAndFieldFormat();
        testCountdownTransitionAndSnapshotCadence();
        testInputDiscardAndConsume();
        testCancelStopsAllBroadcasts();
        testPlayingTimeoutEmitsTimeoutGameOver();

        System.out.println("========================================");
        System.out.println("GameRoomTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 初始阶段/玩家初值/出生点/地图种子/朝向。 */
    private static void testInitialStatePlayersAndMap() {
        RecordingListener listener = new RecordingListener();
        // 故意让槽位顺序的 id 非升序，验证快照排序与槽位出生点相互独立
        GameRoom room = new GameRoom(List.of(new Member(5, "eve"), new Member(2, "bob")), 42L, listener);

        assertEquals("阶段 COUNTDOWN", GameRoom.Phase.COUNTDOWN, room.getPhase());
        assertEquals("phaseRemain=COUNTDOWN_MS", GameConfig.COUNTDOWN_MS, room.getPhaseRemainMs());
        assertEquals("阶段编码 COUNTDOWN=0", 0, GameRoom.Phase.COUNTDOWN.getCode());
        assertEquals("阶段编码 PLAYING=1", 1, GameRoom.Phase.PLAYING.getCode());
        assertEquals("阶段编码 OVER=2", 2, GameRoom.Phase.OVER.getCode());
        assertEquals("种子", 42L, room.getSeed());
        assertEquals("地图由 GameMap.createDefault(seed) 生成",
                GameMap.createDefault(42L).encode(), room.getMap().encode());
        assertEquals("初始无快照", 0, listener.messages.size());
        assertEquals("初始 tickCounter=0", 0, room.getTickCounter());
        assertEquals("初始 snapshotTick=0", 0, room.getSnapshotTick());

        List<PlayerEntity> players = room.getPlayers();
        assertEquals("玩家数 2", 2, players.size());
        PlayerEntity slot0 = players.get(0);
        assertEquals("槽位 0 为 id=5", 5, slot0.getId());
        assertEquals("槽位 0 位置 (1,1)", "1,1", slot0.getX() + "," + slot0.getY());
        assertEquals("槽位 0 facing=DOWN", Direction.DOWN, slot0.getFacing());
        assertEquals("槽位 0 状态 ALIVE", PlayerState.ALIVE, slot0.getState());
        check("槽位 0 存活", slot0.isAlive(), "");
        assertEquals("槽位 0 power=1", 1, slot0.getPower());
        assertEquals("槽位 0 maxBombs=1", 1, slot0.getMaxBombs());
        assertEquals("槽位 0 speed=1", 1, slot0.getSpeed());
        assertEquals("槽位 0 kills=0", 0, slot0.getKills());
        assertEquals("槽位 0 fixedX", 1000, slot0.fixedX());
        assertEquals("槽位 0 fixedY", 1000, slot0.fixedY());

        PlayerEntity slot1 = players.get(1);
        assertEquals("槽位 1 为 id=2", 2, slot1.getId());
        assertEquals("槽位 1 位置 (13,1)", "13,1", slot1.getX() + "," + slot1.getY());
        assertEquals("槽位 1 fixedX", 13000, slot1.fixedX());
        assertEquals("槽位 1 fixedY", 1000, slot1.fixedY());
        assertEquals("槽位 1 朝向 D", "D", String.valueOf(slot1.getFacing().getCode()));

        // 四个槽位出生点
        GameRoom four = new GameRoom(List.of(
                new Member(1, "a"), new Member(2, "b"), new Member(3, "c"), new Member(4, "d")), 7L, listener);
        String[] expectedSpawns = {"1,1", "13,1", "1,11", "13,11"};
        for (int i = 0; i < 4; i++) {
            PlayerEntity p = four.getPlayers().get(i);
            assertEquals("槽位 " + i + " 出生点", expectedSpawns[i], p.getX() + "," + p.getY());
            assertEquals("槽位 " + i + " 初始快照项", (i + 1) + "," + (p.getX() * 1000) + "," + (p.getY() * 1000)
                    + ",D,1,1,1,1,0", p.encodeSnapshot());
        }

        // 参数校验
        expectIllegal("空成员列表", () -> new GameRoom(List.of(), 1L, listener));
        expectIllegal("超过 4 名成员", () -> new GameRoom(List.of(
                new Member(1, "a"), new Member(2, "b"), new Member(3, "c"),
                new Member(4, "d"), new Member(5, "e")), 1L, listener));
    }

    /** 首快照：COUNTDOWN 第 2 tick（tick=1, phase=0, remain=2960）；字段顺序与空字段、pl 排序。 */
    private static void testFirstSnapshotAndFieldFormat() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(5, "eve"), new Member(2, "bob")), 42L, listener);

        room.tick();
        assertEquals("第 1 tick 不广播快照", 0, listener.messages.size());
        assertEquals("第 1 tick 后 remain=2980", 2980, room.getPhaseRemainMs());

        room.tick();
        assertEquals("第 2 tick 广播第 1 个快照", 1, listener.messages.size());
        Message state = listener.messages.get(0);
        assertEquals("快照类型 STATE", MessageType.STATE, state.getType());
        assertEquals("STATE 字段数 8", 8, state.getFieldCount());
        assertEquals("STATE tick=1（广播序号）", "1", state.getField(0));
        assertEquals("STATE phase=0", "0", state.getField(1));
        assertEquals("STATE remain=2960", "2960", state.getField(2));
        assertEquals("STATE map=种子地图编码", GameMap.createDefault(42L).encode(), state.getField(3));
        assertEquals("STATE map 长度 195", 195, state.getField(3).length());
        String expectedPlayers = "2,13000,1000,D,1,1,1,1,0;5,1000,1000,D,1,1,1,1,0";
        assertEquals("STATE pl 按 id 升序（槽位 0=id5 在 (1,1)，槽位 1=id2 在 (13,1)）",
                expectedPlayers, state.getField(4));
        assertEquals("STATE bm 为空字段", "", state.getField(5));
        assertEquals("STATE bl 为空字段", "", state.getField(6));
        assertEquals("STATE it 为空字段", "", state.getField(7));
        assertEquals("STATE 编码字段顺序固定（空字段保留）",
                "STATE|1|0|2960|" + state.getField(3) + "|" + expectedPlayers + "|||\n",
                state.encode());

        room.tick();
        assertEquals("第 3 tick 不广播", 1, listener.messages.size());
        room.tick();
        assertEquals("第 4 tick 广播第 2 个快照", 2, listener.messages.size());
        Message second = listener.messages.get(1);
        assertEquals("第 2 个快照 tick=2", "2", second.getField(0));
        assertEquals("第 2 个快照 phase=0", "0", second.getField(1));
        assertEquals("第 2 个快照 remain=2920", "2920", second.getField(2));
        assertEquals("map 不随 tick 变化", state.getField(3), second.getField(3));
        assertEquals("pl 不随 tick 变化", state.getField(4), second.getField(4));
        assertEquals("getSnapshotTick=2", 2, room.getSnapshotTick());
    }

    /** COUNTDOWN 3 秒（150 tick）同 tick 切入 PLAYING（remain=180000）；PLAYING 连续 100 个快照间隔 2 tick、remain 步进 40。 */
    private static void testCountdownTransitionAndSnapshotCadence() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 99L, listener);
        for (int i = 1; i <= 148; i++) {
            room.tick();
        }
        assertEquals("前 148 tick 共 74 个快照", 74, listener.messages.size());
        Message at148 = listener.messages.get(73);
        assertEquals("tick148 快照 phase=0", "0", at148.getField(1));
        assertEquals("tick148 快照 remain=40", "40", at148.getField(2));
        assertEquals("tick148 快照序号 74", "74", at148.getField(0));

        room.tick(); // tick149 remain=20，odd 不广播
        assertEquals("tick149 不广播", 74, listener.messages.size());
        assertEquals("tick149 仍在 COUNTDOWN", GameRoom.Phase.COUNTDOWN, room.getPhase());
        assertEquals("tick149 remain=20", 20, room.getPhaseRemainMs());

        room.tick(); // tick150 remain=0 → 同 tick 切 PLAYING，remain=180000
        assertEquals("tick150 后阶段 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());
        assertEquals("tick150 后 remain=180000", GameConfig.ROUND_TIME_LIMIT_MS, room.getPhaseRemainMs());
        assertEquals("tick150 广播第 75 个快照", 75, listener.messages.size());
        Message at150 = listener.messages.get(74);
        assertEquals("tick150 快照 tick=75", "75", at150.getField(0));
        assertEquals("tick150 快照 phase=1", "1", at150.getField(1));
        assertEquals("tick150 快照 remain=180000", "180000", at150.getField(2));

        // 从 PLAYING 再推进 200 tick（151..350）→ 恰好 100 个 PLAYING 快照（152,154,...,350）
        int before = listener.messages.size();
        int seqBefore = room.getSnapshotTick();
        for (int i = 0; i < 200; i++) {
            room.tick();
        }
        assertEquals("PLAYING 200 tick 产生 100 个快照", 100, listener.messages.size() - before);
        for (int k = 0; k < 100; k++) {
            Message snap = listener.messages.get(before + k);
            assertEquals("PLAYING 第 " + (k + 1) + " 个快照 tick 严格递增",
                    String.valueOf(seqBefore + k + 1), snap.getField(0));
            assertEquals("PLAYING 第 " + (k + 1) + " 个快照 phase=1", "1", snap.getField(1));
            int expectedRemain = 180000 - 40 * (k + 1);
            assertEquals("PLAYING 第 " + (k + 1) + " 个快照 remain 每快照减 40",
                    String.valueOf(expectedRemain), snap.getField(2));
            if (k > 0) {
                int prevRemain = Integer.parseInt(listener.messages.get(before + k - 1).getField(2));
                int curRemain = Integer.parseInt(snap.getField(2));
                assertEquals("相邻快照间隔 2 tick = 40ms（第 " + (k + 1) + " 个）",
                        40, prevRemain - curRemain);
            }
        }
        Message lastPlaying = listener.messages.get(listener.messages.size() - 1);
        assertEquals("PLAYING 快照期间 pl 始终保持初始状态",
                "1,1000,1000,D,1,1,1,1,0;2,13000,1000,D,1,1,1,1,0",
                lastPlaying.getField(4));
        check("PLAYING 快照 bm/bl/it 仍为空字段",
                lastPlaying.getField(5).isEmpty() && lastPlaying.getField(6).isEmpty()
                        && lastPlaying.getField(7).isEmpty(), "");
    }

    /** 倒计时输入丢弃不缓存；PLAYING 输入被消费；非法输入忽略。 */
    private static void testInputDiscardAndConsume() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 5L, listener);

        room.enqueueInput(1, new Message(MessageType.MOVE, "U", "1"));
        room.enqueueInput(2, new Message(MessageType.BOMB));
        assertEquals("倒计时输入进入队列", 2, room.getPendingInputCount());
        room.tick();
        assertEquals("倒计时 tick 丢弃排队输入，不缓存", 0, room.getPendingInputCount());
        assertEquals("倒计时输入不产生处理计数", 0, room.getProcessedInputCount());

        // 推进到 tick149（仍在 COUNTDOWN）
        for (int i = 0; i < 148; i++) {
            room.tick();
        }
        assertEquals("tick149 仍在 COUNTDOWN", GameRoom.Phase.COUNTDOWN, room.getPhase());
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.enqueueInput(2, new Message(MessageType.BOMB));
        assertEquals("切入 PLAYING 前输入入队", 2, room.getPendingInputCount());
        room.tick(); // tick150：切入 PLAYING，但同时属于倒计时阶段，输入仍丢弃
        assertEquals("切入 PLAYING 的同 tick 仍丢弃倒计时输入", 0, room.getPendingInputCount());
        assertEquals("切入 PLAYING 的同 tick 不处理倒计时输入", 0, room.getProcessedInputCount());
        assertEquals("已切换 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());

        // PLAYING 下非法消息类型/字段被忽略
        room.enqueueInput(1, new Message(MessageType.CHAT, "hi"));
        room.enqueueInput(1, new Message(MessageType.MOVE, "X", "1"));
        room.enqueueInput(1, new Message(MessageType.MOVE, "U"));
        room.enqueueInput(1, null);
        assertEquals("非法输入不入队", 0, room.getPendingInputCount());

        // PLAYING 下合法输入在下一 tick 被消费处理
        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "1"));
        room.enqueueInput(2, new Message(MessageType.BOMB));
        assertEquals("PLAYING 输入入队", 2, room.getPendingInputCount());
        room.tick();
        assertEquals("PLAYING tick 消费输入", 0, room.getPendingInputCount());
        assertEquals("PLAYING 处理 2 个输入", 2, room.getProcessedInputCount());

        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "0"));
        room.onPlayerLeft(2);
        assertEquals("MOVE 与 PlayerLeft 入队", 2, room.getPendingInputCount());
        room.tick();
        assertEquals("全部消费", 4, room.getProcessedInputCount());
        assertEquals("队列清空", 0, room.getPendingInputCount());
    }

    /** 取消后不再 tick、不再广播、输入丢弃。 */
    private static void testCancelStopsAllBroadcasts() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 6L, listener);
        room.tick();
        room.tick();
        assertEquals("取消前已广播 1 个快照", 1, listener.messages.size());
        int tickBefore = room.getTickCounter();

        room.cancel();
        check("cancel 后 isCancelled", room.isCancelled(), "");
        check("cancel 后 isFinished", room.isFinished(), "");
        room.cancel(); // 幂等

        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.onPlayerLeft(1);
        assertEquals("取消后输入不入队", 0, room.getPendingInputCount());

        for (int i = 0; i < 20; i++) {
            room.tick();
        }
        assertEquals("取消后不再广播任何快照", 1, listener.messages.size());
        assertEquals("取消后不再推进 tickCounter", tickBefore, room.getTickCounter());
        assertEquals("取消后 snapshotTick 不变", 1, room.getSnapshotTick());
    }

    /** PLAYING 剩余时间归零：停表、标记结束、回调 GAME_OVER|TIMEOUT、纯超时不补额外快照、不再广播。 */
    private static void testPlayingTimeoutEmitsTimeoutGameOver() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 9L, listener);
        for (int i = 0; i < 150; i++) {
            room.tick();
        }
        assertEquals("tick150 后 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());
        assertEquals("PLAYING 初始 remain=180000", 180000, room.getPhaseRemainMs());

        while (!room.isFinished()) {
            room.tick();
        }
        assertEquals("共 9150 tick 后结束", 9150, room.getTickCounter());
        assertEquals("结束后阶段 OVER", GameRoom.Phase.OVER, room.getPhase());
        assertEquals("结束后 remain=0", 0, room.getPhaseRemainMs());
        check("因超时结束 roundOver=true", room.isRoundOver(), "");
        check("非取消结束", !room.isCancelled(), "");
        check("isFinished=true", room.isFinished(), "");

        // 纯 TIMEOUT 且本 tick 无死亡：保持原快照节奏（偶数 tick 2..9148 共 4574 个），不补额外 STATE
        assertEquals("超时结束前共 4574 个快照", 4574, listener.messages.size());
        Message last = listener.messages.get(listener.messages.size() - 1);
        assertEquals("最后快照序号 4574", "4574", last.getField(0));
        assertEquals("最后快照 phase=1", "1", last.getField(1));
        assertEquals("最后快照 remain=40", "40", last.getField(2));
        boolean onlyState = true;
        for (Message m : listener.messages) {
            if (m.getType() != MessageType.STATE) {
                onlyState = false;
                break;
            }
        }
        check("广播通道仅发送 STATE（GAME_OVER 经 onRoundOver 回调）", onlyState, "");
        assertEquals("超时结束 onRoundOver 调用 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("超时结束原因 TIMEOUT", RoundResult.TIMEOUT, result.reason());
        assertEquals("超时结束 winner=0", 0, result.winnerId());
        assertEquals("超时结束 stats 正确", "1,0,180000,1;2,0,180000,1", result.stats());

        int count = listener.messages.size();
        room.enqueueInput(1, new Message(MessageType.BOMB));
        assertEquals("结束后输入直接丢弃", 0, room.getPendingInputCount());
        for (int i = 0; i < 50; i++) {
            room.tick();
        }
        assertEquals("结束后不再广播任何迟到快照", count, listener.messages.size());
        assertEquals("结束后不再重复 onRoundOver", 1, listener.results.size());
        assertEquals("结束后 tickCounter 不再增长", 9150, room.getTickCounter());
    }

    // ---------------- 辅助 ----------------

    private static final class RecordingListener implements RoundListener {
        final List<Message> messages = new ArrayList<>();
        final List<RoundResult> results = new ArrayList<>();

        @Override
        public void broadcast(Message message) {
            messages.add(message);
        }

        @Override
        public void onRoundOver(RoundResult result) {
            results.add(result);
        }
    }

    private static void expectIllegal(String name, Runnable action) {
        boolean thrown = false;
        try {
            action.run();
        } catch (IllegalArgumentException e) {
            thrown = true;
        }
        check(name + " 抛 IllegalArgumentException", thrown, "未抛出");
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
