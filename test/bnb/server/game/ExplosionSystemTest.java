package bnb.server.game;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.common.TileType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * S-09 爆炸传播与连锁引爆测试（手动 tick / process 推进，不真实等待）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.ExplosionSystemTest}。
 * 覆盖：威力 1 覆盖五格、威力 3 覆盖 13 格、贴墙/边界/立柱截断、软箱覆盖并销毁后停止、
 * 一排多箱只毁第一个、A→B→C 三级连锁每泡只处理一次且 seq 顺序确定、同 tick 相邻到期泡泡各处理一次、
 * 同格多来源 expireAt 取最大值且来源取最小 seq、水柱 20 tick 后消失、软箱摧毁回调、
 * GameRoom 中水泡到期后 STATE 的 bl/map 更新、活跃水柱不阻挡移动。
 */
public final class ExplosionSystemTest {

    private static int passed = 0;
    private static int failed = 0;

    private ExplosionSystemTest() {
    }

    public static void main(String[] args) {
        testPower1FiveCells();
        testPower3ThirteenCells();
        testWallBorderAndPillarTruncation();
        testSoftBoxDestroyStopsAndRowOfBoxes();
        testPower5StopsAtFirstOfThreeBoxes();
        testChainABCEachProcessedOnceAndSeqOrder();
        testSameTickAdjacentExpiredEachProcessedOnce();
        testOverlapExpireAtMaxAndMinSeqSource();
        testBlastDisappearsAfter20Ticks();
        testGameRoomStateBlAndMapAfterBoxExplosion();
        testGameRoomActiveBlastDoesNotBlockMovement();

        System.out.println("========================================");
        System.out.println("ExplosionSystemTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 威力 1 覆盖自身 + 上下左右共 5 格，seq 从 1 开始、expireAt = now+400。 */
    private static void testPower1FiveCells() {
        GameMap map = openMap();
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 7, 7);
        check("威力 1 放泡成功", bombs.tryPlace(p), "");
        List<Bomb> expired = expireAll(bombs);
        assertEquals("到期 1 个", 1, expired.size());
        assertEquals("到期水泡 id=1", 1, expired.get(0).getId());

        ExplosionSystem system = new ExplosionSystem();
        ExplosionResult result = system.process(expired, map, bombs);
        Map<Integer, BlastCell> blasts = system.activeBlasts();
        assertEquals("威力 1 覆盖 5 格", 5, blasts.size());
        assertEquals("覆盖格 idx 集合（上-下-左-中-右）",
                Set.of(idx(7, 6), idx(7, 8), idx(6, 7), idx(7, 7), idx(8, 7)), new HashSet<>(blasts.keySet()));
        for (BlastCell cell : blasts.values()) {
            assertEquals("ownerId=1", 1, cell.ownerId());
            assertEquals("seq=1", 1, cell.seq());
            assertEquals("expireAt=nowMs+400", system.getNowMs() + GameConfig.EXPLOSION_DURATION_MS, cell.expireAt());
            assertEquals("当次快照剩余 400ms", 400, cell.remainingMs(system.getNowMs()));
        }
        assertEquals("result 与水柱查询一致", blasts, result.getActiveBlasts());
        check("result 无摧毁软箱", result.getDestroyedBoxes().isEmpty(), "");
        check("blastAt(7,7) 可查询", system.blastAt(7, 7).isPresent(), "");
        check("blastAt(7,5) 不在范围", system.blastAt(7, 5).isEmpty(), "");
        assertEquals("blastAt 返回 seq=1", 1, system.blastAt(7, 7).orElseThrow().seq());
        assertEquals("blastAt 返回 ownerId=1", 1, system.blastAt(7, 7).orElseThrow().ownerId());
        assertEquals("getLastSeq=1", 1, system.getLastSeq());
    }

    /** 威力 3 在空旷区域覆盖 13 格（自身 + 四方向各 3 格）。 */
    private static void testPower3ThirteenCells() {
        GameMap map = openMap();
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 7, 7);
        p.setPower(3);
        check("威力 3 放泡成功", bombs.tryPlace(p), "");
        ExplosionSystem system = new ExplosionSystem();
        system.process(expireAll(bombs), map, bombs);
        Set<Integer> expected = new HashSet<>();
        expected.add(idx(7, 7));
        // 上、下、左、右各 3 格
        for (int d = 1; d <= 3; d++) {
            expected.add(idx(7, 7 - d));
            expected.add(idx(7, 7 + d));
            expected.add(idx(7 - d, 7));
            expected.add(idx(7 + d, 7));
        }
        assertEquals("威力 3 覆盖 13 格", 13, system.activeBlasts().size());
        assertEquals("13 格位置正确", expected, new HashSet<>(system.activeBlasts().keySet()));
        for (BlastCell cell : system.activeBlasts().values()) {
            assertEquals("威力 3 全为 seq=1", 1, cell.seq());
            assertEquals("威力 3 剩余 400", 400, cell.remainingMs(system.getNowMs()));
        }
    }

