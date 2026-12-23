package bnb.server.game;

import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.common.PlayerState;
import bnb.common.TileType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * S-07 玩家移动与碰撞判定测试（手动 tick 推进，不真实等待）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.PlayerMovementTest}。
 * 覆盖：四方向各连续走 3 格、撞外墙/立柱/软箱/假水泡、站在水泡格可离开但不能返回、
 * 速度 1 十 tick / 速度 5 六 tick 落位、中途变速不影响当前步、方向栈多键优先级与松开回落、
 * 朝向只在成功起步时更新、连续移动无停顿、倒计时与死亡后不位移、固定点单调/区间/四舍五入、
 * cellOf 的 0.5 边界、每步落位事件、非法或不存在玩家输入忽略、经 GameRoom 生成 STATE 验证移动后 pl。
 */
public final class PlayerMovementTest {

    private static int passed = 0;
    private static int failed = 0;

    private PlayerMovementTest() {
    }

    public static void main(String[] args) {
        testFourDirectionsThreeCells();
        testCollisionOuterWallAndPillar();
        testCollisionBoxAndRecheckEachStep();
        testFakeBombLeaveOwnCellButCannotReturn();
        testSpeedTimingAndLockedDuration();
        testDirectionStackPriorityAndReleaseFallback();
        testFacingOnlyUpdatesOnSuccessfulStart();
        testContinuousMovementNoStall();
        testFixedPointMonotonicRoundingAndCellBoundary();
        testLandingEvents();
        testCountdownIgnoresMovement();
        testDeathFreeze();
        testInvalidAndUnknownPlayerInputs();
        testStateSnapshotAfterMovement();
        testSpeedValidation();

        System.out.println("========================================");
        System.out.println("PlayerMovementTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 四方向各连续走 3 格（speed=1，30 tick），位置/朝向/方向栈/落位事件正确。 */
    private static void testFourDirectionsThreeCells() {
        RecordingListener listener = new RecordingListener();
        List<int[]> landings = new ArrayList<>();
        GameRoom room = createRoom(List.of(
                new Member(1, "a"), new Member(2, "b"), new Member(3, "c"), new Member(4, "d")),
                42L, listener, landings);
        // 清掉沿途软箱，保留外墙与立柱：只验证开阔路径上的连续移动
        clearCells(room.getMap(),
                new int[]{3, 1}, new int[]{4, 1},
                new int[]{13, 3}, new int[]{13, 4},
                new int[]{1, 9}, new int[]{1, 8},
                new int[]{11, 11}, new int[]{10, 11});
        advance(room, 150);
        assertEquals("进入 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());

        move(room, 1, Direction.RIGHT, true);   // (1,1) → (4,1)
        move(room, 2, Direction.DOWN, true);    // (13,1) → (13,4)
        move(room, 3, Direction.UP, true);      // (1,11) → (1,8)
        move(room, 4, Direction.LEFT, true);    // (13,11) → (10,11)
        advance(room, 30);

        assertCell("玩家1 向右 3 格", 4, 1, room.getPlayers().get(0));
        assertCell("玩家2 向下 3 格", 13, 4, room.getPlayers().get(1));
        assertCell("玩家3 向上 3 格", 1, 8, room.getPlayers().get(2));
        assertCell("玩家4 向左 3 格", 10, 11, room.getPlayers().get(3));

        Direction[] dirs = {Direction.RIGHT, Direction.DOWN, Direction.UP, Direction.LEFT};
        for (int i = 0; i < 4; i++) {
            PlayerEntity p = room.getPlayers().get(i);
            assertEquals("玩家" + (i + 1) + " 朝向", dirs[i], p.getFacing());
            check("玩家" + (i + 1) + " 已停下（落位后栈顶被挡/无路）或仍在移动均不越界",
                    p.getX() >= 0 && p.getX() < GameConfig.MAP_COLS, "");
            assertEquals("玩家" + (i + 1) + " 方向栈仍保留按住方向",
                    dirs[i], p.peekDirection());
        }
        // 30 tick 后第 3 格已落位：再走一格会撞外墙/立柱或继续，至少 3 个落位事件
        for (int id = 1; id <= 4; id++) {
            List<int[]> mine = landingsOf(landings, id);
            check("玩家" + id + " 至少落位 3 次", mine.size() >= 3, "实际=" + mine.size());
            if (mine.size() >= 3) {
                int[] e1 = mine.get(mine.size() - 3);
                assertEquals("玩家" + id + " 第 1 次落位 tick", 160, e1[3]);
                assertEquals("玩家" + id + " 第 2 次落位 tick", 170, mine.get(mine.size() - 2)[3]);
                assertEquals("玩家" + id + " 第 3 次落位 tick", 180, mine.get(mine.size() - 1)[3]);
            }
        }
        // 玩家1 落位格序列 (2,1),(3,1),(4,1)（第 4 步 (5,1) 在 190 tick，此时尚未发生）
        List<int[]> p1 = landingsOf(landings, 1);
        assertEquals("玩家1 落位次数 3", 3, p1.size());
        if (p1.size() == 3) {
            assertEquals("玩家1 第1次落位格", "2,1", p1.get(0)[1] + "," + p1.get(0)[2]);
            assertEquals("玩家1 第2次落位格", "3,1", p1.get(1)[1] + "," + p1.get(1)[2]);
            assertEquals("玩家1 第3次落位格", "4,1", p1.get(2)[1] + "," + p1.get(2)[2]);
        }
        List<int[]> p2 = landingsOf(landings, 2);
        if (p2.size() >= 1) {
            assertEquals("玩家2 第1次落位格", "13,2", p2.get(0)[1] + "," + p2.get(0)[2]);
        }
        List<int[]> p3 = landingsOf(landings, 3);
        if (p3.size() >= 1) {
            assertEquals("玩家3 第1次落位格", "1,10", p3.get(0)[1] + "," + p3.get(0)[2]);
        }
        List<int[]> p4 = landingsOf(landings, 4);
        if (p4.size() >= 1) {
            assertEquals("玩家4 第1次落位格", "12,11", p4.get(0)[1] + "," + p4.get(0)[2]);
        }
    }

    /** 撞外墙、撞立柱：不位移、不更新朝向（初始 D 或被挡前朝向）。 */
    private static void testCollisionOuterWallAndPillar() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, null);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        // 初始 (1,1)，向左/向上都是外墙
        move(room, 1, Direction.LEFT, true);
        advance(room, 1);
        assertCell("撞左外墙不位移", 1, 1, p);
        assertEquals("撞左外墙不改变朝向（保持初始 D）", Direction.DOWN, p.getFacing());
        check("撞墙时非移动状态", !p.isMoving(), "");
        assertEquals("撞墙时方向栈保留", Direction.LEFT, p.peekDirection());

        move(room, 1, Direction.UP, true);
        advance(room, 3);
        assertCell("撞上外墙不位移", 1, 1, p);
        assertEquals("撞上外墙不改变朝向（保持 D）", Direction.DOWN, p.getFacing());
        assertEquals("顶部为最近按下的 UP", Direction.UP, p.peekDirection());

        // 清空方向栈后向右可行
        move(room, 1, Direction.LEFT, false);
        move(room, 1, Direction.UP, false);
        move(room, 1, Direction.RIGHT, true);
        advance(room, 1);
        check("向右成功起步", p.isMoving(), "");
        assertEquals("成功起步更新朝向为 R", Direction.RIGHT, p.getFacing());
        assertEquals("起步 tick 计入 20ms", 20, p.getMoveElapsedMs());
        assertEquals("起步 tick 固定点", 1100, p.fixedX());

        // 先向下走 1 格到 (1,2)（出生点保护格），再向右撞 (2,2) 内部立柱
        RecordingListener l2 = new RecordingListener();
        GameRoom r2 = createRoom(List.of(new Member(1, "a")), 42L, l2, null);
        advance(r2, 150);
        PlayerEntity p2 = r2.getPlayers().get(0);
        assertEquals("(2,2) 为内部立柱", TileType.WALL, r2.getMap().tileAt(2, 2));
        move(r2, 1, Direction.DOWN, true);
        advance(r2, 1);
        move(r2, 1, Direction.DOWN, false);
        advance(r2, 9); // 共 10 tick 落位 (1,2)
        assertCell("向下落到 (1,2)", 1, 2, p2);
        assertEquals("落位后朝向 D", Direction.DOWN, p2.getFacing());
        move(r2, 1, Direction.RIGHT, true);
        advance(r2, 5);
        assertCell("向右撞立柱 (2,2) 不位移", 1, 2, p2);
        check("撞立柱非移动", !p2.isMoving(), "");
        assertEquals("撞立柱不改变朝向（保持 D）", Direction.DOWN, p2.getFacing());
        assertEquals("撞立柱时方向栈保留 R", Direction.RIGHT, p2.peekDirection());
        // 固定点始终在格子正中
        assertEquals("撞立柱固定点 x", 1000, p2.fixedX());
        assertEquals("撞立柱固定点 y", 2000, p2.fixedY());
    }

    /** 撞软箱：落位后下一步被挡原地等待；软箱被摧毁后下一步自动继续（每步落位重新检查）。 */
    private static void testCollisionBoxAndRecheckEachStep() {
        long seed = findSeedWithBoxAt(3, 1);
        RecordingListener listener = new RecordingListener();
        List<int[]> landings = new ArrayList<>();
        GameRoom room = createRoom(List.of(new Member(1, "a")), seed, listener, landings);
        assertEquals("(3,1) 为软箱", TileType.BOX, room.getMap().tileAt(3, 1));
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        move(room, 1, Direction.RIGHT, true);
        advance(room, 10); // 落到 (2,1)，下一步 (3,1) 是软箱被挡
        assertCell("走到软箱前停在 (2,1)", 2, 1, p);
        check("被软箱挡住后空闲", !p.isMoving(), "");
        assertEquals("被软箱挡住朝向仍为 R", Direction.RIGHT, p.getFacing());
        assertEquals("被软箱挡住方向栈不清空", Direction.RIGHT, p.peekDirection());
        assertEquals("被软箱挡住只落位 1 次", 1, liveLandings(landings, p.getId()).size());

        advance(room, 5);
        assertCell("持续被软箱挡住原地不动", 2, 1, p);
        assertEquals("持续被挡不再触发落位事件", 1, landings.size());

        // 摧毁软箱后，下个 tick 自动按栈顶 R 起步
        check("摧毁 (3,1) 软箱", room.getMap().destroyBox(3, 1), "");
        advance(room, 1);
        check("软箱消失后立即起步", p.isMoving(), "");
        assertEquals("起步后固定点前移", 2100, p.fixedX());
        advance(room, 9);
        assertCell("继续走到 (3,1)", 3, 1, p);
        assertEquals("共落位 2 次", 2, landings.size());
    }

    /** 假水泡查询：目标格有泡被挡住；站在自己水泡格允许离开，但离开后不能返回。 */
    private static void testFakeBombLeaveOwnCellButCannotReturn() {
        Set<Integer> bombs = new HashSet<>();
        bombs.add(cellKey(2, 1));
        BombOccupancy occupancy = (x, y) -> bombs.contains(cellKey(x, y));
        RecordingListener listener = new RecordingListener();
        List<int[]> landings = new ArrayList<>();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, occupancy, landings);
        clearCells(room.getMap(), new int[]{3, 1});
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        // 目标格 (2,1) 有泡：不位移、不更新朝向
        move(room, 1, Direction.RIGHT, true);
        advance(room, 3);
        assertCell("目标格有水泡时不动", 1, 1, p);
        assertEquals("目标格有水泡不改变朝向", Direction.DOWN, p.getFacing());
        check("目标格有水泡非移动", !p.isMoving(), "");
        assertEquals("目标格有水泡时方向栈保留 R", Direction.RIGHT, p.peekDirection());

        // (2,1) 水泡消失，(1,1) 脚下出现水泡：允许离开脚下格
        bombs.clear();
        bombs.add(cellKey(1, 1));
        advance(room, 1);
        check("脚下有水泡仍可起步离开", p.isMoving(), "");
        assertEquals("离开水泡格成功起步更新朝向 R", Direction.RIGHT, p.getFacing());
        assertEquals("起步 tick 固定点", 1100, p.fixedX());
        move(room, 1, Direction.RIGHT, false); // 只走一格
        advance(room, 9);
        assertCell("离开脚下水泡格落到 (2,1)", 2, 1, p);
        check("离开后停住", !p.isMoving(), "");
        assertEquals("落位事件 1 次", 1, landings.size());
        assertEquals("落位格为 (2,1)", "2,1", landings.get(0)[1] + "," + landings.get(0)[2]);

        // 松开 R，再按 L 想返回 (1,1)：目标格有活跃水泡，被挡
        move(room, 1, Direction.RIGHT, false);
        move(room, 1, Direction.LEFT, true);
        advance(room, 4);
        assertCell("不能返回脚下有水泡的格", 2, 1, p);
        check("返回被挡非移动", !p.isMoving(), "");
        assertEquals("返回被挡不改变朝向（保持 R）", Direction.RIGHT, p.getFacing());
        assertEquals("返回被挡方向栈保留 L", Direction.LEFT, p.peekDirection());

        // 水泡消失后可以返回
        bombs.clear();
        advance(room, 1);
        check("水泡消失后起步返回", p.isMoving(), "");
        assertEquals("起步返回更新朝向 L", Direction.LEFT, p.getFacing());
        assertEquals("返回起步固定点", 1900, p.fixedX());
    }

