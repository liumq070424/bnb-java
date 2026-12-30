package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * S-08 水泡放置与倒计时管理测试（手动 tick 推进，不真实等待）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.BombManagerTest}。
 * 覆盖：初始水泡上限 1、maxBombs=3 放满后再按无效、explodeNow 后活跃数减 1 可再放且幂等、
 * 同格/移动中/死亡/倒计时/结束阶段无效、id 每局从 1、同 tick 到期按 id 升序、引信递减与快照 bm 格式、
 * power 锁定、真实 BombManager 接入后移动不能进入水泡格且可从脚下泡离开、BOMB 经 GameRoom 输入生效、
 * 多个泡的 bm 排序、受控 setPower/setMaxBombs 范围校验。
 */
public final class BombManagerTest {

    private static int passed = 0;
    private static int failed = 0;

    private BombManagerTest() {
    }

    public static void main(String[] args) {
        testInitialPlacementAndDefaults();
        testMaxBombsLimitAndExplodeNowReleasesSlot();
        testSameCellAndInvalidPlayerStates();
        testBombIdsPerGameAndIndependentManagers();
        testFuseAdvanceExpiryOrderAndIdempotentExplodeNow();
        testPowerLockedAndControlledSetters();
        testGameRoomBombInputAndSnapshotTiming();
        testGameRoomMultipleBombsSnapshotOrdered();
        testGameRoomInvalidBombInputs();
        testRealBombManagerMovementIntegration();
        testOwnerDeathDoesNotStopBombFuse();

        System.out.println("========================================");
        System.out.println("BombManagerTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 初始上限 1；放置成功字段初值（id=1、fuse=3000、power 锁定、占用查询）。 */
    private static void testInitialPlacementAndDefaults() {
        BombManager manager = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 1);
        assertEquals("初始 maxBombs=1", 1, p.getMaxBombs());
        assertEquals("初始 power=1", 1, p.getPower());
        check("初始存活", p.isAlive(), "");

        check("初始放置成功", manager.tryPlace(p), "");
        List<Bomb> active = manager.active();
        assertEquals("活跃水泡 1 个", 1, active.size());
        Bomb b = active.get(0);
        assertEquals("水泡 id=1", 1, b.getId());
        assertEquals("水泡 cx=1", 1, b.getCx());
        assertEquals("水泡 cy=1", 1, b.getCy());
        assertEquals("水泡 ownerId=1", 1, b.getOwnerId());
        assertEquals("水泡 power=1", 1, b.getPower());
        assertEquals("直接单测初始引信 3000", GameConfig.BOMB_DELAY_MS, b.getFuseRemainMs());
        assertEquals("直接单测初始引信 3000（常量）", 3000, b.getFuseRemainMs());
        check("未爆炸", !b.isExploded(), "");
        check("占用查询 hasBombAt(1,1)", manager.hasBombAt(1, 1), "");
        check("占用查询 hasBombAt(2,1)=false", !manager.hasBombAt(2, 1), "");
        Optional<Bomb> at = manager.bombAt(1, 1);
        check("bombAt(1,1) 存在", at.isPresent() && at.get() == b, "");
        check("bombAt(2,1) 为空", manager.bombAt(2, 1).isEmpty(), "");
        assertEquals("activeCountOf(1)=1", 1, manager.activeCountOf(1));
        assertEquals("activeCountOf(2)=0", 0, manager.activeCountOf(2));
        assertEquals("bomb 快照项", "1,1,1,3000,1,1", b.encodeSnapshot());

        // 初始上限 1：同格再按无效（同格也占用）
        check("上限 1 同格再放无效", !manager.tryPlace(p), "");
        assertEquals("活跃水泡仍 1 个", 1, manager.active().size());
    }

    /** maxBombs=3 放满后再按无效；explodeNow 后活跃数减 1 可再放（id 继续自增）。 */
    private static void testMaxBombsLimitAndExplodeNowReleasesSlot() {
        BombManager manager = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 1);
        p.setMaxBombs(3);
        assertEquals("maxBombs=3", 3, p.getMaxBombs());

        check("第 1 个放 (1,1)", manager.tryPlace(p), "");
        check("第 2 个放 (2,1)", moveToAndPlace(manager, p, 2, 1), "");
        check("第 3 个放 (3,1)", moveToAndPlace(manager, p, 3, 1), "");
        assertEquals("活跃水泡 3 个", 3, manager.active().size());
        assertEquals("activeCountOf=3", 3, manager.activeCountOf(1));
        List<Bomb> active = manager.active();
        assertEquals("id 依次 1,2,3",
                "1,2,3", active.get(0).getId() + "," + active.get(1).getId() + "," + active.get(2).getId());

        // 放满 3 个后到空格再按无效
        movePlayerTo(p, 4, 1);
        check("maxBombs=3 放满后第 4 个无效", !manager.tryPlace(p), "");
        assertEquals("活跃水泡仍 3 个", 3, manager.active().size());
        check("(4,1) 无泡", !manager.hasBombAt(4, 1), "");

        // explodeNow 第 2 个：活跃数减 1、占用移除、可再放
        Bomb second = active.get(1);
        manager.explodeNow(second);
        check("explodeNow 标记已爆炸", second.isExploded(), "");
        assertEquals("explodeNow 后活跃数 2", 2, manager.active().size());
        assertEquals("explodeNow 后 activeCountOf=2", 2, manager.activeCountOf(1));
        check("explodeNow 后 (2,1) 占用释放", !manager.hasBombAt(2, 1), "");
        check("explodeNow 后 bombAt(2,1) 为空", manager.bombAt(2, 1).isEmpty(), "");
        check("其余水泡仍活跃", manager.hasBombAt(1, 1) && manager.hasBombAt(3, 1), "");

        check("explodeNow 后可再放", manager.tryPlace(p), "");
        List<Bomb> after = manager.active();
        assertEquals("新泡 id 继续自增为 4", 4, after.get(after.size() - 1).getId());
        assertEquals("新泡在 (4,1)", "4,1", after.get(after.size() - 1).getCx() + "," + after.get(after.size() - 1).getCy());
        assertEquals("active 按 id 升序 1,3,4",
                "1,3,4", after.get(0).getId() + "," + after.get(1).getId() + "," + after.get(2).getId());
        assertEquals("activeCountOf 恢复 3", 3, manager.activeCountOf(1));

        // 幂等：重复 explodeNow 不重复减少
        manager.explodeNow(second);
        assertEquals("重复 explodeNow 活跃数仍 3", 3, manager.active().size());
        manager.explodeNow(null);

        // 另一个玩家独立计数与上限
        PlayerEntity p2 = new PlayerEntity(2, "b", 1, 5, 1);
        check("另一玩家可放置", manager.tryPlace(p2), "");
        assertEquals("另一玩家 activeCountOf=1", 1, manager.activeCountOf(2));
        assertEquals("玩家1 activeCountOf 仍 3", 3, manager.activeCountOf(1));
        check("另一玩家上限 1 已满再放无效", !moveToAndPlace(manager, p2, 6, 1), "");
    }

