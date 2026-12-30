package bnb.client.ui;

import bnb.client.state.ClientGameState;
import bnb.client.state.InputState;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * C-06/C-07 {@link GamePanel}/{@link BoardRenderer} headless 绘制与键盘接线测试：
 * 无快照同步中、倒计时、对局（含越界坐标/炸弹/水柱/道具/死亡灰化/特效日志/phase2/网络延迟）BufferedImage 绘制不崩溃；
 * KeyListener 转发到 InputState、FocusListener 失焦补发松开、面板可聚焦。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.GamePanelTest}。
 */
public final class GamePanelTest {

    private static int passed = 0;
    private static int failed = 0;

    private GamePanelTest() {
    }

    public static void main(String[] args) {
        try {
            testHeadlessPaintVariousFrames();
            testLowTimePaintAndVariousSizes();
            testKeyAndFocusListeners();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] GamePanelTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("GamePanelTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 各阶段/数据下 headless 绘制到 BufferedImage 不抛异常且画面有内容。 */
    private static void testHeadlessPaintVariousFrames() {
        AtomicLong clock = new AtomicLong(1000L);
        ClientGameState state = new ClientGameState(clock::get);
        state.setSelfId(1);
        state.setIdToName(Map.of(1, "alice", 2, "bob", 3, "carol"));
        InputState input = new InputState(state, msg -> {
        });
        GamePanel panel = edt(() -> new GamePanel(state, input));
        check("GamePanel 可聚焦", panel.isFocusable(), "");
        check("GamePanel 继承 ClientPanel", panel instanceof ClientPanel, "");

        // 1. 无快照（同步中）
        BufferedImage img1 = edt(() -> paint(panel, 800, 600));
        check("无快照同步中绘制成功", img1 != null && img1.getWidth() == 800, "");
        check("背景已填充（非全透明）", (img1.getRGB(0, 0) >>> 24) == 0xFF, "");

        // 2. GAME_START + COUNTDOWN
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 1000);
        String map = mapWithBoxes();
        state.onMessage(stateMsg(1, 0, 3000, map,
                "1,1000,1000,D,1,1,1,1,0;2,3000,1000,D,1,1,1,1,0;3,1000,3000,D,1,1,1,1,0",
                "1,5,5,3000,1,1", "", "6,6,P"), 1000);
        BufferedImage img2 = edt(() -> paint(panel, 800, 600));
        check("倒计时绘制成功", img2 != null, "");

        // 3. PLAYING：玩家（含阵亡/越界坐标）、炸弹、水柱、道具、特效与日志
        state.onMessage(stateMsg(2, 1, 179960, mapWithChanges(),
                "1,2000,1000,R,1,2,1,1,0;2,3000,1000,D,0,1,1,1,1;3,999999,-5000,D,1,1,1,1,2",
                "1,5,5,2980,2,1;2,7,7,100,1,2", "16,400;17,380", "6,6,P;7,7,B;8,8,S"), 1040);
        clock.set(1100L);
        BufferedImage img3 = edt(() -> paint(panel, 800, 600));
        check("PLAYING 全元素绘制成功", img3 != null, "");

        // 4. 网络延迟（时钟推进 >500ms）
        clock.set(2000L);
        check("采样标记网络延迟", state.sample(2000).isNetworkDelay(), "");
        BufferedImage img4 = edt(() -> paint(panel, 800, 600));
        check("网络延迟状态绘制成功", img4 != null, "");

        // 5. phase=2 显示同步中，绘制不崩溃
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 2000);
        state.onMessage(stateMsg(1, 2, 0, map, "1,1000,1000,D,1,1,1,1,0", "", "", ""), 2000);
        BufferedImage img5 = edt(() -> paint(panel, 800, 600));
        check("phase=2 绘制成功", img5 != null, "");

        // 6. 小尺寸面板 / 空列表也不崩溃
        state.reset();
        BufferedImage img6 = edt(() -> paint(panel, 100, 80));
        check("小尺寸空状态绘制成功", img6 != null, "");
        assertEquals("绘制不修改快照数量", 0, state.getSnapshotCount());
    }