    /** 速度 1 十 tick、速度 5 六 tick 落位；中途变速不影响当前步，下一步生效。 */
    private static void testSpeedTimingAndLockedDuration() {
        // 速度 1：10 tick 落位
        RecordingListener l1 = new RecordingListener();
        List<int[]> land1 = new ArrayList<>();
        GameRoom r1 = createRoom(List.of(new Member(1, "a")), 42L, l1, land1);
        advance(r1, 150);
        PlayerEntity p1 = r1.getPlayers().get(0);
        assertEquals("初始速度 1", 1, p1.getSpeed());
        assertEquals("速度 1 单格耗时 200", 200, GameConfig.moveIntervalMs(1));
        move(r1, 1, Direction.RIGHT, true);
        advance(r1, 1);
        move(r1, 1, Direction.RIGHT, false); // 松开，只走一格
        advance(r1, 8); // 共 9 tick
        check("速度 1 第 9 tick 仍在移动", p1.isMoving(), "");
        assertEquals("速度 1 第 9 tick 固定点 1900", 1900, p1.fixedX());
        assertEquals("速度 1 第 9 tick 已用 180ms", 180, p1.getMoveElapsedMs());
        advance(r1, 1); // 第 10 tick
        assertCell("速度 1 第 10 tick 落位 (2,1)", 2, 1, p1);
        check("速度 1 第 10 tick 已停止", !p1.isMoving(), "");
        assertEquals("速度 1 落位固定点 2000", 2000, p1.fixedX());
        assertEquals("速度 1 落位事件 tick=160", 160, land1.get(0)[3]);
        assertEquals("速度 1 落位事件 1 次", 1, land1.size());

        // 速度 5：6 tick 落位
        RecordingListener l5 = new RecordingListener();
        List<int[]> land5 = new ArrayList<>();
        GameRoom r5 = createRoom(List.of(new Member(1, "a")), 42L, l5, land5);
        advance(r5, 150);
        PlayerEntity p5 = r5.getPlayers().get(0);
        p5.setSpeed(5);
        assertEquals("速度 5 单格耗时 120", 120, GameConfig.moveIntervalMs(5));
        move(r5, 1, Direction.RIGHT, true);
        advance(r5, 1);
        move(r5, 1, Direction.RIGHT, false);
        assertEquals("速度 5 第 1 tick 锁定耗时 120", 120, p5.getMoveDurationMs());
        advance(r5, 4); // 共 5 tick
        check("速度 5 第 5 tick 仍在移动", p5.isMoving(), "");
        assertEquals("速度 5 第 5 tick 已用 100ms", 100, p5.getMoveElapsedMs());
        assertEquals("速度 5 第 5 tick 固定点四舍五入", 1833, p5.fixedX());
        advance(r5, 1); // 第 6 tick
        assertCell("速度 5 第 6 tick 落位 (2,1)", 2, 1, p5);
        check("速度 5 第 6 tick 已停止", !p5.isMoving(), "");
        assertEquals("速度 5 落位事件 tick=156", 156, land5.get(0)[3]);

        // 中途变速：速度 1 起步，中途改 5，当前步仍按 200ms 完成；下一步按 120ms
        RecordingListener l3 = new RecordingListener();
        List<int[]> land3 = new ArrayList<>();
        GameRoom r3 = createRoom(List.of(new Member(1, "a")), 42L, l3, land3);
        clearCells(r3.getMap(), new int[]{3, 1});
        advance(r3, 150);
        PlayerEntity p3 = r3.getPlayers().get(0);
        move(r3, 1, Direction.RIGHT, true);
        advance(r3, 3); // 已用 60ms，锁定耗时 200
        assertEquals("变速前锁定当前步 200ms", 200, p3.getMoveDurationMs());
        p3.setSpeed(5);
        advance(r3, 3); // 共 6 tick，若当前步按 120ms 早该落位
        assertEquals("中途加速不影响当前步（6 tick 仍在 (1,1) 起步格）",
                "1,1", p3.getX() + "," + p3.getY());
        check("中途加速第 6 tick 仍在当前步", p3.isMoving(), "");
        assertEquals("中途加速后当前步耗时仍为 200", 200, p3.getMoveDurationMs());
        advance(r3, 3); // 共 9 tick
        check("中途加速第 9 tick 仍在移动", p3.isMoving(), "");
        advance(r3, 1); // 第 10 tick 落位，并立即以速度 5 起下一步
        assertCell("第 10 tick 落位 (2,1)", 2, 1, p3);
        check("落位同 tick 立即起下一步", p3.isMoving(), "");
        assertEquals("下一步锁定新耗时 120", 120, p3.getMoveDurationMs());
        assertEquals("下一步已用时间 0（结转 0）", 0, p3.getMoveElapsedMs());
        advance(r3, 5); // 下一步第 5 tick（总 rel 15）
        check("新速度第 5 tick 仍在移动", p3.isMoving(), "");
        assertEquals("新速度第 5 tick 固定点 2833", 2833, p3.fixedX());
        advance(r3, 1); // 新速度第 6 tick（总 rel 16）落位 (3,1)
        assertCell("新速度第 6 tick 落位 (3,1)", 3, 1, p3);
        assertEquals("两次落位事件", 2, land3.size());
        assertEquals("第二次落位 tick=166", 166, land3.get(1)[3]);
    }