    /** 同格（另一玩家）、移动中、死亡、null 均不能放置。 */
    private static void testSameCellAndInvalidPlayerStates() {
        BombManager manager = new BombManager();
        PlayerEntity p1 = new PlayerEntity(1, "a", 0, 1, 1);
        PlayerEntity p2 = new PlayerEntity(2, "b", 1, 1, 1);
        check("玩家1 放泡成功", manager.tryPlace(p1), "");
        check("玩家2 同格放泡失败", !manager.tryPlace(p2), "");
        assertEquals("同格失败不新增水泡", 1, manager.active().size());
        assertEquals("玩家2 计数仍 0", 0, manager.activeCountOf(2));
        manager.explodeNow(manager.bombAt(1, 1).orElseThrow());
        check("同格释放后玩家2 可放", manager.tryPlace(p2), "");
        Bomb b2 = manager.active().get(0);
        assertEquals("玩家2 的水泡 id=2", 2, b2.getId());
        assertEquals("玩家2 的水泡 ownerId=2", 2, b2.getOwnerId());

        // 移动中无效
        BombManager m2 = new BombManager();
        PlayerEntity moving = new PlayerEntity(1, "a", 0, 1, 1);
        moving.startStep(Direction.RIGHT, 2, 1);
        check("移动中放置无效", !m2.tryPlace(moving), "");
        assertEquals("移动中不生成水泡", 0, m2.active().size());
        moving.advanceElapsed(1000);
        moving.finishStep();
        check("移动到格子空闲后可放置", m2.tryPlace(moving), "");
        assertEquals("空闲放置成功 1 个", 1, m2.active().size());

        // 死亡无效
        BombManager m3 = new BombManager();
        PlayerEntity dead = new PlayerEntity(1, "a", 0, 1, 1);
        dead.markDead();
        check("死亡玩家放置无效", !m3.tryPlace(dead), "");
        assertEquals("死亡玩家不生成水泡", 0, m3.active().size());

        // 移动中死亡冻结也无效
        PlayerEntity frozen = new PlayerEntity(2, "b", 0, 1, 1);
        frozen.startStep(Direction.RIGHT, 2, 1);
        frozen.advanceElapsed(60);
        frozen.markDead();
        check("移动中死亡冻结玩家放置无效", !m3.tryPlace(frozen), "");
        assertEquals("冻结玩家不生成水泡", 0, m3.active().size());

        // null
        check("null 玩家放置无效", !m3.tryPlace(null), "");
    }

