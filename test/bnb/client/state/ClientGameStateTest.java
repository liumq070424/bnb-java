package bnb.client.state;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.ItemType;
import bnb.common.Message;
import bnb.common.MessageType;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * C-08 {@link ClientGameState} 测试：STATE 解析（空列表/非法项跳过）、乱序/重复丢弃、16 帧上限、
 * 100ms 插值、零间隔、首帧同步、500ms 网络延迟冻结与恢复、GAME_START/GAME_OVER、各类特效与日志只触发一次、
 * 特效生命周期与数量上限、渲染 Timer 启停幂等。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.state.ClientGameStateTest}。
 */
public final class ClientGameStateTest {

    private static int passed = 0;
    private static int failed = 0;

    private ClientGameStateTest() {
    }

    public static void main(String[] args) {
        try {
            testParsingEmptyListsAndMalformedItems();
            testOutOfOrderDuplicateAndMaxSnapshots();
            testInterpolationAttributesAndZeroInterval();
            testNetworkDelayFreezeAndRecover();
            testGameStartResetGameOverStopAndTimer();
            testEffectsAndLogsOnceAndExpiry();
            testEffectsBounded();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] ClientGameStateTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("ClientGameStateTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** STATE 字段解析、空列表正常、单条非法项跳过；异常头部忽略。 */
    private static void testParsingEmptyListsAndMalformedItems() {
        AtomicLong clock = new AtomicLong(0);
        ClientGameState state = new ClientGameState(clock::get);
        check("尚无快照 sample 返回同步中", state.sample(1000).isSyncing(), "");
        check("尚无快照 getLatestSnapshot=null", state.getLatestSnapshot() == null, "");

        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 500);
        String map = mapOf();
        String pl = "1,1500,1000,R,1,2,3,4,5;bad-item;2,2000,1000,U,0,1,1,1,1;3,abc,1000,D,1,1,1,1,0";
        String bm = "1,2,3,2960,2,1;2,3,3,1000,1;bad;3,x,3,100,1,1";
        String bl = "16,400;bad";
        String it = "2,3,P;bad;3,4,X;4,5,S";
        state.onMessage(stateMsg(10, 1, 179000, map, pl, bm, bl, it), 2000);
        RenderFrame latest = state.getLatestSnapshot();
        check("有效 STATE 被接受", latest != null, "");
        if (latest != null) {
            assertEquals("tick 解析", 10, latest.getTick());
            assertEquals("phase 解析", 1, latest.getPhase());
            assertEquals("remain 解析", 179000, latest.getRemainMs());
            assertEquals("map 解析", map, latest.getMap());
            assertEquals("pl 跳过非法项后保留 2 人", 2, latest.getPlayers().size());
            RenderFrame.Player p1 = latest.getPlayers().get(0);
            assertEquals("pl 字段解析 id", 1, p1.id());
            assertEquals("pl 字段解析 fx/fy", "1500,1000", p1.fx() + "," + p1.fy());
            assertEquals("pl 字段解析 dir", Direction.RIGHT, p1.dir());
            check("pl 字段解析 alive", p1.alive(), "");
            assertEquals("pl 字段解析属性与击杀",
                    "2,3,4,5", p1.power() + "," + p1.maxBombs() + "," + p1.speed() + "," + p1.kills());
            RenderFrame.Player p2 = latest.getPlayers().get(1);
            assertEquals("第二个玩家 dir", Direction.UP, p2.dir());
            check("第二个玩家 alive=0", !p2.alive(), "");
            assertEquals("bm 跳过非法项保留 1 个", 1, latest.getBombs().size());
            RenderFrame.Bomb bomb = latest.getBombs().get(0);
            assertEquals("bm 字段解析", "1,2,3,2960,2,1",
                    bomb.id() + "," + bomb.cx() + "," + bomb.cy() + "," + bomb.remainMs()
                            + "," + bomb.power() + "," + bomb.ownerId());
            assertEquals("bl 跳过非法项保留 1 个", 1, latest.getBlasts().size());
            assertEquals("bl 字段解析", "16,400",
                    latest.getBlasts().get(0).idx() + "," + latest.getBlasts().get(0).remainMs());
            assertEquals("it 跳过非法项保留 2 个", 2, latest.getItems().size());
            RenderFrame.Item i0 = latest.getItems().get(0);
            assertEquals("it 字段解析", "2,3,POWER", i0.cx() + "," + i0.cy() + "," + i0.type());
            assertEquals("it 字段解析类型", ItemType.SPEED, latest.getItems().get(1).type());
            assertEquals("到达时间记录", 2000L, latest.getArrivalTimeMs());
        }

        // 空列表正常
        state.onMessage(stateMsg(11, 1, 179980, map, "", "", "", ""), 2040);
        RenderFrame empty = state.getLatestSnapshot();
        check("空列表解析为空", empty != null && empty.getPlayers().isEmpty() && empty.getBombs().isEmpty()
                && empty.getBlasts().isEmpty() && empty.getItems().isEmpty(), "");

        // 字段不足/数字非法 STATE 被忽略
        int before = state.getSnapshotCount();
        state.onMessage(new Message(MessageType.STATE, "12", "1"), 2080);
        state.onMessage(new Message(MessageType.STATE, "bad", "1", "1", map, "", "", "", ""), 2080);
        assertEquals("异常头部 STATE 被忽略", before, state.getSnapshotCount());
    }

    /** 乱序/重复 tick 丢弃；最多保留 MAX_SNAPSHOTS=16 帧（去掉最旧）。 */
    private static void testOutOfOrderDuplicateAndMaxSnapshots() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String map = mapOf();
        String pl = "1,1000,1000,D,1,1,1,1,0";
        state.onMessage(stateMsg(5, 1, 180000, map, pl, "", "", ""), 1000);
        assertEquals("首帧 tick=5 接受", 1, state.getSnapshotCount());
        state.onMessage(stateMsg(5, 1, 180000, map, pl, "", "", ""), 1040);
        assertEquals("重复 tick=5 丢弃", 1, state.getSnapshotCount());
        state.onMessage(stateMsg(4, 1, 180000, map, pl, "", "", ""), 1080);
        assertEquals("乱序 tick=4 丢弃", 1, state.getSnapshotCount());
        assertEquals("最大 tick 仍为 5", 5, state.getMaxReceivedTick());

        for (int tick = 6; tick <= 30; tick++) {
            state.onMessage(stateMsg(tick, 1, 180000 - tick * 20, map, pl, "", "", ""),
                    1000 + (tick - 5) * 40L);
        }
        assertEquals("最多保留 16 帧", ClientGameState.MAX_SNAPSHOTS, state.getSnapshotCount());
        List<RenderFrame> snaps = state.getSnapshots();
        assertEquals("保留最近 16 帧：最旧 tick=15", 15, snaps.get(0).getTick());
        assertEquals("保留最近 16 帧：最新 tick=30", 30, snaps.get(snaps.size() - 1).getTick());
        assertEquals("最大已接收 tick=30", 30, state.getMaxReceivedTick());
        assertEquals("16 帧上限与常量 16 一致", 16, GameConfig.MAX_SNAPSHOTS);
    }