    /** 贴边界与贴内部立柱/墙时水柱截断，墙格不被覆盖。 */
    private static void testWallBorderAndPillarTruncation() {
        // 贴左上边界：左侧 (0,1) 与上方 (1,0) 为外墙，不覆盖
        GameMap map = openMap();
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 1);
        p.setPower(3);
        check("边界放泡成功", bombs.tryPlace(p), "");
        ExplosionSystem system = new ExplosionSystem();
        system.process(expireAll(bombs), map, bombs);
        Set<Integer> expectedBorder = new HashSet<>(Set.of(
                idx(1, 1),
                idx(2, 1), idx(3, 1), idx(4, 1),
                idx(1, 2), idx(1, 3), idx(1, 4)
        ));
        assertEquals("贴边界威力 3 只覆盖 7 格", 7, system.activeBlasts().size());
        assertEquals("贴边界覆盖位置正确（不含墙格）", expectedBorder, new HashSet<>(system.activeBlasts().keySet()));
        check("外墙 (0,1) 不被覆盖", !system.hasBlastAt(0, 1), "");
        check("外墙 (1,0) 不被覆盖", !system.hasBlastAt(1, 0), "");
        assertEquals("墙格保持 WALL", TileType.WALL, map.tileAt(0, 1));
        assertEquals("墙格保持 WALL", TileType.WALL, map.tileAt(1, 0));