    /** 每局 id 从 1 开始；不同管理器互不影响。 */
    private static void testBombIdsPerGameAndIndependentManagers() {
        BombManager a = new BombManager();
        BombManager b = new BombManager();
        PlayerEntity pa = new PlayerEntity(1, "a", 0, 1, 1);
        PlayerEntity pb = new PlayerEntity(1, "a", 0, 1, 1);
        pa.setMaxBombs(2);
        check("管理器 A 首次放置", a.tryPlace(pa), "");
        check("管理器 B 首次放置", b.tryPlace(pb), "");
        assertEquals("管理器 A 首个 id=1", 1, a.active().get(0).getId());
        assertEquals("管理器 B 首个 id=1", 1, b.active().get(0).getId());
        check("管理器 A 第二次放置", moveToAndPlace(a, pa, 2, 1), "");
        assertEquals("管理器 A 第二个 id=2", 2, a.active().get(1).getId());
        assertEquals("管理器 B 仍只有 1 个", 1, b.active().size());
    }

    /** 引信每 tick 递减 20；同 tick 到期按 id 升序移出并返回；explodeNow 幂等且不重复到期。 */
    private static void testFuseAdvanceExpiryOrderAndIdempotentExplodeNow() {
        BombManager manager = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 1);
        p.setMaxBombs(3);
        p.setPower(2);
        check("放第 1 个", manager.tryPlace(p), "");
        check("放第 2 个", moveToAndPlace(manager, p, 2, 1), "");
        check("放第 3 个", moveToAndPlace(manager, p, 3, 1), "");

        List<Bomb> expired = manager.advance(1);
        check("第 1 次 advance 无到期", expired.isEmpty(), "");
        for (Bomb b : manager.active()) {
            assertEquals("advance 后引信 2980（id=" + b.getId() + "）", 2980, b.getFuseRemainMs());
        }
        manager.advance(2);
        for (Bomb b : manager.active()) {
            assertEquals("2 次 advance 后引信 2960（id=" + b.getId() + "）", 2960, b.getFuseRemainMs());
        }
        assertEquals("2960/2 快照项", "1,1,1,2960,2,1", manager.active().get(0).encodeSnapshot());

        // 继续推进 147 次（总计 149 次，引信 20ms）
        for (int k = 3; k <= 149; k++) {
            check("第 " + k + " 次 advance 未到期", manager.advance(k).isEmpty(), "");
        }
        assertEquals("149 次后引信 20", 20, manager.active().get(0).getFuseRemainMs());
        assertEquals("149 次后活跃 3 个", 3, manager.active().size());

