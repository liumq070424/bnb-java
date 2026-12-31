package bnb.client.ui;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * C-09 {@link ResultPanel} 测试：标题/副标题映射（含 TIMEOUT 按玩家区分失败/平局、ALL_DEAD 全平局）、
 * stats 解析与显示顺序/存活时长格式/本人高亮与“(你)”/缺失昵称与 stats 无自己、5 列统计表（存活状态+赛果）、
 * 返回按钮禁用与状态文字、离开按钮停止倒计时与禁用、自动返回倒计时（注入短时间）、
 * 已点击返回不重复自动发送、ERROR 停止计时器。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.ResultPanelTest}。
 */
public final class ResultPanelTest {

    private static int passed = 0;
    private static int failed = 0;

    private ResultPanelTest() {
    }

    public static void main(String[] args) {
        try {
            testTitleSubtitleAndStatsDisplay();
            testTimeoutPerPlayerOutcomeAndAllDeadDraw();
            testDeclaredDeadWinnerNeverShownAsWinner();
            testBackButtonOnceAndNoDuplicateAutoReturn();
            testAutoReturnAtZeroOnce();
            testLeaveButtonAndErrorStopCountdown();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] ResultPanelTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("ResultPanelTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 标题/副标题映射；stats 原始顺序解析、存活时长 1 位小数+“ 秒”、本人高亮与 (你)、缺失昵称/无自己。 */
    private static void testTitleSubtitleAndStatsDisplay() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        ResultPanel panel = edt(frame::getResultPanel);

        // 胜利（winner == selfId）
        edtRun(() -> panel.setResult("LAST_SURVIVOR", 7,
                "2,0,12300,0;7,3,120500,1;bad;3,x,10,1", 7, Map.of(2, "bob", 7, "alice")));
        edtRun(() -> {
            assertEquals("winner==自己 → 胜利！", "胜利！", panel.getTitleText());
            assertEquals("LAST_SURVIVOR 副标题", "最后存活", panel.getSubtitleText());
            assertEquals("stats 保留原始顺序（跳过非法行）", 2, panel.getRowCount());
            assertEquals("行 0 昵称", "bob", panel.getTableValueAt(0, 0));
            assertEquals("行 0 击杀", 0, panel.getTableValueAt(0, 1));
            assertEquals("行 0 存活时长 12.3 秒", "12.3 秒", panel.getTableValueAt(0, 2));
            assertEquals("行 0 存活状态阵亡", "阵亡", panel.getTableValueAt(0, 3));
            assertEquals("行 0 赛果失败", "失败", panel.getTableValueAt(0, 4));
            assertEquals("行 1 本人标 (你)", "alice (你)", panel.getTableValueAt(1, 0));
            assertEquals("行 1 击杀", 3, panel.getTableValueAt(1, 1));
            assertEquals("行 1 存活时长 120.5 秒", "120.5 秒", panel.getTableValueAt(1, 2));
            assertEquals("行 1 存活状态存活", "存活", panel.getTableValueAt(1, 3));
            assertEquals("行 1 赛果胜利", "胜利", panel.getTableValueAt(1, 4));
            assertEquals("统计表 5 列", 5, panel.getStatsTable().getColumnCount());
            assertEquals("表头第4列存活状态", "存活状态", panel.getStatsTable().getColumnName(3));
            assertEquals("表头第5列赛果", "赛果", panel.getStatsTable().getColumnName(4));
            assertEquals("本人行索引高亮", 1, panel.getSelfRowIndex());
        });

        // 平局 winner=0；stats 中没有自己也能正常显示；昵称缺失 fallback 玩家#id
        edtRun(() -> panel.setResult("TIMEOUT", 0, "99,1,1500,1;100,0,320,0", 7, Map.of()));
        edtRun(() -> {
            assertEquals("winner=0 → 平局", "平局", panel.getTitleText());
            assertEquals("TIMEOUT 副标题", "时间耗尽", panel.getSubtitleText());
            assertEquals("stats 无自己正常显示 2 行", 2, panel.getRowCount());
            assertEquals("缺失昵称显示玩家#99", "玩家#99", panel.getTableValueAt(0, 0));
            assertEquals("存活时长 1.5 秒", "1.5 秒", panel.getTableValueAt(0, 2));
            assertEquals("存活状态存活", "存活", panel.getTableValueAt(0, 3));
            assertEquals("无自己 TIMEOUT 存活者赛果平局", "平局", panel.getTableValueAt(0, 4));
            assertEquals("缺失昵称显示玩家#100", "玩家#100", panel.getTableValueAt(1, 0));
            assertEquals("无自己 TIMEOUT 阵亡者赛果失败", "失败", panel.getTableValueAt(1, 4));
            assertEquals("无本人行", -1, panel.getSelfRowIndex());
        });

        // 其他玩家获胜：昵称/缺失 fallback；ALL_DEAD/OPPONENTS_LEFT/未知 reason
        edtRun(() -> panel.setResult("ALL_DEAD", 8, "7,0,1000,0;8,2,2000,1", 7, Map.of(7, "alice", 8, "bob")));
        edtRun(() -> {
            assertEquals("他人获胜标题", "[bob] 获胜", panel.getTitleText());
            assertEquals("ALL_DEAD 副标题", "同归于尽", panel.getSubtitleText());
            assertEquals("他人获胜本人仍标记", "alice (你)", panel.getTableValueAt(0, 0));
            assertEquals("唯一胜者时失败者赛果失败", "失败", panel.getTableValueAt(0, 4));
            assertEquals("唯一胜者时胜者赛果胜利", "胜利", panel.getTableValueAt(1, 4));
            assertEquals("本人行索引", 0, panel.getSelfRowIndex());
        });
        edtRun(() -> panel.setResult("OPPONENTS_LEFT", 9, "9,1,500,1", 7, Map.of()));
        edtRun(() -> {
            assertEquals("胜者昵称缺失 fallback", "[玩家#9] 获胜", panel.getTitleText());
            assertEquals("OPPONENTS_LEFT 副标题", "对手全部离开", panel.getSubtitleText());
            assertEquals("OPPONENTS_LEFT 胜者赛果胜利", "胜利", panel.getTableValueAt(0, 4));
        });
        edtRun(() -> panel.setResult("UNKNOWN_REASON", 0, "", 7, Map.of()));
        edtRun(() -> {
            assertEquals("未知 reason 原样显示", "UNKNOWN_REASON", panel.getSubtitleText());
            assertEquals("空 stats 正常 0 行", 0, panel.getRowCount());
        });

        // 静态方法
        assertEquals("reason 映射 LAST_SURVIVOR", "最后存活", ResultPanel.reasonText("LAST_SURVIVOR"));
        assertEquals("reason 映射 TIMEOUT", "时间耗尽", ResultPanel.reasonText("TIMEOUT"));
        assertEquals("reason 映射 ALL_DEAD", "同归于尽", ResultPanel.reasonText("ALL_DEAD"));
        assertEquals("reason 映射 OPPONENTS_LEFT", "对手全部离开", ResultPanel.reasonText("OPPONENTS_LEFT"));
        assertEquals("未知 reason", "X", ResultPanel.reasonText("X"));
        List<ResultPanel.StatRow> parsed = ResultPanel.parseStats("3,2,10500,1;bad;4,0,900,0");
        assertEquals("parseStats 保持顺序并跳过非法", 2, parsed.size());
        assertEquals("parseStats id", 3, parsed.get(0).id());
        assertEquals("parseStats kills/survived/alive", "2,10500,true",
                parsed.get(0).kills() + "," + parsed.get(0).survivedMs() + "," + parsed.get(0).alive());
        check("parseStats 空串为空", ResultPanel.parseStats("").isEmpty(), "");
        edtRun(frame::shutdown);
    }

    /** 声明的胜者在 stats 中为“阵亡”或所有玩家均阵亡时，页面顶部不能显示“获胜/胜利”，应为“平局”。 */
    private static void testDeclaredDeadWinnerNeverShownAsWinner() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        ResultPanel panel = edt(frame::getResultPanel);
        Map<Integer, String> names = Map.of(1, "alice", 2, "bob");

        // 2 人全部阵亡但服务器/数据仍给出 winner=1：标题与赛果不能显示“获胜/胜利”
        String allDead = "1,0,1200,0;2,0,1100,0";
        for (int self : new int[]{1, 2}) {
            edtRun(() -> panel.setResult("LAST_SURVIVOR", 1, allDead, self, names));
            edtRun(() -> {
                assertEquals("全部阵亡即使 winner=1 标题也不为获胜 self=" + self,
                        "平局", panel.getTitleText());
                assertEquals("全部阵亡两行存活状态均为阵亡",
                        "阵亡,阵亡", panel.getTableValueAt(0, 3) + "," + panel.getTableValueAt(1, 3));
                assertEquals("全部阵亡赛果全部平局",
                        "平局,平局", panel.getTableValueAt(0, 4) + "," + panel.getTableValueAt(1, 4));
            });
        }

        // 不同结束原因但声明的胜者已阵亡且无人存活：同样不得显示获胜
        for (String reason : new String[]{"OPPONENTS_LEFT", "TIMEOUT", "ALL_DEAD"}) {
            edtRun(() -> panel.setResult(reason, 2, allDead, 2, names));
            edtRun(() -> {
                assertEquals(reason + " 全部阵亡且 winner 已阵亡标题平局", "平局", panel.getTitleText());
                assertEquals(reason + " 全部阵亡赛果全部平局",
                        "平局,平局", panel.getTableValueAt(0, 4) + "," + panel.getTableValueAt(1, 4));
            });
        }

        // 声明胜者阵亡但另有存活者：不显示该阵亡玩家获胜；赛果不能给阵亡者“胜利”
        edtRun(() -> panel.setResult("LAST_SURVIVOR", 1, "1,0,1000,0;2,0,2000,1", 2, names));
        edtRun(() -> {
            assertEquals("胜者阵亡时标题不为该玩家获胜", "平局", panel.getTitleText());
            assertEquals("行0阵亡者赛果不为胜利", "平局", panel.getTableValueAt(0, 4));
            assertEquals("行1存活者赛果平局（与标题自洽）", "平局", panel.getTableValueAt(1, 4));
        });

        // 声明的胜者确实存活：保持原有获胜展示
        edtRun(() -> panel.setResult("LAST_SURVIVOR", 2, "1,0,1000,0;2,0,2000,1", 1, names));
        edtRun(() -> {
            assertEquals("胜者存活时保持他人获胜标题", "[bob] 获胜", panel.getTitleText());
            assertEquals("胜者存活时胜者赛果胜利", "胜利", panel.getTableValueAt(1, 4));
            assertEquals("胜者存活时阵亡者赛果失败", "失败", panel.getTableValueAt(0, 4));
        });
        edtRun(frame::shutdown);
    }

