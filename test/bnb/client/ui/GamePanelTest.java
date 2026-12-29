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
                "1,5,5,3000,1", "", "6,6,P"), 1000);
        BufferedImage img2 = edt(() -> paint(panel, 800, 600));
        check("倒计时绘制成功", img2 != null, "");

        // 3. PLAYING：玩家（含阵亡/越界坐标）、炸弹、水柱、道具、特效与日志
        state.onMessage(stateMsg(2, 1, 179960, mapWithChanges(),
                "1,2000,1000,R,1,2,1,1,0;2,3000,1000,D,0,1,1,1,1;3,999999,-5000,D,1,1,1,1,2",
                "1,5,5,2980,2;2,7,7,100,1", "16,400;17,380", "6,6,P;7,7,B;8,8,S"), 1040);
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
