package bnb.client.ui;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * C-09 MainFrame 结算接入与并发收口测试：GAME_OVER 传入结果数据/昵称/自己；
 * RESULT 中 ERROR 417 BACK_TO_ROOM 视为服务端已重置切回 ROOM 且不弹错误、本地 ready 清零；
 * 仅当前 RESULT 才按 417 切回 ROOM；470/411/ROOM_LEFT/断线/窗口关闭停止 ResultPanel 计时器；
 * 自动返回与服务端重置（ROOM_UPDATE）或超时（417）两种先后顺序不重复、不卡死。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.MainFrameResultTest}。
 */
public final class MainFrameResultTest {

    private static int passed = 0;
    private static int failed = 0;

    private MainFrameResultTest() {
    }

    public static void main(String[] args) {
        try {
            testGameOverDataAnd417BackToRoomSwitchesRoom();
            testNonResult417BackToRoomShowsErrorAndResultLeavesStopTimer();
            testAutoReturnWithServerResetAndTimeoutSequences();
            testRepeatedMalformedGameOverAndResultErrorStopsTimer();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] MainFrameResultTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("MainFrameResultTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** GAME_OVER 数据传入 ResultPanel；RESULT 中 417 BACK_TO_ROOM 切回 ROOM、停表、清标志、ready 清零、无错误提示。 */
    private static void testGameOverDataAnd417BackToRoomSwitchesRoom() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> frame.getResultPanel().setCountdownForTest(5, 25));
        enterResult(frame);
        edtRun(() -> {
            assertEquals("GAME_OVER 切 RESULT", MainFrame.Screen.RESULT, frame.getCurrentScreen());
            ResultPanel panel = frame.getResultPanel();
            assertEquals("结果标题（自己获胜）", "胜利！", panel.getTitleText());
            assertEquals("结果副标题", "最后存活", panel.getSubtitleText());
            assertEquals("stats 行数", 2, panel.getRowCount());
            assertEquals("stats 昵称映射与本人标记", "alice (你)", panel.getTableValueAt(0, 0));
            assertEquals("stats 他人昵称", "bob", panel.getTableValueAt(1, 0));
            assertTrue("进入 RESULT 启动倒计时", panel.isCountdownRunning(), "");
            assertTrue("返回按钮初始可用", panel.isBackButtonEnabled(), "");

            panel.getBackButton().doClick();
            assertEquals("点击返回发送 BACK_TO_ROOM", 1, client.sentOfType(MessageType.BACK_TO_ROOM).size());
            assertTrue("MainFrame backToRoomSent=true", frame.hasSentBackToRoom(), "");
        });

        // 服务端已超时重置后返回 417：切回 ROOM、无错误提示、倒计时停止、房间 ready 清零
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "417", "BACK_TO_ROOM", "当前状态无法执行该操作")));
        edtRun(() -> {
            assertEquals("417 BACK_TO_ROOM 切回 ROOM", MainFrame.Screen.ROOM, frame.getCurrentScreen());
            assertTrue("ResultPanel 倒计时已停止", !frame.getResultPanel().isCountdownRunning(), "");
            assertTrue("backToRoomSent 已清除", !frame.hasSentBackToRoom(), "");
            assertEquals("无错误提示留在 ResultPanel", "", frame.getResultPanel().getMessage());
            assertEquals("RoomPanel 无错误提示", "", frame.getRoomPanel().getMessage());
            assertEquals("房间标题保持", "房间：roomA（#1）", frame.getRoomPanel().getHeaderText());
            assertEquals("本地 ready 同步为未准备", "bob - 未准备", frame.getRoomPanel().getSlotText(1));
            assertEquals("不重复发送 BACK_TO_ROOM", 1, client.sentOfType(MessageType.BACK_TO_ROOM).size());
        });
        edtRun(frame::shutdown);
    }

    /** 非 RESULT 中 417 BACK_TO_ROOM 不切回 ROOM 而按普通错误提示；411/ROOM_LEFT/断线/窗口关闭停止计时器。 */
    private static void testNonResult417BackToRoomShowsErrorAndResultLeavesStopTimer() {
        // ROOM 中收到 417 BACK_TO_ROOM：不切界面，显示错误
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        gotoRoom(frame);
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "417", "BACK_TO_ROOM", "x")));
        edtRun(() -> {
            assertEquals("ROOM 中 417 BACK_TO_ROOM 不切界面", MainFrame.Screen.ROOM, frame.getCurrentScreen());
            assertEquals("ROOM 显示普通错误", "当前状态无法执行该操作", frame.getRoomPanel().getMessage());
        });
        edtRun(frame::shutdown);

        // RESULT 中 ERROR 411：MainFrame 统一回大厅并请求列表，ResultPanel 计时器停止
        TestGameClient client411 = new TestGameClient();
        client411.connected = true;
        MainFrame frame411 = edt(() -> new MainFrame(client411, false));
        enterResult(frame411);
        edtRun(() -> {
            assertTrue("411 前倒计时运行", frame411.getResultPanel().isCountdownRunning(), "");
            frame411.onMessage(new Message(MessageType.ERROR, "411", "LEAVE_ROOM", "x"));
        });
        edtRun(() -> {
            assertEquals("RESULT 中 411 回 LOBBY", MainFrame.Screen.LOBBY, frame411.getCurrentScreen());
            assertTrue("411 停止 ResultPanel 计时器", !frame411.getResultPanel().isCountdownRunning(), "");
            assertEquals("大厅显示 411 中文原因", "房间不存在或已解散", frame411.getLobbyPanel().getMessage());
            assertEquals("411 后 LIST_ROOMS", MessageType.LIST_ROOMS, client411.lastSent().getType());
        });
        edtRun(frame411::shutdown);

        // RESULT 中 ROOM_LEFT：回大厅并停表
        TestGameClient clientLeft = new TestGameClient();
        clientLeft.connected = true;
        MainFrame frameLeft = edt(() -> new MainFrame(clientLeft, false));
        enterResult(frameLeft);
        edtRun(() -> frameLeft.onMessage(new Message(MessageType.ROOM_LEFT, "1")));
        edtRun(() -> {
            assertEquals("RESULT 中 ROOM_LEFT 回 LOBBY", MainFrame.Screen.LOBBY, frameLeft.getCurrentScreen());
            assertTrue("ROOM_LEFT 停止 ResultPanel 计时器", !frameLeft.getResultPanel().isCountdownRunning(), "");
        });
        edtRun(frameLeft::shutdown);

        // RESULT 中断线：回 LOGIN 并停表
        TestGameClient clientDisc = new TestGameClient();
        clientDisc.connected = true;
        MainFrame frameDisc = edt(() -> new MainFrame(clientDisc, false));
        enterResult(frameDisc);
        edtRun(() -> frameDisc.onDisconnected("SERVER_CLOSED"));
        edtRun(() -> {
            assertEquals("RESULT 中断线回 LOGIN", MainFrame.Screen.LOGIN, frameDisc.getCurrentScreen());
            assertTrue("断线停止 ResultPanel 计时器", !frameDisc.getResultPanel().isCountdownRunning(), "");
        });
        edtRun(frameDisc::shutdown);

        // RESULT 中窗口关闭：停表并 close
        TestGameClient clientClose = new TestGameClient();
        clientClose.connected = true;
        MainFrame frameClose = edt(() -> new MainFrame(clientClose, false));
        enterResult(frameClose);
        edtRun(frameClose::shutdown);
        edtRun(() -> {
            assertTrue("窗口关闭停止 ResultPanel 计时器", !frameClose.getResultPanel().isCountdownRunning(), "");
            assertTrue("窗口关闭 close WINDOW_CLOSED", clientClose.closeReasons.contains("WINDOW_CLOSED"),
                    clientClose.closeReasons.toString());
        });
    }

    /** 自动返回与服务端重置/超时的先后顺序均不重复发送、不卡死。 */
    private static void testAutoReturnWithServerResetAndTimeoutSequences() throws Exception {
        // 场景 1：自动返回先发送，随后服务端重置 ROOM_UPDATE 到达 → 切 ROOM，不重复发送
        TestGameClient client1 = new TestGameClient();
        client1.connected = true;
        MainFrame frame1 = edt(() -> new MainFrame(client1, false));
        edtRun(() -> frame1.getResultPanel().setCountdownForTest(1, 20));
        enterResult(frame1);
        assertTrue("场景1 自动发送 BACK_TO_ROOM",
                waitUntil(() -> client1.sentOfType(MessageType.BACK_TO_ROOM).size() == 1, 3000));
        edtRun(() -> frame1.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:0")));
        edtRun(() -> {
            assertEquals("场景1 ROOM_UPDATE 后切 ROOM", MainFrame.Screen.ROOM, frame1.getCurrentScreen());
            assertTrue("场景1 停表", !frame1.getResultPanel().isCountdownRunning(), "");
            assertTrue("场景1 清 backToRoomSent", !frame1.hasSentBackToRoom(), "");
            assertEquals("场景1 房间数据更新未准备", "bob - 未准备", frame1.getRoomPanel().getSlotText(1));
        });
        Thread.sleep(100);
        edtRun(() -> assertEquals("场景1 不重复发送 BACK_TO_ROOM",
                1, client1.sentOfType(MessageType.BACK_TO_ROOM).size()));
        edtRun(frame1::shutdown);

        // 场景 2：自动返回先发送，随后服务端超时返回 417 → 切 ROOM，不重复发送
        TestGameClient client2 = new TestGameClient();
        client2.connected = true;
        MainFrame frame2 = edt(() -> new MainFrame(client2, false));
        edtRun(() -> frame2.getResultPanel().setCountdownForTest(1, 20));
        enterResult(frame2);
        assertTrue("场景2 自动发送 BACK_TO_ROOM",
                waitUntil(() -> client2.sentOfType(MessageType.BACK_TO_ROOM).size() == 1, 3000));
        edtRun(() -> frame2.onMessage(new Message(MessageType.ERROR, "417", "BACK_TO_ROOM", "x")));
        edtRun(() -> {
            assertEquals("场景2 417 后切 ROOM", MainFrame.Screen.ROOM, frame2.getCurrentScreen());
            assertTrue("场景2 停表", !frame2.getResultPanel().isCountdownRunning(), "");
            assertTrue("场景2 清 backToRoomSent", !frame2.hasSentBackToRoom(), "");
        });
        Thread.sleep(100);
        edtRun(() -> assertEquals("场景2 不重复发送 BACK_TO_ROOM",
                1, client2.sentOfType(MessageType.BACK_TO_ROOM).size()));
        edtRun(frame2::shutdown);

        // 场景 3：点击返回后倒计时未到 0，服务端重置 ROOM_UPDATE 先到 → 切 ROOM 停表，不再自动发送
        TestGameClient client3 = new TestGameClient();
        client3.connected = true;
        MainFrame frame3 = edt(() -> new MainFrame(client3, false));
        edtRun(() -> frame3.getResultPanel().setCountdownForTest(3, 20));
        enterResult(frame3);
        edtRun(() -> frame3.getResultPanel().getBackButton().doClick());
        assertEquals("场景3 点击返回发送一次", 1, client3.sentOfType(MessageType.BACK_TO_ROOM).size());
        edtRun(() -> frame3.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:0")));
        edtRun(() -> {
            assertEquals("场景3 切回 ROOM", MainFrame.Screen.ROOM, frame3.getCurrentScreen());
            assertTrue("场景3 停表", !frame3.getResultPanel().isCountdownRunning(), "");
        });
        Thread.sleep(150);
        edtRun(() -> {
            assertEquals("场景3 不自动重复发送", 1, client3.sentOfType(MessageType.BACK_TO_ROOM).size());
            assertEquals("场景3 保持 ROOM", MainFrame.Screen.ROOM, frame3.getCurrentScreen());
        });
        edtRun(frame3::shutdown);
    }

    /** 重复/非法 GAME_OVER 忽略；RESULT 中其他 ERROR 停止计时器并显示中文原因。 */
    private static void testRepeatedMalformedGameOverAndResultErrorStopsTimer() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> frame.getResultPanel().setCountdownForTest(10, 50));
        gotoGame(frame);
        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR"))); // 字段缺失
        edtRun(() -> {
            assertEquals("字段非法 GAME_OVER 被忽略", MainFrame.Screen.GAME, frame.getCurrentScreen());
            assertTrue("未进入 RESULT 不启动倒计时", !frame.getResultPanel().isCountdownRunning(), "");
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_OVER, "TIMEOUT", "0",
                "7,0,180000,1;8,0,180000,1")));
        edtRun(() -> {
            assertEquals("合法 GAME_OVER 进入 RESULT", MainFrame.Screen.RESULT, frame.getCurrentScreen());
            assertEquals("平局标题", "平局", frame.getResultPanel().getTitleText());
            assertTrue("倒计时运行中", frame.getResultPanel().isCountdownRunning(), "");
        });
        int resetBefore = frame.getResultPanel().getResetCount();
        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "7", "7,1,1,1")));
        edtRun(() -> {
            assertEquals("RESULT 中重复 GAME_OVER 忽略（不切界面）", MainFrame.Screen.RESULT, frame.getCurrentScreen());
            assertEquals("重复 GAME_OVER 不重置 ResultPanel", resetBefore, frame.getResultPanel().getResetCount());
            assertEquals("标题保持原结果", "平局", frame.getResultPanel().getTitleText());
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "500", "CHAT", "x")));
        edtRun(() -> {
            assertEquals("RESULT 中 ERROR 停留 RESULT", MainFrame.Screen.RESULT, frame.getCurrentScreen());
            assertTrue("RESULT 中 ERROR 停止计时器", !frame.getResultPanel().isCountdownRunning(), "");
            assertEquals("RESULT 中 ERROR 显示中文原因",
                    "服务器内部错误，请稍后重试", frame.getResultPanel().getMessage());
        });
        edtRun(frame::shutdown);
    }

    // ---------------- 辅助 ----------------

    private static void gotoRoom(MainFrame frame) {
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7",
                    "7:alice:0;8:bob:0"));
        });
    }

    private static void gotoGame(MainFrame frame) {
        gotoRoom(frame);
        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000")));
    }

    private static void enterResult(MainFrame frame) {
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7",
                    "7:alice:0;8:bob:0"));
            // 让 bob 在开局前处于已准备，验证 417 重置后本地 ready 清零
            frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                    "7:alice:0;8:bob:1"));
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "7",
                    "7,1,120500,1;8,0,118300,0"));
        });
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

    private static boolean waitUntil(BooleanSupplier condition, long timeoutMs) {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(5L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return condition.getAsBoolean();
            }
        }
        return condition.getAsBoolean();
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

    private static void assertTrue(String name, boolean ok) {
        assertTrue(name, ok, "");
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        assertTrue(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }
}