    /** 3 人 TIMEOUT：玩家 1 阵亡、2/3 存活；1 的客户端标题“失败”，2/3 的客户端标题“平局”；赛果列分别失败/平局/平局。 */
    private static void testTimeoutPerPlayerOutcomeAndAllDeadDraw() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        ResultPanel panel = edt(frame::getResultPanel);
        String stats = "1,0,60000,0;2,2,180000,1;3,0,180000,1";
        Map<Integer, String> names = Map.of(1, "alice", 2, "bob", 3, "carol");

        // 玩家 1 已阵亡：标题“失败”
        edtRun(() -> panel.setResult("TIMEOUT", 0, stats, 1, names));
        edtRun(() -> {
            assertEquals("TIMEOUT 自己阵亡标题失败", "失败", panel.getTitleText());
            assertEquals("TIMEOUT 副标题时间耗尽", "时间耗尽", panel.getSubtitleText());
            assertEquals("3 行统计", 3, panel.getRowCount());
            assertEquals("1 存活状态阵亡", "阵亡", panel.getTableValueAt(0, 3));
            assertEquals("1 赛果失败", "失败", panel.getTableValueAt(0, 4));
            assertEquals("2 存活状态存活", "存活", panel.getTableValueAt(1, 3));
            assertEquals("2 赛果平局", "平局", panel.getTableValueAt(1, 4));
            assertEquals("3 存活状态存活", "存活", panel.getTableValueAt(2, 3));
            assertEquals("3 赛果平局", "平局", panel.getTableValueAt(2, 4));
        });

