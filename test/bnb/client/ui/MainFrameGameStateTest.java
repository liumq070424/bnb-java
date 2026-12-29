package bnb.client.ui;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * C-06/C-07/C-08 MainFrame 接入测试：GAME_START 重置状态/切 GAME/启动渲染 Timer/聚焦、
 * STATE 仅在 GAME 转发、ROOM_UPDATE 在 GAME 更新昵称、GAME_OVER 先停表再切 RESULT 并保留状态、
 * 离开 GAME/ROOM_LEFT/断线/窗口关闭停止 Timer 并清空输入状态、键盘发送经 InputState 与结算补发松开。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.MainFrameGameStateTest}。
 */
public final class MainFrameGameStateTest {

    private static int passed = 0;
    private static int failed = 0;

    private MainFrameGameStateTest() {
    }

    public static void main(String[] args) {
        try {
            testGameStartStateStateForwardingAndGameOver();
            testLeaveGameByRoomLeftDisconnectAndShutdown();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] MainFrameGameStateTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("MainFrameGameStateTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** GAME_START 状态重置/切 GAME/启动 Timer；STATE 仅 GAME 转发；ROOM_UPDATE 更新昵称；GAME_OVER 先停表再切 RESULT。 */
    private static void testGameStartStateStateForwardingAndGameOver() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
        });
        // 非 GAME 界面收到 STATE 不转发给 ClientGameState
        edtRun(() -> frame.onMessage(stateMsg(1, 0, 3000, "")));
        assertEquals("ROOM 中 STATE 被忽略", 0, frame.getGameState().getSnapshotCount());
        check("ROOM 中渲染 Timer 未运行", !frame.getGameState().isRenderTimerRunning(), "");
        check("ROOM 中 input 非激活", !frame.getInputState().isActive(), "");

        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000")));
        edtRun(() -> {
            assertEquals("GAME_START 切 GAME", MainFrame.Screen.GAME, frame.getCurrentScreen());
            assertEquals("状态保存 selfId", 7, frame.getGameState().getSelfId());
            assertEquals("状态保存昵称映射", "alice", frame.getGameState().getName(7));
            check("进入 GAME 启动渲染 Timer", frame.getGameState().isRenderTimerRunning(), "");
            check("进入 GAME 激活输入状态", frame.getInputState().isActive(), "");
            assertTrue("GAME 面板为正式 GamePanel", frame.getPanel(MainFrame.Screen.GAME) instanceof GamePanel, "");
        });