    /** 100ms 插值：位置线性插值，朝向/存活/属性/击杀取 A，地图/bm/bl/it/phase/remain 取最新帧；零间隔不除零。 */
    private static void testInterpolationAttributesAndZeroInterval() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String map1 = mapOf();
        String map2 = mapWith(Map.of(20, '1'));
        state.onMessage(stateMsg(1, 0, 3000, map1,
                "1,1000,1000,U,1,1,1,1,0", "1,5,5,3000,1,1", "", "6,6,P"), 1000);
        // renderTime = nowMs - 100：首帧到达时间 1000，before renderTime 仍同步中
        check("renderTime 早于首帧到达时间返回同步中", state.sample(1050).isSyncing(), "");
        RenderFrame f1 = state.sample(1100); // renderTime=1000 == 首帧到达
        check("到达 renderTime 后不再同步中", !f1.isSyncing(), "");
        assertEquals("单帧时取 A 位置", 1000, f1.getPlayers().get(0).fx());
        assertEquals("单帧地图取最新", map1, f1.getMap());

        state.onMessage(stateMsg(2, 1, 179960, map2,
                "1,2000,1000,D,0,2,2,2,3", "2,6,6,2000,2,2", "17,380", "7,7,B"), 1100);
        RenderFrame mid = state.sample(1150); // renderTime=1050，A=1000(1000), B=1100(2000)，alpha=0.5
        assertEquals("插值中点 fx=1500", 1500, mid.getPlayers().get(0).fx());
        assertEquals("插值中点 fy 保持", 1000, mid.getPlayers().get(0).fy());
        RenderFrame.Player pa = state.getSnapshots().get(0).getPlayers().get(0);
        RenderFrame.Player midPlayer = mid.getPlayers().get(0);
        assertEquals("朝向取 A", pa.dir(), midPlayer.dir());
        assertEquals("存活取 A", pa.alive(), midPlayer.alive());
        assertEquals("威力等属性取 A", "1,1,1,0",
                midPlayer.power() + "," + midPlayer.maxBombs() + "," + midPlayer.speed() + "," + midPlayer.kills());
        assertEquals("地图取最新帧", map2, mid.getMap());
        assertEquals("phase 取最新帧", 1, mid.getPhase());
        assertEquals("remain 取最新帧", 179960, mid.getRemainMs());
        assertEquals("bm 取最新帧", "2,6,6,2000,2,2", mid.getBombs().get(0).id() + "," + mid.getBombs().get(0).cx()
                + "," + mid.getBombs().get(0).cy() + "," + mid.getBombs().get(0).remainMs()
                + "," + mid.getBombs().get(0).power() + "," + mid.getBombs().get(0).ownerId());
        assertEquals("bl 取最新帧", 17, mid.getBlasts().get(0).idx());
        assertEquals("it 取最新帧", ItemType.BOMB, mid.getItems().get(0).type());