        // 玩家 2 存活到 TIMEOUT：标题“平局”，统计表赛果不变
        edtRun(() -> panel.setResult("TIMEOUT", 0, stats, 2, names));
        edtRun(() -> {
            assertEquals("TIMEOUT 自己存活标题平局", "平局", panel.getTitleText());
            assertEquals("2 玩家2 行标记 (你)", "bob (你)", panel.getTableValueAt(1, 0));
            assertEquals("2 三行赛果仍为失败/平局/平局",
                    "失败,平局,平局", panel.getTableValueAt(0, 4) + "," + panel.getTableValueAt(1, 4)
                            + "," + panel.getTableValueAt(2, 4));
        });

        // 玩家 3 存活到 TIMEOUT：标题同样“平局”
        edtRun(() -> panel.setResult("TIMEOUT", 0, stats, 3, names));
        edtRun(() -> assertEquals("TIMEOUT 玩家3 标题平局", "平局", panel.getTitleText()));

        // ALL_DEAD：winner=0 所有玩家赛果“平局”，任何客户端标题“平局”
        String allDead = "1,1,1000,0;2,0,900,0;3,1,2000,0";
        for (int self : new int[]{1, 2, 3}) {
            edtRun(() -> panel.setResult("ALL_DEAD", 0, allDead, self, names));
            edtRun(() -> {
                assertEquals("ALL_DEAD 标题平局 self=" + self, "平局", panel.getTitleText());
                assertEquals("ALL_DEAD 全部平局",
                        "平局,平局,平局", panel.getTableValueAt(0, 4) + "," + panel.getTableValueAt(1, 4)
                                + "," + panel.getTableValueAt(2, 4));
                assertEquals("ALL_DEAD 存活状态保留",
                        "阵亡,阵亡,阵亡", panel.getTableValueAt(0, 3) + "," + panel.getTableValueAt(1, 3)
                                + "," + panel.getTableValueAt(2, 3));
            });
        }