    /** 不同字号（UI 字体 +1 初始化后）、爆炸范围预警与阶段化剩余时间提醒下 headless 绘制不崩溃，HUD 颜色符合阶段。 */
    private static void testLowTimePaintAndVariousSizes() {
        edtRun(UiFonts::install);
        AtomicLong clock = new AtomicLong(2000L);
        ClientGameState state = new ClientGameState(clock::get);
        state.setSelfId(1);
        state.setIdToName(Map.of(1, "很长的玩家昵称一二三四", 2, "bob", 3, "carol", 4, "dave"));
        InputState input = new InputState(state, msg -> {
        });
        GamePanel panel = edt(() -> new GamePanel(state, input));
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 1000);
        String pl = "1,1000,1000,D,1,2,3,4,5;2,3000,1000,D,1,1,1,1,1;3,1000,3000,D,1,1,1,1,2;4,13000,11000,D,1,1,1,1,0";
        String bm = "1,3,3,2960,2,1;2,5,5,1000,1,2;3,7,7,600,1,3;4,9,9,200,1,4";

        // >30 秒：白色正常字号，无红色提醒；同时绘制多个水泡的爆炸范围预警不崩溃
        clock.set(2000L);
        state.onMessage(stateMsg(1, 1, 31000, mapWithBoxes(), pl, bm, "", "6,6,P"), 1500);
        BufferedImage normal = edt(() -> paint(panel, 840, 640));
        check(">30 秒正常绘制（含预警）成功", normal != null && normal.getWidth() == 840, "");
        check(">30 秒顶部时间无红色提醒像素", !hasRedPixel(normal), "");
        check("预警绘制了深/浅轮廓像素（非纯背景）", hasPreviewOutlinePixel(normal, 840, 640), "");

        // 30 秒边界进入 BLINK：now=2000 为完整红色；now=2500 数字变浅但标签仍红色
        state.onMessage(stateMsg(2, 1, 30000, mapWithBoxes(), pl, bm, "", "6,6,P"), 1500);
        clock.set(2000L);
        BufferedImage blinkFull = edt(() -> paint(panel, 840, 640));
        check("30 秒 BLINK 完整红色绘制成功", blinkFull != null && hasRedPixel(blinkFull), "");
        clock.set(2500L);
        BufferedImage blinkDim = edt(() -> paint(panel, 840, 640));
        check("30 秒 BLINK 数字变浅绘制成功", blinkDim != null && hasRedPixel(blinkDim), "");
        check("BLINK 完整与变浅画面有差异", !java.util.Arrays.equals(
                blinkFull.getRGB(0, 0, 220, 40, null, 0, 220),
                blinkDim.getRGB(0, 0, 220, 40, null, 0, 220)), "");

        // 6 秒仍为 BLINK；5 秒进入 FINAL_FIVE 弹跳（4875ms 为进入 5 秒后 125ms）
        state.onMessage(stateMsg(3, 1, 6000, mapWithBoxes(), pl, bm, "", "6,6,P"), 2000);
        clock.set(2200L);
        BufferedImage blink6 = edt(() -> paint(panel, 840, 640));
        check("6 秒 BLINK 绘制成功", blink6 != null && hasRedPixel(blink6), "");

        state.onMessage(stateMsg(4, 1, 4875, mapWithBoxes(), pl, bm, "", "6,6,P"), 2100);
        clock.set(2300L);
        BufferedImage final5 = edt(() -> paint(panel, 840, 640));
        check("5 秒 FINAL_FIVE 弹跳绘制成功", final5 != null && hasRedPixel(final5), "");

        // 1 秒 FINAL_FIVE 弹跳、0 秒不再提醒
        state.onMessage(stateMsg(5, 1, 875, mapWithBoxes(), pl, bm, "", "6,6,P"), 2200);
        clock.set(2400L);
        BufferedImage final1 = edt(() -> paint(panel, 840, 640));
        check("1 秒 FINAL_FIVE 绘制成功", final1 != null && hasRedPixel(final1), "");
        state.onMessage(stateMsg(6, 1, 0, mapWithBoxes(), pl, bm, "", "6,6,P"), 2300);
        clock.set(2500L);
        BufferedImage zero = edt(() -> paint(panel, 840, 640));
        check("0 秒绘制成功且无红色提醒", zero != null && !hasRedPixel(zero), "");