        RenderFrame after = state.sample(1300); // renderTime=1200 >= 最新 1100 → 最新帧不超调
        assertEquals("renderTime 超过最新帧取最新位置 fx=2000", 2000, after.getPlayers().get(0).fx());
        assertEquals("renderTime 超过最新帧属性取最新（D/alive=0/power=2）", "DOWN,false,2",
                after.getPlayers().get(0).dir() + "," + after.getPlayers().get(0).alive()
                        + "," + after.getPlayers().get(0).power());

        // 零间隔：两帧到达时间相同不得除零
        state.onMessage(stateMsg(3, 1, 179920, map2,
                "1,3000,1000,D,1,1,1,1,0", "", "", ""), 1200);
        state.onMessage(stateMsg(4, 1, 179880, map2,
                "1,4000,1000,D,1,1,1,1,0", "", "", ""), 1200);
        boolean threw = false;
        RenderFrame sameTime = null;
        try {
            sameTime = state.sample(1300); // renderTime=1200
        } catch (RuntimeException e) {
            threw = true;
        }
        check("零间隔不除零不抛异常", !threw && sameTime != null, "");
        if (sameTime != null) {
            assertEquals("零间隔取最新帧位置", 4000, sameTime.getPlayers().get(0).fx());
        }
    }

    /** 超过 500ms 无新快照标记网络延迟并冻结最后状态；新快照到达后恢复插值与标志。 */
    private static void testNetworkDelayFreezeAndRecover() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String map = mapOf();
        state.onMessage(stateMsg(1, 1, 180000, map, "1,1000,1000,R,1,1,1,1,0", "", "", ""), 1000);
        state.onMessage(stateMsg(2, 1, 179960, map, "1,2000,1000,R,1,1,1,1,0", "", "", ""), 1100);

        RenderFrame noDelay = state.sample(1600); // 最新到达 1100，diff=500 未超过
        check("500ms 未超过不标记延迟", !noDelay.isNetworkDelay(), "");
        assertEquals("未延迟取最新位置", 2000, noDelay.getPlayers().get(0).fx());

        RenderFrame delayed = state.sample(1601); // diff=501 > 500
        check("超过 500ms 标记网络延迟", delayed.isNetworkDelay(), "");
        check("延迟帧不处于同步中", !delayed.isSyncing(), "");
        assertEquals("延迟冻结最后状态位置", 2000, delayed.getPlayers().get(0).fx());
        assertEquals("延迟冻结最后状态 tick", 2, delayed.getTick());

        state.onMessage(stateMsg(3, 1, 179920, map, "1,3000,1000,R,1,1,1,1,0", "", "", ""), 1700);
        RenderFrame recovered = state.sample(1700); // renderTime=1600，A=1100(2000)，B=1700(3000)
        check("新快照到达后延迟标记恢复", !recovered.isNetworkDelay(), "");
        check("恢复后正常插值", recovered.getPlayers().get(0).fx() > 2000
                && recovered.getPlayers().get(0).fx() < 3000,
                "fx=" + recovered.getPlayers().get(0).fx());
        assertEquals("恢复后插值结果约 2833", 2833, recovered.getPlayers().get(0).fx());
    }

    /** GAME_START 重置缓冲/特效/日志/计时并停表；GAME_OVER 停表保留最后状态；start/stop 幂等。 */
    private static void testGameStartResetGameOverStopAndTimer() {
        AtomicInteger repaints = new AtomicInteger();
        ClientGameState state = new ClientGameState(() -> 0L);
        state.setRepaintCallback(repaints::incrementAndGet);
        check("初始 Timer 未运行", !state.isRenderTimerRunning(), "");
        state.start();
        state.start();
        check("start 幂等且运行中", state.isRenderTimerRunning(), "");
        state.stop();
        state.stop();
        check("stop 幂等且已停止", !state.isRenderTimerRunning(), "");

        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String map = mapOf();
        state.onMessage(stateMsg(1, 1, 180000, map, "1,1000,1000,D,1,1,1,1,0", "", "", ""), 1000);
        state.onMessage(stateMsg(2, 1, 179960, mapWith(Map.of(5, '2')),
                "1,1000,1000,D,1,1,1,1,0", "", "5,400", ""), 1040);
        state.start();
        check("对局中 Timer 运行", state.isRenderTimerRunning(), "");
        check("产生特效与日志前快照存在", state.getSnapshotCount() == 2, "");

        // GAME_START：清零全部缓冲/特效/日志/计时状态并停表
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 2000);
        assertEquals("GAME_START 清空快照缓冲", 0, state.getSnapshotCount());
        assertEquals("GAME_START 清空最大 tick", 0, state.getMaxReceivedTick());
        check("GAME_START 清空特效", state.getEffects(2000).isEmpty(), "");
        check("GAME_START 清空日志", state.getLogs(2000).isEmpty(), "");
        check("GAME_START 重置 playStartedAt", state.getPlayStartedAtMs() < 0, "");
        check("GAME_START 停止渲染 Timer", !state.isRenderTimerRunning(), "");
        check("GAME_START 后 sample 同步中", state.sample(2100).isSyncing(), "");

        // GAME_OVER：停止 Timer 并保留最后状态
        state.onMessage(stateMsg(1, 1, 180000, map, "1,1000,1000,D,1,1,1,1,0", "", "", ""), 3000);
        state.start();
        check("GAME_OVER 前 Timer 运行", state.isRenderTimerRunning(), "");
        state.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "1", "1,1,100,1"), 3040);
        check("GAME_OVER 停止渲染 Timer", !state.isRenderTimerRunning(), "");
        check("GAME_OVER 保留最后状态", state.getSnapshotCount() == 1 && state.isGameOver(), "");
        RenderFrame afterOver = state.sample(999999);
        check("GAME_OVER 后保留最后帧不进入同步中", !afterOver.isSyncing() && afterOver.getTick() == 1, "");
        state.onMessage(stateMsg(2, 1, 179960, map, "1,2000,1000,D,1,1,1,1,0", "", "", ""), 4000);
        assertEquals("GAME_OVER 后忽略迟到 STATE", 1, state.getSnapshotCount());
    }

    /** 差异检测：新水柱/碎箱/阵亡/拾取各触发一次对应时长特效与日志；到期清理；重复状态不再触发。 */
    private static void testEffectsAndLogsOnceAndExpiry() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.setIdToName(Map.of(1, "alice", 2, "bob", 3, "carol"));
        state.setSelfId(1);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String map1 = mapWith(Map.of(18, '2')); // (3,1) 软箱
        String map2 = mapWith(Map.of(18, '0'));
        String basePl = "1,1000,1000,D,1,1,1,1,0;2,2000,1000,D,1,1,1,1,0;3,3000,1000,D,1,1,1,1,0";
        String nextPl = "1,1000,1000,D,1,2,1,1,0;2,2000,1000,D,0,1,1,1,0;3,3000,1000,D,1,1,1,2,0";
        String items1 = "4,1,P;5,1,S";
        String items2 = "";
        state.onMessage(stateMsg(1, 1, 180000, map1, basePl, "", "", items1), 1000);
        state.onMessage(stateMsg(2, 1, 179960, map2, nextPl, "", "16,400", items2), 1100);

        List<Effect> effects = state.getEffects(1100);
        assertEquals("三类特效各 1 个", 3, effects.size());
        Effect blast = findEffect(effects, Effect.Type.BLAST);
        Effect box = findEffect(effects, Effect.Type.BOX_BREAK);
        Effect death = findEffect(effects, Effect.Type.DEATH);
        check("爆炸特效存在", blast != null, "");
        if (blast != null) {
            assertEquals("爆炸特效位置 (1,1)", "1,1", blast.getX() + "," + blast.getY());
            assertEquals("爆炸特效时长 300", 300L, blast.getDurationMs());
            assertEquals("爆炸特效开始时间", 1100L, blast.getStartTimeMs());
        }
        check("碎箱特效存在", box != null, "");
        if (box != null) {
            assertEquals("碎箱特效位置 (3,1)", "3,1", box.getX() + "," + box.getY());
            assertEquals("碎箱特效时长 400", 400L, box.getDurationMs());
        }
        check("阵亡特效存在", death != null, "");
        if (death != null) {
            assertEquals("阵亡特效位置取固定点", "2000,1000", death.getFixedX() + "," + death.getFixedY());
            assertEquals("阵亡特效时长 400", 400L, death.getDurationMs());
        }

        List<ClientGameState.EventLog> logs = state.getLogs(1100);
        assertEquals("产生 3 条事件日志", 3, logs.size());
        check("死亡日志含昵称与淘汰", hasLogContaining(logs, "[bob] 被淘汰"), logsTexts(logs));
        check("自身拾取日志", hasLogContaining(logs, "获得 威力 +1"), logsTexts(logs));
        check("其他玩家拾取日志", hasLogContaining(logs, "[carol] 拾取了道具"), logsTexts(logs));

        // 同一状态再次到达（新 tick 但无变化）不重复触发
        state.onMessage(stateMsg(3, 1, 179920, map2, nextPl, "", "16,400", items2), 1200);
        assertEquals("无变化帧不重复产生特效", 3, state.getEffects(1200).size());
        assertEquals("无变化帧不重复产生日志", 3, state.getLogs(1200).size());
        // 重复 tick 被丢弃不重复触发
        state.onMessage(stateMsg(2, 1, 179960, map2, nextPl, "", "16,400", items2), 1240);
        assertEquals("重复 tick 不重复触发", 3, state.getEffects(1240).size());

        // 到期清理：爆炸 300ms 先过期，碎箱/阵亡 400ms 后过期
        assertEquals("爆炸特效 300ms 到期清理", 2, state.getEffects(1400).size());
        check("到期后不再包含 BLAST", findEffect(state.getEffects(1400), Effect.Type.BLAST) == null, "");
        check("碎箱/阵亡 400ms 到期清理", state.getEffects(1500).isEmpty(), "");
        check("日志 3000ms 后清理", state.getLogs(1100 + ClientGameState.LOG_DURATION_MS).isEmpty(), "");
        check("日志显示中段 alpha 为 1", logs.get(0).getAlpha(1100) == 1.0f, "");
        float fade = logs.get(0).getAlpha(1100 + ClientGameState.LOG_DURATION_MS - ClientGameState.LOG_FADE_MS / 2);
        check("日志末尾淡出 alpha 介于 0~1", fade > 0f && fade < 1f, "alpha=" + fade);
    }

    /** 特效数量有界：大量同时存在的特效不超过 MAX_EFFECTS。 */
    private static void testEffectsBounded() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String allBox = repeatChar('2');
        String allEmpty = repeatChar('0');
        String pl = "1,1000,1000,D,1,1,1,1,0";
        state.onMessage(stateMsg(1, 1, 180000, allBox, pl, "", "", ""), 1000);
        state.onMessage(stateMsg(2, 1, 179960, allEmpty, pl, "", "", ""), 1010); // 195 个碎箱
        state.onMessage(stateMsg(3, 1, 179920, allBox, pl, "", "", ""), 1020);
        state.onMessage(stateMsg(4, 1, 179880, allEmpty, pl, "", "", ""), 1030); // 再 195 个
        List<Effect> active = state.getEffects(1100);
        assertEquals("特效数量受 MAX_EFFECTS 上限约束", ClientGameState.MAX_EFFECTS, active.size());
        check("特效到期后全部清理", state.getEffects(2000).isEmpty(), "");
    }

    // ---------------- 辅助 ----------------

    private static Message stateMsg(int tick, int phase, int remain, String map,
                                    String pl, String bm, String bl, String it) {
        return new Message(MessageType.STATE, String.valueOf(tick), String.valueOf(phase),
                String.valueOf(remain), map, pl, bm, bl, it);
    }

    private static String mapOf() {
        return repeatChar('0');
    }

    private static String mapWith(Map<Integer, Character> overrides) {
        char[] arr = new char[GameConfig.MAP_ROWS * GameConfig.MAP_COLS];
        Arrays.fill(arr, '0');
        for (Map.Entry<Integer, Character> e : overrides.entrySet()) {
            arr[e.getKey()] = e.getValue();
        }
        return new String(arr);
    }

    private static String repeatChar(char c) {
        char[] arr = new char[GameConfig.MAP_ROWS * GameConfig.MAP_COLS];
        Arrays.fill(arr, c);
        return new String(arr);
    }

    private static Effect findEffect(List<Effect> effects, Effect.Type type) {
        for (Effect e : effects) {
            if (e.getType() == type) {
                return e;
            }
        }
        return null;
    }

    private static boolean hasLogContaining(List<ClientGameState.EventLog> logs, String text) {
        for (ClientGameState.EventLog l : logs) {
            if (l.getText().contains(text)) {
                return true;
            }
        }
        return false;
    }

    private static String logsTexts(List<ClientGameState.EventLog> logs) {
        StringBuilder sb = new StringBuilder();
        for (ClientGameState.EventLog l : logs) {
            sb.append(l.getText()).append(" | ");
        }
        return sb.toString();
    }

    private static void check(String name, boolean ok, String detail) {
        assertTrue(name, ok, detail);
    }

    private static void assertTrue(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "  ->  " + detail);
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        assertTrue(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }
}
