package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * S-11 死亡、胜负判定与回合结算集成测试（GameRoom 手动 tick 推进，不真实等待）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.GameOverTest}。
 * 覆盖：1v1 A 炸死 B → LAST_SURVIVOR / A.kills=1；B 自炸 → A 胜且双方 kills=0；
 * 同 tick 双方死亡 → ALL_DEAD（DEAD 按 playerId 升序）；A 放泡后同 tick 死亡仍获得击杀；
 * 三级连锁 B 的泡炸死 C → C 归属 B；无操作 180000ms → TIMEOUT 与 stats；
 * 3 人 2 人离开 → OPPONENTS_LEFT（含离开者 stats/alive/survivedMs）；全部离开无 GAME_OVER；
 * DEAD 在 STATE 之后、奇数 tick 死亡补 STATE、最终 STATE→DEAD→GAME_OVER、GAME_OVER 后无 STATE 且只一次；
 * 死亡玩家同 tick 落位不拾取；死亡玩家不能再移动/放泡；超时 tick 最后死亡时死亡优先；
 * 单玩家无事件不自动结束。
 */
public final class GameOverTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameOverTest() {
    }

    public static void main(String[] args) {
        testOneVsOneBombKillLastSurvivorAndFinalOrder();
        testSelfBombNoKills();
        testBothDieSameTickAllDeadDeadOrder();
        testBombOwnerDiesSameTickStillGetsKill();
        testChainAttributionBCausesCDeathAndDeadCannotAct();
        testOddDeathTickSendsExtraStateBeforeDead();
        testDeadPlayerSkipsPickupOnLandingTick();
        testTimeoutTickLastDeathDeathPriority();
        testSinglePlayerNoEventsDoesNotAutoEnd();
        testPlayerLeftOpponentsLeftStatsAndAllLeftNoGameOver();

        System.out.println("========================================");
        System.out.println("GameOverTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 1v1 A 的泡炸死 B → LAST_SURVIVOR、A.kills=1、B.alive=0；最终 STATE→DEAD→GAME_OVER；之后无 STATE/DEAD 且只一次。 */
    private static void testOneVsOneBombKillLastSurvivorAndFinalOrder() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 42L, listener);
        GameScheduler scheduler = new GameScheduler(() -> 0L);
        scheduler.register(room);
        advance(room, 150);
        PlayerEntity a = room.getPlayers().get(0);
        PlayerEntity b = room.getPlayers().get(1);

        // B 站到 A 的水柱范围 (2,1)，A 在 (1,1) 放泡后离开到安全格
        movePlayerTo(b, 2, 1);
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151 放置
        movePlayerTo(a, 13, 11);
        advance(room, 149); // tick300 爆炸

        assertEquals("B 阵亡", false, b.isAlive());
        assertEquals("A 存活", true, a.isAlive());
        assertEquals("A.kills=1", 1, a.getKills());
        assertEquals("B.alive=0", false, b.isAlive());
        assertEquals("A survivedMs=3000", 3000, a.getSurvivedMs());
        assertEquals("B survivedMs=3000", 3000, b.getSurvivedMs());
        check("回合结束 isRoundOver", room.isRoundOver(), "");
        check("结束后从调度器注销", scheduler.activeRoomCount() == 0, "active=" + scheduler.activeRoomCount());
        assertEquals("阶段 OVER", GameRoom.Phase.OVER, room.getPhase());

        assertEquals("onRoundOver 调用 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("LAST_SURVIVOR", RoundResult.LAST_SURVIVOR, result.reason());
        assertEquals("winner=A(1)", 1, result.winnerId());
        assertEquals("stats 按 id 升序", "1,1,3000,1;2,0,3000,0", result.stats());
        check("getRoundResult 与回调一致", room.getRoundResult() == result, "");

        // 末尾事件序列：最终 STATE → DEAD → RoundResult
        int n = listener.events.size();
        check("末尾 3 个事件为 STATE/DEAD/RoundResult", n >= 3
                && isMessage(listener.events.get(n - 3), MessageType.STATE)
                && isMessage(listener.events.get(n - 2), MessageType.DEAD)
                && listener.events.get(n - 1) instanceof RoundResult, describeTail(listener));
        Message finalState = (Message) listener.events.get(n - 3);
        assertEquals("最终 STATE tick 序号 150（偶数 tick 与正常快照合并）", "150", finalState.getField(0));
        assertEquals("最终 STATE phase 仍为 PLAYING=1", "1", finalState.getField(1));
        assertEquals("最终 STATE remain=177000", "177000", finalState.getField(2));
        assertEquals("最终 STATE pl 反映 A 存活 kills=1、B 阵亡",
                "1,13000,11000,D,1,1,1,1,1;2,2000,1000,D,0,1,1,1,0", finalState.getField(4));
        Message dead = (Message) listener.events.get(n - 2);
        assertEquals("DEAD 字段数 2", 2, dead.getFieldCount());
        assertEquals("DEAD playerId=2", "2", dead.getField(0));
        assertEquals("DEAD killerId=1", "1", dead.getField(1));
        assertEquals("末尾无其他 DEAD", 1, messagesOfType(listener, MessageType.DEAD).size());

        // GAME_OVER 之后无任何 STATE/DEAD，且不重复回调
        int eventCount = listener.events.size();
        int tickBefore = room.getTickCounter();
        for (int i = 0; i < 50; i++) {
            room.tick();
        }
        room.enqueueInput(1, new Message(MessageType.BOMB));
        assertEquals("GAME_OVER 后无任何新消息/回调", eventCount, listener.events.size());
        assertEquals("GAME_OVER 只一次", 1, listener.results.size());
        assertEquals("结束后 tickCounter 不再增长", tickBefore, room.getTickCounter());
        assertEquals("结束后输入被忽略", 0, room.getPendingInputCount());
    }

    /** B 自己的泡炸死自己 → 自杀 killerId=0，A 胜且双方 kills=0。 */
    private static void testSelfBombNoKills() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 42L, listener);
        advance(room, 150);
        PlayerEntity a = room.getPlayers().get(0);
        PlayerEntity b = room.getPlayers().get(1);

        room.enqueueInput(2, new Message(MessageType.BOMB)); // B 在出生点 (13,1) 放泡并停留
        room.tick(); // tick151
        advance(room, 149); // tick300

        assertEquals("B 自炸阵亡", false, b.isAlive());
        assertEquals("A 存活", true, a.isAlive());
        assertEquals("A.kills=0", 0, a.getKills());
        assertEquals("B.kills=0", 0, b.getKills());
        assertEquals("结果 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("LAST_SURVIVOR", RoundResult.LAST_SURVIVOR, result.reason());
        assertEquals("winner=A(1)", 1, result.winnerId());
        assertEquals("stats 双方 kills=0", "1,0,3000,1;2,0,3000,0", result.stats());

        int n = listener.events.size();
        check("末尾 STATE→DEAD→Result", n >= 3
                && isMessage(listener.events.get(n - 3), MessageType.STATE)
                && isMessage(listener.events.get(n - 2), MessageType.DEAD)
                && listener.events.get(n - 1) instanceof RoundResult, describeTail(listener));
        Message dead = (Message) listener.events.get(n - 2);
        assertEquals("自杀 DEAD playerId=2", "2", dead.getField(0));
        assertEquals("自杀 DEAD killerId=0", "0", dead.getField(1));
        Message state = (Message) listener.events.get(n - 3);
        assertEquals("最终 STATE pl B alive=0",
                "2,13000,1000,D,0,1,1,1,0", playerEntry(state.getField(4), 2));
    }

    /** 同 tick 双方死亡 → ALL_DEAD、winner=0；DEAD 按 playerId 升序（与槽位顺序无关）。 */
    private static void testBothDieSameTickAllDeadDeadOrder() {
        RecordingListener listener = new RecordingListener();
        // 槽位 0=id5 在 (1,1)，槽位 1=id2 在 (13,1)
        GameRoom room = new GameRoom(List.of(new Member(5, "eve"), new Member(2, "bob")), 42L, listener);
        advance(room, 150);
        PlayerEntity p5 = room.getPlayers().get(0);
        PlayerEntity p2 = room.getPlayers().get(1);

        room.enqueueInput(5, new Message(MessageType.BOMB));
        room.enqueueInput(2, new Message(MessageType.BOMB));
        room.tick(); // tick151 双方同时原地放泡
        advance(room, 149); // tick300 双方同 tick 各自被自己的水柱淘汰

        check("双方均阵亡", !p5.isAlive() && !p2.isAlive(), "");
        assertEquals("双方 kills=0", 0, p5.getKills() + p2.getKills());
        assertEquals("结果 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("ALL_DEAD", RoundResult.ALL_DEAD, result.reason());
        assertEquals("ALL_DEAD winner=0", 0, result.winnerId());
        assertEquals("stats 按 playerId 升序", "2,0,3000,0;5,0,3000,0", result.stats());

        List<Message> deads = messagesOfType(listener, MessageType.DEAD);
        assertEquals("2 条 DEAD", 2, deads.size());
        assertEquals("DEAD 第 1 条按 id 为 2", "2", deads.get(0).getField(0));
        assertEquals("DEAD 第 1 条 killerId=0", "0", deads.get(0).getField(1));
        assertEquals("DEAD 第 2 条按 id 为 5", "5", deads.get(1).getField(0));
        assertEquals("DEAD 第 2 条 killerId=0", "0", deads.get(1).getField(1));
        int n = listener.events.size();
        check("末尾 STATE→DEAD→DEAD→Result", n >= 4
                && isMessage(listener.events.get(n - 4), MessageType.STATE)
                && isMessage(listener.events.get(n - 3), MessageType.DEAD)
                && isMessage(listener.events.get(n - 2), MessageType.DEAD)
                && listener.events.get(n - 1) instanceof RoundResult, describeTail(listener));
    }

    /** A 放泡后同 tick 也死亡（自杀）而该泡同 tick 炸死 B → A.kills=1，B 归属 A；C 存活胜出。 */
    private static void testBombOwnerDiesSameTickStillGetsKill() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(
                new Member(1, "A"), new Member(2, "B"), new Member(3, "C")), 42L, listener);
        advance(room, 150);
        PlayerEntity a = room.getPlayers().get(0);
        PlayerEntity b = room.getPlayers().get(1);
        PlayerEntity c = room.getPlayers().get(2);

        movePlayerTo(b, 2, 1);
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151 A 在 (1,1) 放泡，A 与 B 都停留在水柱范围
        advance(room, 149); // tick300

        check("A 与 B 同 tick 阵亡", !a.isAlive() && !b.isAlive(), "");
        check("C 存活", c.isAlive(), "");
        assertEquals("A 虽同 tick 死亡仍获得击杀 → A.kills=1", 1, a.getKills());
        assertEquals("B.kills=0", 0, b.getKills());
        assertEquals("C.kills=0", 0, c.getKills());
        assertEquals("结果 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("LAST_SURVIVOR", RoundResult.LAST_SURVIVOR, result.reason());
        assertEquals("winner=C(3)", 3, result.winnerId());
        assertEquals("stats", "1,1,3000,0;2,0,3000,0;3,0,3000,1", result.stats());

        List<Message> deads = messagesOfType(listener, MessageType.DEAD);
        assertEquals("2 条 DEAD", 2, deads.size());
        assertEquals("DEAD A 自杀 killerId=0", "0", deads.get(0).getField(1));
        assertEquals("DEAD B killerId=A(1)", "1", deads.get(1).getField(1));
        int n = listener.events.size();
        check("末尾 STATE→DEAD→DEAD→Result", n >= 4
                && isMessage(listener.events.get(n - 4), MessageType.STATE)
                && isMessage(listener.events.get(n - 3), MessageType.DEAD)
                && isMessage(listener.events.get(n - 2), MessageType.DEAD)
                && listener.events.get(n - 1) instanceof RoundResult, describeTail(listener));
    }

    /** 三级连锁 A→B→C：C 被 B 的水泡水柱炸死 → C 归属 B；死亡玩家不能再移动/放泡。 */
    private static void testChainAttributionBCausesCDeathAndDeadCannotAct() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(
                new Member(1, "A"), new Member(2, "B"), new Member(3, "C")), 42L, listener);
        advance(room, 150);
        // 清掉连锁路径上的软箱（否则 (3,1) 软箱会挡住 B 的水柱无法引爆 C 的泡）
        room.getMap().destroyBox(3, 1);
        room.getMap().destroyBox(4, 1);
        PlayerEntity a = room.getPlayers().get(0);
        PlayerEntity b = room.getPlayers().get(1);
        PlayerEntity c = room.getPlayers().get(2);
        movePlayerTo(b, 2, 1);
        movePlayerTo(c, 3, 1);

        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151 A 泡 (1,1)
        movePlayerTo(a, 13, 11);
        advance(room, 8); // tick159
        room.enqueueInput(2, new Message(MessageType.BOMB));
        room.tick(); // tick160 B 泡 (2,1)
        movePlayerTo(b, 1, 11);
        advance(room, 9); // tick169
        room.enqueueInput(3, new Message(MessageType.BOMB));
        room.tick(); // tick170 C 泡 (3,1)，C 留在原地
        advance(room, 130); // tick300 A 泡到期 → 连锁 B → C

        check("C 阵亡", !c.isAlive(), "");
        check("A、B 存活（回合继续）", a.isAlive() && b.isAlive(), "");
        assertEquals("C 归属 B → B.kills=1", 1, b.getKills());
        assertEquals("A.kills=0", 0, a.getKills());
        assertEquals("C.kills=0", 0, c.getKills());
        check("回合未结束", listener.results.isEmpty() && !room.isFinished(), "");

        List<Message> deads = messagesOfType(listener, MessageType.DEAD);
        assertEquals("仅 C 一条 DEAD", 1, deads.size());
        assertEquals("DEAD playerId=3", "3", deads.get(0).getField(0));
        assertEquals("DEAD killerId=2（B）", "2", deads.get(0).getField(1));
        int n = listener.events.size();
        check("死亡 tick 末尾 STATE→DEAD", n >= 2
                && isMessage(listener.events.get(n - 2), MessageType.STATE)
                && isMessage(listener.events.get(n - 1), MessageType.DEAD), describeTail(listener));
        Message state = (Message) listener.events.get(n - 2);
        assertEquals("死亡结算 STATE pl 反映 B.kills=1、C 阵亡",
                "1,0", playerEntry(state.getField(4), 2).split(",")[8] + ","
                        + playerEntry(state.getField(4), 3).split(",")[4]);
        assertEquals("死亡结算 STATE phase=1", "1", state.getField(1));

        // 死亡玩家 C 不能再移动/放泡：输入被忽略，位置保留，方向栈/移动状态保持死亡冻结
        int eventCount = listener.events.size();
        room.enqueueInput(3, new Message(MessageType.MOVE, "R", "1"));
        room.enqueueInput(3, new Message(MessageType.BOMB));
        room.tick(); // tick301
        assertEquals("C 位置保留在 (3,1)", "3,1", c.getX() + "," + c.getY());
        check("C 未移动且非移动中", !c.isMoving(), "");
        check("C 方向栈为空", c.getPressedDirs().isEmpty(), "");
        check("死亡玩家不能再放泡", room.getBombManager().active().isEmpty(), "");
        assertEquals("死亡玩家输入不产生新消息/结算", eventCount, listener.events.size());
    }

    /** 奇数 tick 死亡即使不在正常快照点也补发一份 STATE，随后发送 DEAD；下一偶数 tick 正常继续快照。 */
    private static void testOddDeathTickSendsExtraStateBeforeDead() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(
                new Member(1, "A"), new Member(2, "B"), new Member(3, "C")), 42L, listener);
        advance(room, 150);
        PlayerEntity a = room.getPlayers().get(0);
        PlayerEntity b = room.getPlayers().get(1);
        PlayerEntity c = room.getPlayers().get(2);
        movePlayerTo(b, 2, 1);

        advance(room, 1); // tick151（不放泡）
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick152 放泡 → 150 次推进后 tick301（奇数）爆炸
        movePlayerTo(a, 13, 11);
        advance(room, 149); // tick301

        check("B 阵亡", !b.isAlive(), "");
        check("A、C 存活回合继续", a.isAlive() && c.isAlive() && listener.results.isEmpty(), "");
        check("不是偶数快照点 tick301", room.getTickCounter() == 301, "tick=" + room.getTickCounter());
        int n = listener.events.size();
        check("tick301 末尾补发 STATE 再发 DEAD", n >= 2
                && isMessage(listener.events.get(n - 2), MessageType.STATE)
                && isMessage(listener.events.get(n - 1), MessageType.DEAD), describeTail(listener));
        Message state = (Message) listener.events.get(n - 2);
        assertEquals("补发 STATE 序号 151", "151", state.getField(0));
        assertEquals("补发 STATE phase=1", "1", state.getField(1));
        assertEquals("补发 STATE remain 反映 tick301 elapsed=3020", "176980", state.getField(2));
        assertEquals("补发 STATE pl B alive=0", "0", playerEntry(state.getField(4), 2).split(",")[4]);
        Message dead = (Message) listener.events.get(n - 1);
        assertEquals("DEAD playerId=2", "2", dead.getField(0));
        assertEquals("DEAD killerId=1", "1", dead.getField(1));
        assertEquals("仅 1 条 DEAD", 1, messagesOfType(listener, MessageType.DEAD).size());

        // 下一偶数 tick302 正常快照，序号严格递增
        room.tick(); // tick302
        Message next = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick302 正常快照序号 152", "152", next.getField(0));
        assertEquals("tick302 快照 remain=176960", "176960", next.getField(2));
        assertEquals("总 DEAD 仍 1 条", 1, messagesOfType(listener, MessageType.DEAD).size());
    }

    /** 死亡结算在 ⑤ 拾取之前：同 tick 落位的玩家被水柱命中后被淘汰、不拾取该格道具且属性不变。 */
    private static void testDeadPlayerSkipsPickupOnLandingTick() {
        RecordingListener listener = new RecordingListener();
        ItemManager itemManager = new ItemManager(new SequenceRandom(0, 0)); // 掉落 POWER
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener, itemManager);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);
        // 在 (2,1) 放置 POWER，保护批次等于 tick300 爆炸批次（150），避免被旧道具清理销毁，聚焦死亡与拾取顺序
        itemManager.onBoxDestroyed(2, 1, 150);

        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151 在 (1,1) 放泡，玩家留在原地
        advance(room, 139); // tick290（泡引信还剩 200ms）
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick(); // tick291 起步向 (2,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 9); // tick300：恰好落到 (2,1) 且同 tick 水泡爆炸

        assertEquals("玩家在 (2,1) 落位同 tick 被水柱淘汰", false, p.isAlive());
        assertEquals("位置保留 (2,1)", "2,1", p.getX() + "," + p.getY());
        check("死亡玩家未拾取道具，道具仍在地上", itemManager.itemAt(2, 1).isPresent(), "");
        assertEquals("死亡玩家属性未提升 power=1", 1, p.getPower());
        assertEquals("结果 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("单玩家死亡 ALL_DEAD", RoundResult.ALL_DEAD, result.reason());
        assertEquals("死亡发生在 elapsed=3000", "1,0,3000,0", result.stats());
        int n = listener.events.size();
        check("末尾 STATE→DEAD→Result", n >= 3
                && isMessage(listener.events.get(n - 3), MessageType.STATE)
                && isMessage(listener.events.get(n - 2), MessageType.DEAD)
                && listener.events.get(n - 1) instanceof RoundResult, describeTail(listener));
        Message state = (Message) listener.events.get(n - 3);
        assertEquals("最终 STATE it 仍含未拾取道具 2,1,P", "2,1,P", state.getField(7));
        assertEquals("最终 STATE pl 死亡玩家 power 仍 1",
                "1,2000,1000,R,0,1,1,1,0", state.getField(4));
    }

    /** 超时 tick 同时发生最后死亡：先执行死亡结算，结果按死亡（LAST_SURVIVOR）而非 TIMEOUT。 */
    private static void testTimeoutTickLastDeathDeathPriority() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 42L, listener);
        advance(room, 150);
        advance(room, 8850); // tick9000
        assertEquals("tick9000", 9000, room.getTickCounter());
        PlayerEntity a = room.getPlayers().get(0);
        PlayerEntity b = room.getPlayers().get(1);
        movePlayerTo(b, 2, 1);
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick9001 放泡 → tick9150（PLAYING 限时归零同 tick）爆炸
        movePlayerTo(a, 13, 11);
        advance(room, 149); // tick9150

        assertEquals("共 9150 tick", 9150, room.getTickCounter());
        check("B 在超时 tick 被水柱淘汰", !b.isAlive(), "");
        check("A 存活", a.isAlive(), "");
        assertEquals("结果 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("死亡结果优先：LAST_SURVIVOR 而非 TIMEOUT", RoundResult.LAST_SURVIVOR, result.reason());
        assertEquals("winner=A(1)", 1, result.winnerId());
        assertEquals("stats：A 存活至 180000，B 死亡于 180000", "1,1,180000,1;2,0,180000,0", result.stats());

        List<Message> deads = messagesOfType(listener, MessageType.DEAD);
        assertEquals("1 条 DEAD", 1, deads.size());
        assertEquals("DEAD playerId=2", "2", deads.get(0).getField(0));
        assertEquals("DEAD killerId=1", "1", deads.get(0).getField(1));
        int n = listener.events.size();
        check("末尾 STATE→DEAD→Result", n >= 3
                && isMessage(listener.events.get(n - 3), MessageType.STATE)
                && isMessage(listener.events.get(n - 2), MessageType.DEAD)
                && listener.events.get(n - 1) instanceof RoundResult, describeTail(listener));
        Message state = (Message) listener.events.get(n - 3);
        assertEquals("最终 STATE phase 仍为 1", "1", state.getField(1));
        assertEquals("最终 STATE remain=0", "0", state.getField(2));
        assertEquals("最终 STATE pl A kills=1",
                "1,13000,11000,D,1,1,1,1,1", playerEntry(state.getField(4), 1));
        assertEquals("最终 STATE pl B alive=0",
                "2,2000,1000,D,0,1,1,1,0", playerEntry(state.getField(4), 2));
    }

    /** 单玩家无事件（无死亡/离开/未到时限）不自动结束（不无条件判"存活≤1"）。 */
    private static void testSinglePlayerNoEventsDoesNotAutoEnd() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener);
        advance(room, 150);
        advance(room, 100); // tick250，PLAYING elapsed=2000ms
        check("单玩家无事件不自动结束", !room.isFinished() && !room.isRoundOver(), "");
        assertEquals("仍处于 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());
        check("无 onRoundOver", listener.results.isEmpty(), "");
        assertEquals("无 DEAD", 0, messagesOfType(listener, MessageType.DEAD).size());
        check("玩家存活", room.getPlayers().get(0).isAlive(), "");
        // 原快照节奏不变：COUNTDOWN 75 + PLAYING 偶数 tick 152..250 共 50 = 125
        assertEquals("快照数量保持原节奏 125", 125, listener.messages.size());
        Message last = listener.messages.get(listener.messages.size() - 1);
        assertEquals("最后快照序号 125", "125", last.getField(0));
        assertEquals("last phase=1", "1", last.getField(1));
        assertEquals("last remain=178000", "178000", last.getField(2));
    }

    /** PlayerLeft：不伪装水柱死亡、不发 DEAD；离开者保留在 players 且 alive=0、survivedMs 为离开时 elapsed；
     *  3 人 2 人离开剩 1 人 → OPPONENTS_LEFT；全部离开不产生 GAME_OVER。 */
    private static void testPlayerLeftOpponentsLeftStatsAndAllLeftNoGameOver() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(
                new Member(1, "A"), new Member(2, "B"), new Member(3, "C")), 42L, listener);
        advance(room, 150);
        advance(room, 49); // tick199
        PlayerEntity p1 = room.getPlayers().get(0);
        PlayerEntity p2 = room.getPlayers().get(1);
        PlayerEntity p3 = room.getPlayers().get(2);

        // tick200 elapsed=1000：处理 A 离开；剩 B、C 两人存活不结束
        room.onPlayerLeft(1);
        room.tick(); // tick200
        check("离开者 A alive=0 且仍在 players", !p1.isAlive() && room.getPlayers().contains(p1), "");
        assertEquals("A.survivedMs=离开时 elapsed 1000", 1000, p1.getSurvivedMs());
        check("离开不发 DEAD", messagesOfType(listener, MessageType.DEAD).isEmpty(), "");
        check("剩 2 人未结算", listener.results.isEmpty() && !room.isFinished(), "");
        Message afterFirstLeave = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick200 快照反映 A alive=0", "0", playerEntry(afterFirstLeave.getField(4), 1).split(",")[4]);

        // tick201 elapsed=1020：处理 B 离开；非离开玩家只剩 C（存活）→ OPPONENTS_LEFT winner=C
        int statesBefore = listener.messages.size();
        room.onPlayerLeft(2);
        room.tick(); // tick201
        assertEquals("B.survivedMs=离开时 elapsed 1020", 1020, p2.getSurvivedMs());
        assertEquals("结果 1 次", 1, listener.results.size());
        RoundResult result = listener.results.get(0);
        assertEquals("OPPONENTS_LEFT", RoundResult.OPPONENTS_LEFT, result.reason());
        assertEquals("存活剩余者 C 胜 winner=3", 3, result.winnerId());
        assertEquals("离开者保留在 stats 且 alive=0、survivedMs 为离开时值",
                "1,0,1000,0;2,0,1020,0;3,0,1020,1", result.stats());
        assertEquals("C.survivedMs=回合结束 elapsed 1020", 1020, p3.getSurvivedMs());
        check("离开不产生 DEAD", messagesOfType(listener, MessageType.DEAD).isEmpty(), "");
        assertEquals("无死亡不补发额外 STATE", statesBefore, listener.messages.size());
        check("末尾事件为 RoundResult（无死亡直接结束）",
                listener.events.get(listener.events.size() - 1) == result, "");
        check("回合结束", room.isRoundOver() && room.getPhase() == GameRoom.Phase.OVER, "");

        // 全部玩家离开：不产生 GAME_OVER
        RecordingListener l2 = new RecordingListener();
        GameRoom room2 = new GameRoom(List.of(new Member(1, "A"), new Member(2, "B")), 42L, l2);
        advance(room2, 150);
        room2.onPlayerLeft(1);
        room2.onPlayerLeft(2);
        room2.tick(); // tick151 elapsed=20
        check("全部离开不产生 onRoundOver", l2.results.isEmpty(), "");
        check("全部离开无 DEAD", messagesOfType(l2, MessageType.DEAD).isEmpty(), "");
        check("全部离开后回合未产生 GAME_OVER", !room2.isRoundOver(), "");
        check("全部离开者 alive=0 保留在 players",
                !room2.getPlayers().get(0).isAlive() && !room2.getPlayers().get(1).isAlive(), "");
        assertEquals("离开时 elapsed 20", 20, room2.getPlayers().get(0).getSurvivedMs());
        advance(room2, 5);
        check("后续 tick 仍不产生 GAME_OVER", l2.results.isEmpty(), "");
    }

    // ---------------- 辅助 ----------------

    private static final class RecordingListener implements RoundListener {
        final List<Object> events = new ArrayList<>();
        final List<Message> messages = new ArrayList<>();
        final List<RoundResult> results = new ArrayList<>();

        @Override
        public void broadcast(Message message) {
            events.add(message);
            messages.add(message);
        }

        @Override
        public void onRoundOver(RoundResult result) {
            events.add(result);
            results.add(result);
        }
    }

    /** 测试用固定序列随机源：按顺序返回预设的 nextInt(100) 结果。 */
    private static final class SequenceRandom extends Random {
        private final int[] values;
        private int index = 0;

        SequenceRandom(int... values) {
            this.values = values;
        }

        @Override
        public int nextInt(int bound) {
            if (index >= values.length) {
                throw new AssertionError("SequenceRandom 预设值已用尽（bound=" + bound + "）");
            }
            int value = values[index++];
            if (value < 0 || value >= bound) {
                throw new AssertionError("SequenceRandom 值 " + value + " 超出 bound=" + bound);
            }
            return value;
        }
    }

    private static void advance(GameRoom room, int ticks) {
        for (int i = 0; i < ticks; i++) {
            room.tick();
        }
    }

    /** 测试辅助：把空闲玩家直接放到指定格（保持空闲状态与统一朝向 D）。 */
    private static void movePlayerTo(PlayerEntity p, int x, int y) {
        p.startStep(Direction.DOWN, x, y);
        p.advanceElapsed(1000);
        p.finishStep();
    }

    private static boolean isMessage(Object event, MessageType type) {
        return event instanceof Message m && m.getType() == type;
    }

    private static List<Message> messagesOfType(RecordingListener listener, MessageType type) {
        List<Message> result = new ArrayList<>();
        for (Message m : listener.messages) {
            if (m.getType() == type) {
                result.add(m);
            }
        }
        return result;
    }

    private static String playerEntry(String plField, int playerId) {
        String prefix = playerId + ",";
        for (String item : plField.split(";")) {
            if (item.startsWith(prefix)) {
                return item;
            }
        }
        return "missing";
    }

    private static String describeTail(RecordingListener listener) {
        List<Object> events = listener.events;
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, events.size() - 5); i < events.size(); i++) {
            Object e = events.get(i);
            if (e instanceof Message m) {
                sb.append(m.getType()).append(" ");
            } else if (e instanceof RoundResult r) {
                sb.append("RESULT:").append(r.reason()).append(" ");
            }
        }
        return sb.toString();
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
