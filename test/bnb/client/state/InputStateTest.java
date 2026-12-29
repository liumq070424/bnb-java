package bnb.client.state;

import bnb.common.Direction;
import bnb.common.Message;
import bnb.common.MessageType;

import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * C-07 {@link InputState} 测试：键位映射、等价方向键引用计数、BOMB 按下沿、PLAYING/alive/当前界面的发送门控、
 * 倒计时按键进入 PLAYING 不补发、失焦/切出补发松开、断线不补发、死亡清空本地状态不补发、消息不含 playerId。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.state.InputStateTest}。
 */
public final class InputStateTest {

    private static int passed = 0;
    private static int failed = 0;

    private InputStateTest() {
    }

    public static void main(String[] args) {
        try {
            testKeyMappings();
            testEquivalentDirectionKeysAndMessageFormat();
            testBombEdgeAndHold();
            testGateCountdownPlayingAndHeldKeyNoRetroSend();
            testActiveFlagAndReleaseAllConnected();
            testDeathClearsWithoutRelease();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] InputStateTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("InputStateTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 键位映射：↑/W→U、↓/S→D、←/A→L、→/D→R；空格/J 为炸弹键。 */
    private static void testKeyMappings() {
        assertEquals("↑→U", Direction.UP, InputState.directionForKey(KeyEvent.VK_UP));
        assertEquals("W→U", Direction.UP, InputState.directionForKey(KeyEvent.VK_W));
        assertEquals("↓→D", Direction.DOWN, InputState.directionForKey(KeyEvent.VK_DOWN));
        assertEquals("S→D", Direction.DOWN, InputState.directionForKey(KeyEvent.VK_S));
        assertEquals("←→L", Direction.LEFT, InputState.directionForKey(KeyEvent.VK_LEFT));
        assertEquals("A→L", Direction.LEFT, InputState.directionForKey(KeyEvent.VK_A));
        assertEquals("→→R", Direction.RIGHT, InputState.directionForKey(KeyEvent.VK_RIGHT));
        assertEquals("D→R", Direction.RIGHT, InputState.directionForKey(KeyEvent.VK_D));
        assertEquals("非方向键返回 null", null, InputState.directionForKey(KeyEvent.VK_K));
        check("空格为炸弹键", InputState.isBombKey(KeyEvent.VK_SPACE), "");
        check("J 为炸弹键", InputState.isBombKey(KeyEvent.VK_J), "");
        check("K 非炸弹键", !InputState.isBombKey(KeyEvent.VK_K), "");
    }

    /** 等价方向键引用计数：同时按下只发一次 MOVE|dir|1，全部松开才发一次 MOVE|dir|0；消息无 playerId。 */
    private static void testEquivalentDirectionKeysAndMessageFormat() {
        ClientGameState state = playingState(true);
        List<Message> sent = new ArrayList<>();
        InputState input = new InputState(state, sent::add);

        input.keyPressed(KeyEvent.VK_UP);
        assertEquals("按下 ↑ 发送一次 MOVE|U|1", 1, sent.size());
        assertMove(sent.get(0), "U", "1");
        input.keyPressed(KeyEvent.VK_UP); // 系统自动重复
        assertEquals("自动重复不再发送", 1, sent.size());
        input.keyPressed(KeyEvent.VK_W);
        assertEquals("等价键 W 按下不重复发送", 1, sent.size());
        input.keyReleased(KeyEvent.VK_UP);
        assertEquals("松开 ↑ 但 W 仍按住不发送松开", 1, sent.size());
        input.keyReleased(KeyEvent.VK_W);
        assertEquals("全部等价键松开发送一次 MOVE|U|0", 2, sent.size());
        assertMove(sent.get(1), "U", "0");
        input.keyReleased(KeyEvent.VK_W);
        assertEquals("重复松开不再发送", 2, sent.size());

        // 其他三个方向映射
        input.keyPressed(KeyEvent.VK_S);
        assertMove(sent.get(sent.size() - 1), "D", "1");
        input.keyReleased(KeyEvent.VK_S);
        assertMove(sent.get(sent.size() - 1), "D", "0");
        input.keyPressed(KeyEvent.VK_A);
        assertMove(sent.get(sent.size() - 1), "L", "1");
        input.keyReleased(KeyEvent.VK_A);
        assertMove(sent.get(sent.size() - 1), "L", "0");
        input.keyPressed(KeyEvent.VK_RIGHT);
        assertMove(sent.get(sent.size() - 1), "R", "1");
        input.keyReleased(KeyEvent.VK_RIGHT);
        assertMove(sent.get(sent.size() - 1), "R", "0");

        // 所有消息都不带 playerId（MOVE 恰好 2 字段、BOMB 0 字段）
        for (Message m : sent) {
            if (m.getType() == MessageType.MOVE) {
                assertEquals("MOVE 恰好 2 个字段（dir,down）", 2, m.getFieldCount());
            }
        }
    }

    /** BOMB 按下沿只发一次；按住/自动重复/等价键同时按不重复；松开再按才第二个。 */
    private static void testBombEdgeAndHold() {
        ClientGameState state = playingState(true);
        List<Message> sent = new ArrayList<>();
        InputState input = new InputState(state, sent::add);

        input.keyPressed(KeyEvent.VK_SPACE);
        assertEquals("按下空格发送一次 BOMB", 1, sent.size());
        assertEquals("BOMB 类型", MessageType.BOMB, sent.get(0).getType());
        assertEquals("BOMB 无字段（无 playerId）", 0, sent.get(0).getFieldCount());
        for (int i = 0; i < 5; i++) {
            input.keyPressed(KeyEvent.VK_SPACE);
        }
        assertEquals("按住/自动重复不重复发送 BOMB", 1, sent.size());
        input.keyPressed(KeyEvent.VK_J);
        assertEquals("空格按住时再按 J 不重复发送", 1, sent.size());
        input.keyReleased(KeyEvent.VK_SPACE);
        assertEquals("仍按住 J 不产生新 BOMB", 1, sent.size());
        input.keyReleased(KeyEvent.VK_J);
        input.keyPressed(KeyEvent.VK_SPACE);
        assertEquals("松开后再按产生第二个 BOMB", 2, sent.size());
        input.keyReleased(KeyEvent.VK_SPACE);
        input.keyPressed(KeyEvent.VK_J);
        assertEquals("J 同样触发下一个 BOMB", 3, sent.size());
    }

    /** 倒计时/未到 PLAYING 不发送 MOVE/BOMB；进入 PLAYING 时仍按住的旧键不补发。 */
    private static void testGateCountdownPlayingAndHeldKeyNoRetroSend() {
        ClientGameState state = countdownState();
        List<Message> sent = new ArrayList<>();
        InputState input = new InputState(state, sent::add);

        input.keyPressed(KeyEvent.VK_UP);
        input.keyPressed(KeyEvent.VK_SPACE);
        assertTrue("倒计时阶段不发送 MOVE/BOMB", sent.isEmpty(), sent.toString());
        // 切入 PLAYING，但 ↑ 仍按住：不补发
        updateState(state, 2, RenderFrame.PHASE_PLAYING, true, 40);
        input.onSnapshot();
        assertTrue("进入 PLAYING 时仍按住的旧键不补发", sent.isEmpty(), sent.toString());
        input.keyReleased(KeyEvent.VK_UP);
        assertTrue("未发送过的旧键松开也不发送 MOVE|0", sent.isEmpty(), sent.toString());
        // 重新按下才发送
        input.keyPressed(KeyEvent.VK_UP);
        assertEquals("PLAYING 下重新按下发送 MOVE|U|1", 1, sent.size());
        assertMove(sent.get(0), "U", "1");
        // 空格之前按住未发送且已松开? 上面没有释放 SPACE，仍按住，不补发；释放重按
        input.keyReleased(KeyEvent.VK_SPACE);
        assertEquals("倒计时按下的 BOMB 未补发", 1, sent.size());
        input.keyPressed(KeyEvent.VK_SPACE);
        assertEquals("PLAYING 下重新按空格才发 BOMB", 2, sent.size());
        assertEquals("第二条为 BOMB", MessageType.BOMB, sent.get(1).getType());
    }

    /** 非 GAME 界面(active=false)不发送；切出/失焦 releaseAll 对已发送按下补发 MOVE|0（连接仍在时）。 */
    private static void testActiveFlagAndReleaseAllConnected() {
        ClientGameState state = playingState(true);
        List<Message> sent = new ArrayList<>();
        AtomicBoolean connected = new AtomicBoolean(true);
        InputState input = new InputState(state, sent::add, connected::get);

        input.keyPressed(KeyEvent.VK_UP);
        input.keyPressed(KeyEvent.VK_RIGHT);
        assertEquals("按下两个方向发送 2 条", 2, sent.size());
        // 失焦/切出：补发已发送方向的松开
        input.releaseAll();
        assertEquals("releaseAll 补发两个方向 MOVE|0", 4, sent.size());
        assertTrue("补发包含 U|0 与 R|0",
                containsMove(sent, "U", "0") && containsMove(sent, "R", "0"), sent.toString());
        input.keyPressed(KeyEvent.VK_DOWN);
        assertMove("releaseAll 后重新按键可发送", sent.get(sent.size() - 1), "D", "1");
        input.keyReleased(KeyEvent.VK_DOWN);

        // 非 GAME 界面（active=false）不发送
        int beforeInactive = sent.size();
        input.setActive(false);
        input.keyPressed(KeyEvent.VK_LEFT);
        input.keyPressed(KeyEvent.VK_SPACE);
        assertEquals("active=false 时不发送任何消息", beforeInactive, sent.size());
        input.setActive(true);
        input.keyReleased(KeyEvent.VK_LEFT);
        assertEquals("在非 GAME 按下的旧键激活后松开不补发", beforeInactive, sent.size());

        // 连接已断开时 releaseAll 不补发
        List<Message> sent2 = new ArrayList<>();
        AtomicBoolean connected2 = new AtomicBoolean(true);
        InputState input2 = new InputState(state, sent2::add, connected2::get);
        input2.keyPressed(KeyEvent.VK_W);
        input2.keyPressed(KeyEvent.VK_SPACE);
        int beforeDisconnect = sent2.size();
        connected2.set(false);
        input2.releaseAll();
        assertEquals("连接断开时 releaseAll 不补发消息", beforeDisconnect, sent2.size());
        // 切出 GAME(active=false) 同样对已发送方向补发松开
        List<Message> sent3 = new ArrayList<>();
        InputState input3 = new InputState(state, sent3::add);
        input3.keyPressed(KeyEvent.VK_LEFT);
        input3.setActive(false);
        assertEquals("setActive(false) 补发已发送方向的 MOVE|0", 2, sent3.size());
        assertMove(sent3.get(1), "L", "0");
    }

    /** 收到自己 alive=0 的快照：只清空本地状态并停止发送，不补发 MOVE|0；之后按键全部忽略。 */
    private static void testDeathClearsWithoutRelease() {
        ClientGameState state = playingState(true);
        List<Message> sent = new ArrayList<>();
        InputState input = new InputState(state, sent::add);
        input.keyPressed(KeyEvent.VK_UP);
        input.keyPressed(KeyEvent.VK_SPACE);
        assertEquals("死亡前已发送 2 条", 2, sent.size());

        updateState(state, 2, RenderFrame.PHASE_PLAYING, false, 40);
        input.onSnapshot();
        assertEquals("死亡只清空本地状态，不补发 MOVE|0", 2, sent.size());
        input.keyReleased(KeyEvent.VK_UP);
        input.keyPressed(KeyEvent.VK_RIGHT);
        input.keyPressed(KeyEvent.VK_SPACE);
        assertEquals("死亡后松开/按下均不发送", 2, sent.size());
        input.releaseAll();
        assertEquals("死亡后 releaseAll 也不补发", 2, sent.size());
    }

    // ---------------- 辅助 ----------------

    private static ClientGameState playingState(boolean alive) {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.setSelfId(1);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        updateState(state, 1, RenderFrame.PHASE_PLAYING, alive, 20);
        return state;
    }

    private static ClientGameState countdownState() {
        ClientGameState state = new ClientGameState(() -> 0L);
        state.setSelfId(1);
        state.onMessage(new Message(MessageType.GAME_START, "3000", "180000"), 0);
        updateState(state, 1, RenderFrame.PHASE_COUNTDOWN, true, 20);
        return state;
    }

    private static void updateState(ClientGameState state, int tick, int phase, boolean alive, long arrival) {
        String pl = "1,1000,1000,D," + (alive ? "1" : "0") + ",1,1,1,0";
        Message msg = new Message(MessageType.STATE, String.valueOf(tick), String.valueOf(phase),
                "1000", "", pl, "", "", "");
        state.onMessage(msg, arrival);
    }

    private static boolean containsMove(List<Message> sent, String dir, String down) {
        for (Message m : sent) {
            if (m.getType() == MessageType.MOVE && m.getFieldCount() == 2
                    && dir.equals(m.getField(0)) && down.equals(m.getField(1))) {
                return true;
            }
        }
        return false;
    }

    private static void assertMove(Message msg, String dir, String down) {
        assertEquals("MOVE 类型", MessageType.MOVE, msg.getType());
        assertEquals("MOVE 字段数 2", 2, msg.getFieldCount());
        assertEquals("MOVE dir", dir, msg.getField(0));
        assertEquals("MOVE down", down, msg.getField(1));
    }

    private static void assertMove(String name, Message msg, String dir, String down) {
        assertEquals(name, MessageType.MOVE, msg.getType());
        assertEquals(name + " dir", dir, msg.getField(0));
        assertEquals(name + " down", down, msg.getField(1));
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