        // 贴内部立柱：(2,2) 与 (4,2) 为硬墙立柱，左右立即截断；上 1 格后撞边界外墙，下 2 格
        GameMap map2 = openMap();
        assertEquals("(2,2) 为内部立柱", TileType.WALL, map2.tileAt(2, 2));
        assertEquals("(4,2) 为内部立柱", TileType.WALL, map2.tileAt(4, 2));
        BombManager bombs2 = new BombManager();
        PlayerEntity p2 = new PlayerEntity(1, "a", 0, 3, 2);
        p2.setPower(2);
        check("贴立柱放泡成功", bombs2.tryPlace(p2), "");
        ExplosionSystem system2 = new ExplosionSystem();
        system2.process(expireAll(bombs2), map2, bombs2);
        Set<Integer> expectedPillar = new HashSet<>(Set.of(idx(3, 2), idx(3, 1), idx(3, 3), idx(3, 4)));
        assertEquals("贴立柱威力 2 覆盖 4 格", 4, system2.activeBlasts().size());
        assertEquals("贴立柱位置正确", expectedPillar, new HashSet<>(system2.activeBlasts().keySet()));
        check("内部立柱 (2,2) 不被覆盖", !system2.hasBlastAt(2, 2), "");
        check("内部立柱 (4,2) 不被覆盖", !system2.hasBlastAt(4, 2), "");
        check("上方边界 (3,0) 不被覆盖", !system2.hasBlastAt(3, 0), "");
    }

    /** 遇软箱：覆盖该格、销毁并停止；一排多个箱子只摧毁第一个；回调收到被毁格。 */
    private static void testSoftBoxDestroyStopsAndRowOfBoxes() {
        long seed = findSeedWithBoxesAt(new int[]{3, 1}, new int[]{4, 1});
        GameMap map = GameMap.createDefault(seed);
        assertEquals("(3,1) 为软箱", TileType.BOX, map.tileAt(3, 1));
        assertEquals("(4,1) 为软箱", TileType.BOX, map.tileAt(4, 1));
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 2, 1);
        p.setPower(3);
        check("软箱前放泡成功", bombs.tryPlace(p), "");

        List<int[]> callbacks = new ArrayList<>();
        ExplosionSystem system = new ExplosionSystem();
        system.setBoxDestroyedListener((x, y) -> callbacks.add(new int[]{x, y}));
        ExplosionResult result = system.process(expireAll(bombs), map, bombs);

        // 中心 (2,1)、左 (1,1)、右 (3,1) 软箱覆盖并停止（威力 3 不再延伸到 (4,1)）
        Set<Integer> expected = new HashSet<>(Set.of(idx(2, 1), idx(1, 1), idx(3, 1)));
        assertEquals("软箱场景覆盖 3 格（含被毁软箱格）", 3, system.activeBlasts().size());
        assertEquals("覆盖位置正确", expected, new HashSet<>(system.activeBlasts().keySet()));
        check("(4,1) 第二个软箱未被覆盖", !system.hasBlastAt(4, 1), "");
        assertEquals("(3,1) 软箱被销毁为 EMPTY", TileType.EMPTY, map.tileAt(3, 1));
        assertEquals("一排多箱只毁第一个，(4,1) 仍为 BOX", TileType.BOX, map.tileAt(4, 1));

        assertEquals("result 记录 1 个被毁软箱", 1, result.getDestroyedBoxes().size());
        assertEquals("result 被毁格 (3,1)", "3,1",
                result.getDestroyedBoxes().get(0)[0] + "," + result.getDestroyedBoxes().get(0)[1]);
        assertEquals("回调收到 1 次", 1, callbacks.size());
        assertEquals("回调被毁格 (3,1)", "3,1", callbacks.get(0)[0] + "," + callbacks.get(0)[1]);
        assertEquals("result 活跃水柱与查询一致", system.activeBlasts(), result.getActiveBlasts());
    }

    /** 威力 5 对一排 3 个箱子只毁第一个（覆盖软箱格后停止，后续箱子不被覆盖也不被销毁）。 */
    private static void testPower5StopsAtFirstOfThreeBoxes() {
        long seed = findSeedWithBoxesAt(new int[]{3, 1}, new int[]{4, 1}, new int[]{5, 1});
        GameMap map = GameMap.createDefault(seed);
        assertEquals("(3,1) 为软箱", TileType.BOX, map.tileAt(3, 1));
        assertEquals("(4,1) 为软箱", TileType.BOX, map.tileAt(4, 1));
        assertEquals("(5,1) 为软箱", TileType.BOX, map.tileAt(5, 1));
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 2, 1);
        p.setPower(5);
        check("威力 5 放泡成功", bombs.tryPlace(p), "");
        ExplosionSystem system = new ExplosionSystem();
        ExplosionResult result = system.process(expireAll(bombs), map, bombs);

        Set<Integer> expected = new HashSet<>(Set.of(idx(2, 1), idx(1, 1), idx(3, 1)));
        assertEquals("威力 5 遇首个箱子后停止：仅覆盖 3 格", 3, system.activeBlasts().size());
        assertEquals("覆盖位置为中心、左邻与首个箱子格",
                expected, new HashSet<>(system.activeBlasts().keySet()));
        check("(4,1) 第二个箱子不被覆盖", !system.hasBlastAt(4, 1), "");
        check("(5,1) 第三个箱子不被覆盖", !system.hasBlastAt(5, 1), "");
        assertEquals("只记录 1 个被毁软箱", 1, result.getDestroyedBoxes().size());
        assertEquals("被毁格为第一个箱子 (3,1)", "3,1",
                result.getDestroyedBoxes().get(0)[0] + "," + result.getDestroyedBoxes().get(0)[1]);
        assertEquals("(3,1) 变为 EMPTY", TileType.EMPTY, map.tileAt(3, 1));
        assertEquals("(4,1) 仍为 BOX", TileType.BOX, map.tileAt(4, 1));
        assertEquals("(5,1) 仍为 BOX", TileType.BOX, map.tileAt(5, 1));
    }

    /** A→B→C 三级连锁：每泡只处理一次，seq 按出队顺序 1,2,3；初始到期泡即使 isExploded=false 也处理。 */
    private static void testChainABCEachProcessedOnceAndSeqOrder() {
        GameMap map = openMap();
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 3);
        p.setPower(2);
        p.setMaxBombs(3);

        check("A 放泡 (1,3)", bombs.tryPlace(p), "");
        advanceBombs(bombs, 10);          // A 引信 2800
        movePlayerTo(p, 3, 3);
        check("B 放泡 (3,3)", bombs.tryPlace(p), "");
        advanceBombs(bombs, 10);          // A 2600, B 2800
        movePlayerTo(p, 5, 3);
        check("C 放泡 (5,3)", bombs.tryPlace(p), "");
        advanceBombs(bombs, 129);         // A 20, B 220, C 420
        List<Bomb> expired = bombs.advance(9999); // A 到期移出；B 200、C 400 仍活跃
        assertEquals("只有 A 到期", 1, expired.size());
        assertEquals("到期的是 A(id=1)", 1, expired.get(0).getId());
        check("A 初始到期 isExploded 仍为 false", !expired.get(0).isExploded(), "");
        assertEquals("B、C 仍活跃", 2, bombs.active().size());
        check("B 仍在 (3,3) 占用", bombs.hasBombAt(3, 3), "");
        check("C 仍在 (5,3) 占用", bombs.hasBombAt(5, 3), "");

        ExplosionSystem system = new ExplosionSystem();
        ExplosionResult result = system.process(expired, map, bombs);

        assertEquals("连锁共分配 3 个 seq（每泡只处理一次）", 3, system.getLastSeq());
        check("B、C 已被连锁移除活跃", bombs.active().isEmpty() && !bombs.hasBombAt(3, 3) && !bombs.hasBombAt(5, 3), "");
        // seq 顺序确定：A 的右向延伸格 (2,3)=seq1，B 的右向延伸格 (4,3)=seq2，C 的右向延伸格 (6,3)=seq3
        assertEquals("(2,3) 来自 A seq=1", "1,1", sourceOf(system, 2, 3));
        assertEquals("(4,3) 来自 B seq=2", "1,2", sourceOf(system, 4, 3));
        assertEquals("(6,3) 来自 C seq=3", "1,3", sourceOf(system, 6, 3));
        // B 所在格 (3,3) 先被 A 的水柱覆盖（seq1），合并保留 seq 最小来源
        assertEquals("(3,3) 来源取最小 seq=1", "1,1", sourceOf(system, 3, 3));
        // C 所在格 (5,3) 先被 B 的水柱覆盖（seq2），合并保留 seq 最小来源
        assertEquals("(5,3) 来源取最小 seq=2", "1,2", sourceOf(system, 5, 3));
        // C 向右威力 2 覆盖 (7,3)，再 (8,3)? 威力 2 → i=1 (6,3), i=2 (7,3)
        assertEquals("(7,3) 来自 C seq=3", "1,3", sourceOf(system, 7, 3));
        check("(8,3) 超出 C 威力 2 范围", !system.hasBlastAt(8, 3), "");
        for (BlastCell cell : system.activeBlasts().values()) {
            check("连锁水柱 expireAt 一致", cell.expireAt() == system.getNowMs() + 400, "");
        }
        check("result 无软箱被毁（空旷地图）", result.getDestroyedBoxes().isEmpty(), "");
        check("result 活跃水柱与查询一致", result.getActiveBlasts().equals(system.activeBlasts()), "");
    }

    /** 同一 tick 两个相邻的到期水泡各自只处理一次（seq 共 2 个，不因 isExploded 跳过）。 */
    private static void testSameTickAdjacentExpiredEachProcessedOnce() {
        GameMap map = openMap();
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 5, 3);
        p.setPower(1);
        p.setMaxBombs(2);
        check("相邻 A 放泡 (5,3)", bombs.tryPlace(p), "");
        movePlayerTo(p, 6, 3);
        check("相邻 B 放泡 (6,3)", bombs.tryPlace(p), "");
        assertEquals("两泡同 tick 前均活跃", 2, bombs.active().size());

        List<Bomb> expired = expireAll(bombs);
        assertEquals("同 tick 两个到期", 2, expired.size());
        assertEquals("到期按 id 升序 1,2", "1,2", expired.get(0).getId() + "," + expired.get(1).getId());
        check("到期后占用已清空", !bombs.hasBombAt(5, 3) && !bombs.hasBombAt(6, 3), "");

        ExplosionSystem system = new ExplosionSystem();
        system.process(expired, map, bombs);
        assertEquals("相邻同 tick 到期各处理一次：seq 总数 2", 2, system.getLastSeq());

        // A 覆盖 (5,3),(4,3),(6,3),(5,2),(5,4)；B 覆盖 (6,3),(7,3),(5,3)（上下为立柱）
        // 重叠格 (5,3),(6,3) 保留 seq 最小来源 A(1,1)，每格只出现一项
        assertEquals("(5,3) 来源 A seq=1", "1,1", sourceOf(system, 5, 3));
        assertEquals("(6,3) 来源 A seq=1", "1,1", sourceOf(system, 6, 3));
        assertEquals("(4,3) 来自 A seq=1", "1,1", sourceOf(system, 4, 3));
        assertEquals("(7,3) 来自 B seq=2", "1,2", sourceOf(system, 7, 3));
        assertEquals("去重后共 6 格", 6, system.activeBlasts().size());
        assertEquals("(5,2) 来自 A", "1,1", sourceOf(system, 5, 2));
        assertEquals("(5,4) 来自 A", "1,1", sourceOf(system, 5, 4));
    }

    /** 同一格多枚水柱：expireAt 取最大、ownerId/seq 取最小 seq 来源；跨越 tick 的重叠亦然。 */
    private static void testOverlapExpireAtMaxAndMinSeqSource() {
        GameMap map = openMap();
        BombManager bombs = new BombManager();
        PlayerEntity ownerA = new PlayerEntity(1, "a", 0, 5, 3);
        PlayerEntity ownerB = new PlayerEntity(2, "b", 1, 7, 3);
        ownerA.setPower(1);
        ownerB.setPower(1);
        ExplosionSystem system = new ExplosionSystem();

        check("A(owner1) 放泡 (5,3)", bombs.tryPlace(ownerA), "");
        // 前 10 tick：A 从 3000 递减到 2800
        for (int t = 0; t < 10; t++) {
            List<Bomb> expired = bombs.advance(t);
            check("前 10 tick 无到期", expired.isEmpty(), "");
            system.process(expired, map, bombs);
        }
        assertEquals("10 tick 后 A 引信 2800", 2800, bombs.bombAt(5, 3).orElseThrow().getFuseRemainMs());
        check("B(owner2) 放泡 (7,3)", bombs.tryPlace(ownerB), "");
        assertEquals("B 初始引信 3000", 3000, bombs.bombAt(7, 3).orElseThrow().getFuseRemainMs());

        // 再 140 tick：A 到期；B 引信 200（仍活跃）
        List<Bomb> expiredAt150 = List.of();
        for (int t = 0; t < 140; t++) {
            List<Bomb> expired = bombs.advance(10 + t);
            if (!expired.isEmpty()) {
                expiredAt150 = expired;
            }
            system.process(expired, map, bombs);
        }
        assertEquals("第 150 tick 只有 A 到期", 1, expiredAt150.size());
        assertEquals("到期的是 A", 1, expiredAt150.get(0).getId());
        assertEquals("此时系统时间 3000ms", 3000, system.getNowMs());
        assertEquals("B 仍活跃且引信 200", 200, bombs.bombAt(7, 3).orElseThrow().getFuseRemainMs());
        BlastCell overlapAfterA = system.blastAt(6, 3).orElseThrow();
        assertEquals("A 爆炸后 (6,3) owner1 seq1 expireAt 3400",
                "1,1,3400", overlapAfterA.ownerId() + "," + overlapAfterA.seq() + "," + overlapAfterA.expireAt());

        // 再 10 tick：B 在 tick160 到期并覆盖 (6,3)，A 水柱尚余 200ms
        List<Bomb> expiredAt160 = List.of();
        for (int t = 0; t < 10; t++) {
            List<Bomb> expired = bombs.advance(150 + t);
            if (!expired.isEmpty()) {
                expiredAt160 = expired;
            }
            system.process(expired, map, bombs);
        }
        assertEquals("第 160 tick B 到期", 1, expiredAt160.size());
        assertEquals("到期的是 B", 2, expiredAt160.get(0).getId());
        assertEquals("此时系统时间 3200ms", 3200, system.getNowMs());
        assertEquals("seq 总数为 2", 2, system.getLastSeq());

        // 重叠格 (6,3)：expireAt 取 max(3400,3600)=3600；owner/seq 取最小 seq 来源 A(1,1)
        BlastCell overlap = system.blastAt(6, 3).orElseThrow();
        assertEquals("重叠格 expireAt 取最大值 3600", 3600, overlap.expireAt());
        assertEquals("重叠格 ownerId 取最小 seq 来源 1", 1, overlap.ownerId());
        assertEquals("重叠格 seq 取最小来源 seq 1", 1, overlap.seq());
        assertEquals("重叠格重叠后重新记 400ms", 400, overlap.remainingMs(system.getNowMs()));
        // B 独占格 (8,3)：owner2 seq2 expireAt 3600
        BlastCell onlyB = system.blastAt(8, 3).orElseThrow();
        assertEquals("B 独占格 owner2 seq2 expireAt3600",
                "2,2,3600", onlyB.ownerId() + "," + onlyB.seq() + "," + onlyB.expireAt());
        // A 独占格 (4,3)：未被 B 刷新，仍为 expireAt 3400 剩余 200ms
        BlastCell onlyA = system.blastAt(4, 3).orElseThrow();
        assertEquals("A 独占格保持 expireAt 3400", 3400, onlyA.expireAt());
        assertEquals("A 独占格剩余 200ms", 200, onlyA.remainingMs(system.getNowMs()));
        // 两泡各 5 格，仅 (6,3) 重叠 → 共 9 格，每格一项
        assertEquals("活跃水柱去重后 9 格", 9, system.activeBlasts().size());
        assertEquals("活跃水柱键集合无重复", 9, new HashSet<>(system.activeBlasts().keySet()).size());
    }

    /** 水柱持续 400ms：创建当次 400，19 tick 后剩余 20，20 tick 后消失（无新到期泡也推进）。 */
    private static void testBlastDisappearsAfter20Ticks() {
        GameMap map = openMap();
        BombManager bombs = new BombManager();
        PlayerEntity p = new PlayerEntity(1, "a", 0, 7, 7);
        check("放泡成功", bombs.tryPlace(p), "");
        ExplosionSystem system = new ExplosionSystem();
        ExplosionResult created = system.process(expireAll(bombs), map, bombs);
        assertEquals("创建当次活跃 5 格", 5, created.getActiveBlasts().size());
        assertEquals("创建当次每个剩余 400ms", "", remainingError(created.getActiveBlasts(), 400, system.getNowMs()));

        for (int k = 1; k <= 19; k++) {
            ExplosionResult r = system.process(List.of(), map, bombs);
            assertEquals("第 " + k + " tick 后仍活跃 5 格", 5, r.getActiveBlasts().size());
        }
        assertEquals("19 tick 后剩余 20ms",
                20, system.blastAt(7, 7).orElseThrow().remainingMs(system.getNowMs()));
        assertEquals("19 tick 后系统时间 400ms", 400, system.getNowMs());

        ExplosionResult gone = system.process(List.of(), map, bombs);
        check("20 tick 后水柱消失", gone.getActiveBlasts().isEmpty() && system.activeBlasts().isEmpty(), "");
        check("20 tick 后 blastAt 为空", system.blastAt(7, 7).isEmpty(), "");
        assertEquals("20 tick 后系统时间 420ms", 420, system.getNowMs());
    }

    /** GameRoom：水泡到期后 STATE 的 bl、map 正确更新；软箱摧毁回调收到被毁格；20 tick 后 bl 清空。 */
    private static void testGameRoomStateBlAndMapAfterBoxExplosion() {
        long seed = findSeedWithBoxesAt(new int[]{3, 1}, new int[]{4, 1});
        RecordingListener listener = new RecordingListener();
        // 注入固定随机序列：被毁软箱 (3,1) 必定掉落 POWER（先 0<30 掉落，再 0 选类型）
        ItemManager itemManager = new ItemManager(new SequenceRandom(0, 0));
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), seed, listener, itemManager);
        String initialMap = room.getMap().encode();
        assertEquals("初始 (3,1) 为软箱", TileType.BOX, room.getMap().tileAt(3, 1));
        assertEquals("初始 (4,1) 为软箱", TileType.BOX, room.getMap().tileAt(4, 1));

        List<int[]> boxCallbacks = new ArrayList<>();
        room.getExplosionSystem().setBoxDestroyedListener((x, y) -> boxCallbacks.add(new int[]{x, y}));

        advance(room, 150);
        listener.messages.clear();
        PlayerEntity p = room.getPlayers().get(0);

        // 向右走到 (2,1)（(2,1) 为出生点保护格，必然空地）
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        room.tick(); // tick151 起步
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 9); // tick160 落位 (2,1)
        assertEquals("玩家走到 (2,1)", "2,1", p.getX() + "," + p.getY());
        check("落位后停住", !p.isMoving(), "");

        // 在 (2,1) 放泡（tick161），随后离开爆炸范围到 (1,2)（S-11 死亡判定会真实淘汰水柱内玩家）
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick161
        check("(2,1) 生成水泡", room.getBombManager().hasBombAt(2, 1), "");
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "1"));
        room.tick(); // tick162 起步向左
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "0"));
        advance(room, 9); // tick171 落到 (1,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "1"));
        room.tick(); // tick172 起步向下
        room.enqueueInput(1, new Message(MessageType.MOVE, "D", "0"));
        advance(room, 9); // tick181 落到 (1,2)（安全格）
        assertEquals("玩家到达安全格 (1,2)", "1,2", p.getX() + "," + p.getY());
        advance(room, 129); // tick310
        check("玩家未被水柱命中仍存活", p.isAlive(), "");
        assertEquals("tick310 水泡到期移出活跃", 0, room.getBombManager().active().size());
        check("tick310 炸弹占用释放", !room.getBombManager().hasBombAt(2, 1), "");

        // 爆炸结果：中心 (2,1)、左 (1,1)、右 (3,1) 软箱被覆盖并停止；上下为墙
        assertEquals("tick310 回调收到被毁软箱 (3,1)", 1, boxCallbacks.size());
        assertEquals("回调坐标 (3,1)", "3,1", boxCallbacks.get(0)[0] + "," + boxCallbacks.get(0)[1]);
        assertEquals("(3,1) 软箱已销毁", TileType.EMPTY, room.getMap().tileAt(3, 1));
        assertEquals("(4,1) 第二个软箱未销毁", TileType.BOX, room.getMap().tileAt(4, 1));

        Message at310 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick310 快照 tick=155", "155", at310.getField(0));
        GameMap expectedMap = GameMap.createDefault(seed);
        expectedMap.destroyBox(3, 1);
        String expectedMapText = expectedMap.encode();
        check("STATE map 已从初始地图变化", !initialMap.equals(at310.getField(3)), "");
        assertEquals("STATE map 正确反映 (3,1) 软箱被毁", expectedMapText, at310.getField(3));
        // idx: (1,1)=16, (2,1)=17, (3,1)=18
        assertEquals("STATE bl 为爆炸当 tick 400ms 且按 idx 升序",
                "16,400;17,400;18,400", at310.getField(6));
        assertEquals("STATE bl 每格只出现一项", 3, at310.getField(6).split(";").length);
        // S-10：箱毁掉落 POWER 于 (3,1)，被当轮水柱覆盖仍保留（当轮免疫）
        assertEquals("tick310 箱毁掉落 POWER 出现在 it", "3,1,P", at310.getField(7));
        assertEquals("tick310 ItemManager 地上有 (3,1) POWER",
                "POWER", itemManager.itemAt(3, 1).map(Enum::name).orElse("none"));

        // 19 tick 后剩余 20ms，20 tick 后消失
        advance(room, 19); // tick329
        assertEquals("tick329 距到期 19 tick 仍有 3 格水柱", 3, room.getExplosionSystem().activeBlasts().size());
        assertEquals("tick329 (2,1) 剩余 20ms",
                20, room.getExplosionSystem().blastAt(2, 1).orElseThrow()
                        .remainingMs(room.getExplosionSystem().getNowMs()));
        advance(room, 1); // tick330
        check("tick330 水柱清空", room.getExplosionSystem().activeBlasts().isEmpty(), "");
        Message at330 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("tick330 快照 tick=165", "165", at330.getField(0));
        assertEquals("STATE bl 20 tick 后清空为空字段", "", at330.getField(6));
        assertEquals("STATE map 保持已毁软箱状态", expectedMapText, at330.getField(3));
        // 水柱消失后道具仍留在地上
        assertEquals("tick330 水柱消失后道具仍在 it", "3,1,P", at330.getField(7));
        check("tick330 ItemManager 道具仍在", itemManager.itemAt(3, 1).isPresent(), "");
    }

    /** 活跃水柱不阻挡移动：水柱存在期间玩家仍可走入水柱格（按 S-11 在本 tick 末尾被淘汰并结束回合）。 */
    private static void testGameRoomActiveBlastDoesNotBlockMovement() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = new GameRoom(List.of(new Member(1, "alice")), 42L, listener);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        // 在脚下 (1,1) 放泡，随后走到 (3,1) 避开 tick300 爆炸（清掉 (3,1) 可能的软箱）
        room.enqueueInput(1, new Message(MessageType.BOMB));
        room.tick(); // tick151
        room.getMap().destroyBox(3, 1);
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "1"));
        advance(room, 10); // tick152..161：落到 (2,1) 并继续走向 (3,1)
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "0"));
        advance(room, 10); // tick162..171：落到 (3,1) 停住
        assertEquals("玩家到达 (3,1) 避开爆炸", "3,1", p.getX() + "," + p.getY());
        advance(room, 129); // tick300
        check("tick300 (2,1) 有活跃水柱", room.getExplosionSystem().hasBlastAt(2, 1), "");
        assertEquals("tick300 水柱剩余 400ms",
                400, room.getExplosionSystem().blastAt(2, 1).orElseThrow()
                        .remainingMs(room.getExplosionSystem().getNowMs()));

        // 向水柱格 (2,1) 移动：水柱不阻挡起步
        room.enqueueInput(1, new Message(MessageType.MOVE, "L", "1"));
        room.tick(); // tick301
        check("活跃水柱不阻挡移动：起步成功", p.isMoving(), "");
        assertEquals("移动目标仍为水柱格 (2,1)", "2,1", p.getToX() + "," + p.getToY());
        assertEquals("朝向更新为 L", bnb.common.Direction.LEFT, p.getFacing());
        assertEquals("起步固定点 2900", 2900, p.fixedX());
        check("progress=0.1 所在格仍为安全格 (3,1)，tick301 仍存活", p.isAlive(), "");
        Message at300 = listener.messages.get(listener.messages.size() - 1);
        assertEquals("最近快照（tick300 偶数）bl 含 (2,1) 等 3 格",
                "16,400;17,400;31,400", at300.getField(6));

        // 继续移动：progress≥0.5 后所在格记为目标格 (2,1)，本 tick 末尾被水柱淘汰
        advance(room, 4); // tick305：progress=0.5
        check("进入活跃水柱格 progress≥0.5 后本 tick 末尾被淘汰", !p.isAlive(), "");
        assertEquals("单玩家死亡按 ALL_DEAD 结算", 1, listener.results.size());
        assertEquals("结束原因 ALL_DEAD", RoundResult.ALL_DEAD, listener.results.get(0).reason());
        assertEquals("ALL_DEAD winner=0", 0, listener.results.get(0).winnerId());
        assertEquals("死亡时存活时长正确", "1,0,3100,0", listener.results.get(0).stats());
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

    /** 测试用固定序列随机源：按顺序返回预设的 nextInt(100) 结果，用尽即报错。 */
    private static final class SequenceRandom extends java.util.Random {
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

    /** 生成默认地图并清除所有软箱，仅保留外墙与内部立柱，用于空旷场景传播测试。 */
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

    private static String sourceOf(ExplosionSystem system, int x, int y) {
        BlastCell cell = system.blastAt(x, y).orElse(null);
        if (cell == null) {
            return "null";
        }
        return cell.ownerId() + "," + cell.seq();
    }

    private static String remainingError(Map<Integer, BlastCell> blasts, int expected, int nowMs) {
        for (BlastCell cell : blasts.values()) {
            if (cell.remainingMs(nowMs) != expected) {
                return "期望全为 " + expected + "，实际 " + cell.remainingMs(nowMs);
            }
        }
        return "";
    }

    /** 连续 150 次 advance（150 × 20ms = 3000ms）收集到期水泡。 */
    private static List<Bomb> expireAll(BombManager bombs) {
        List<Bomb> expired = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            expired.addAll(bombs.advance(i));
        }
        return expired;
    }

    private static void advanceBombs(BombManager bombs, int ticks) {
        for (int i = 0; i < ticks; i++) {
            List<Bomb> expired = bombs.advance(i);
            if (!expired.isEmpty()) {
                throw new AssertionError("测试构造误差：advance 提前到期 " + expired.size() + " 个");
            }
        }
    }

    private static void advance(GameRoom room, int ticks) {
        for (int i = 0; i < ticks; i++) {
            room.tick();
        }
    }

    private static void movePlayerTo(PlayerEntity p, int x, int y) {
        p.startStep(bnb.common.Direction.RIGHT, x, y);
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