        // 唯一胜者时赛果列：胜者胜利，其余失败（含 winner 为他人）
        edtRun(() -> panel.setResult("LAST_SURVIVOR", 2, "1,0,1000,0;2,1,5000,1;3,0,2000,0", 1, names));
        edtRun(() -> {
            assertEquals("LAST_SURVIVOR 他人获胜标题", "[bob] 获胜", panel.getTitleText());
            assertEquals("唯一胜者赛果列失败/胜利/失败",
                    "失败,胜利,失败", panel.getTableValueAt(0, 4) + "," + panel.getTableValueAt(1, 4)
                            + "," + panel.getTableValueAt(2, 4));
        });
        edtRun(frame::shutdown);
    }

    /** 点击返回：只发送一次 BACK_TO_ROOM、按钮禁用、状态文字“等待其他玩家…（N 秒后自动返回）”；到 0 不重复自动发送。 */
    private static void testBackButtonOnceAndNoDuplicateAutoReturn() throws Exception {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> frame.getResultPanel().setCountdownForTest(3, 25));
        enterResult(frame);

        edtRun(() -> {
            ResultPanel panel = frame.getResultPanel();
            assertEquals("进入 RESULT 开始倒计时", true, panel.isCountdownRunning());
            assertEquals("倒计时初始 3 秒", 3, panel.getRemainingSeconds());
            assertTrue("初始状态文字含倒计时秒数", panel.getStatusText().contains("3"), panel.getStatusText());
            panel.getBackButton().doClick();
            assertEquals("点击返回发送 1 次 BACK_TO_ROOM", 1, client.sentOfType(MessageType.BACK_TO_ROOM).size());
            assertTrue("点击后按钮禁用", !panel.isBackButtonEnabled(), "");
            assertTrue("点击后标志 backSent", panel.isBackSent(), "");
            assertTrue("状态文字“等待其他玩家…”", panel.getStatusText().startsWith("等待其他玩家…（"),
                    panel.getStatusText());
            panel.getBackButton().doClick(); // 禁用/重复无效果
            panel.getBackButton().doClick();
            assertEquals("重复点击不重复发送", 1, client.sentOfType(MessageType.BACK_TO_ROOM).size());
        });
        assertTrue("倒计时继续至结束停止",
                waitUntil(() -> edtGet(() -> !frame.getResultPanel().isCountdownRunning()), 3000));
        Thread.sleep(120);
        edtRun(() -> {
            assertEquals("已点击返回后到 0 不再自动重复发送", 1, client.sentOfType(MessageType.BACK_TO_ROOM).size());
            assertEquals("剩余秒数到 0", 0, frame.getResultPanel().getRemainingSeconds());
            assertEquals("结束状态文字", "等待其他玩家…", frame.getResultPanel().getStatusText());
        });
        edtRun(frame::shutdown);
    }

    /** 无人点击时 15 秒（测试注入短时间）到 0 自动发送 BACK_TO_ROOM 一次并禁用按钮。 */
    private static void testAutoReturnAtZeroOnce() throws Exception {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> frame.getResultPanel().setCountdownForTest(2, 25));
        enterResult(frame);
        edtRun(() -> {
            ResultPanel panel = frame.getResultPanel();
            assertTrue("倒计时运行中", panel.isCountdownRunning(), "");
            assertTrue("尚未发送 BACK_TO_ROOM", client.sentOfType(MessageType.BACK_TO_ROOM).isEmpty(), "");
            assertEquals("返回按钮初始可用", true, panel.isBackButtonEnabled());
        });
        assertTrue("自动返回发送 BACK_TO_ROOM",
                waitUntil(() -> client.sentOfType(MessageType.BACK_TO_ROOM).size() == 1, 3000));
        edtRun(() -> {
            ResultPanel panel = frame.getResultPanel();
            assertTrue("自动发送后倒计时停止", !panel.isCountdownRunning(), "");
            assertTrue("自动发送后按钮禁用", !panel.isBackButtonEnabled(), "");
            assertTrue("自动发送标志置位", panel.isBackSent(), "");
            assertEquals("自动发送后状态文字", "等待其他玩家…", panel.getStatusText());
        });
        Thread.sleep(120);
        edtRun(() -> assertEquals("自动返回只发送一次",
                1, client.sentOfType(MessageType.BACK_TO_ROOM).size()));
        edtRun(frame::shutdown);
    }

    /** 离开按钮发送 LEAVE_ROOM 一次、禁用并立即停止倒计时；收到 ERROR 时停止计时器并显示中文原因。 */
    private static void testLeaveButtonAndErrorStopCountdown() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> frame.getResultPanel().setCountdownForTest(15, 1000));
        enterResult(frame);
        edtRun(() -> {
            ResultPanel panel = frame.getResultPanel();
            assertTrue("初始倒计时运行", panel.isCountdownRunning(), "");
            panel.getLeaveButton().doClick();
            assertEquals("点击离开发送 LEAVE_ROOM", 1, client.sentOfType(MessageType.LEAVE_ROOM).size());
            assertTrue("离开按钮禁用", !panel.isLeaveButtonEnabled(), "");
            assertTrue("离开后倒计时立即停止", !panel.isCountdownRunning(), "");
            panel.getLeaveButton().doClick();
            assertEquals("离开不重复发送", 1, client.sentOfType(MessageType.LEAVE_ROOM).size());
        });

        // 新的 RESULT 下收到 ERROR：停止计时器并显示中文原因
        TestGameClient client2 = new TestGameClient();
        client2.connected = true;
        MainFrame frame2 = edt(() -> new MainFrame(client2, false));
        edtRun(() -> frame2.getResultPanel().setCountdownForTest(15, 1000));
        enterResult(frame2);
        edtRun(() -> {
            assertTrue("新结算倒计时运行", frame2.getResultPanel().isCountdownRunning(), "");
            frame2.onMessage(new Message(MessageType.ERROR, "417", "LEAVE_ROOM", "x"));
            assertEquals("ERROR 后仍 RESULT", MainFrame.Screen.RESULT, frame2.getCurrentScreen());
            assertTrue("ERROR 后倒计时已停", !frame2.getResultPanel().isCountdownRunning(), "");
            assertEquals("ERROR 中文提示", "当前状态无法执行该操作", frame2.getResultPanel().getMessage());
        });
        edtRun(frame2::shutdown);
        edtRun(frame::shutdown);
    }

    // ---------------- 辅助 ----------------

    private static void enterResult(MainFrame frame) {
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7",
                    "7:alice:0;8:bob:0"));
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "7",
                    "7,1,100,1;8,0,90,0"));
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

    private static <T> T edtGet(java.util.concurrent.Callable<T> action) {
        return edt(action);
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

    private static void check(String name, boolean ok, String detail) {
        assertTrue(name, ok, detail);
    }

    private static void assertTrue(String name, boolean ok) {
        assertTrue(name, ok, "");
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        assertTrue(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }
}
