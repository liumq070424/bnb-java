package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.ItemType;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.common.TileType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/**
 * S-10 软箱摧毁、道具掉落与拾取测试（手动 tick 推进，不真实等待）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.ItemManagerTest}。
 * 覆盖：固定种子掉落序列可复现、随机顺序与阈值/类型边界、10000 次统计分布、拾取 POWER/BOMB/SPEED
 * 属性 +1/满级消耗不变/事件、每格至多一个、本 tick 落位才拾取/连续移动不跳过/死亡不拾取、
 * 当轮及同 tick 连锁水柱免疫/水柱消失后仍可拾取/后续新爆炸销毁/旧道具被新水柱销毁、
 * GameRoom 集成 BOMB→箱毁→掉落入 it→落位拾取→it 更新、默认 seed 与注入 Random、STATE it 排序、
 * SPEED 下一步生效、BOMB 立即生效、POWER 只影响之后水泡。
 */
public final class ItemManagerTest {

    private static int passed = 0;
    private static int failed = 0;

    private ItemManagerTest() {
    }

    public static void main(String[] args) {
        testFixedSeedSequenceReproducible();
        testRandomOrderAndThresholds();
        testDropRateAndTypeDistribution10000();
        testPickupEffectsCapsAndEvents();
        testSameCellAtMostOneItem();
        testBlastProtectionBatchRulesDirect();
        testBlastProtectionBatchWithRealExplosionSystemChain();
        testGameRoomBoxDropImmunityAndPickup();
        testGameRoomDefaultSeedRandomDrop();
        testGameRoomStateItSorting();
        testGameRoomLandingOnlyContinuousAndSpeedNextStep();
        testGameRoomDeadPlayerSkipsPickup();
        testPowerOnlyFutureAndMaxBombsImmediate();

        System.out.println("========================================");
        System.out.println("ItemManagerTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 固定种子下掉落序列（格子→类型）完全可复现。 */
    private static void testFixedSeedSequenceReproducible() {
        ItemManager a = new ItemManager(new Random(20261223L));
        ItemManager b = new ItemManager(new Random(20261223L));
        for (int y = 1; y <= 10; y++) {
            for (int x = 1; x <= 13; x++) {
                a.onBoxDestroyed(x, y, 1);
                b.onBoxDestroyed(x, y, 1);
            }
        }
        check("固定种子有道具掉落", a.count() > 0, "count=" + a.count());
        assertEquals("同种子 130 次摧毁的地上道具表完全一致", a.items(), b.items());
        for (int y = 1; y <= 10; y++) {
            for (int x = 1; x <= 13; x++) {
                assertEquals("同种子 (" + x + "," + y + ") 类型一致",
                        a.itemAt(x, y), b.itemAt(x, y));
            }
        }
    }

    /** 随机顺序：先 nextInt(100) 判掉落（<30），掉落后再 nextInt(100) 选类型（0-39/40-79/80-99）。 */
    private static void testRandomOrderAndThresholds() {
        // 不掉落：仅调用一次 nextInt(100)
        SequenceRandom noDropRng = new SequenceRandom(30);
        ItemManager noDrop = new ItemManager(noDropRng);
        noDrop.onBoxDestroyed(2, 2, 1);
        check("roll=30 不掉落", noDrop.itemAt(2, 2).isEmpty(), "");
        assertEquals("不掉落只消耗 1 次 nextInt(100)", List.of(100), noDropRng.bounds);

        // 掉落边界与类型边界
        int[][] cases = {
                {29, 0, ItemType.POWER.ordinal()},
                {29, 39, ItemType.POWER.ordinal()},
                {29, 40, ItemType.BOMB.ordinal()},
                {29, 79, ItemType.BOMB.ordinal()},
                {29, 80, ItemType.SPEED.ordinal()},
                {29, 99, ItemType.SPEED.ordinal()}
        };
        ItemType[] byOrdinal = ItemType.values();
        for (int i = 0; i < cases.length; i++) {
            int dropRoll = cases[i][0];
            int typeRoll = cases[i][1];
            ItemType expected = byOrdinal[cases[i][2]];
            SequenceRandom rng = new SequenceRandom(dropRoll, typeRoll);
            ItemManager mgr = new ItemManager(rng);
            mgr.onBoxDestroyed(3, 3, 1);
            assertEquals("dropRoll=" + dropRoll + ",typeRoll=" + typeRoll + " → " + expected,
                    Optional.of(expected), mgr.itemAt(3, 3));
            assertEquals("掉落消耗 2 次 nextInt，均为 100",
                    List.of(100, 100), rng.bounds);
        }
    }

    /** 固定种子模拟 10000 次摧毁：掉落率 30%±2，类型分布 40/40/20±2（不含占位干扰）。 */
    private static void testDropRateAndTypeDistribution10000() {
        ItemManager mgr = new ItemManager(new Random(20261223L));
        PlayerEntity picker = new PlayerEntity(1, "stat", 0, 1, 1);
        int drops = 0;
        int power = 0;
        int bomb = 0;
        int speed = 0;
        for (int i = 0; i < 10000; i++) {
            mgr.onBoxDestroyed(1, 1, 1);
            Optional<ItemType> got = mgr.pickupAt(1, 1, picker);
            if (got.isPresent()) {
                drops++;
                switch (got.get()) {
                    case POWER -> power++;
                    case BOMB -> bomb++;
                    case SPEED -> speed++;
                }
            }
        }
        check("10000 次后地上清空（占位不干扰）", mgr.count() == 0, "count=" + mgr.count());
        check("有掉落样本", drops > 0, "drops=" + drops);
        double dropRate = drops / 10000.0;
        check("掉落率 30%±2%（实际 " + dropRate + "）", dropRate >= 0.28 && dropRate <= 0.32, "rate=" + dropRate);
        double powerRatio = power / (double) drops;
        double bombRatio = bomb / (double) drops;
        double speedRatio = speed / (double) drops;
        check("POWER 比例 40%±2%（实际 " + powerRatio + "）",
                Math.abs(powerRatio - 0.40) <= 0.02, "ratio=" + powerRatio);
        check("BOMB 比例 40%±2%（实际 " + bombRatio + "）",
                Math.abs(bombRatio - 0.40) <= 0.02, "ratio=" + bombRatio);
        check("SPEED 比例 20%±2%（实际 " + speedRatio + "）",
                Math.abs(speedRatio - 0.20) <= 0.02, "ratio=" + speedRatio);
    }

    /** 拾取三类道具属性 +1/地面移除/事件；属性 5 时仍消耗但不变；死亡/无道具不拾取。 */
    private static void testPickupEffectsCapsAndEvents() {
        // 三类道具正常拾取
        ItemType[] types = {ItemType.POWER, ItemType.BOMB, ItemType.SPEED};
        int[] typeRolls = {0, 40, 80};
        for (int i = 0; i < types.length; i++) {
            ItemType type = types[i];
            ItemManager mgr = new ItemManager(new SequenceRandom(0, typeRolls[i]));
            List<String> events = new ArrayList<>();
            mgr.setPickupListener((id, t) -> events.add(id + "," + t.getCode()));
            PlayerEntity p = new PlayerEntity(1, "a", 0, 5, 5);
            mgr.onBoxDestroyed(5, 5, 1);
            assertEquals("放置 " + type + " 成功", Optional.of(type), mgr.itemAt(5, 5));
            Optional<ItemType> got = mgr.pickupAt(5, 5, p);
            assertEquals("拾取返回 " + type, Optional.of(type), got);
            check("拾取后地面移除 " + type, mgr.itemAt(5, 5).isEmpty() && mgr.count() == 0, "");
            int expected = p.getId();
            assertEquals("拾取事件 " + expected + "," + type.getCode(),
                    List.of(expected + "," + type.getCode()), events);
            switch (type) {
                case POWER -> {
                    assertEquals("POWER 后 power=2", 2, p.getPower());
                    assertEquals("POWER 不影响 maxBombs", 1, p.getMaxBombs());
                    assertEquals("POWER 不影响 speed", 1, p.getSpeed());
                }
                case BOMB -> {
                    assertEquals("BOMB 后 maxBombs=2", 2, p.getMaxBombs());
                    assertEquals("BOMB 不影响 power", 1, p.getPower());
                    assertEquals("BOMB 不影响 speed", 1, p.getSpeed());
                }
                case SPEED -> {
                    assertEquals("SPEED 后 speed=2", 2, p.getSpeed());
                    assertEquals("SPEED 不影响 power", 1, p.getPower());
                    assertEquals("SPEED 不影响 maxBombs", 1, p.getMaxBombs());
                }
            }
        }

        // 属性为 5 时拾取仍消耗但不变
        for (int i = 0; i < types.length; i++) {
            ItemType type = types[i];
            ItemManager mgr = new ItemManager(new SequenceRandom(0, typeRolls[i]));
            List<String> events = new ArrayList<>();
            mgr.setPickupListener((id, t) -> events.add(id + "," + t.getCode()));
            PlayerEntity maxed = new PlayerEntity(1, "max", 0, 6, 6);
            maxed.setPower(5);
            maxed.setMaxBombs(5);
            maxed.setSpeed(5);
            mgr.onBoxDestroyed(6, 6, 1);
            Optional<ItemType> got = mgr.pickupAt(6, 6, maxed);
            assertEquals("满级仍拾取 " + type, Optional.of(type), got);
            check("满级拾取后地面移除 " + type, mgr.itemAt(6, 6).isEmpty(), "");
            assertEquals("满级拾取仍触发事件", 1, events.size());
            check("满级属性保持 5/5/5",
                    maxed.getPower() == 5 && maxed.getMaxBombs() == 5 && maxed.getSpeed() == 5,
                    maxed.getPower() + "/" + maxed.getMaxBombs() + "/" + maxed.getSpeed());
        }

        // 死亡玩家不拾取（道具保留、无事件）
        ItemManager deadMgr = new ItemManager(new SequenceRandom(0, 0));
        List<String> deadEvents = new ArrayList<>();
        deadMgr.setPickupListener((id, t) -> deadEvents.add(id + "," + t.getCode()));
        deadMgr.onBoxDestroyed(7, 7, 1);
        PlayerEntity dead = new PlayerEntity(1, "dead", 0, 7, 7);
        dead.markDead();
        check("死亡玩家 pickupAt 返回空", deadMgr.pickupAt(7, 7, dead).isEmpty(), "");
        check("死亡玩家不消耗道具", deadMgr.itemAt(7, 7).isPresent(), "");
        check("死亡玩家不触发拾取事件", deadEvents.isEmpty(), "");
        check("属性不变", dead.getPower() == 1, "");
        check("null 玩家返回空且不消耗", deadMgr.pickupAt(7, 7, null).isEmpty() && deadMgr.itemAt(7, 7).isPresent(), "");
        PlayerEntity alive = new PlayerEntity(2, "alive", 0, 7, 7);
        check("无道具格拾取返回空", deadMgr.pickupAt(8, 8, alive).isEmpty(), "");
    }

    /** 每格至多 1 个道具：重复掉落不覆盖已有道具。 */
    private static void testSameCellAtMostOneItem() {
        ItemManager mgr = new ItemManager(new SequenceRandom(0, 0, 0, 80));
        mgr.onBoxDestroyed(4, 4, 1); // POWER
        assertEquals("首次掉落 POWER", Optional.of(ItemType.POWER), mgr.itemAt(4, 4));
        mgr.onBoxDestroyed(4, 4, 1); // 第二次也判定掉落 SPEED，但同格已有
        assertEquals("同格仍只有 1 个", 1, mgr.count());
        assertEquals("同格保留已有 POWER 不被覆盖", Optional.of(ItemType.POWER), mgr.itemAt(4, 4));
        PlayerEntity p = new PlayerEntity(1, "a", 0, 4, 4);
        mgr.pickupAt(4, 4, p);
        check("拾取后清空", mgr.itemAt(4, 4).isEmpty() && mgr.count() == 0, "");
    }

    /** 保护批次直接测试：同批次不销毁、水柱消失后仍在、更新批次水柱销毁。 */
    private static void testBlastProtectionBatchRulesDirect() {
        ItemManager mgr = new ItemManager(new SequenceRandom(0, 0)); // POWER
        mgr.onBoxDestroyed(5, 5, 1);
        int idx = idx(5, 5);

        Map<Integer, BlastCell> sameBatch = Map.of(idx, new BlastCell(1, 1, 420, 1));
        mgr.expireUnderBlasts(sameBatch);
        check("当轮水柱（同批次）不销毁箱毁掉落道具", mgr.itemAt(5, 5).isPresent(), "");

        // 下一 tick 旧水柱仍在（批次仍为 1），道具保护批次为 1：仍不销毁
        mgr.expireUnderBlasts(Map.of(idx, new BlastCell(1, 1, 400, 1)));
        check("旧水柱持续期间不销毁该道具", mgr.itemAt(5, 5).isPresent(), "");

        // 水柱消失（无水柱）后道具仍留在地上
        mgr.expireUnderBlasts(Map.of());
        check("水柱消失后道具仍留在地上", mgr.itemAt(5, 5).isPresent(), "");

        // 其他格的水柱不影响
        mgr.expireUnderBlasts(Map.of(idx(6, 5), new BlastCell(1, 2, 420, 2)));
        check("其他格水柱不销毁该道具", mgr.itemAt(5, 5).isPresent(), "");

        // 之后新的爆炸在同一格产生水柱（批次 2 > 保护批次 1）→ 销毁
        mgr.expireUnderBlasts(Map.of(idx, new BlastCell(1, 2, 420, 2)));
        check("后续更新批次的新水柱覆盖该格时销毁道具", mgr.itemAt(5, 5).isEmpty(), "");

        // 早就在地上的道具（保护批次 1），被新爆炸批次 3 水柱覆盖 → 销毁
        ItemManager oldMgr = new ItemManager(new SequenceRandom(0, 40)); // BOMB
        oldMgr.onBoxDestroyed(2, 2, 1);
        check("早就在地上的道具建立", oldMgr.itemAt(2, 2).isPresent(), "");
        oldMgr.expireUnderBlasts(Map.of(idx(2, 2), new BlastCell(2, 5, 600, 3)));
        check("早已在地上、被新水柱覆盖的道具销毁", oldMgr.itemAt(2, 2).isEmpty(), "");
    }

    /** 真实 ExplosionSystem 批次：同 tick 连锁同批次不销毁；跨 tick 旧水柱不销毁；后续新爆炸批次销毁；保留 owner/seq。 */
    private static void testBlastProtectionBatchWithRealExplosionSystemChain() {
        GameMap map = openMap();
        ExplosionSystem system = new ExplosionSystem();
        BombManager bombs = new BombManager();
        PlayerEntity pA = new PlayerEntity(1, "A", 0, 5, 3);
        PlayerEntity pB = new PlayerEntity(2, "B", 1, 6, 3);
        check("A 放泡", bombs.tryPlace(pA), "");
        for (int i = 0; i < 10; i++) {
            List<Bomb> expired = bombs.advance(i);
            check("前 10 tick 无到期", expired.isEmpty(), "");
            system.process(expired, map, bombs);
        }
        check("B 放泡", bombs.tryPlace(pB), "");
        List<Bomb> expired = new ArrayList<>();
        for (int i = 0; i < 140; i++) {
            expired.addAll(bombs.advance(10 + i));
        }
        assertEquals("A 到期（连锁前）", 1, expired.size());
        ExplosionResult chainResult = system.process(expired, map, bombs);
        assertEquals("同 tick 连锁 A→B 分配 seq=2", 2, system.getLastSeq());
        int chainBatch = chainResult.getBlastBatch();
        int firstSeq = chainResult.getActiveBlasts().get(idx(5, 3)).seq();
        int secondSeq = chainResult.getActiveBlasts().get(idx(7, 3)).seq();
        assertEquals("A 来源格 (5,3) seq=1", 1, firstSeq);
        assertEquals("B 独占格 (7,3) 来源 seq=2", 2, secondSeq);
        for (BlastCell cell : chainResult.getActiveBlasts().values()) {
            assertEquals("连锁水柱同属当轮批次", chainBatch, cell.batch());
        }

        ItemManager items = new ItemManager(new SequenceRandom(0, 0, 0, 0)); // 两次均掉落 POWER
        items.onBoxDestroyed(5, 3, chainBatch);
        items.expireUnderBlasts(chainResult.getActiveBlasts());
        check("同 tick 链式水柱不销毁新掉落道具", items.itemAt(5, 3).isPresent(), "");

        // 后续空 tick 推进：旧水柱仍在但批次不更新，道具仍保留
        for (int i = 0; i < 2; i++) {
            ExplosionResult r = system.process(List.of(), map, bombs);
            items.expireUnderBlasts(r.getActiveBlasts());
        }
        check("旧水柱持续期间道具保留", items.itemAt(5, 3).isPresent(), "");

        // 后续新的爆炸在同一格产生水柱：批次更新，销毁道具；owner/seq 保持最小来源语义
        BombManager bombs2 = new BombManager();
        PlayerEntity pC = new PlayerEntity(3, "C", 2, 5, 3);
        check("后续新泡放 (5,3)", bombs2.tryPlace(pC), "");
        List<Bomb> laterExpired = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            laterExpired.addAll(bombs2.advance(i));
        }
        ExplosionResult laterResult = system.process(laterExpired, map, bombs2);
        check("后续新爆炸批次大于当轮批次", laterResult.getBlastBatch() > chainBatch,
                "chain=" + chainBatch + " later=" + laterResult.getBlastBatch());
        BlastCell merged = system.blastAt(5, 3).orElseThrow();
        assertEquals("S-11 ownerId 仍为最小 seq 来源（A=1）", 1, merged.ownerId());
        assertEquals("S-11 seq 仍为最小来源 seq=1", 1, merged.seq());
        assertEquals("最新批次更新为后续新爆炸批次", laterResult.getBlastBatch(), merged.batch());
        items.expireUnderBlasts(laterResult.getActiveBlasts());
        check("后续新爆炸在该格产生水柱时销毁旧道具", items.itemAt(5, 3).isEmpty(), "");

        // 该次新爆炸掉落的道具（保护批次 = 新批次）对当轮水柱免疫
        items.onBoxDestroyed(5, 3, laterResult.getBlastBatch());
        items.expireUnderBlasts(laterResult.getActiveBlasts());
        check("新爆炸当轮掉落的道具对新批次同轮水柱免疫", items.itemAt(5, 3).isPresent(), "");
    }

    /** GameRoom 集成：BOMB→箱毁→掉落→当轮水柱免疫→水柱消失仍可拾取→落位拾取→STATE it/pl 更新。 */
    private static void testGameRoomBoxDropImmunityAndPickup() {
        long seed = findSeedWithBoxesAt(new int[]{3, 1}, new int[]{4, 1});
        RecordingListener listener = new RecordingListener();
        ItemManager itemManager = new ItemManager(new SequenceRandom(0, 0)); // 掉落 POWER
        List<String> picks = new ArrayList<>();
        itemManager.setPickupListener((id, type) -> picks.add(id + "," + type.getCode()));
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), seed, listener, itemManager);
        check("getItemManager 返回注入实例", room.getItemManager() == itemManager, "");
        advance(room, 150);
        listener.messages.clear();
        PlayerEntity p = room.getPlayers().get(0);