        // STATE 在 GAME 中转发并更新状态；重复 GAME_START 忽略
        edtRun(() -> frame.onMessage(stateMsg(1, 0, 2960,
                "7,1000,1000,D,1,1,1,1,0;8,13000,1000,D,1,1,1,1,0")));
        edtRun(() -> {
            assertEquals("GAME 中 STATE 写入状态模型", 1, frame.getGameState().getSnapshotCount());
            assertEquals("STATE tick 解析", 1, frame.getGameState().getLatestSnapshot().getTick());
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000")));
        edtRun(() -> assertEquals("GAME 中重复 GAME_START 不重置状态",
                1, frame.getGameState().getSnapshotCount()));

        // ROOM_UPDATE 在 GAME 中更新昵称映射并刷新状态/面板（不切界面）
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alicia:0;8:bobby:0")));
        edtRun(() -> {
            assertEquals("GAME 中 ROOM_UPDATE 保持 GAME", MainFrame.Screen.GAME, frame.getCurrentScreen());
            assertEquals("状态昵称映射已更新", "alicia", frame.getGameState().getName(7));
            assertEquals("自定义昵称映射", "bobby", frame.getGameState().getName(8));
            assertEquals("主框架 idToName 已更新", "alicia", frame.getIdToName().get(7));
        });

        // 进入 PLAYING：输入状态门控通过，按键经 InputState 发送 MOVE/BOMB
        edtRun(() -> frame.onMessage(stateMsg(2, 1, 179960,
                "7,1000,1000,D,1,1,1,1,0;8,13000,1000,D,1,1,1,1,0")));
        edtRun(() -> {
            frame.getInputState().keyPressed(KeyEvent.VK_UP);
            frame.getInputState().keyPressed(KeyEvent.VK_SPACE);
        });
        edtRun(() -> {
            List<Message> moves = client.sentOfType(MessageType.MOVE);
            assertTrue("GAME 中 PLAYING 按键发送 MOVE|U|1",
                    !moves.isEmpty() && "U".equals(moves.get(moves.size() - 1).getField(0))
                            && "1".equals(moves.get(moves.size() - 1).getField(1)),
                    "moves=" + moves.size());
            assertEquals("GAME 中发送 BOMB", 1, client.sentOfType(MessageType.BOMB).size());
        });

        // GAME_OVER：先转给 ClientGameState 停止 Timer，再切 RESULT；结算补发已按方向松开
        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "7",
                "7,1,120500,1;8,0,118300,0")));
        edtRun(() -> {
            assertEquals("GAME_OVER 切 RESULT", MainFrame.Screen.RESULT, frame.getCurrentScreen());
            check("GAME_OVER 停止渲染 Timer", !frame.getGameState().isRenderTimerRunning(), "");
            check("GAME_OVER 停用输入状态", !frame.getInputState().isActive(), "");
            check("GAME_OVER 状态模型标记结束并保留最后快照",
                    frame.getGameState().isGameOver() && frame.getGameState().getSnapshotCount() == 2, "");
            assertEquals("GAME_OVER 数据保存", "LAST_SURVIVOR", frame.getGameOverReason());
            List<Message> moves = client.sentOfType(MessageType.MOVE);
            Message last = moves.get(moves.size() - 1);
            assertTrue("GAME_OVER 结算对已发送按下方向补发 MOVE|0",
                    "U".equals(last.getField(0)) && "0".equals(last.getField(1)), last.encode());
            assertTrue("RESULT 仍为占位面板", !(frame.getPanel(MainFrame.Screen.RESULT) instanceof GamePanel)
                    || frame.getPanel(MainFrame.Screen.RESULT) instanceof PlaceholderPanel, "");
        });
        // RESULT 阶段不再接受 STATE
        edtRun(() -> frame.onMessage(stateMsg(3, 1, 179900,
                "7,1000,1000,D,1,1,1,1,0;8,13000,1000,D,1,1,1,1,0")));
        edtRun(() -> assertEquals("RESULT 中 STATE 不再转发", 2, frame.getGameState().getSnapshotCount()));

        // 返回房间再开新局：GAME_START 重置状态并重新启动 Timer/输入
        edtRun(() -> {
            frame.sendBackToRoom();
            frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                    "7:alicia:0;8:bobby:0"));
        });
        edtRun(() -> {
            assertEquals("返回流程切回 ROOM", MainFrame.Screen.ROOM, frame.getCurrentScreen());
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
        });
        edtRun(() -> {
            assertEquals("再次开局切 GAME", MainFrame.Screen.GAME, frame.getCurrentScreen());
            assertEquals("再次开局清空旧快照", 0, frame.getGameState().getSnapshotCount());
            check("再次开局 gameOver 重置", !frame.getGameState().isGameOver(), "");
            check("再次开局启动 Timer", frame.getGameState().isRenderTimerRunning(), "");
            check("再次开局激活输入状态", frame.getInputState().isActive(), "");
            assertEquals("再次开局保留昵称映射", "alicia", frame.getGameState().getName(7));
        });
        edtRun(frame::shutdown);
        edtRun(() -> check("shutdown 停止渲染 Timer", !frame.getGameState().isRenderTimerRunning(), ""));
    }

    /** 离开 GAME 的异常路径：ROOM_LEFT、断线、窗口关闭均停止 Timer 并清空输入状态。 */
    private static void testLeaveGameByRoomLeftDisconnectAndShutdown() {
        // ROOM_LEFT 离开 GAME
        TestGameClient client1 = new TestGameClient();
        client1.connected = true;
        MainFrame frame1 = edt(() -> new MainFrame(client1, false));
        gotoPlaying(frame1);
        edtRun(() -> frame1.getInputState().keyPressed(KeyEvent.VK_LEFT));
        edtRun(() -> frame1.onMessage(new Message(MessageType.ROOM_LEFT, "1")));
        edtRun(() -> {
            assertEquals("ROOM_LEFT 切 LOBBY", MainFrame.Screen.LOBBY, frame1.getCurrentScreen());
            check("ROOM_LEFT 停止渲染 Timer", !frame1.getGameState().isRenderTimerRunning(), "");
            check("ROOM_LEFT 清空输入状态", !frame1.getInputState().isActive(), "");
            List<Message> moves = client1.sentOfType(MessageType.MOVE);
            Message last = moves.get(moves.size() - 1);
            assertTrue("离开 GAME 补发已按方向 MOVE|0",
                    "L".equals(last.getField(0)) && "0".equals(last.getField(1)), last.encode());
        });
        edtRun(frame1::shutdown);

        // 断线离开 GAME
        TestGameClient client2 = new TestGameClient();
        client2.connected = true;
        MainFrame frame2 = edt(() -> new MainFrame(client2, false));
        gotoPlaying(frame2);
        edtRun(() -> frame2.onDisconnected("SERVER_CLOSED"));
        edtRun(() -> {
            assertEquals("断线回 LOGIN", MainFrame.Screen.LOGIN, frame2.getCurrentScreen());
            check("断线停止渲染 Timer", !frame2.getGameState().isRenderTimerRunning(), "");
            check("断线清空输入状态", !frame2.getInputState().isActive(), "");
        });
        edtRun(frame2::shutdown);

        // 窗口关闭
        TestGameClient client3 = new TestGameClient();
        client3.connected = true;
        MainFrame frame3 = edt(() -> new MainFrame(client3, false));
        gotoPlaying(frame3);
        edtRun(() -> {
            frame3.getInputState().keyPressed(KeyEvent.VK_RIGHT);
            frame3.shutdown();
        });
        edtRun(() -> {
            check("窗口关闭停止渲染 Timer", !frame3.getGameState().isRenderTimerRunning(), "");
            check("窗口关闭清空输入状态", !frame3.getInputState().isActive(), "");
            assertTrue("窗口关闭先 close WINDOW_CLOSED", client3.closeReasons.contains("WINDOW_CLOSED"),
                    client3.closeReasons.toString());
        });
    }

    // ---------------- 辅助 ----------------

    private static void gotoPlaying(MainFrame frame) {
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame.onMessage(stateMsg(1, 1, 179960,
                    "7,1000,1000,D,1,1,1,1,0;8,13000,1000,D,1,1,1,1,0"));
        });
    }

    private static Message stateMsg(int tick, int phase, int remain, String pl) {
        return new Message(MessageType.STATE, String.valueOf(tick), String.valueOf(phase),
                String.valueOf(remain), "", pl, "", "", "");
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
