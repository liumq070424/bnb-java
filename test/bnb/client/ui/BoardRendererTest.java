package bnb.client.ui;

import bnb.client.state.RenderFrame;

import java.awt.Color;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * C-06 {@link BoardRenderer} 可单测逻辑：
 * 水泡爆炸范围预警计算（中心、四向 power、硬墙停止、软箱包含后停止、多水泡重叠优先级、ownerId=0 兜底）、
 * 顶部剩余时间阶段（向上取整、30/6/5/1 边界、数字闪烁、新整秒弹跳一次）、
 * 水泡按 ownerId 的基础色/浅色填充/深色描边与中性灰蓝兜底。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.BoardRendererTest}。
 */
public final class BoardRendererTest {

    private static int passed = 0;
    private static int failed = 0;

    private BoardRendererTest() {
    }

    public static void main(String[] args) {
        try {
            testBlastPreviewRange();
            testTimeStagesCeilAndAnimations();
            testBombColorsByOwner();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] BoardRendererTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("BoardRendererTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 爆炸范围预览：中心、四向 power、硬墙停止、软箱包含后停止、多泡重叠借用引信/id 优先级、ownerId=0 兜底。 */
    private static void testBlastPreviewRange() {
        // 全空地图上 (5,5) power=2：中心 + 四向 2 格共 9 格
        String empty = emptyMap();
        List<BoardRenderer.BlastPreviewCell> cells = BoardRenderer.bombPreviewCells(5, 5, 2, 1, empty);
        Set<Integer> idx = indices(cells);
        assertEquals("中心格包含", 9, cells.size());
        check("中心格 (5,5) 在范围内", idx.contains(idx(5, 5)), "");
        for (int step = 1; step <= 2; step++) {
            check("左 " + step + " 格", idx.contains(idx(5 - step, 5)), "");
            check("右 " + step + " 格", idx.contains(idx(5 + step, 5)), "");
            check("上 " + step + " 格", idx.contains(idx(5, 5 - step)), "");
            check("下 " + step + " 格", idx.contains(idx(5, 5 + step)), "");
        }
        check("所有范围格 ownerId=1", cells.stream().allMatch(c -> c.ownerId() == 1), "");

        // 遇硬墙停止且墙格不画入：右 (7,5) 为墙，power=3 → 仅 (6,5)，不含 (7,5)/(8,5)
        char[] wallMap = empty.toCharArray();
        wallMap[idx(7, 5)] = '1';
        List<BoardRenderer.BlastPreviewCell> wallCells = BoardRenderer.bombPreviewCells(5, 5, 3, 1, new String(wallMap));
        Set<Integer> wallIdx = indices(wallCells);
        check("硬墙前 (6,5) 包含", wallIdx.contains(idx(6, 5)), "");
        check("硬墙格 (7,5) 不包含", !wallIdx.contains(idx(7, 5)), "");
        check("硬墙后 (8,5) 不包含", !wallIdx.contains(idx(8, 5)), "");
        check("其他方向仍延伸 3 格", wallIdx.contains(idx(2, 5)) && wallIdx.contains(idx(5, 2))
                && wallIdx.contains(idx(5, 8)), "");

        // 遇软箱包含该格后停止：上 (5,3) 为软箱，power=3 → 含 (5,4)、(5,3)，不含 (5,2)
        char[] boxMap = empty.toCharArray();
        boxMap[idx(5, 3)] = '2';
        List<BoardRenderer.BlastPreviewCell> boxCells = BoardRenderer.bombPreviewCells(5, 5, 3, 2, new String(boxMap));
        Set<Integer> boxIdx = indices(boxCells);
        check("软箱前 (5,4) 包含", boxIdx.contains(idx(5, 4)), "");
        check("软箱格 (5,3) 画入预警", boxIdx.contains(idx(5, 3)), "");
        check("软箱后 (5,2) 停止", !boxIdx.contains(idx(5, 2)), "");

        // 边界：靠近左上角 (0,0) power=2 不越界
        List<BoardRenderer.BlastPreviewCell> corner = BoardRenderer.bombPreviewCells(0, 0, 2, 1, empty);
        check("角落不越界", indices(corner).size() == 5 && corner.stream().allMatch(
                c -> c.cx() >= 0 && c.cx() < 15 && c.cy() >= 0 && c.cy() < 13), "");

        // 多个水泡重叠：引信剩余时间短者优先；相同剩余时间取 id 小者；同格只保留一条
        RenderFrame frame = frame(1, RenderFrame.PHASE_PLAYING, 1000, empty, List.of(
                new RenderFrame.Bomb(1, 5, 5, 2000, 2, 1),
                new RenderFrame.Bomb(2, 8, 5, 1000, 2, 2)));
        List<BoardRenderer.BlastPreviewCell> preview = BoardRenderer.computeBlastPreview(frame);
        Set<Integer> seen = new HashSet<>();
        boolean noDup = true;
        for (BoardRenderer.BlastPreviewCell c : preview) {
            if (!seen.add(c.idx())) {
                noDup = false;
            }
        }
        check("重叠范围同格只保留一条", noDup, "");
        assertEquals("重叠优先引信最短： (5,5) 仅泡1→owner1", 1, ownerAt(preview, 5, 5));
        assertEquals("重叠优先引信最短： (6,5) 泡2(1000ms)优于泡1(2000ms)→owner2", 2, ownerAt(preview, 6, 5));
        assertEquals("重叠优先引信最短： (7,5) 泡2(1000ms)优于泡1(2000ms)→owner2", 2, ownerAt(preview, 7, 5));
        assertEquals("泡2 中心 (8,5)→owner2", 2, ownerAt(preview, 8, 5));
        // 排序稳定：按 idx 升序
        boolean sorted = true;
        for (int i = 1; i < preview.size(); i++) {
            if (preview.get(i - 1).idx() >= preview.get(i).idx()) {
                sorted = false;
            }
        }
        check("预警结果按格索引升序", sorted, "");

        // 相同 remainMs 时 id 最小者优先
        RenderFrame tie = frame(2, RenderFrame.PHASE_PLAYING, 1000, empty, List.of(
                new RenderFrame.Bomb(5, 5, 5, 1000, 1, 3),
                new RenderFrame.Bomb(3, 5, 5, 1000, 1, 4)));
        List<BoardRenderer.BlastPreviewCell> tiePreview = BoardRenderer.computeBlastPreview(tie);
        assertEquals("相同引信取水泡 id 最小者 owner4", 4, ownerAt(tiePreview, 5, 5));

        // ownerId=0 兜底：范围格 ownerId 保留 0，颜色走中性灰蓝
        RenderFrame fallback = frame(3, RenderFrame.PHASE_PLAYING, 1000, empty, List.of(
                new RenderFrame.Bomb(1, 5, 5, 1000, 1, 0)));
        List<BoardRenderer.BlastPreviewCell> fallbackCells = BoardRenderer.computeBlastPreview(fallback);
        check("ownerId=0 范围格仍保留 ownerId=0",
                fallbackCells.size() == 5 && fallbackCells.stream().allMatch(c -> c.ownerId() == 0), "");
        Color neutralPreview = BoardRenderer.blastPreviewColor(0);
        check("ownerId=0 预警色为中性灰蓝兜底",
                neutralPreview.equals(BoardRenderer.bubbleFillColor(0, false))
                        && neutralPreview.getBlue() >= neutralPreview.getRed(), "color=" + neutralPreview);
        check("ownerId=0 预警描边为中性深色",
                BoardRenderer.blastPreviewOutlineColor(0).equals(BoardRenderer.bubbleOutlineColor(0)), "");
        check("不同主人预警色可区分",
                !BoardRenderer.blastPreviewColor(1).equals(BoardRenderer.blastPreviewColor(2))
                        && !BoardRenderer.blastPreviewColor(2).equals(BoardRenderer.blastPreviewColor(3))
                        && !BoardRenderer.blastPreviewColor(3).equals(BoardRenderer.blastPreviewColor(4)), "");
        check("空水泡列表无预警", BoardRenderer.computeBlastPreview(frame(4, RenderFrame.PHASE_PLAYING, 1000, empty, List.of())).isEmpty(), "");
        check("null 帧无预警", BoardRenderer.computeBlastPreview(null).isEmpty(), "");
    }

    /** 显示秒数 ceil、30/6/5/1 边界、30~6 数字闪烁、5~1 新整秒一次性弹跳、字号不再持续摆动、非 PLAYING 不触发。 */
    private static void testTimeStagesCeilAndAnimations() {
        // 向上取整与 mm:ss 显示：remain>0 时不会提前显示 00:00
        assertEquals("30001ms 显示 31 秒", 31, BoardRenderer.displayedRemainSeconds(frame(1, 30001)));
        assertEquals("30000ms 显示 30 秒", 30, BoardRenderer.displayedRemainSeconds(frame(1, 30000)));
        assertEquals("6000ms 显示 6 秒", 6, BoardRenderer.displayedRemainSeconds(frame(1, 6000)));
        assertEquals("5999ms 向上取整为 6 秒", 6, BoardRenderer.displayedRemainSeconds(frame(1, 5999)));
        assertEquals("5001ms 向上取整为 6 秒显示 00:06", "00:06", BoardRenderer.formatHudTime(5001));
        assertEquals("5000ms 显示 00:05", "00:05", BoardRenderer.formatHudTime(5000));
        assertEquals("4001ms 向上取整显示 00:05", "00:05", BoardRenderer.formatHudTime(4001));
        assertEquals("4000ms 显示 00:04", "00:04", BoardRenderer.formatHudTime(4000));
        assertEquals("3000ms 显示 00:03", "00:03", BoardRenderer.formatHudTime(3000));
        assertEquals("2000ms 显示 00:02", "00:02", BoardRenderer.formatHudTime(2000));
        assertEquals("1000ms 显示 00:01", "00:01", BoardRenderer.formatHudTime(1000));
        assertEquals("999ms 向上取整显示 00:01", "00:01", BoardRenderer.formatHudTime(999));
        assertEquals("1ms 向上取整显示 00:01", "00:01", BoardRenderer.formatHudTime(1));
        assertEquals("0ms 显示 00:00", "00:00", BoardRenderer.formatHudTime(0));
        assertEquals("负值按 0 处理", "00:00", BoardRenderer.formatHudTime(-100));

        // 边界阶段（PLAYING 非同步）
        RenderFrame f30001 = frame(1, 30001);
        RenderFrame f30000 = frame(1, 30000);
        RenderFrame f6001 = frame(1, 6001);
        RenderFrame f6000 = frame(1, 6000);
        RenderFrame f5001 = frame(1, 5001);
        RenderFrame f5000 = frame(1, 5000);
        RenderFrame f1000 = frame(1, 1000);
        RenderFrame f1 = frame(1, 1);
        RenderFrame f0 = frame(1, 0);
        assertEquals("31 秒 NORMAL", BoardRenderer.HudTimeStage.NORMAL, BoardRenderer.hudTimeStage(f30001));
        assertEquals("30 秒进入 BLINK", BoardRenderer.HudTimeStage.BLINK, BoardRenderer.hudTimeStage(f30000));
        assertEquals("6001ms(ceil=7) BLINK", BoardRenderer.HudTimeStage.BLINK, BoardRenderer.hudTimeStage(f6001));
        assertEquals("6000ms(6 秒) BLINK", BoardRenderer.HudTimeStage.BLINK, BoardRenderer.hudTimeStage(f6000));
        assertEquals("5001ms(ceil=6) 仍 BLINK", BoardRenderer.HudTimeStage.BLINK, BoardRenderer.hudTimeStage(f5001));
        assertEquals("5000ms 进入 FINAL_FIVE", BoardRenderer.HudTimeStage.FINAL_FIVE, BoardRenderer.hudTimeStage(f5000));
        assertEquals("1000ms(1 秒) FINAL_FIVE", BoardRenderer.HudTimeStage.FINAL_FIVE, BoardRenderer.hudTimeStage(f1000));
        assertEquals("1ms(ceil=1) FINAL_FIVE", BoardRenderer.HudTimeStage.FINAL_FIVE, BoardRenderer.hudTimeStage(f1));
        assertEquals("0ms 不提醒 NORMAL", BoardRenderer.HudTimeStage.NORMAL, BoardRenderer.hudTimeStage(f0));

        check("非同步 PLAYING 才触发",
                BoardRenderer.hudTimeStage(frame(1, RenderFrame.PHASE_COUNTDOWN, 3000, false, false))
                        == BoardRenderer.HudTimeStage.NORMAL
                        && BoardRenderer.hudTimeStage(frame(1, RenderFrame.PHASE_OVER, 0, false, false))
                        == BoardRenderer.HudTimeStage.NORMAL
                        && BoardRenderer.hudTimeStage(RenderFrame.syncing()) == BoardRenderer.HudTimeStage.NORMAL
                        && BoardRenderer.hudTimeStage(null) == BoardRenderer.HudTimeStage.NORMAL, "");
        check("网络延迟但 PLAYING 仍按 remainMs 判断",
                BoardRenderer.hudTimeStage(frame(1, RenderFrame.PHASE_PLAYING, 5000, true, false))
                        == BoardRenderer.HudTimeStage.FINAL_FIVE
                        && BoardRenderer.hudTimeStage(frame(1, RenderFrame.PHASE_PLAYING, 6000, true, false))
                        == BoardRenderer.HudTimeStage.BLINK, "");

        // 字号：本版再 +2 → 正常 17；BLINK/FINAL 固定 18，不随时间摆动
        assertEquals(">30 秒字号 17", 17, BoardRenderer.hudTimeFontSize(f30001));
        assertEquals("30 秒字号固定 18（不再持续摆动）", 18, BoardRenderer.hudTimeFontSize(f30000));
        assertEquals("6 秒字号固定 18", 18, BoardRenderer.hudTimeFontSize(f6000));
        assertEquals("5 秒字号固定 18", 18, BoardRenderer.hudTimeFontSize(f5000));
        assertEquals("1 秒字号固定 18", 18, BoardRenderer.hudTimeFontSize(f1000));
        assertEquals(">30 秒白色", Color.WHITE, BoardRenderer.hudTimeColor(f30001));
        check("30 秒红色", BoardRenderer.hudTimeColor(f30000).equals(new Color(255, 72, 72)), "");
        check("5 秒红色", BoardRenderer.hudTimeColor(f5000).equals(new Color(255, 72, 72)), "");

        // 30~6 秒：仅数字按约 500ms 在 1.0/0.3 间闪烁；标签/其他阶段不闪
        assertEquals("BLINK now=0 完整", 1.0f, BoardRenderer.digitBlinkAlpha(f30000, 0L));
        assertEquals("BLINK now=499 完整", 1.0f, BoardRenderer.digitBlinkAlpha(f30000, 499L));
        assertEquals("BLINK now=500 变浅 0.3", 0.3f, BoardRenderer.digitBlinkAlpha(f30000, 500L));
        assertEquals("BLINK now=1000 恢复完整", 1.0f, BoardRenderer.digitBlinkAlpha(f30000, 1000L));
        assertEquals("FINAL_FIVE 不闪烁", 1.0f, BoardRenderer.digitBlinkAlpha(f5000, 500L));
        assertEquals("NORMAL 不闪烁", 1.0f, BoardRenderer.digitBlinkAlpha(f30001, 500L));

        // 5~1 秒：每进入新整秒一次 250ms 弹跳，其余时间静止
        assertEquals("5 秒入口(5000ms)缩放 1.0", 1.0f, BoardRenderer.digitBounceScale(f5000));
        float peak5 = BoardRenderer.digitBounceScale(frame(1, 4875));
        check("5 秒进入 125ms 时放大到约 1.2", peak5 > 1.15f && peak5 < 1.25f, "scale=" + peak5);
        assertEquals("5 秒进入 250ms 后回落到 1.0", 1.0f, BoardRenderer.digitBounceScale(frame(1, 4750)));
        assertEquals("5 秒中段静止", 1.0f, BoardRenderer.digitBounceScale(frame(1, 4500)));
        assertEquals("4 秒入口(4000ms)缩放 1.0", 1.0f, BoardRenderer.digitBounceScale(frame(1, 4000)));
        float peak4 = BoardRenderer.digitBounceScale(frame(1, 3875));
        check("4 秒进入 125ms 时弹跳", peak4 > 1.15f && peak4 < 1.25f, "scale=" + peak4);
        assertEquals("4 秒 250ms 后静止", 1.0f, BoardRenderer.digitBounceScale(frame(1, 3749)));
        float peak1 = BoardRenderer.digitBounceScale(frame(1, 875));
        check("1 秒进入 125ms 时弹跳", peak1 > 1.15f && peak1 < 1.25f, "scale=" + peak1);
        assertEquals("1 秒 250ms 后静止", 1.0f, BoardRenderer.digitBounceScale(frame(1, 700)));
        assertEquals("30~6 秒不弹跳", 1.0f, BoardRenderer.digitBounceScale(frame(1, 6000)));
        assertEquals(">30 秒不弹跳", 1.0f, BoardRenderer.digitBounceScale(frame(1, 30001)));
        assertEquals("倒计时不弹跳",
                1.0f, BoardRenderer.digitBounceScale(frame(1, RenderFrame.PHASE_COUNTDOWN, 3000, false, false)));
    }

    /** 四名玩家水泡颜色可区分、比玩家基础色浅、闪烁更浅且仍在主人色系；ownerId=0 中性灰蓝兜底。 */
    private static void testBombColorsByOwner() {
        Color[] bases = new Color[4];
        Color[] fills = new Color[4];
        Color[] flashes = new Color[4];
        for (int id = 1; id <= 4; id++) {
            bases[id - 1] = BoardRenderer.playerBaseColor(id);
            fills[id - 1] = BoardRenderer.bubbleFillColor(id, false);
            flashes[id - 1] = BoardRenderer.bubbleFillColor(id, true);
            check("ownerId=" + id + " 水泡填充比基础色浅", brighter(fills[id - 1], bases[id - 1]),
                    "base=" + bases[id - 1] + " fill=" + fills[id - 1]);
            check("ownerId=" + id + " 水泡描边比基础色深",
                    brighter(bases[id - 1], BoardRenderer.bubbleOutlineColor(id)),
                    "outline=" + BoardRenderer.bubbleOutlineColor(id));
            check("ownerId=" + id + " 最后 1 秒闪烁更浅",
                    brighter(flashes[id - 1], fills[id - 1]),
                    "fill=" + fills[id - 1] + " flash=" + flashes[id - 1]);
            check("ownerId=" + id + " 闪烁仍在主人色系（非统一蓝）",
                    sameHueDominance(bases[id - 1], flashes[id - 1]),
                    "base=" + bases[id - 1] + " flash=" + flashes[id - 1]);
            check("ownerId=" + id + " 填充同属主人色系",
                    sameHueDominance(bases[id - 1], fills[id - 1]), "");
        }
        check("四名玩家基础色互不相同", allDistinct(bases), "");
        check("四名玩家水泡填充色互不相同", allDistinct(fills), "");
        check("四名玩家水泡闪烁色互不相同", allDistinct(flashes), "");

        Color neutral = BoardRenderer.playerBaseColor(0);
        check("ownerId=0 使用中性灰蓝兜底",
                neutral.getBlue() >= neutral.getGreen() && neutral.getGreen() >= neutral.getRed()
                        && neutral.getBlue() - neutral.getRed() < 60 && allDistinct(
                        new Color[]{neutral, bases[0], bases[1], bases[2], bases[3]}),
                "neutral=" + neutral);
        Color neutralFill = BoardRenderer.bubbleFillColor(0, false);
        Color neutralFlash = BoardRenderer.bubbleFillColor(0, true);
        check("ownerId=0 水泡填充为浅灰蓝", brighter(neutralFill, neutral) && brighter(neutralFlash, neutralFill),
                "neutralFill=" + neutralFill);
        check("负 ownerId 同样走兜底", BoardRenderer.bubbleFillColor(-3, false).equals(neutralFill)
                && BoardRenderer.bubbleOutlineColor(-3).equals(BoardRenderer.bubbleOutlineColor(0)), "");
        check("ownerId=0 描边为中性色深色",
                brighter(neutral, BoardRenderer.bubbleOutlineColor(0)), "");
    }

    // ---------------- 辅助 ----------------

    private static RenderFrame frame(int phase, int remainMs) {
        return frame(phase, remainMs, false, false);
    }

    private static RenderFrame frame(int phase, int remainMs, boolean networkDelay, boolean syncing) {
        return frame(1, phase, remainMs, networkDelay, syncing);
    }

    private static RenderFrame frame(int tick, int phase, int remainMs, boolean networkDelay, boolean syncing) {
        return new RenderFrame(tick, phase, remainMs, "", List.of(), List.of(), List.of(), List.of(),
                1000L, syncing, networkDelay, -1L);
    }

    private static RenderFrame frame(int tick, int phase, int remainMs, String map, List<RenderFrame.Bomb> bombs) {
        return new RenderFrame(tick, phase, remainMs, map, List.of(), bombs, List.of(), List.of(),
                1000L, false, false, -1L);
    }

    private static String emptyMap() {
        char[] arr = new char[13 * 15];
        java.util.Arrays.fill(arr, '0');
        return new String(arr);
    }

    private static int idx(int x, int y) {
        return y * 15 + x;
    }

    private static Set<Integer> indices(List<BoardRenderer.BlastPreviewCell> cells) {
        Set<Integer> set = new HashSet<>();
        for (BoardRenderer.BlastPreviewCell c : cells) {
            set.add(c.idx());
        }
        return set;
    }

    private static int ownerAt(List<BoardRenderer.BlastPreviewCell> cells, int x, int y) {
        for (BoardRenderer.BlastPreviewCell c : cells) {
            if (c.cx() == x && c.cy() == y) {
                return c.ownerId();
            }
        }
        return -1;
    }

    private static boolean brighter(Color a, Color b) {
        return luminanceSum(a) > luminanceSum(b);
    }

    private static int luminanceSum(Color c) {
        return c.getRed() + c.getGreen() + c.getBlue();
    }

    /** 颜色主通道相对排序与基础色一致（同为红/绿/黄/蓝或灰蓝色系）。 */
    private static boolean sameHueDominance(Color base, Color color) {
        if (base.getBlue() > base.getRed() && base.getBlue() > base.getGreen()) {
            return color.getBlue() >= color.getRed();
        }
        if (base.getRed() > base.getGreen() && base.getRed() > base.getBlue()) {
            return color.getRed() >= color.getBlue();
        }
        if (base.getGreen() > base.getRed() && base.getGreen() > base.getBlue()) {
            return color.getGreen() >= color.getRed();
        }
        return color.getRed() >= color.getBlue() || color.getGreen() >= color.getBlue();
    }

    private static boolean allDistinct(Color[] colors) {
        for (int i = 0; i < colors.length; i++) {
            for (int j = i + 1; j < colors.length; j++) {
                if (colors[i].equals(colors[j])) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void check(String name, boolean condition, String detail) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + (detail.isEmpty() ? "" : "：" + detail));
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "：期望 " + expected + "，实际 " + actual);
        }
    }
}