        // 走到 (2,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick();
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 9); // tick160
        assertEquals("玩家到达 (2,1)", "2,1", p.getX() + "," + p.getY());

        // 放泡后离开 (2,1) 爆炸范围到 (1,2)（S-11 死亡判定会真实淘汰水柱内玩家）
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick161
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "1"));
        room.tick(); // tick162 起步向左
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "0"));
        advance(room, 9); // tick171 落到 (1,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "1"));
        room.tick(); // tick172 起步向下
        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "0"));
        advance(room, 9); // tick181 落到 (1,2)（安全格）
        advance(room, 129); // tick310 箱毁
        check("玩家在安全格未被淘汰", p.isAlive(), "");
        assertEquals("箱毁后 (3,1) 变 EMPTY", TileType.EMPTY, room.getMap().tileAt(3, 1));
        assertEquals("未掉落的第二个箱子 (4,1) 仍为 BOX", TileType.BOX, room.getMap().tileAt(4, 1));
        assertEquals("箱毁掉落 POWER 于 (3,1)", Optional.of(ItemType.POWER), itemManager.itemAt(3, 1));
        Message at310 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick310 快照含掉落道具 it=3,1,P", "3,1,P", at310.getField(7));
        assertEquals("tick310 bl 含箱格 (3,1)=idx18", "16,400;17,400;18,400", at310.getField(6));
        assertEquals("拾取前 pl power 仍 1",
                "1,1000,2000,D,1,1,1,1,0", at310.getField(4));
        check("掉落当 tick 未被水柱销毁", itemManager.itemAt(3, 1).isPresent(), "");

        // 19 tick 后水柱仍在、道具仍在；20 tick 后水柱消失、道具仍在地上
        advance(room, 19); // tick329
        check("tick329 水柱仍在且道具仍在",
                room.getExplosionSystem().hasBlastAt(3, 1) && itemManager.itemAt(3, 1).isPresent(), "");
        advance(room, 1); // tick330
        check("tick330 水柱消失", room.getExplosionSystem().activeBlasts().isEmpty(), "");
        Message at330 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick330 水柱消失后 it 仍含道具", "3,1,P", at330.getField(7));
        assertEquals("tick330 bl 空字段", "", at330.getField(6));

        // 从 (1,2) 经 (1,1) → (2,1) → (3,1) 走入 (3,1) 落位拾取 POWER（(4,1) 仍为软箱阻挡停下）
        room.enqueueInput(1, new Message(MessageType.MOVE, "U", "1"));
        room.tick(); // tick331 起步向上
        room.enqueueInput(1, new Message(MessageType.MOVE, "U", "0"));
        advance(room, 9); // tick340 落到 (1,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick(); // tick341 起步向右
        advance(room, 19); // tick342..360：tick350 落 (2,1) 连走，tick360 落 (3,1) 被 (4,1) 软箱挡停
        assertEquals("玩家落到 (3,1)", "3,1", p.getX() + "," + p.getY());
        check("落位后拾取，地面清空", itemManager.itemAt(3, 1).isEmpty(), "");
        assertEquals("拾取 POWER 后 power=2", 2, p.getPower());
        assertEquals("拾取事件 1 次", List.of("1,P"), picks);
        Message at360 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick360 快照 tick=180", "180", at360.getField(0));
        assertEquals("STATE pl 反映 power=2",
                "1,3000,1000,R,1,2,1,1,0", at360.getField(4));
        assertEquals("STATE it 拾取后清空空字段", "", at360.getField(7));
    }

    /** GameRoom 默认使用 new Random(seed)：掉落结果与该种子参考 Random 序列一致。 */
    private static void testGameRoomDefaultSeedRandomDrop() {
        long seed = findSeedForBoxAndDropAt(3, 1, 4, 1);
        Random ref = new Random(seed);
        int dropRoll = ref.nextInt(100);
        check("所选种子参考首 roll < 30", dropRoll < 30, "roll=" + dropRoll);
        int typeRoll = ref.nextInt(100);
        ItemType expected = typeRoll < GameConfig.ITEM_WEIGHT_POWER
                ? ItemType.POWER
                : (typeRoll < GameConfig.ITEM_WEIGHT_POWER + GameConfig.ITEM_WEIGHT_BOMB
                ? ItemType.BOMB : ItemType.SPEED);

        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), seed, listener);
        advance(room, 150);
        // 走到 (2,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick();
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 9); // tick160
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick161
        // 离开 (2,1) 爆炸范围到 (1,2)，避免单玩家被水柱淘汰导致回合结束
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "1"));
        room.tick(); // tick162 起步向左
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "0"));
        advance(room, 9); // tick171 落到 (1,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "1"));
        room.tick(); // tick172 起步向下
        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "0"));
        advance(room, 9); // tick181 落到 (1,2)
        advance(room, 129); // tick310 箱毁
        assertEquals("默认 seed 的 RNG 掉落类型与 new Random(seed) 一致",
                Optional.of(expected), room.getItemManager().itemAt(3, 1));
        assertEquals("仅掉落的第一个箱子有道具", 1, room.getItemManager().count());
        check("(4,1) 无道具", room.getItemManager().itemAt(4, 1).isEmpty(), "");
    }

    /** STATE it 按 (y,x) 升序编码 cx,cy,type；起始格道具不拾取；空时空字段。 */
    private static void testGameRoomStateItSorting() {
        RecordingListener listener = new RecordingListener();
        // 依次掉落：SPEED 于 (5,2)、POWER 于 (1,1)、BOMB 于 (3,1)
        ItemManager itemManager = new ItemManager(new SequenceRandom(0, 80, 0, 0, 0, 40));
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener, itemManager);
        advance(room, 150);
        listener.messages.clear();
        itemManager.onBoxDestroyed(5, 2, 1);
        itemManager.onBoxDestroyed(1, 1, 1);
        itemManager.onBoxDestroyed(3, 1, 1);
        assertEquals("地上 3 个道具", 3, itemManager.count());

        // 玩家一直站在起始格 (1,1) 上，不触发落位拾取
        advance(room, 4); // tick154 偶数快照
        PlayerEntity p = room.getPlayers().get(0);
        assertEquals("起始格道具不被拾取，属性仍初始", 1, p.getPower());
        check("起始格道具仍在", itemManager.itemAt(1, 1).isPresent(), "");
        Message state = listener.messages.get(listener.messages.size() - 1);
        assertEquals("STATE it 按 (y,x) 升序：1,1,P;3,1,B;5,2,S",
                "1,1,P;3,1,B;5,2,S", state.getField(7));
        assertEquals("STATE pl 属性未变",
                "1,1000,1000,D,1,1,1,1,0", state.getField(4));

        // 清空地面后 it 为空字段
        itemManager.pickupAt(1, 1, p);
        itemManager.pickupAt(3, 1, p);
        itemManager.pickupAt(5, 2, p);
        advance(room, 2); // tick156 偶数快照
        Message empty = listener.messages.get(listener.messages.size() - 1);
        assertEquals("无道具时 STATE it 保留空字段", "", empty.getField(7));
    }

    /** 仅本 tick 落位玩家拾取：经过中/起始格不拾取；连续移动每落位都拾取（isMoving=true 也不跳过）；SPEED 下一步生效。 */
    private static void testGameRoomLandingOnlyContinuousAndSpeedNextStep() {
        RecordingListener listener = new RecordingListener();
        // 依次掉落：POWER 于 (1,1)、BOMB 于 (2,1)、SPEED 于 (3,1)
        ItemManager itemManager = new ItemManager(new SequenceRandom(0, 0, 0, 40, 0, 80));
        List<String> picks = new ArrayList<>();
        itemManager.setPickupListener((id, type) -> picks.add(id + "," + type.getCode()));
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener, itemManager);
        clearCells(room.getMap(), new int[]{3, 1}, new int[]{4, 1}, new int[]{5, 1});
        advance(room, 150);
        listener.messages.clear();
        PlayerEntity p = room.getPlayers().get(0);
        itemManager.onBoxDestroyed(1, 1, 1);
        itemManager.onBoxDestroyed(2, 1, 1);
        itemManager.onBoxDestroyed(3, 1, 1);

        // 空闲 5 tick：站在起始格 (1,1) 道具上也不拾取
        advance(room, 5); // tick155
        check("起始格道具未拾取", itemManager.itemAt(1, 1).isPresent() && p.getPower() == 1, "");
        check("无拾取事件", picks.isEmpty(), "");

        // 起步向右：经过中不拾取
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick(); // tick156 起步，目标 (2,1)，尚未落位
        check("起步移动中", p.isMoving(), "");
        check("起步 tick 未拾取目标格道具", itemManager.itemAt(2, 1).isPresent() && p.getMaxBombs() == 1, "");
        advance(room, 8); // tick164 已用 180ms，仍在移动
        check("经过中 (2,1) 未落位不拾取", p.isMoving() && itemManager.itemAt(2, 1).isPresent(), "");
        assertEquals("经过中属性仍不变", 1, p.getMaxBombs());

        // tick165 落到 (2,1)：连续移动立即开始下一步（isMoving=true），⑤ 仍应拾取 BOMB
        advance(room, 1); // tick165
        check("在 (2,1) 落位后立即继续下一步（isMoving=true）", p.isMoving(), "");
        assertEquals("下一步目标 (3,1)", "3,1", p.getToX() + "," + p.getToY());
        check("连续移动落位仍拾取 BOMB（isMoving=true 不跳过）",
                itemManager.itemAt(2, 1).isEmpty() && p.getMaxBombs() == 2,
                "item=" + itemManager.itemAt(2, 1) + " maxBombs=" + p.getMaxBombs());
        assertEquals("拾取事件为 BOMB", List.of("1,B"), picks);

        // tick166 偶数快照：pl 反映 maxBombs=2，it 剩余 (1,1,P),(3,1,S)
        advance(room, 1); // tick166
        Message at166 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick166 快照 pl 反映 maxBombs=2",
                "1,2100,1000,R,1,1,2,1,0", at166.getField(4));
        assertEquals("tick166 快照 it 已移除 (2,1) 并保留余下按 (y,x) 排序",
                "1,1,P;3,1,S", at166.getField(7));

        // tick175 落到 (3,1)：拾取 SPEED（speed=2）；当前已起步的下一步仍用旧速度 200ms 锁定
        advance(room, 9); // tick175
        check("在 (3,1) 落位拾取 SPEED", itemManager.itemAt(3, 1).isEmpty() && p.getSpeed() == 2,
                "speed=" + p.getSpeed());
        assertEquals("连续拾取事件 B,S", List.of("1,B", "1,S"), picks);
        check("拾取 SPEED 后继续下一步", p.isMoving(), "");
        assertEquals("已起步的下一步仍锁定旧耗时 200ms", 200, p.getMoveDurationMs());

        // 松开 R：当前步走到 (4,1) 停下
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 9); // tick184
        check("tick184 仍在旧速度步中", p.isMoving(), "");
        advance(room, 1); // tick185 落位 (4,1) 停下
        assertEquals("tick185 停在 (4,1)", "4,1", p.getX() + "," + p.getY());
        check("tick185 已停止", !p.isMoving(), "");

        // 再次按 R：新一步使用 speed=2 → 180ms（9 tick）
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick(); // tick186 起步
        assertEquals("SPEED 后下一步耗时 180ms", 180, p.getMoveDurationMs());
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 8); // tick194 共 9 tick 落位 (5,1)
        assertEquals("speed=2 下 9 tick 落到 (5,1)", "5,1", p.getX() + "," + p.getY());
        check("speed=2 落位后停止", !p.isMoving(), "");
        // 起始格 POWER 道具始终未被拾取
        check("起始格 POWER 始终未拾取", itemManager.itemAt(1, 1).isPresent() && p.getPower() == 1, "");
    }

    /** 死亡玩家在落位时（② 后、⑤ 前）也不拾取：⑤ 按当前存活状态过滤。 */
    private static void testGameRoomDeadPlayerSkipsPickup() {
        RecordingListener listener = new RecordingListener();
        ItemManager itemManager = new ItemManager(new SequenceRandom(0, 0)); // POWER 于 (2,1)
        List<String> picks = new ArrayList<>();
        itemManager.setPickupListener((id, type) -> picks.add(id + "," + type.getCode()));
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener, itemManager);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);
        itemManager.onBoxDestroyed(2, 1, 1);

        List<Integer> landingCallbacks = new ArrayList<>();
        room.setLandingListener((id, x, y) -> {
            landingCallbacks.add(id);
            if (x == 2 && y == 1) {
                p.markDead();
            }
        });
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        advance(room, 10); // 10 tick 后落到 (2,1)
        assertEquals("外部 LandingListener 仍被兼容调用", 1, landingCallbacks.size());
        assertTrue("玩家在落位瞬间已死亡", !p.isAlive(), "");
        check("死亡玩家不拾取，道具保留",
                itemManager.itemAt(2, 1).isPresent() && p.getPower() == 1, "power=" + p.getPower());
        check("死亡玩家无拾取事件", picks.isEmpty(), "");
    }

    /** BOMB 立即生效可多放一个泡；POWER 只影响之后放置的水泡，已放水泡威力锁定。 */
    private static void testPowerOnlyFutureAndMaxBombsImmediate() {
        ItemManager mgr = new ItemManager(new SequenceRandom(0, 40, 0, 0)); // BOMB 于 (1,1)，POWER 于 (2,1)
        mgr.onBoxDestroyed(1, 1, 1);
        mgr.onBoxDestroyed(2, 1, 1);
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 1);
        BombManager bombs = new BombManager();

        check("初始上限 1：第 1 个泡成功", bombs.tryPlace(p), "");
        Bomb first = bombs.active().get(0);
        assertEquals("已放第 1 个泡 power=1", 1, first.getPower());
        check("初始上限 1 已满：移动到 (2,1) 前先拾取 BOMB at (1,1)",
                mgr.pickupAt(1, 1, p).isPresent(), "");
        assertEquals("拾取 BOMB 后 maxBombs 立即=2", 2, p.getMaxBombs());

        movePlayerTo(p, 2, 1);
        check("maxBombs=2 后可放第 2 个泡", bombs.tryPlace(p), "");
        Bomb second = bombs.active().get(1);
        assertEquals("第 2 个泡仍为 power=1", 1, second.getPower());
        check("拾取 (2,1) POWER", mgr.pickupAt(2, 1, p).isPresent(), "");
        assertEquals("拾取 POWER 后玩家 power=2", 2, p.getPower());
        assertEquals("已放第 1 个泡 power 仍锁定 1", 1, first.getPower());
        assertEquals("已放第 2 个泡 power 仍锁定 1", 1, second.getPower());

        movePlayerTo(p, 3, 1);
        check("maxBombs=2 已满第 3 个泡失败", !bombs.tryPlace(p), "");
        bombs.explodeNow(first);
        assertEquals("explodeNow 后 activeCount 1", 1, bombs.activeCountOf(1));
        check("释放名额后可放第 3 个泡", bombs.tryPlace(p), "");
        Bomb third = bombs.bombAt(3, 1).orElseThrow();
        assertEquals("第 3 个泡使用新 power=2", 2, third.getPower());
        assertEquals("pressedDirs 无关：仅验证属性", 2, p.getPower());
    }

    // ---------------- 辅助 ----------------

    private static final class RecordingListener implements RoundListener {
        final List<Message> messages = new ArrayList<>();

        @Override
        public void broadcast(Message message) {
            messages.add(message);
        }
    }

    /** 测试用固定序列随机源，并记录每次 nextInt 的 bound。 */
    private static final class SequenceRandom extends Random {
        private final int[] values;
        private int index = 0;
        final List<Integer> bounds = new ArrayList<>();

        SequenceRandom(int... values) {
            this.values = values;
        }

        @Override
        public int nextInt(int bound) {
            bounds.add(bound);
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

    private static GameMap openMap() {
        GameMap map = GameMap.createDefault(42L);
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                if (map.tileAt(x, y) == TileType.BOX) {
                    map.destroyBox(x, y);
                }
            }
        }
        return map;
    }

    private static int idx(int x, int y) {
        return y * GameConfig.MAP_COLS + x;
    }

    private static void advance(GameRoom room, int ticks) {
        for (int i = 0; i < ticks; i++) {
            room.tick();
        }
    }

    private static void clearCells(GameMap map, int[]... cells) {
        for (int[] c : cells) {
            map.destroyBox(c[0], c[1]);
        }
    }

    private static void movePlayerTo(PlayerEntity p, int x, int y) {
        p.startStep(Direction.RIGHT, x, y);
        p.advanceElapsed(1000);
        p.finishStep();
    }

    private static long findSeedWithBoxesAt(int[]... cells) {
        for (long seed = 1; seed < 100000; seed++) {
            GameMap map = GameMap.createDefault(seed);
            boolean allBox = true;
            for (int[] c : cells) {
                if (map.tileAt(c[0], c[1]) != TileType.BOX) {
                    allBox = false;
                    break;
                }
            }
            if (allBox) {
                return seed;
            }
        }
        throw new AssertionError("未找到满足软箱位置条件的种子");
    }

    private static long findSeedForBoxAndDropAt(int boxX, int boxY, int secondBoxX, int secondBoxY) {
        for (long seed = 1; seed < 100000; seed++) {
            GameMap map = GameMap.createDefault(seed);
            if (map.tileAt(boxX, boxY) != TileType.BOX || map.tileAt(secondBoxX, secondBoxY) != TileType.BOX) {
                continue;
            }
            Random r = new Random(seed);
            if (r.nextInt(100) < 30) {
                return seed;
            }
        }
        throw new AssertionError("未找到落在首个软箱且首 roll 掉落的种子");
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