        // 不同面板尺寸（含最小窗口 840×640 与更大/更小尺寸）均不崩溃
        int sizeTick = 10;
        for (int[] size : new int[][]{{840, 640}, {960, 720}, {1200, 800}, {640, 480}}) {
            clock.set(3000L);
            state.onMessage(stateMsg(sizeTick++, 1, 15000, mapWithBoxes(), pl, bm, "16,400", "6,6,P"), 2600);
            BufferedImage img = edt(() -> paint(panel, size[0], size[1]));
            check("BLINK " + size[0] + "×" + size[1] + " 绘制成功", img != null, "");
        }

        // 网络延迟但仍在 PLAYING：按 remainMs 判断（5000ms 属 FINAL_FIVE，红色仍显示）
        clock.set(4000L);
        state.onMessage(stateMsg(20, 1, 5000, mapWithBoxes(), pl, bm, "", "6,6,P"), 2600);
        clock.set(5000L);
        BufferedImage delayedLow = edt(() -> paint(panel, 840, 640));
        check("网络延迟+最后 5 秒绘制成功且红色", delayedLow != null && hasRedPixel(delayedLow), "");

        // 倒计时阶段即使 remain=3000（<=30000）也不应出现红色提醒
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 5000);
        state.onMessage(stateMsg(21, 0, 3000, mapWithBoxes(), pl, "", "", ""), 5000);
        clock.set(5200L);
        BufferedImage countdown = edt(() -> paint(panel, 840, 640));
        check("倒计时阶段绘制成功且无红色提醒", countdown != null && !hasRedPixel(countdown), "");
    }

    /** GamePanel KeyListener 转发 keyPressed/keyReleased 到 InputState；失焦补发松开；非当前界面不发送。 */
    private static void testKeyAndFocusListeners() {
        AtomicLong clock = new AtomicLong(1000L);
        ClientGameState state = new ClientGameState(clock::get);
        state.setSelfId(1);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 1000);
        state.onMessage(stateMsg(1, 1, 180000, mapWithBoxes(),
                "1,1000,1000,D,1,1,1,1,0", "", "", ""), 1000);
        List<Message> sent = new ArrayList<>();
        InputState input = new InputState(state, sent::add, () -> true);
        GamePanel panel = edt(() -> new GamePanel(state, input));
        KeyListener[] keys = panel.getKeyListeners();
        FocusListener[] focuses = panel.getFocusListeners();
        check("注册了 KeyListener", keys.length >= 1, "");
        check("注册了 FocusListener", focuses.length >= 1, "");

        edtRun(() -> {
            KeyEvent press = new KeyEvent(panel, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_UP, KeyEvent.CHAR_UNDEFINED);
            for (KeyListener l : keys) {
                l.keyPressed(press);
            }
        });
        assertEquals("面板按键 UP 发送 MOVE|U|1", 1, sent.size());
        assertMove(sent.get(0), "U", "1");

        edtRun(() -> {
            KeyEvent press2 = new KeyEvent(panel, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_SPACE, ' ');
            for (KeyListener l : keys) {
                l.keyPressed(press2);
            }
        });
        assertEquals("面板按键空格发送 BOMB", 2, sent.size());
        assertEquals("BOMB 类型", MessageType.BOMB, sent.get(1).getType());

        // 失焦：补发已发送方向的松开，空格标志清零
        edtRun(() -> {
            FocusEvent lost = new FocusEvent(panel, FocusEvent.FOCUS_LOST);
            for (FocusListener l : focuses) {
                l.focusLost(lost);
            }
        });
        assertEquals("失焦补发 MOVE|U|0", 3, sent.size());
        assertMove(sent.get(2), "U", "0");

        // 失焦后重新按空格可以再次触发（标志已清零）
        edtRun(() -> {
            KeyEvent press3 = new KeyEvent(panel, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_SPACE, ' ');
            for (KeyListener l : keys) {
                l.keyPressed(press3);
            }
        });
        assertEquals("失焦后再次按空格发送 BOMB", 4, sent.size());
        assertEquals("第 4 条为 BOMB", MessageType.BOMB, sent.get(3).getType());

        // keyReleased 转发：松开空格不发送，释放方向
        edtRun(() -> {
            KeyEvent pressW = new KeyEvent(panel, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_W, 'w');
            KeyEvent releaseW = new KeyEvent(panel, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_W, 'w');
            for (KeyListener l : keys) {
                l.keyPressed(pressW);
                l.keyReleased(releaseW);
            }
        });
        assertMove("面板 W 按下松开产生 MOVE|U|1 与 MOVE|U|0", sent.get(sent.size() - 2), "U", "1");
        assertMove("面板 W 松开产生 MOVE|U|0", sent.get(sent.size() - 1), "U", "0");
    }

    // ---------------- 辅助 ----------------

    private static BufferedImage paint(GamePanel panel, int width, int height) {
        panel.setSize(width, height);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        try {
            panel.paint(g2);
        } finally {
            g2.dispose();
        }
        return image;
    }

    private static boolean hasRedPixel(BufferedImage img) {
        int w = Math.min(img.getWidth(), 220);
        int h = Math.min(img.getHeight(), 40);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r > 200 && g < 120 && b < 120) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 检查棋盘某格边缘附近是否存在不属于地板背景的预警轮廓像素（深色描边或主人浅色主线）。 */
    private static boolean hasPreviewOutlinePixel(BufferedImage img, int width, int height) {
        int boardX = Math.max(0, (width - BoardRenderer.BOARD_WIDTH) / 2);
        int boardY = Math.max(0, (height - BoardRenderer.BOARD_HEIGHT) / 2);
        int tile = bnb.common.GameConfig.TILE_SIZE;
        // 水泡1在 (3,3) power=2，检查中心格边框区域 (px+4, py+4) 附近是否有深色描边
        int px = boardX + 3 * tile;
        int py = boardY + 3 * tile;
        for (int y = py + 3; y <= py + 7; y++) {
            for (int x = px + 3; x <= px + 7; x++) {
                if (x < 0 || y < 0 || x >= img.getWidth() || y >= img.getHeight()) {
                    continue;
                }
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                // 地板浅色 (222,230,238)/(206,216,226) 与背景深色 (26,34,48) 之外：存在有彩色轮廓
                if (Math.abs(r - g) > 18 || Math.abs(g - b) > 18) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Message stateMsg(int tick, int phase, int remain, String map,
                                    String pl, String bm, String bl, String it) {
        return new Message(MessageType.STATE, String.valueOf(tick), String.valueOf(phase),
                String.valueOf(remain), map, pl, bm, bl, it);
    }

    private static String mapWithBoxes() {
        char[] arr = new char[13 * 15];
        Arrays.fill(arr, '0');
        // 外圈墙与一些软箱
        for (int x = 0; x < 15; x++) {
            arr[x] = '1';
            arr[12 * 15 + x] = '1';
        }
        for (int y = 0; y < 13; y++) {
            arr[y * 15] = '1';
            arr[y * 15 + 14] = '1';
        }
        arr[1 * 15 + 3] = '2';
        arr[1 * 15 + 4] = '2';
        arr[2 * 15 + 2] = '1';
        arr[2 * 15 + 3] = '2';
        return new String(arr);
    }

    private static String mapWithChanges() {
        char[] arr = mapWithBoxes().toCharArray();
        arr[1 * 15 + 3] = '0'; // 箱子被炸
        return new String(arr);
    }

    private static void assertMove(Message msg, String dir, String down) {
        assertEquals("MOVE 类型", MessageType.MOVE, msg.getType());
        assertEquals("MOVE dir", dir, msg.getField(0));
        assertEquals("MOVE down", down, msg.getField(1));
    }

    private static void assertMove(String name, Message msg, String dir, String down) {
        assertEquals(name + " 类型", MessageType.MOVE, msg.getType());
        assertEquals(name + " dir", dir, msg.getField(0));
        assertEquals(name + " down", down, msg.getField(1));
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
