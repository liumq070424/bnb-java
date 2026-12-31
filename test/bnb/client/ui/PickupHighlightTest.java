package bnb.client.ui;

import bnb.client.state.ClientGameState;
import bnb.client.state.InputState;
import bnb.client.state.RenderFrame;
import bnb.common.ItemType;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * C-06 左下角玩家信息“获得道具”属性高亮测试：ClientGameState 结构化拾取高亮（P/B/S、自己/其他玩家、
 * 2 秒边界、重复获得重置、满属性不产生）、BoardRenderer 分段绘制规则（仅对应属性分段高亮、字体与行距不变）
 * 以及 headless 绘制不崩溃。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.PickupHighlightTest}。
 */
public final class PickupHighlightTest {

    private static int passed = 0;
    private static int failed = 0;

    private PickupHighlightTest() {
    }

    public static void main(String[] args) {
        try {
            testStructuredHighlightsPbSAndOwners();
            testExpiryBoundaryRepeatAndReset();
            testRendererSegmentsAndFontUnchanged();
            testHeadlessPaintWithHighlight();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] PickupHighlightTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("PickupHighlightTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 自己拾取 P、其他玩家拾取 B/S：结构化高亮包含玩家 id、属性类型与到达时间，并与拾取日志同源。 */
    private static void testStructuredHighlightsPbSAndOwners() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.setSelfId(1);
        state.setIdToName(Map.of(1, "alice", 2, "bob", 3, "carol"));
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String map = mapOf();
        String pl1 = "1,1000,1000,D,1,1,1,1,0;2,2000,1000,D,1,1,1,1,0;3,3000,1000,D,1,1,1,1,0";
        String pl2 = "1,1000,1000,D,1,2,1,1,0;2,2000,1000,D,1,1,2,1,0;3,3000,1000,D,1,1,1,2,0";
        // 三个道具消失，属性增益分别为：自己威力、bob 水泡数、carol 速度
        state.onMessage(stateMsg(1, 1, 180000, map, pl1, "4,1,P;5,1,B;6,1,S"), 1000);
        state.onMessage(stateMsg(2, 1, 179960, map, pl2, ""), 1100);
        List<ClientGameState.PickupHighlight> highlights = state.getPickupHighlights();
        assertEquals("P/B/S 产生 3 条结构化拾取高亮", 3, highlights.size());
        check("自己拾取 P（威力）高亮：playerId=1, POWER, arrival=1100",
                hasHighlight(highlights, 1, ItemType.POWER, 1100L), highlights.toString());
        check("其他玩家 bob 拾取 B（水泡）高亮：playerId=2, BOMB",
                hasHighlight(highlights, 2, ItemType.BOMB, 1100L), highlights.toString());
        check("其他玩家 carol 拾取 S（速度）高亮：playerId=3, SPEED",
                hasHighlight(highlights, 3, ItemType.SPEED, 1100L), highlights.toString());
        check("拾取日志仍存在且与高亮同源",
                hasLog(state.getLogs(1100), "获得 威力 +1")
                        && hasLog(state.getLogs(1100), "[bob] 拾取了道具")
                        && hasLog(state.getLogs(1100), "[carol] 拾取了道具"), "");
    }

    /** 2 秒窗口边界（1999ms 有效、2000ms 失效）；重复获得同一属性从最新一次重新计时；满属性不增加不产生高亮。 */
    private static void testExpiryBoundaryRepeatAndReset() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.setSelfId(1);
        state.setIdToName(Map.of(1, "alice"));
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        String map = mapOf();
        String pl1 = "1,1000,1000,D,1,1,1,1,0";
        String pl2 = "1,1000,1000,D,1,2,1,1,0";
        state.onMessage(stateMsg(1, 1,180000, map, pl1, "4,1,P"), 1000);
        state.onMessage(stateMsg(2, 1,179960, map, pl2, ""), 2000);
        List<ClientGameState.PickupHighlight> h = state.getPickupHighlights();
        assertEquals("一条高亮", 1, h.size());
        check("2 秒边界：到达后 0ms 有效", h.get(0).isActive(2000L), "");
        check("2 秒边界：1999ms 仍有效", h.get(0).isActive(3999L), "");
        check("2 秒边界：正好 2000ms 失效", !h.get(0).isActive(4000L), "");
        check("2 秒边界：2001ms 失效", !h.get(0).isActive(4001L), "");

        // 4 秒后再次获得同一属性 P：从最新一次获得（arrival=6000）重新计时
        state.onMessage(stateMsg(3, 1,179900, map, pl2, "4,1,P"), 5000);
        String pl3 = "1,1000,1000,D,1,3,1,1,0";
        state.onMessage(stateMsg(4, 1,179860, map, pl3, ""), 6000);
        List<ClientGameState.PickupHighlight> repeated = state.getPickupHighlights();
        assertEquals("重复获得同一属性只保留最新一条", 1, repeated.size());
        assertEquals("重复获得到达时间更新为最新 6000", 6000L, repeated.get(0).arrivalTimeMs());
        check("重复获得 1999ms 后仍有效", repeated.get(0).isActive(7999L), "");
        check("重复获得 2000ms 后失效（重新计时）", !repeated.get(0).isActive(8000L), "");

        // 已满属性（power=5）拾取道具不增加属性 → 不产生新高亮/不重置
        String plMax = "1,1000,1000,D,1,5,1,1,0";
        state.onMessage(stateMsg(5, 1,179800, map, plMax, "4,1,P"), 9000);
        state.onMessage(stateMsg(6, 1,179760, map, plMax, ""), 10000);
        List<ClientGameState.PickupHighlight> afterMax = state.getPickupHighlights();
        check("满属性未增加时不产生新高亮", afterMax.isEmpty(), afterMax.toString());

        // 重新开局重置拾取高亮
        state.onMessage(stateMsg(7, 1,179700, map, pl1, "4,1,P"), 10500);
        state.onMessage(stateMsg(8, 1,179660, map, pl1 + ";", ""), 10600);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 11000);
        check("GAME_START 重置拾取高亮", state.getPickupHighlights().isEmpty(), "");
    }

    /** 分段文本与原信息行完全一致；仅威力/水泡/速度分段带对应类型；字体 13 与行距 16 保持不变。 */
    private static void testRendererSegmentsAndFontUnchanged() {
        RenderFrame.Player p = new RenderFrame.Player(1, 1000, 1000, bnb.common.Direction.DOWN, true,
                2, 3, 4, 5);
        List<BoardRenderer.PlayerInfoSegment> segs = BoardRenderer.playerInfoSegments("alice", true, p);
        StringBuilder sb = new StringBuilder();
        for (BoardRenderer.PlayerInfoSegment seg : segs) {
            sb.append(seg.text());
        }
        assertEquals("分段合并文本与原信息行一致",
                "alice (你) · 存活 · 威力 2 · 水泡 3 · 速度 4 · 击杀 5", sb.toString());
        long typed = segs.stream().filter(s -> s.highlightType() != null).count();
        assertEquals("仅 3 个属性分段带高亮类型", 3, (int) typed);
        assertEquals("威力分段类型", ItemType.POWER, segs.get(2).highlightType());
        assertEquals("威力分段文本", "威力 2", segs.get(2).text());
        assertEquals("水泡分段类型", ItemType.BOMB, segs.get(4).highlightType());
        assertEquals("水泡分段文本", "水泡 3", segs.get(4).text());
        assertEquals("速度分段类型", ItemType.SPEED, segs.get(6).highlightType());
        assertEquals("速度分段文本", "速度 4", segs.get(6).text());
        check("昵称/状态/击杀/分隔符分段不带高亮类型",
                segs.get(0).highlightType() == null && segs.get(1).highlightType() == null
                        && segs.get(3).highlightType() == null && segs.get(5).highlightType() == null
                        && segs.get(7).highlightType() == null, "");
        assertEquals("左下角玩家信息字号保持 13", 13, BoardRenderer.PLAYER_INFO_FONT_SIZE);
        assertEquals("左下角玩家信息行距保持 16", 16, BoardRenderer.PLAYER_INFO_LINE_HEIGHT);

        List<ClientGameState.PickupHighlight> hs = List.of(
                new ClientGameState.PickupHighlight(1, ItemType.POWER, 1000L),
                new ClientGameState.PickupHighlight(2, ItemType.SPEED, 1000L));
        check("自己威力 1999ms 高亮", BoardRenderer.isPickupHighlighted(hs, 1, ItemType.POWER, 2999L), "");
        check("自己威力 2000ms 不高亮", !BoardRenderer.isPickupHighlighted(hs, 1, ItemType.POWER, 3000L), "");
        check("自己水泡未获得不高亮", !BoardRenderer.isPickupHighlighted(hs, 1, ItemType.BOMB, 1500L), "");
        check("其他玩家速度高亮", BoardRenderer.isPickupHighlighted(hs, 2, ItemType.SPEED, 2999L), "");
        check("其他玩家威力不高亮", !BoardRenderer.isPickupHighlighted(hs, 2, ItemType.POWER, 1500L), "");
        check("高亮颜色为红色系", BoardRenderer.PICKUP_HIGHLIGHT_COLOR.getRed() > 200
                && BoardRenderer.PICKUP_HIGHLIGHT_COLOR.getGreen() < 120
                && BoardRenderer.PICKUP_HIGHLIGHT_COLOR.getBlue() < 120, "");
    }

    /** 带激活高亮状态下 headless 绘制不崩溃（字体块与分段绘制）。 */
    private static void testHeadlessPaintWithHighlight() {
        AtomicLong clock = new AtomicLong(2000L);
        ClientGameState state = new ClientGameState(clock::get);
        state.setSelfId(1);
        state.setIdToName(Map.of(1, "alice", 2, "bob", 3, "carol", 4, "dave"));
        InputState input = new InputState(state, msg -> {
        });
        GamePanel panel = edt(() -> new GamePanel(state, input));
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 1000);
        String pl1 = "1,1000,1000,D,1,1,1,1,0;2,2000,1000,D,1,1,1,1,0;3,3000,1000,D,1,1,1,1,0;4,4000,1000,D,1,1,1,1,0";
        String pl2 = "1,1000,1000,D,1,2,1,1,0;2,2000,1000,D,1,1,2,1,0;3,3000,1000,D,1,1,1,2,0;4,4000,1000,D,1,1,1,1,0";
        state.onMessage(stateMsg(1, 1, 180000, mapOf(), pl1, "4,1,P;5,1,B;6,1,S"), 1500);
        state.onMessage(stateMsg(2, 1, 179960, mapOf(), pl2, ""), 1600);
        check("存在激活拾取高亮", !state.getPickupHighlights(2000).isEmpty(), "");
        edtRun(() -> {
            panel.setSize(920, 700);
            BufferedImage img = new BufferedImage(920, 700, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = img.createGraphics();
            try {
                panel.paint(g2);
            } finally {
                g2.dispose();
            }
            check("带高亮 headless 绘制成功", hasVisiblePixels(img), "");
        });
    }

    // ---------------- 辅助 ----------------

    private static boolean hasHighlight(List<ClientGameState.PickupHighlight> list,
                                        int playerId, ItemType type, long arrival) {
        for (ClientGameState.PickupHighlight h : list) {
            if (h.playerId() == playerId && h.itemType() == type && h.arrivalTimeMs() == arrival) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasLog(List<ClientGameState.EventLog> logs, String text) {
        for (ClientGameState.EventLog l : logs) {
            if (l.getText().equals(text)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasVisiblePixels(BufferedImage img) {
        int bg = img.getRGB(0, 0);
        int diff = 0;
        for (int y = 0; y < img.getHeight(); y += 8) {
            for (int x = 0; x < img.getWidth(); x += 8) {
                if (img.getRGB(x, y) != bg) {
                    diff++;
                }
            }
        }
        return diff > 50;
    }

    private static String mapOf() {
        char[] arr = new char[13 * 15];
        java.util.Arrays.fill(arr, '0');
        return new String(arr);
    }

    private static Message stateMsg(int tick, int phase, int remain, String map, String pl, String items) {
        return new Message(MessageType.STATE, String.valueOf(tick), String.valueOf(phase),
                String.valueOf(remain), map, pl, "", "", items);
    }

    private static <T> T edt(java.util.concurrent.Callable<T> action) {
        AtomicReference<T> ref = new AtomicReference<>();
        AtomicReference<RuntimeException> err = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    ref.set(action.call());
                } catch (RuntimeException e) {
                    err.set(e);
                } catch (Exception e) {
                    err.set(new RuntimeException(e));
                }
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        if (err.get() != null) {
            throw err.get();
        }
        return ref.get();
    }

    private static void edtRun(Runnable action) {
        edt(() -> {
            action.run();
            return null;
        });
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + (detail.isEmpty() ? "" : " -> " + detail));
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
