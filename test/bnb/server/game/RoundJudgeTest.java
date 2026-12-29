package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * S-11 {@link RoundJudge} 纯逻辑测试：死亡判定（cellOf）、击杀归属（自杀/无主/同 tick 死亡/连锁来源）、
 * 存活统计、胜负条件（LAST_SURVIVOR / ALL_DEAD / TIMEOUT / OPPONENTS_LEFT）、stats 编码与离开者字段。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.RoundJudgeTest}。
 */
public final class RoundJudgeTest {

    private static int passed = 0;
    private static int failed = 0;

    private RoundJudgeTest() {
    }

    public static void main(String[] args) {
        testDeathAttributionSelfAndNoOwner();
        testSameTickCollectionIndependentKillerDiesStillGetsKill();
        testMovingCellOfUsedForDeath();
        testChainAttributionPerBlastCell();
        testLastSurvivorAllDeadTimeout();
        testOpponentsLeftAliveAndDeadWinners();
        testEncodeStatsSortingAndLeaverFields();

        System.out.println("========================================");
        System.out.println("RoundJudgeTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 1v1 A 的泡炸死 B → killer=A 且 A.kills=1；B 自炸 → killer=0 且双方 kills=0；无主不加击杀。 */
    private static void testDeathAttributionSelfAndNoOwner() {
        RoundJudge judge = new RoundJudge();

        // A 的泡炸死 B
        PlayerEntity a = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity b = new PlayerEntity(2, "B", 1, 2, 1);
        List<RoundJudge.DeathEvent> deaths = judge.evaluateDeaths(
                List.of(a, b), Map.of(idx(2, 1), new BlastCell(1, 1, 420, 1)), 120500);
        assertEquals("A 炸死 B：死亡事件 1 个", 1, deaths.size());
        assertEquals("死亡事件为 B", 2, deaths.get(0).playerId());
        assertEquals("击杀归属 A", 1, deaths.get(0).killerId());
        check("B 阵亡", !b.isAlive(), "");
        assertEquals("B survivedMs=死亡时 elapsed", 120500, b.getSurvivedMs());
        check("A 存活", a.isAlive(), "");
        assertEquals("A.kills=1", 1, a.getKills());
        assertEquals("B.kills=0", 0, b.getKills());
        a.setSurvivedMs(120500);
        assertEquals("stats 输出 A 存活 B 阵亡", "1,1,120500,1;2,0,120500,0", judge.encodeStats(List.of(a, b)));

        // B 自己的泡炸死自己：自杀 killer=0，双方 kills=0
        PlayerEntity a2 = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity b2 = new PlayerEntity(2, "B", 1, 2, 1);
        List<RoundJudge.DeathEvent> self = judge.evaluateDeaths(
                List.of(a2, b2), Map.of(idx(2, 1), new BlastCell(2, 7, 420, 1)), 5000);
        assertEquals("自杀死亡事件 1 个", 1, self.size());
        assertEquals("自杀 killerId=0", 0, self.get(0).killerId());
        check("自杀后 B 阵亡", !b2.isAlive(), "");
        assertEquals("自杀后 A.kills=0", 0, a2.getKills());
        assertEquals("自杀后 B.kills=0", 0, b2.getKills());
        assertEquals("自杀 survivedMs=5000", 5000, b2.getSurvivedMs());

        // 无主（ownerId=0 或不在对局玩家中）不计击杀
        PlayerEntity a3 = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity b3 = new PlayerEntity(2, "B", 1, 2, 1);
        List<RoundJudge.DeathEvent> noOwner = judge.evaluateDeaths(
                List.of(a3, b3), Map.of(
                        idx(2, 1), new BlastCell(0, 1, 420, 1),
                        idx(1, 1), new BlastCell(999, 1, 420, 1)), 123);
        assertEquals("无主死亡事件 2 个", 2, noOwner.size());
        for (RoundJudge.DeathEvent d : noOwner) {
            assertEquals("无主 killerId=0（player=" + d.playerId() + "）", 0, d.killerId());
        }
        assertEquals("无主不增加任何击杀", 0, a3.getKills() + b3.getKills());

        // 没有水柱命中时无事件且不修改状态
        PlayerEntity a4 = new PlayerEntity(1, "A", 0, 1, 1);
        check("无水柱命中返回空列表",
                judge.evaluateDeaths(List.of(a4), Map.of(idx(3, 3), new BlastCell(1, 1, 420, 1)), 100).isEmpty(), "");
        check("未命中仍存活且 survivedMs=0", a4.isAlive() && a4.getSurvivedMs() == 0, "");
    }

    /** 先收集再统一应用：同 tick 死亡互不影响；击杀者同 tick 死亡仍正常加击杀；A 自杀不给自己加击杀。 */
    private static void testSameTickCollectionIndependentKillerDiesStillGetsKill() {
        RoundJudge judge = new RoundJudge();
        PlayerEntity a = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity b = new PlayerEntity(2, "B", 1, 2, 1);
        PlayerEntity c = new PlayerEntity(3, "C", 2, 3, 1);
        Map<Integer, BlastCell> blasts = Map.of(
                idx(1, 1), new BlastCell(1, 1, 420, 1), // A 站在自己水柱中（自杀）
                idx(2, 1), new BlastCell(1, 1, 420, 1)); // B 被 A 的水柱命中
        List<RoundJudge.DeathEvent> deaths = judge.evaluateDeaths(List.of(a, b, c), blasts, 800);
        assertEquals("同 tick 死亡 2 人", 2, deaths.size());
        assertEquals("死亡事件按 playerId 升序 1,2",
                "1,2", deaths.get(0).playerId() + "," + deaths.get(1).playerId());
        assertEquals("A 自杀 killerId=0", 0, deaths.get(0).killerId());
        assertEquals("B 归属 A killerId=1", 1, deaths.get(1).killerId());
        check("A、B 均阵亡", !a.isAlive() && !b.isAlive(), "");
        check("C 存活", c.isAlive(), "");
        assertEquals("A 虽同 tick 死亡仍获得击杀 B → A.kills=1", 1, a.getKills());
        assertEquals("B.kills=0", 0, b.getKills());
        assertEquals("A survivedMs=800", 800, a.getSurvivedMs());
        assertEquals("B survivedMs=800", 800, b.getSurvivedMs());
    }

    /** 死亡判定使用 PlayerEntity.cellOf：progress<0.5 记起点格，progress>=0.5 记目标格。 */
    private static void testMovingCellOfUsedForDeath() {
        RoundJudge judge = new RoundJudge();

        // progress=0.4 < 0.5：所在格为起点 (1,1)，目标格 (2,1) 有 blast 不致死，起点格有 blast 才致死
        PlayerEntity killer = new PlayerEntity(2, "killer", 1, 5, 5);
        PlayerEntity early = new PlayerEntity(1, "early", 0, 1, 1);
        early.startStep(Direction.RIGHT, 2, 1);
        early.advanceElapsed(80);
        check("progress=0.4", Math.abs(early.progress() - 0.4) < 1e-9, "p=" + early.progress());
        check("目标格水柱不命中 progress<0.5",
                judge.evaluateDeaths(List.of(early, killer), Map.of(idx(2, 1), new BlastCell(2, 1, 420, 1)), 100)
                        .isEmpty(), "");
        List<RoundJudge.DeathEvent> earlyHit = judge.evaluateDeaths(
                List.of(early, killer), Map.of(idx(1, 1), new BlastCell(2, 1, 420, 1)), 100);
        assertEquals("起点格水柱命中 progress<0.5", 1, earlyHit.size());
        assertEquals("归属 blast 主人", 2, earlyHit.get(0).killerId());

        // progress=0.5：所在格为目标格 (2,1)，起点格水柱不致死，目标格水柱致死
        PlayerEntity killer2 = new PlayerEntity(2, "killer2", 1, 5, 5);
        PlayerEntity half = new PlayerEntity(3, "half", 0, 1, 1);
        half.startStep(Direction.RIGHT, 2, 1);
        half.advanceElapsed(100);
        check("progress=0.5", Math.abs(half.progress() - 0.5) < 1e-9, "p=" + half.progress());
        check("起点格水柱不命中 progress>=0.5",
                judge.evaluateDeaths(List.of(half, killer2), Map.of(idx(1, 1), new BlastCell(2, 1, 420, 1)), 100)
                        .isEmpty(), "");
        List<RoundJudge.DeathEvent> halfHit = judge.evaluateDeaths(
                List.of(half, killer2), Map.of(idx(2, 1), new BlastCell(2, 1, 420, 1)), 100);
        assertEquals("目标格水柱命中 progress=0.5", 1, halfHit.size());
    }

    /** 链式爆炸按各水柱格各自来源归属：B 的水泡炸死 C → C 归属 B；B 同 tick 也死亡仍获得击杀。 */
    private static void testChainAttributionPerBlastCell() {
        RoundJudge judge = new RoundJudge();
        PlayerEntity a = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity b = new PlayerEntity(2, "B", 1, 2, 1);
        PlayerEntity c = new PlayerEntity(3, "C", 2, 3, 1);
        Map<Integer, BlastCell> blasts = Map.of(
                idx(2, 1), new BlastCell(1, 1, 420, 1), // B 在 A 的水柱中
                idx(3, 1), new BlastCell(2, 2, 420, 1)); // C 在 B 的水柱中
        List<RoundJudge.DeathEvent> deaths = judge.evaluateDeaths(List.of(a, b, c), blasts, 400);
        assertEquals("两人死亡", 2, deaths.size());
        assertEquals("B 归属 A", 1, deaths.get(0).killerId());
        assertEquals("C 归属 B", 2, deaths.get(1).killerId());
        assertEquals("A.kills=1", 1, a.getKills());
        assertEquals("B 虽同 tick 死亡仍获得击杀 → B.kills=1", 1, b.getKills());
        assertEquals("C.kills=0", 0, c.getKills());
    }

    /** 胜负规则：LAST_SURVIVOR / ALL_DEAD / TIMEOUT，存活 1 优先于 TIMEOUT，存活 0 优先于 TIMEOUT。 */
    private static void testLastSurvivorAllDeadTimeout() {
        RoundJudge judge = new RoundJudge();

        // 存活 1 人 → LAST_SURVIVOR（stats 按 playerId 升序，幸存者 survivedMs 设为当前 elapsed）
        PlayerEntity p5 = new PlayerEntity(5, "e", 0, 1, 1);
        PlayerEntity p2 = new PlayerEntity(2, "b", 1, 2, 1);
        p2.markDead();
        p2.setSurvivedMs(1500);
        Optional<RoundResult> last = judge.checkEnd(List.of(p5, p2), 120500, Set.of());
        check("存活 1 人产生结算", last.isPresent(), "");
        if (last.isPresent()) {
            assertEquals("LAST_SURVIVOR", RoundResult.LAST_SURVIVOR, last.get().reason());
            assertEquals("winner=5", 5, last.get().winnerId());
            assertEquals("stats 按 id 升序且幸存者 alive=1", "2,0,1500,0;5,0,120500,1", last.get().stats());
        }
        assertEquals("回合结束仍存活者 survivedMs=elapsed", 120500, p5.getSurvivedMs());

        // 存活 0 人 → ALL_DEAD
        PlayerEntity d1 = new PlayerEntity(1, "a", 0, 1, 1);
        PlayerEntity d2 = new PlayerEntity(2, "b", 1, 1, 1);
        d1.markDead();
        d2.markDead();
        d1.setSurvivedMs(100);
        d2.setSurvivedMs(200);
        Optional<RoundResult> allDead = judge.checkEnd(List.of(d1, d2), 300, Set.of());
        check("存活 0 人产生结算", allDead.isPresent(), "");
        if (allDead.isPresent()) {
            assertEquals("ALL_DEAD", RoundResult.ALL_DEAD, allDead.get().reason());
            assertEquals("ALL_DEAD winner=0", 0, allDead.get().winnerId());
            assertEquals("ALL_DEAD stats", "1,0,100,0;2,0,200,0", allDead.get().stats());
        }

        // TIMEOUT：存活 ≥ 2 且 PLAYING 已进行 ≥ 180000ms
        PlayerEntity t7 = new PlayerEntity(7, "g", 0, 1, 1);
        PlayerEntity t3 = new PlayerEntity(3, "c", 1, 2, 1);
        check("未到限时（179980ms）不结束",
                judge.checkEnd(List.of(t7, t3), GameConfig.ROUND_TIME_LIMIT_MS - 20, Set.of()).isEmpty(), "");
        Optional<RoundResult> timeout = judge.checkEnd(List.of(t7, t3), GameConfig.ROUND_TIME_LIMIT_MS, Set.of());
        check("到达限时产生 TIMEOUT", timeout.isPresent(), "");
        if (timeout.isPresent()) {
            assertEquals("TIMEOUT", RoundResult.TIMEOUT, timeout.get().reason());
            assertEquals("TIMEOUT winner=0", 0, timeout.get().winnerId());
            assertEquals("TIMEOUT stats 按 id 升序且存活者 survivedMs=180000",
                    "3,0,180000,1;7,0,180000,1", timeout.get().stats());
        }
        assertEquals("TIMEOUT stats 后存活者 survivedMs=180000", 180000, t7.getSurvivedMs());

        // 仅 1 人存活到达限时 → LAST_SURVIVOR 优先于 TIMEOUT
        PlayerEntity s1 = new PlayerEntity(4, "d", 0, 1, 1);
        PlayerEntity s2 = new PlayerEntity(9, "i", 1, 2, 1);
        s2.markDead();
        s2.setSurvivedMs(1000);
        Optional<RoundResult> oneAliveAtLimit = judge.checkEnd(
                List.of(s1, s2), GameConfig.ROUND_TIME_LIMIT_MS, Set.of());
        check("限时 tick 存活 1 人产生结算", oneAliveAtLimit.isPresent(), "");
        if (oneAliveAtLimit.isPresent()) {
            assertEquals("限时存活 1 人结果 LAST_SURVIVOR", RoundResult.LAST_SURVIVOR,
                    oneAliveAtLimit.get().reason());
            assertEquals("限时存活 1 人 winner=4", 4, oneAliveAtLimit.get().winnerId());
        }

        // 同 tick 死亡且到达限时：存活 0 → ALL_DEAD 优先于 TIMEOUT
        PlayerEntity x1 = new PlayerEntity(1, "a", 0, 1, 1);
        PlayerEntity x2 = new PlayerEntity(2, "b", 1, 2, 1);
        x1.markDead();
        x2.markDead();
        Optional<RoundResult> allDeadAtLimit = judge.checkEnd(
                List.of(x1, x2), GameConfig.ROUND_TIME_LIMIT_MS, Set.of());
        check("限时 tick 全部死亡产生 ALL_DEAD", allDeadAtLimit.isPresent()
                && RoundResult.ALL_DEAD.equals(allDeadAtLimit.get().reason()), "");
    }

    /** 3 人中 2 人离开剩 1 人 → OPPONENTS_LEFT；剩 1 人存活胜者为其，否则 winner=0；全部离开不产生结算。 */
    private static void testOpponentsLeftAliveAndDeadWinners() {
        RoundJudge judge = new RoundJudge();

        // 剩余者存活 → OPPONENTS_LEFT winner=剩余者
        PlayerEntity a1 = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity a2 = new PlayerEntity(2, "B", 1, 2, 1);
        PlayerEntity a3 = new PlayerEntity(3, "C", 2, 3, 1);
        a1.markDead();
        a1.setSurvivedMs(1000);
        a2.markDead();
        a2.setSurvivedMs(2000);
        Optional<RoundResult> alive = judge.checkEnd(List.of(a1, a2, a3), 3000, Set.of(1, 2));
        check("剩 1 存活者产生结算", alive.isPresent(), "");
        if (alive.isPresent()) {
            assertEquals("OPPONENTS_LEFT", RoundResult.OPPONENTS_LEFT, alive.get().reason());
            assertEquals("存活剩余者胜 winner=3", 3, alive.get().winnerId());
            assertEquals("离开者保留在 stats 且 alive=0，survivedMs 为离开时 elapsed",
                    "1,0,1000,0;2,0,2000,0;3,0,3000,1", alive.get().stats());
        }

        // 剩余者已死亡 → OPPONENTS_LEFT winner=0（原因仍为 OPPONENTS_LEFT，不是 ALL_DEAD）
        PlayerEntity b1 = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity b2 = new PlayerEntity(2, "B", 1, 2, 1);
        PlayerEntity b3 = new PlayerEntity(3, "C", 2, 3, 1);
        b1.markDead();
        b1.setSurvivedMs(1000);
        b2.markDead();
        b2.setSurvivedMs(2000);
        b3.markDead();
        b3.setSurvivedMs(500);
        Optional<RoundResult> dead = judge.checkEnd(List.of(b1, b2, b3), 3000, Set.of(1, 2));
        check("剩 1 已死玩家产生结算", dead.isPresent(), "");
        if (dead.isPresent()) {
            assertEquals("原因仍为 OPPONENTS_LEFT", RoundResult.OPPONENTS_LEFT, dead.get().reason());
            assertEquals("剩余者已死 winner=0", 0, dead.get().winnerId());
            assertEquals("stats 保留死亡时长", "1,0,1000,0;2,0,2000,0;3,0,500,0", dead.get().stats());
        }

        // 3 人仅 1 人离开，剩 2 人存活 → 不结束
        PlayerEntity c1 = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity c2 = new PlayerEntity(2, "B", 1, 2, 1);
        PlayerEntity c3 = new PlayerEntity(3, "C", 2, 3, 1);
        c1.markDead();
        c1.setSurvivedMs(100);
        check("3 人剩 2 人 alive 不结束",
                judge.checkEnd(List.of(c1, c2, c3), 200, Set.of(1)).isEmpty(), "");

        // 全部离开 → 不产生 GAME_OVER（empty）
        PlayerEntity e1 = new PlayerEntity(1, "A", 0, 1, 1);
        PlayerEntity e2 = new PlayerEntity(2, "B", 1, 2, 1);
        e1.markDead();
        e2.markDead();
        check("全部离开不产生结算",
                judge.checkEnd(List.of(e1, e2), 3000, Set.of(1, 2)).isEmpty(), "");
    }

    /** stats 对全部开局玩家按 playerId 升序输出 id,kills,survivedMs,alive；离开者保留且 alive=0。 */
    private static void testEncodeStatsSortingAndLeaverFields() {
        RoundJudge judge = new RoundJudge();
        PlayerEntity p9 = new PlayerEntity(9, "i", 0, 1, 1);
        PlayerEntity p4 = new PlayerEntity(4, "d", 1, 2, 1);
        PlayerEntity p1 = new PlayerEntity(1, "a", 2, 3, 1);
        p9.addKill();
        p9.addKill();
        p9.setSurvivedMs(5000);
        p4.markDead();
        p4.setSurvivedMs(3000);
        p1.setSurvivedMs(4500);
        p1.markDead(); // 中途离开者：alive=0、survivedMs 保留离开时值
        assertEquals("encodeStats 按 id 升序且含离开者",
                "1,0,4500,0;4,0,3000,0;9,2,5000,1",
                judge.encodeStats(List.of(p9, p4, p1)));
    }

    // ---------------- 辅助 ----------------

    private static int idx(int x, int y) {
        return y * GameConfig.MAP_COLS + x;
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