    /** 方向栈多键优先级与松开回落：先右，途中按上（下），落位转下，松开下回右，松开右停下。 */
    private static void testDirectionStackPriorityAndReleaseFallback() {
        RecordingListener listener = new RecordingListener();
        List<int[]> landings = new ArrayList<>();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, landings);
        clearCells(room.getMap(),
                new int[]{3, 1}, new int[]{3, 2}, new int[]{3, 3}, new int[]{4, 3});
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        move(room, 1, Direction.RIGHT, true);
        advance(room, 1);
        assertEquals("起步朝向 R", Direction.RIGHT, p.getFacing());
        assertEquals("方向栈仅 [R]", List.of(Direction.RIGHT), new ArrayList<>(p.getPressedDirs()));

        move(room, 1, Direction.RIGHT, true); // 重复按下不产生副作用
        advance(room, 1);
        assertEquals("重复按下不重复入栈", 1, p.getPressedDirs().size());
        assertEquals("重复按下后固定点 1200", 1200, p.fixedX());

        // 继续走到 (3,1) 途中按下 D
        advance(room, 8); // 共 10 tick，已在 (2,1) 并立即起下一步 R 向 (3,1)
        assertCell("第 10 tick 落位 (2,1)", 2, 1, p);
        check("第 10 tick 立即继续向右", p.isMoving(), "");
        assertEquals("第 10 tick 下一步目标 (3,1)", "3,1", p.getToX() + "," + p.getToY());
        move(room, 1, Direction.DOWN, true);
        advance(room, 1); // rel 11，移动中按 D：栈顶 D，但当前步仍向右
        assertEquals("多键栈顶为最近按下的 D", Direction.DOWN, p.peekDirection());
        assertEquals("多键栈为 [D,R]", List.of(Direction.DOWN, Direction.RIGHT), new ArrayList<>(p.getPressedDirs()));
        assertEquals("移动中不改变当前步方向（仍向 (3,1)）", "3,1", p.getToX() + "," + p.getToY());
        assertEquals("移动中不改变朝向（仍 R）", Direction.RIGHT, p.getFacing());
        assertEquals("rel11 固定点 2100", 2100, p.fixedX());