        // 第 150 次：3 个同 tick 到期，按 id 升序返回
        List<Bomb> all = manager.advance(150);
        assertEquals("第 150 次到期 3 个", 3, all.size());
        assertEquals("到期按 id 升序 1,2,3",
                "1,2,3", all.get(0).getId() + "," + all.get(1).getId() + "," + all.get(2).getId());
        for (Bomb b : all) {
            assertEquals("到期水泡 remainMs=0（id=" + b.getId() + "）", 0, b.getFuseRemainMs());
        }
        check("到期后活跃列表为空", manager.active().isEmpty(), "");
        assertEquals("到期后 activeCountOf=0", 0, manager.activeCountOf(1));
        check("到期后占用全部释放",
                !manager.hasBombAt(1, 1) && !manager.hasBombAt(2, 1) && !manager.hasBombAt(3, 1), "");
        check("到期后 bombAt 为空", manager.bombAt(1, 1).isEmpty(), "");
        check("再 advance 无到期", manager.advance(151).isEmpty(), "");
        check("到期水泡再次 explodeNow 无副作用", noThrow(() -> manager.explodeNow(all.get(0))), "");

        // explodeNow 幂等：不重复引爆、不重复到期
        BombManager m = new BombManager();
        PlayerEntity q = new PlayerEntity(1, "a", 0, 1, 1);
        q.setMaxBombs(2);
        check("idempotent 放泡1", m.tryPlace(q), "");
        check("idempotent 放泡2", moveToAndPlace(m, q, 2, 1), "");
        for (int k = 0; k < 5; k++) {
            m.advance(k);
        }
        Bomb b1 = m.bombAt(1, 1).orElseThrow();
        Bomb b2 = m.bombAt(2, 1).orElseThrow();
        assertEquals("explodeNow 前两条引信 2900", 2900, b1.getFuseRemainMs());
        m.explodeNow(b1);
        check("explodeNow 后 b1 标记已爆炸", b1.isExploded(), "");
        check("explodeNow 后占用移除", !m.hasBombAt(1, 1), "");
        assertEquals("explodeNow 后活跃 1 个", 1, m.active().size());
        assertEquals("explodeNow 后 activeCountOf=1", 1, m.activeCountOf(1));
        m.explodeNow(b1);
        m.explodeNow(b1);
        assertEquals("重复 explodeNow 活跃仍 1 个", 1, m.active().size());
        assertEquals("重复 explodeNow 不影响 b2", b2, m.active().get(0));
        check("b2 未被标记爆炸", !b2.isExploded(), "");
        // 推进剩余 145 次：b1 不再被 decrement/返回，b2 到期时只返回 b2
        List<Bomb> expired2 = new ArrayList<>();
        for (int k = 0; k < 150; k++) {
            expired2.addAll(m.advance(k));
        }
        assertEquals("已 explodeNow 的 b1 不会重复到期", 1, expired2.size());
        assertEquals("仅 b2 到期", b2.getId(), expired2.get(0).getId());
        check("b2 到期后活跃为空", m.active().isEmpty(), "");
    }

    /** power 在放置时锁定；setPower/setMaxBombs 受控范围校验。 */
    private static void testPowerLockedAndControlledSetters() {
        BombManager manager = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 1);
        p.setMaxBombs(2);
        p.setPower(3);
        check("power=3 放第 1 个", manager.tryPlace(p), "");
        Bomb b1 = manager.active().get(0);
        assertEquals("第 1 个 power 锁定 3", 3, b1.getPower());
        p.setPower(5);
        assertEquals("玩家改 power=5 后已放水泡 power 仍 3", 3, b1.getPower());
        assertEquals("已放水泡快照 power 仍 3 与 ownerId", "1,1,1,3000,3,1", b1.encodeSnapshot());
        check("第 2 个放泡", moveToAndPlace(manager, p, 2, 1), "");
        Bomb b2 = manager.active().get(1);
        assertEquals("第 2 个 power 使用新值 5", 5, b2.getPower());
        assertEquals("第 2 个快照项", "2,2,1,3000,5,1", b2.encodeSnapshot());

        // 受控范围校验
        check("setPower(0) 抛 IllegalArgumentException",
                throwsIllegal(() -> p.setPower(0)), "");
        check("setPower(6) 抛 IllegalArgumentException",
                throwsIllegal(() -> p.setPower(GameConfig.MAX_EXPLOSION_RANGE + 1)), "");
        check("非法 setPower 后 power 保持 5", p.getPower() == 5, "power=" + p.getPower());
        check("setMaxBombs(0) 抛 IllegalArgumentException",
                throwsIllegal(() -> p.setMaxBombs(0)), "");
        check("setMaxBombs(6) 抛 IllegalArgumentException",
                throwsIllegal(() -> p.setMaxBombs(GameConfig.MAX_BOMB_LIMIT + 1)), "");
        check("非法 setMaxBombs 后 maxBombs 保持 2", p.getMaxBombs() == 2, "maxBombs=" + p.getMaxBombs());
        p.setPower(1);
        p.setPower(GameConfig.MAX_EXPLOSION_RANGE);
        p.setMaxBombs(GameConfig.INITIAL_BOMB_LIMIT);
        p.setMaxBombs(GameConfig.MAX_BOMB_LIMIT);
        assertEquals("合法边界设置生效：power=5", 5, p.getPower());
        assertEquals("合法边界设置生效：maxBombs=5", 5, p.getMaxBombs());
    }

    /** BOMB 经 GameRoom 输入生效；放置同 tick ③ 立即推进 20ms；STATE bm 格式与到期清空。 */
    private static void testGameRoomBombInputAndSnapshotTiming() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 42L, listener);
        check("GameRoom 默认创建本局 BombManager", room.getBombManager() != null, "");
        advance(room, 150);
        assertEquals("tick150 后 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());
        listener.messages.clear();

        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151：① 放置，③ 同 tick 推进 20ms
        BombManager bombs = room.getBombManager();
        assertEquals("BOMB 输入生效：活跃 1 个", 1, bombs.active().size());
        Bomb b = bombs.active().get(0);
        assertEquals("水泡 id=1", 1, b.getId());
        assertEquals("水泡在 (1,1)", "1,1", b.getCx() + "," + b.getCy());
        assertEquals("放置同 tick ③ 推进 20ms：2980", 2980, b.getFuseRemainMs());
        assertEquals("tick151 奇数不广播", 0, listener.messages.size());

        room.tick(); // tick152：再推进 20ms → 2960，并广播快照
        assertEquals("tick152 引信 2960", 2960, b.getFuseRemainMs());
        assertEquals("tick152 广播 1 个快照", 1, listener.messages.size());
        Message state = listener.messages.get(0);
        assertEquals("STATE tick=76", "76", state.getField(0));
        assertEquals("STATE phase=1", "1", state.getField(1));
        assertEquals("STATE remain=179960", "179960", state.getField(2));
        assertEquals("STATE pl 玩家仍在出生点",
                "1,1000,1000,D,1,1,1,1,0;2,13000,1000,D,1,1,1,1,0", state.getField(4));
        assertEquals("STATE bm 格式 id,cx,cy,remainMs,power,ownerId", "1,1,1,2960,1,1", state.getField(5));
        assertEquals("STATE bl 仍为空", "", state.getField(6));
        assertEquals("STATE it 仍为空", "", state.getField(7));

        // 玩家离开 (1,1) 爆炸范围到 (3,1)，避免 S-11 水柱淘汰结束回合（清掉 (3,1) 可能的软箱）
        room.getMap().destroyBox(3, 1);
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        advance(room, 10); // tick153..162：落到 (2,1) 并继续走向 (3,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 10); // tick163..172：落到 (3,1) 停住
        assertEquals("玩家离开爆炸范围到达 (3,1)", "3,1",
                room.getPlayers().get(0).getX() + "," + room.getPlayers().get(0).getY());

        // 继续推进至 tick300：共 150 次 advance（tick151..300），引信归零到期移出并产生水柱
        advance(room, 128); // 172 + 128 = 300
        assertEquals("tick300 到期后活跃列表为空", 0, bombs.active().size());
        check("玩家与水柱共存：无人死亡回合继续", room.getPlayers().get(0).isAlive()
                && room.getPlayers().get(1).isAlive(), "");
        check("tick300 到期后占用释放", !bombs.hasBombAt(1, 1), "");
        Message at300 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick300 快照 tick=150", "150", at300.getField(0));
        assertEquals("到期水泡不再出现在 bm，保留空字段", "", at300.getField(5));
        // 爆炸当 tick：水柱覆盖 (1,1) 及可通行邻格 (2,1),(1,2)，idx 按升序且新水柱记为 400ms
        assertEquals("爆炸当 tick bl 非空（16=(1,1),17=(2,1),31=(1,2)）",
                "16,400;17,400;31,400", at300.getField(6));
        assertEquals("bl 不重复（每格一项）", 3, at300.getField(6).split(";").length);
        assertEquals("STATE it 仍为空", "", at300.getField(7));

        // 水柱持续 400ms：20 tick 后消失，bl 恢复空字段
        advance(room, 20); // tick320
        Message at320 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick320 快照 tick=160", "160", at320.getField(0));
        assertEquals("爆炸 20 tick 后 bl 清空", "", at320.getField(6));
        assertEquals("tick320 it 仍为空", "", at320.getField(7));
    }

    /** 多个泡的 bm 按 id 升序（与玩家槽位/坐标无关）；power 取自各自放置时；每局 id 从 1。 */
    private static void testGameRoomMultipleBombsSnapshotOrdered() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 42L, listener);
        advance(room, 150);
        PlayerEntity p1 = room.getPlayers().get(0);
        PlayerEntity p2 = room.getPlayers().get(1);
        p1.setPower(3);
        p2.setPower(2);
        listener.messages.clear();

        // 同一 tick 内先消费玩家2 的放泡、再消费玩家1 的放泡 → id1 属于玩家2(13,1)，id2 属于玩家1(1,1)
        room.enqueueInput(2, new Message(MessageType.BOMB));
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151
        List<Bomb> active = room.getBombManager().active();
        assertEquals("同时放 2 个泡", 2, active.size());
        assertEquals("id1 属于先消费的玩家2", "1,2,13,1", active.get(0).getId() + "," + active.get(0).getOwnerId()
                + "," + active.get(0).getCx() + "," + active.get(0).getCy());
        assertEquals("id2 属于玩家1", "2,1,1,1", active.get(1).getId() + "," + active.get(1).getOwnerId()
                + "," + active.get(1).getCx() + "," + active.get(1).getCy());
        assertEquals("id1 power=2", 2, active.get(0).getPower());
        assertEquals("id2 power=3", 3, active.get(1).getPower());

        room.tick(); // tick152 快照
        Message state = listener.messages.get(listener.messages.size() - 1);
        assertEquals("bm 按 id 升序拼接（与坐标无关）",
                "1,13,1,2960,2,2;2,1,1,2960,3,1", state.getField(5));
        assertEquals("pl 反映受控 power 设置",
                "1,1000,1000,D,1,3,1,1,0;2,13000,1000,D,1,2,1,1,0", state.getField(4));

        // 第二局 id 重新从 1 开始
        RecordingListener l2 = new RecordingListener();
        GameRoom room2 = new GameRoom(List.of(new Member(1, "alice")), 42L, l2);
        advance(room2, 150);
        room2.enqueueInput(1, new Message(MessageType.BOMB));
        room2.tick();
        List<Bomb> second = room2.getBombManager().active();
        assertEquals("新对局首个水泡 id 从 1 开始", 1, second.get(0).getId());
        assertEquals("新对局水泡初始推进后 2980", 2980, second.get(0).getFuseRemainMs());
    }

    /** 倒计时、移动中、死亡、结束阶段及不存在玩家的 BOMB 输入无效。 */
    private static void testGameRoomInvalidBombInputs() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener);
        PlayerEntity p = room.getPlayers().get(0);

        // 倒计时阶段丢弃
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick1 COUNTDOWN
        assertEquals("倒计时输入被丢弃不缓存", 0, room.getPendingInputCount());
        assertEquals("倒计时不生成水泡", 0, room.getBombManager().active().size());

        advance(room, 148); // tick149 仍 COUNTDOWN
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick150 切入 PLAYING，但属于倒计时阶段仍丢弃
        assertEquals("切入 PLAYING 同 tick 仍丢弃倒计时输入", 0, room.getProcessedInputCount());
        assertEquals("切入 PLAYING 同 tick 不生成水泡", 0, room.getBombManager().active().size());
        assertEquals("已切到 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());

        // 不存在玩家
        room.enqueueInput(999, new Message(MessageType.BOMB));
        room.tick(); // tick151
        assertEquals("不存在玩家的 BOMB 被忽略", 0, room.getBombManager().active().size());
        check("(1,1) 无泡", !room.getBombManager().hasBombAt(1, 1), "");

        // 移动中
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick(); // tick152 起步向右
        check("玩家已进入移动", p.isMoving(), "");
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick153 移动中放泡应无效
        assertEquals("移动中 BOMB 无效", 0, room.getBombManager().active().size());
        check("移动中未生成水泡占用", !room.getBombManager().hasBombAt(1, 1), "");

        // 死亡
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        room.tick(); // tick154
        p.markDead();
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick155
        assertTrue("死亡 BOMB 无效", room.getBombManager().active().isEmpty(), "");

        // 结束阶段：推进到 PLAYING 超时结束
        RecordingListener l2 = new RecordingListener();
        GameRoom room2 = new GameRoom(List.of(new Member(1, "alice")), 42L, l2);
        advance(room2, 150);
        assertEquals("room2 进入 PLAYING", GameRoom.Phase.PLAYING, room2.getPhase());
        while (!room2.isFinished()) {
            room2.tick();
        }
        assertEquals("room2 结束阶段 OVER", GameRoom.Phase.OVER, room2.getPhase());
        assertEquals("room2 超时结算回调一次（单玩家存活按 LAST_SURVIVOR 结束）", 1, l2.results.size());
        assertEquals("room2 结算原因 LAST_SURVIVOR", RoundResult.LAST_SURVIVOR, l2.results.get(0).reason());
        assertEquals("room2 结算 winner=1", 1, l2.results.get(0).winnerId());
        room2.enqueueInput(1, new Message(MessageType.BOMB));
        assertEquals("结束阶段 BOMB 直接丢弃不入队", 0, room2.getPendingInputCount());
        advance(room2, 5);
        assertEquals("结束阶段不生成水泡", 0, room2.getBombManager().active().size());
        check("结束阶段无占用", !room2.getBombManager().hasBombAt(1, 1), "");
    }

    /** 真实 BombManager 作为默认占用地：不能进入水泡格，但可从脚下水泡格离开；explodeNow 后恢复通行。 */
    private static void testRealBombManagerMovementIntegration() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);
        assertEquals("初始在 (1,1)", "1,1", p.getX() + "," + p.getY());

        // 在脚下 (1,1) 放泡
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151
        check("脚下 (1,1) 生成水泡", room.getBombManager().hasBombAt(1, 1), "");
        Bomb bomb = room.getBombManager().bombAt(1, 1).orElseThrow();

        // 站在水泡格上可以离开（只判定目标格 (2,1) 无泡）
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick(); // tick152 起步向右，从脚下水泡格离开
        check("站在水泡格上允许离开起步", p.isMoving(), "");
        assertEquals("离开水泡格朝向 R", Direction.RIGHT, p.getFacing());
        assertEquals("离开水泡格起步固定点 1100", 1100, p.fixedX());
        Message at152 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("离开时水泡仍在 bm 中（2960，含 ownerId）", "1,1,1,2960,1,1", at152.getField(5));

        // 松开 R，10 tick 落到 (2,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 9); // tick161
        assertEquals("离开水泡格后落到 (2,1)", "2,1", p.getX() + "," + p.getY());
        check("落位后停住", !p.isMoving(), "");

        // 按 L 试图返回 (1,1)：目标格有活跃水泡，被挡且朝向不变
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "1"));
        advance(room, 3); // tick162..164
        assertEquals("不能进入水泡格 (1,1)，停在 (2,1)", "2,1", p.getX() + "," + p.getY());
        check("被水泡挡后非移动", !p.isMoving(), "");
        assertEquals("被水泡挡不改变朝向（保持 R）", Direction.RIGHT, p.getFacing());
        assertEquals("被水泡挡方向栈保留 L", Direction.LEFT, p.peekDirection());

        // explodeNow 移除该泡后恢复通行
        room.getBombManager().explodeNow(bomb);
        check("explodeNow 标记已爆炸", bomb.isExploded(), "");
        check("explodeNow 后占用移除", !room.getBombManager().hasBombAt(1, 1), "");
        assertEquals("explodeNow 后 activeCountOf=0", 0, room.getBombManager().activeCountOf(1));
        room.tick(); // tick165：栈顶 L 目标 (1,1) 已可通行，起步返回
        check("explodeNow 后起步返回", p.isMoving(), "");
        assertEquals("返回更新朝向 L", Direction.LEFT, p.getFacing());
        assertEquals("返回起步固定点 1900", 1900, p.fixedX());
        advance(room, 9); // tick174 落到 (1,1)
        assertEquals("返回水泡原格 (1,1)", "1,1", p.getX() + "," + p.getY());
        check("返回后栈顶 L 撞左外墙停下", !p.isMoving(), "");
    }

    /** 主人死亡后已放置的水泡仍继续计时，并按时到期产生水柱（S-08 验收补充）。 */
    private static void testOwnerDeathDoesNotStopBombFuse() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151：放置并在 ③ 推进 20ms
        Bomb bomb = room.getBombManager().bombAt(1, 1).orElseThrow();
        assertEquals("放置同 tick 引信 2980", 2980, bomb.getFuseRemainMs());

        p.markDead();
        check("主人死亡", !p.isAlive(), "");
        room.tick(); // tick152
        assertEquals("主人死亡后水泡仍继续递减（2960）", 2960, bomb.getFuseRemainMs());

        advance(room, 8); // tick160：共 10 次推进
        assertEquals("死亡后 10 tick 引信 2800", 2800, bomb.getFuseRemainMs());
        assertEquals("死亡后水泡仍在活跃列表", 1, room.getBombManager().active().size());
        check("死亡后水泡仍在占用查询", room.getBombManager().hasBombAt(1, 1), "");
        Message at160 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick160 快照 pl alive=0", "1,1000,1000,D,0,1,1,1,0", at160.getField(4));
        assertEquals("tick160 快照 bm 仍在计时（含 ownerId）", "1,1,1,2800,1,1", at160.getField(5));

        advance(room, 140); // tick300：共 150 次推进，到期
        assertEquals("主人死亡后水泡仍按时到期", 0, room.getBombManager().active().size());
        Message at300 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("死亡主人水泡到期仍产生水柱", "16,400;17,400;31,400", at300.getField(6));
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

    private static void advance(GameRoom room, int ticks) {
        for (int i = 0; i < ticks; i++) {
            room.tick();
        }
    }

    /** 测试辅助：用 PlayerEntity 内部落位入口把玩家移到指定格（保持空闲状态）。 */
    private static void movePlayerTo(PlayerEntity p, int x, int y) {
        p.startStep(Direction.RIGHT, x, y);
        p.advanceElapsed(1000);
        p.finishStep();
    }

    private static boolean moveToAndPlace(BombManager manager, PlayerEntity p, int x, int y) {
        movePlayerTo(p, x, y);
        return manager.tryPlace(p);
    }

    private static boolean throwsIllegal(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static boolean noThrow(Runnable action) {
        try {
            action.run();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void assertTrue(String name, boolean condition, String detail) {
        check(name, condition, detail);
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