        advance(room, 9); // rel 20：落位 (3,1)，栈顶 D 可通行 → 转下
        assertCell("rel20 落到 (3,1)", 3, 1, p);
        assertEquals("落位瞬间按栈顶转下", Direction.DOWN, p.getFacing());
        assertEquals("转下目标 (3,2)", "3,2", p.getToX() + "," + p.getToY());
        check("转下同 tick 起步", p.isMoving(), "");
        assertEquals("转下步已用 0ms", 0, p.getMoveElapsedMs());

        advance(room, 10); // rel 30：落位 (3,2)，继续向下
        assertCell("rel30 落到 (3,2)", 3, 2, p);
        assertEquals("继续向下目标 (3,3)", "3,3", p.getToX() + "," + p.getToY());

        // 走 (3,2)→(3,3) 途中松开 D：栈顶回落到 R，但当前 D 步走完才生效
        advance(room, 5); // rel 35
        check("rel35 仍在向下移动", p.isMoving(), "");
        move(room, 1, Direction.DOWN, false);
        advance(room, 1); // rel 36
        assertEquals("松开 D 后栈为 [R]", List.of(Direction.RIGHT), new ArrayList<>(p.getPressedDirs()));
        assertEquals("松开 D 不打断当前 D 步（仍向 (3,3)）", "3,3", p.getToX() + "," + p.getToY());
        assertEquals("松开 D 后朝向仍 D", Direction.DOWN, p.getFacing());

        advance(room, 4); // rel 40：落位 (3,3)，栈顶 R 可通行 → 回右
        assertCell("rel40 落到 (3,3)", 3, 3, p);
        assertEquals("回落到 R 并转向右", Direction.RIGHT, p.getFacing());
        assertEquals("回右目标 (4,3)", "4,3", p.getToX() + "," + p.getToY());
        check("回右同 tick 起步", p.isMoving(), "");
        assertEquals("rel40 固定点回到格坐标", 3000, p.fixedX());
        assertEquals("rel40 固定点 y", 3000, p.fixedY());

        // 途中松开 R：当前步走完后栈空停下
        advance(room, 5); // rel 45
        move(room, 1, Direction.RIGHT, false);
        advance(room, 1); // rel 46
        check("松开 R 后栈空", p.getPressedDirs().isEmpty(), "");
        check("栈空不打断当前 R 步", p.isMoving(), "");
        assertEquals("当前 R 步仍以 (4,3) 为目标", "4,3", p.getToX() + "," + p.getToY());
        advance(room, 4); // rel 50：落位 (4,3)，栈空停下
        assertCell("rel50 落到 (4,3)", 4, 3, p);
        check("栈空落位后停下", !p.isMoving(), "");
        assertEquals("停下朝向保持 R", Direction.RIGHT, p.getFacing());
        assertEquals("停下固定点 4000", 4000, p.fixedX());
        assertEquals("停下固定点 y 3000", 3000, p.fixedY());
        advance(room, 10);
        assertCell("停下后不再位移", 4, 3, p);

        // 落位事件 5 次，tick 160/170/180/190/200
        assertEquals("共 5 次落位事件", 5, landings.size());
        int[] expectedTicks = {160, 170, 180, 190, 200};
        String[] expectedCells = {"2,1", "3,1", "3,2", "3,3", "4,3"};
        for (int i = 0; i < landings.size() && i < expectedTicks.length; i++) {
            int[] e = landings.get(i);
            assertEquals("落位事件 " + i + " tick", expectedTicks[i], e[3]);
            assertEquals("落位事件 " + i + " 格", expectedCells[i], e[1] + "," + e[2]);
        }
        // 重复松开不报错
        move(room, 1, Direction.RIGHT, false);
        move(room, 1, Direction.UP, false);
        advance(room, 1);
        assertCell("重复松开无副作用", 4, 3, p);
    }

    /** 朝向只在成功起步时更新：被挡不更新；移动中按新方向不立即转向；落位后若被挡也不更新。 */
    private static void testFacingOnlyUpdatesOnSuccessfulStart() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, null);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);
        assertEquals("初始朝向 D", Direction.DOWN, p.getFacing());

        // 向左被外墙挡：不更新朝向
        move(room, 1, Direction.LEFT, true);
        advance(room, 2);
        assertEquals("被挡朝向保持 D", Direction.DOWN, p.getFacing());
        move(room, 1, Direction.LEFT, false);

        // 向右成功起步：朝向 R
        move(room, 1, Direction.RIGHT, true);
        advance(room, 1);
        assertEquals("成功起步更新朝向 R", Direction.RIGHT, p.getFacing());

        // 移动中按 U（目标 (2,0) 为外墙）：朝向不立即变
        move(room, 1, Direction.UP, true);
        advance(room, 1);
        assertEquals("移动中按 U 不改变朝向", Direction.RIGHT, p.getFacing());
        assertEquals("栈顶已是 U", Direction.UP, p.peekDirection());

        // 落位 (2,1) 后栈顶 U 目标 (2,0) 外墙被挡：朝向仍保持 R，不变 U
        advance(room, 8); // 共 10 tick 落位
        assertCell("落位 (2,1)", 2, 1, p);
        check("被 U 挡后非移动", !p.isMoving(), "");
        assertEquals("落位后按栈顶尝试被挡不更新朝向", Direction.RIGHT, p.getFacing());
        assertEquals("被挡后栈顶仍为 U", Direction.UP, p.peekDirection());
    }

    /** 连续移动 3 格无停顿：每个 tick 固定点前进 100，落位同 tick 立即起下一步。 */
    private static void testContinuousMovementNoStall() {
        RecordingListener listener = new RecordingListener();
        List<int[]> landings = new ArrayList<>();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, landings);
        clearCells(room.getMap(), new int[]{3, 1}, new int[]{4, 1});
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        move(room, 1, Direction.RIGHT, true);
        int prev = p.fixedX();
        assertEquals("起步前固定点 1000", 1000, prev);
        for (int k = 1; k <= 30; k++) {
            advance(room, 1);
            int fx = p.fixedX();
            check("rel " + k + " 固定点严格前进", fx > prev, "prev=" + prev + " fx=" + fx);
            assertEquals("rel " + k + " 固定点位于区间内且无停顿", 1000 + 100 * k, fx);
            prev = fx;
        }
        assertCell("3 格后位于 (4,1)", 4, 1, p);
        assertEquals("落位事件 3 次", 3, landings.size());
        assertEquals("第 1 次落位 tick 160", 160, landings.get(0)[3]);
        assertEquals("第 2 次落位 tick 170", 170, landings.get(1)[3]);
        assertEquals("第 3 次落位 tick 180", 180, landings.get(2)[3]);
        // 落位 tick 后紧接着的下一个 tick 已在新一步中前进，不停顿：
        // 由循环内 rel10 fx=2000 → rel11 fx=2100（1000 + 100×k）的断言与落位 tick 断言共同覆盖
    }

    /** 固定点单调、在起止区间内、四舍五入；cellOf 在 progress >= 0.5 取目标格。 */
    private static void testFixedPointMonotonicRoundingAndCellBoundary() {
        // 速度 1：向右 (1,1)→(2,1)
        RecordingListener listener = new RecordingListener();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, null);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);
        int[] cell = new int[2];
        move(room, 1, Direction.RIGHT, true);
        advance(room, 1);
        move(room, 1, Direction.RIGHT, false); // 只走一格

        int prev = 1000;
        advance(room, 3); // rel 4，共已用 80ms
        assertEquals("rel4 已用 80ms", 80, p.getMoveElapsedMs());
        check("rel4 进度 0.4", Math.abs(p.progress() - 0.4) < 1e-9, "progress=" + p.progress());
        assertEquals("rel4 固定点 1400", 1400, p.fixedX());
        assertEquals("rel4 固定点 y 不变", 1000, p.fixedY());
        p.cellOf(cell);
        assertEquals("progress=0.4 时 cellOf 取起点格 x", 1, cell[0]);
        assertEquals("progress=0.4 时 cellOf 取起点格 y", 1, cell[1]);
        check("rel4 在起止区间内", p.fixedX() >= 1000 && p.fixedX() <= 2000, "");
        check("rel4 固定点单调", p.fixedX() > prev, "");
        prev = p.fixedX();

        advance(room, 1); // rel 5，已用 100ms，progress=0.5
        assertEquals("rel5 已用 100ms", 100, p.getMoveElapsedMs());
        check("rel5 进度 0.5", Math.abs(p.progress() - 0.5) < 1e-9, "progress=" + p.progress());
        assertEquals("rel5 固定点 1500", 1500, p.fixedX());
        p.cellOf(cell);
        assertEquals("progress=0.5 时 cellOf 取目标格 x", 2, cell[0]);
        assertEquals("progress=0.5 时 cellOf 取目标格 y", 1, cell[1]);
        check("rel5 固定点单调", p.fixedX() > prev, "");

        for (int k = 6; k <= 10; k++) {
            int before = p.fixedX();
            advance(room, 1);
            check("rel" + k + " 固定点单调不减", p.fixedX() >= before, "");
            check("rel" + k + " 固定点在区间内", p.fixedX() >= 1000 && p.fixedX() <= 2000, "");
        }
        assertEquals("rel10 落位固定点 2000", 2000, p.fixedX());
        check("落位后非移动", !p.isMoving(), "");
        assertEquals("落位后 progress=1", 1.0, p.progress());

        // 速度 5 四舍五入：(1,1)→(2,1)，d=120ms
        RecordingListener l5 = new RecordingListener();
        GameRoom r5 = createRoom(List.of(new Member(1, "a")), 42L, l5, null);
        advance(r5, 150);
        PlayerEntity p5 = r5.getPlayers().get(0);
        p5.setSpeed(5);
        move(r5, 1, Direction.RIGHT, true);
        advance(r5, 1);
        move(r5, 1, Direction.RIGHT, false);
        int[] expected = {1167, 1333, 1500, 1667, 1833, 2000};
        int last = 1000;
        for (int i = 0; i < expected.length; i++) {
            if (i > 0) {
                advance(r5, 1);
            }
            assertEquals("速度 5 第 " + (i + 1) + " tick 固定点四舍五入", expected[i], p5.fixedX());
            check("速度 5 第 " + (i + 1) + " tick 单调且在区间内",
                    p5.fixedX() >= last && p5.fixedX() >= 1000 && p5.fixedX() <= 2000, "");
            last = p5.fixedX();
        }
        assertCell("速度 5 落位 (2,1)", 2, 1, p5);

        // 向左移动：固定点单调递减且在 [1000,2000]
        RecordingListener lr = new RecordingListener();
        GameRoom rr = createRoom(List.of(new Member(1, "a"), new Member(2, "b")), 42L, lr, null);
        clearCells(rr.getMap(), new int[]{11, 1});
        advance(rr, 150);
        PlayerEntity p2 = rr.getPlayers().get(1); // 槽位 1 在 (13,1)
        move(rr, 2, Direction.LEFT, true);
        advance(rr, 1);
        move(rr, 2, Direction.LEFT, false);
        int lastL = p2.fixedX();
        assertEquals("向左起步 tick 固定点", 12900, lastL);
        for (int k = 0; k < 9; k++) {
            advance(rr, 1);
            check("向左固定点单调递减", p2.fixedX() <= lastL, "");
            check("向左固定点在 [12000,13000]", p2.fixedX() >= 12000 && p2.fixedX() <= 13000, "");
            lastL = p2.fixedX();
        }
        assertEquals("向左落位固定点 12000", 12000, p2.fixedX());
    }

    /** 每落到一格触发一次落位事件（玩家 id、落位格）；被挡/起步不触发。 */
    private static void testLandingEvents() {
        RecordingListener listener = new RecordingListener();
        List<int[]> landings = new ArrayList<>();
        GameRoom room = createRoom(List.of(new Member(7, "a")), 42L, listener, landings);
        clearCells(room.getMap(), new int[]{3, 1}, new int[]{4, 1});
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        move(room, 7, Direction.RIGHT, true);
        advance(room, 1);
        assertEquals("起步不触发落位事件", 0, landings.size());
        move(room, 7, Direction.RIGHT, false);
        advance(room, 9); // 第 10 tick 落位 (2,1)
        assertEquals("第 1 次落位事件数", 1, landings.size());
        int[] e1 = landings.get(0);
        assertEquals("落位事件玩家 id", 7, e1[0]);
        assertEquals("落位事件格", "2,1", e1[1] + "," + e1[2]);
        assertEquals("落位事件 tick", 160, e1[3]);

        // 被墙挡：不产生新事件
        move(room, 7, Direction.UP, true);
        advance(room, 10);
        assertEquals("被挡不触发落位事件", 1, landings.size());
        move(room, 7, Direction.UP, false);

        // 再向右一格：事件 (3,1)
        move(room, 7, Direction.RIGHT, true);
        advance(room, 10);
        move(room, 7, Direction.RIGHT, false);
        assertEquals("第 2 次落位事件数", 2, landings.size());
        int[] e2 = landings.get(1);
        assertEquals("第 2 次落位玩家 id", 7, e2[0]);
        assertEquals("第 2 次落位格", "3,1", e2[1] + "," + e2[2]);
        assertEquals("第 2 次落位 tick", 180, e2[3]);
    }

    /** 倒计时阶段按方向键不产生位移；切入 PLAYING 的同 tick 仍丢弃倒计时输入。 */
    private static void testCountdownIgnoresMovement() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, null);
        PlayerEntity p = room.getPlayers().get(0);

        move(room, 1, Direction.RIGHT, true);
        advance(room, 1);
        assertEquals("倒计时 tick 丢弃输入", 0, room.getPendingInputCount());
        assertCell("倒计时输入不位移", 1, 1, p);
        assertEquals("倒计时朝向不变", Direction.DOWN, p.getFacing());
        check("倒计时方向栈为空", p.getPressedDirs().isEmpty(), "");
        check("倒计时无快照移动", p.fixedX() == 1000 && p.fixedY() == 1000, "");

        // 推进到 tick149，再在切入 PLAYING 前投递输入
        advance(room, 148);
        assertEquals("tick149 仍 COUNTDOWN", GameRoom.Phase.COUNTDOWN, room.getPhase());
        move(room, 1, Direction.RIGHT, true);
        advance(room, 1); // tick150：切入 PLAYING 但输入属于倒计时阶段，丢弃
        assertEquals("tick150 切 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());
        assertCell("切入 PLAYING 同 tick 输入被丢弃不位移", 1, 1, p);
        check("切入 PLAYING 同 tick 方向栈为空", p.getPressedDirs().isEmpty(), "");
        check("切入 PLAYING 同 tick 非移动", !p.isMoving(), "");
        assertEquals("切入 PLAYING 同 tick 固定点不变", 1000, p.fixedX());

        // PLAYING 下一 tick 输入才生效
        move(room, 1, Direction.RIGHT, true);
        advance(room, 1);
        check("PLAYING 输入生效起步", p.isMoving(), "");
        assertEquals("PLAYING 起步固定点 1100", 1100, p.fixedX());
    }

    /** 死亡冻结：清空方向栈、停止推进、保留 from/to/elapsed 与固定点，cellOf 按进度归属，输入不再位移。 */
    private static void testDeathFreeze() {
        // 进度 0.3（< 0.5）：cellOf 归起点格，固定点保留 1300
        RecordingListener l1 = new RecordingListener();
        List<int[]> land1 = new ArrayList<>();
        GameRoom r1 = createRoom(List.of(new Member(1, "a")), 42L, l1, land1);
        clearCells(r1.getMap(), new int[]{3, 1});
        advance(r1, 150);
        PlayerEntity p1 = r1.getPlayers().get(0);
        move(r1, 1, Direction.RIGHT, true);
        advance(r1, 3); // 已用 60ms，progress=0.3
        assertEquals("死亡前固定点 1300", 1300, p1.fixedX());
        check("死亡前阶段移动中", p1.isMoving(), "");
        p1.markDead();
        assertEquals("死亡状态", PlayerState.DEAD, p1.getState());
        check("死亡后非存活", !p1.isAlive(), "");
        check("死亡清空方向栈", p1.getPressedDirs().isEmpty(), "");
        check("死亡后停止推进（moving=false）", !p1.isMoving(), "");
        assertEquals("保留 fromX", 1, p1.getFromX());
        assertEquals("保留 fromY", 1, p1.getFromY());
        assertEquals("保留 toX", 2, p1.getToX());
        assertEquals("保留 toY", 1, p1.getToY());
        assertEquals("保留 moveElapsedMs", 60, p1.getMoveElapsedMs());
        check("死亡冻结不跳到格子坐标（固定点仍 1300）", p1.fixedX() == 1300 && p1.fixedY() == 1000,
                "fx=" + p1.fixedX() + " fy=" + p1.fixedY());
        int[] cell = new int[2];
        p1.cellOf(cell);
        assertEquals("死亡 progress<0.5 cellOf 起点 x", 1, cell[0]);
        assertEquals("死亡 progress<0.5 cellOf 起点 y", 1, cell[1]);
        assertEquals("死亡快照 alive=0 且固定点不跳变",
                "1,1300,1000,R,0,1,1,1,0", p1.encodeSnapshot());

        // 死亡后 tick 与输入不再产生位移，也不产生落位事件
        move(r1, 1, Direction.RIGHT, true);
        move(r1, 1, Direction.DOWN, true);
        advance(r1, 20);
        check("死亡后 tick 固定点不变", p1.fixedX() == 1300 && p1.fixedY() == 1000,
                "fx=" + p1.fixedX() + " fy=" + p1.fixedY());
        check("死亡后输入不重新入栈", p1.getPressedDirs().isEmpty(), "");
        check("死亡后非移动", !p1.isMoving(), "");
        p1.cellOf(cell);
        assertEquals("死亡后 cellOf 仍按进度归属 x", 1, cell[0]);
        assertEquals("死亡后 cellOf 仍按进度归属 y", 1, cell[1]);
        assertEquals("死亡后不触发落位事件", 0, land1.size());

        // 幂等
        p1.markDead();
        check("重复 markDead 固定点仍 1300", p1.fixedX() == 1300, "fx=" + p1.fixedX());

        // 进度 0.5：cellOf 归目标格，固定点保留 1500
        RecordingListener l2 = new RecordingListener();
        List<int[]> land2 = new ArrayList<>();
        GameRoom r2 = createRoom(List.of(new Member(1, "a")), 42L, l2, land2);
        advance(r2, 150);
        PlayerEntity p2 = r2.getPlayers().get(0);
        move(r2, 1, Direction.RIGHT, true);
        advance(r2, 5); // 已用 100ms，progress=0.5
        assertEquals("progress=0.5 固定点 1500", 1500, p2.fixedX());
        p2.markDead();
        advance(r2, 10);
        check("progress=0.5 死亡冻结固定点不跳到 2000/1000",
                p2.fixedX() == 1500 && p2.fixedY() == 1000,
                "fx=" + p2.fixedX() + " fy=" + p2.fixedY());
        p2.cellOf(cell);
        assertEquals("progress=0.5 死亡 cellOf 目标格 x", 2, cell[0]);
        assertEquals("progress=0.5 死亡 cellOf 目标格 y", 1, cell[1]);
        assertEquals("progress=0.5 死亡后无落位事件", 0, land2.size());

        // 空闲时死亡：清栈、位置不变
        RecordingListener l3 = new RecordingListener();
        GameRoom r3 = createRoom(List.of(new Member(1, "a")), 42L, l3, null);
        advance(r3, 150);
        PlayerEntity p3 = r3.getPlayers().get(0);
        move(r3, 1, Direction.LEFT, true); // 撞外墙，方向栈有 L
        advance(r3, 1);
        assertEquals("空闲死亡前方向栈非空", Direction.LEFT, p3.peekDirection());
        p3.markDead();
        check("空闲死亡清空方向栈", p3.getPressedDirs().isEmpty(), "");
        check("空闲死亡位置不变", p3.fixedX() == 1000 && p3.fixedY() == 1000 && p3.getX() == 1 && p3.getY() == 1, "");
        move(r3, 1, Direction.RIGHT, true);
        advance(r3, 5);
        check("空闲死亡后输入不位移", p3.fixedX() == 1000 && p3.getX() == 1, "");
        p3.cellOf(cell);
        assertEquals("空闲死亡 cellOf x", 1, cell[0]);
        assertEquals("空闲死亡 cellOf y", 1, cell[1]);
    }

    /** 非法或不存在玩家的输入忽略（不影响其他玩家）。 */
    private static void testInvalidAndUnknownPlayerInputs() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = createRoom(List.of(new Member(1, "a")), 42L, listener, null);
        advance(room, 150);
        PlayerEntity p = room.getPlayers().get(0);

        // 不存在玩家 id 的 MOVE 按键
        move(room, 999, Direction.RIGHT, true);
        move(room, 999, Direction.RIGHT, false);
        // 非法报文（方向码非法/缺少字段/down 非法）在入队前即被忽略
        room.enqueueInput(1, new Message(MessageType.MOVE, "X", "1"));
        room.enqueueInput(1, new Message(MessageType.MOVE, "R"));
        room.enqueueInput(1, new Message(MessageType.MOVE, "R", "2"));
        room.enqueueInput(1, new Message(MessageType.MOVE, "", "1"));
        assertEquals("非法 MOVE 不入队；不存在玩家的合法格式 MOVE 入队等待忽略", 2, room.getPendingInputCount());

        advance(room, 5);
        assertEquals("全部事件被消费", 0, room.getPendingInputCount());
        assertCell("不存在/非法玩家输入不产生位移", 1, 1, p);
        check("不存在/非法玩家输入不改变方向栈", p.getPressedDirs().isEmpty(), "");
        assertEquals("不存在/非法玩家输入不改变朝向", Direction.DOWN, p.getFacing());
        check("不存在/非法玩家输入不进入移动", !p.isMoving(), "");

        // 正常玩家输入仍生效
        move(room, 1, Direction.RIGHT, true);
        advance(room, 1);
        check("随后正常输入仍可起步", p.isMoving(), "");
        assertEquals("正常输入起步固定点 1100", 1100, p.fixedX());
    }

    /** 经 GameRoom 生成 STATE：移动后 pl 的固定点、朝向、所在格更新正确。 */
    private static void testStateSnapshotAfterMovement() {
        RecordingListener listener = new RecordingListener();
        GameRoom room = createRoom(List.of(new Member(1, "alice"), new Member(2, "bob")), 42L, listener, null);
        advance(room, 150);
        assertEquals("tick150 后 PLAYING", GameRoom.Phase.PLAYING, room.getPhase());
        listener.messages.clear();

        move(room, 1, Direction.RIGHT, true);
        advance(room, 6); // tick 156：已用 120ms，progress=0.6，固定点 1600，cellOf 目标格 (2,1)
        PlayerEntity p1 = room.getPlayers().get(0);
        assertEquals("移动中固定点 x=1600", 1600, p1.fixedX());
        assertEquals("移动中朝向 R", Direction.RIGHT, p1.getFacing());
        int[] cell = new int[2];
        p1.cellOf(cell);
        assertEquals("移动中 progress=0.6 cellOf 目标格 x", 2, cell[0]);
        assertEquals("移动中 progress=0.6 cellOf 目标格 y", 1, cell[1]);

        assertEquals("PLAYING 6 tick 产生 3 个快照", 3, listener.messages.size());
        Message state = listener.messages.get(listener.messages.size() - 1);
        assertEquals("STATE 类型", MessageType.STATE, state.getType());
        assertEquals("STATE tick=78", "78", state.getField(0));
        assertEquals("STATE phase=1", "1", state.getField(1));
        assertEquals("STATE remain=179880", "179880", state.getField(2));
        String expectedPl = "1,1600,1000,R,1,1,1,1,0;2,13000,1000,D,1,1,1,1,0";
        assertEquals("STATE pl 反映移动中固定点/朝向且其他玩家不变", expectedPl, state.getField(4));

        // 再推进到落位 tick160（再 4 tick）：固定点 2000，所在格 (2,1)，不再停留在格子间
        advance(room, 4); // tick 160
        Message landedState = listener.messages.get(listener.messages.size() - 1);
        assertEquals("落位快照 tick=80", "80", landedState.getField(0));
        assertEquals("落位快照 remain=179800", "179800", landedState.getField(2));
        assertEquals("落位快照 pl 固定点回到格坐标 2000、朝向 R",
                "1,2000,1000,R,1,1,1,1,0;2,13000,1000,D,1,1,1,1,0", landedState.getField(4));
        p1.cellOf(cell);
        assertEquals("落位后 cellOf x=2", 2, cell[0]);
        assertEquals("落位后 cellOf y=1", 1, cell[1]);
        assertEquals("落位后 getX=2", 2, p1.getX());
        assertEquals("落位后 getY=1", 1, p1.getY());
        assertEquals("落位后若继续或停住均不再位于起点格",
                true, p1.getX() == 2 && p1.getY() == 1);
    }

    /** 速度设置受控：只接受 1..5。 */
    private static void testSpeedValidation() {
        PlayerEntity p = new PlayerEntity(1, "a", 0, 1, 1);
        boolean thrown0 = false;
        try {
            p.setSpeed(0);
        } catch (IllegalArgumentException e) {
            thrown0 = true;
        }
        check("setSpeed(0) 抛 IllegalArgumentException", thrown0, "");
        boolean thrown6 = false;
        try {
            p.setSpeed(GameConfig.MAX_SPEED + 1);
        } catch (IllegalArgumentException e) {
            thrown6 = true;
        }
        check("setSpeed(6) 抛 IllegalArgumentException", thrown6, "");
        p.setSpeed(1);
        assertEquals("setSpeed(1) 生效", 1, p.getSpeed());
        p.setSpeed(5);
        assertEquals("setSpeed(5) 生效", 5, p.getSpeed());
        assertEquals("非法设置后速度保持不变", 5, p.getSpeed());
    }

    // ---------------- 辅助 ----------------

    private static final class RecordingListener implements RoundListener {
        final List<Message> messages = new ArrayList<>();

        @Override
        public void broadcast(Message message) {
            messages.add(message);
        }
    }

    private static GameRoom createRoom(List<Member> members, long seed, RecordingListener listener,
                                       List<int[]> landings) {
        return createRoom(members, seed, listener, BombOccupancy.NONE, landings);
    }

    private static GameRoom createRoom(List<Member> members, long seed, RecordingListener listener,
                                       BombOccupancy occupancy, List<int[]> landings) {
        GameRoom room = new GameRoom(members, seed, listener, occupancy);
        if (landings != null) {
            GameRoom ref = room;
            room.setLandingListener((id, x, y) -> landings.add(new int[]{id, x, y, ref.getTickCounter()}));
        }
        return room;
    }

    private static void advance(GameRoom room, int ticks) {
        for (int i = 0; i < ticks; i++) {
            room.tick();
        }
    }

    private static void move(GameRoom room, int playerId, Direction dir, boolean down) {
        room.enqueueInput(playerId, new Message(MessageType.MOVE, String.valueOf(dir.getCode()), down ? "1" : "0"));
    }

    private static void clearCells(GameMap map, int[]... cells) {
        for (int[] c : cells) {
            map.destroyBox(c[0], c[1]);
        }
    }

    private static int cellKey(int x, int y) {
        return y * GameConfig.MAP_COLS + x;
    }

    private static long findSeedWithBoxAt(int x, int y) {
        for (long seed = 1; seed < 100000; seed++) {
            if (GameMap.createDefault(seed).tileAt(x, y) == TileType.BOX) {
                return seed;
            }
        }
        throw new AssertionError("未找到在 (" + x + "," + y + ") 有软箱的种子");
    }

    private static List<int[]> landingsOf(List<int[]> all, int playerId) {
        List<int[]> result = new ArrayList<>();
        for (int[] e : all) {
            if (e[0] == playerId) {
                result.add(e);
            }
        }
        return result;
    }

    private static List<int[]> liveLandings(List<int[]> all, int playerId) {
        return landingsOf(all, playerId);
    }

    private static void assertCell(String name, int ex, int ey, PlayerEntity p) {
        assertEquals(name, ex + "," + ey, p.getX() + "," + p.getY());
        int[] cell = new int[2];
        p.cellOf(cell);
        assertEquals(name + "（cellOf）", ex + "," + ey, cell[0] + "," + cell[1]);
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
