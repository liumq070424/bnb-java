package bnb.client.ui;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * C-04 {@link LobbyPanel} 测试：房间名/昵称校验、ROOM_LIST 解析（空列表/格式异常行）、房间状态/人数显示、
 * 自动刷新与选中保持、按钮可用性、创建/加入请求期间禁用与 ERROR 恢复并立即 LIST_ROOMS、
 * 离开大厅停止定时器、退出登录清理。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.LobbyPanelTest}。
 */
public final class LobbyPanelTest {

    private static int passed = 0;
    private static int failed = 0;

    private LobbyPanelTest() {
    }

    public static void main(String[] args) {
        try {
            testRoomListParsingAndDisplay();
            testRefreshTimerAndSelectionPreserved();
            testJoinCreateButtonsAndErrors();
            testLogoutAndLeaveLobbyStopsTimer();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] LobbyPanelTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("LobbyPanelTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** ROOM_LIST 解析：空列表、排序、状态/人数显示、异常行跳过并记录。 */
    private static void testRoomListParsingAndDisplay() {
        List<LobbyPanel.RoomRow> empty = LobbyPanel.parseRoomList("");
        assertTrue("空 rooms 字段解析为空列表", empty.isEmpty() && LobbyPanel.parseRoomList(null).isEmpty(), "");
        String raw = "3,roomC,1,4,WAITING,5;bad-line;1,roomA,2,4,PLAYING,7;"
                + "2,roomB,0,4,RESULT,8;4,roomD,x,4,WAITING,9;5,roomE,1,4,UNKNOWN,10;6,roomF,3,4,WAITING,11";
        List<LobbyPanel.RoomRow> rows = LobbyPanel.parseRoomList(raw);
        assertEquals("跳过异常行后剩 4 行", 4, rows.size());
        assertEquals("按房间号升序", "1,2,3,6",
                rows.get(0).roomId() + "," + rows.get(1).roomId() + "," + rows.get(2).roomId() + "," + rows.get(3).roomId());
        assertEquals("PLAYING 中文", "游戏中", rows.get(0).stateLabel());
        assertEquals("RESULT 中文", "结算中", rows.get(1).stateLabel());
        assertEquals("WAITING 中文", "等待中", rows.get(2).stateLabel());
        assertEquals("解析房间名字段", "roomC", rows.get(2).roomName());
        assertEquals("解析 hostId", 7, rows.get(0).hostId());

        // 大厅界面显示
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
        });
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            assertEquals("进入大厅顶部玩家标签", "当前玩家：alice（7）", lobby.getPlayerLabelText());
            assertEquals("空列表列数 0", 0, lobby.getTableRowCount());
            assertTrue("空列表显示提示", lobby.isEmptyHintVisible(), "");
            assertEquals("空列表提示文本", "暂无房间，点击创建房间开始游戏", lobby.getEmptyHintText());
            assertTrue("无选中时加入按钮禁用", !lobby.getJoinButton().isEnabled(), "");
            assertTrue("创建/刷新按钮可用", lobby.getCreateButton().isEnabled() && lobby.getRefreshButton().isEnabled(), "");
            assertEquals("进入大厅立即发送 LIST_ROOMS", 1, client.sentOfType(MessageType.LIST_ROOMS).size());
            assertTrue("进入大厅启动刷新定时器", lobby.isRefreshTimerRunning(), "");
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LIST, raw)));
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            assertEquals("表格 4 行", 4, lobby.getTableRowCount());
            assertTrue("非空列表隐藏空提示", !lobby.isEmptyHintVisible(), "");
            assertEquals("列：房间号", 1, lobby.getTableValueAt(0, 0));
            assertEquals("列：房间名", "roomA", lobby.getTableValueAt(0, 1));
            assertEquals("列：人数 cur/4", "2/4", lobby.getTableValueAt(0, 2));
            assertEquals("列：状态中文", "游戏中", lobby.getTableValueAt(0, 3));
            assertEquals("列：结算状态", "结算中", lobby.getTableValueAt(1, 3));
            assertEquals("列：等待状态", "等待中", lobby.getTableValueAt(2, 3));
            assertEquals("列：人数 3/4", "3/4", lobby.getTableValueAt(3, 2));
        });
        // 再次收到空列表
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LIST, "")));
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            assertEquals("空列表清空表格", 0, lobby.getTableRowCount());
            assertTrue("空列表重新显示提示", lobby.isEmptyHintVisible(), "");
            assertTrue("空列表加入按钮禁用", !lobby.getJoinButton().isEnabled(), "");
        });
        edtRun(frame::shutdown);
    }

    /** 定时刷新（2000ms 自动发送 LIST_ROOMS）与刷新后按房间号保持选中；选中房间消失则清空选择。 */
    private static void testRefreshTimerAndSelectionPreserved() throws Exception {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
        });
        int sentAfterEnter = client.sentOfType(MessageType.LIST_ROOMS).size();
        assertTrue("定时器 2000ms 后自动发送再次 LIST_ROOMS",
                waitUntil(() -> client.sentOfType(MessageType.LIST_ROOMS).size() > sentAfterEnter, 4000));

        String list1 = "1,roomA,1,4,WAITING,7;2,roomB,2,4,PLAYING,8;3,roomC,1,4,WAITING,9";
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LIST, list1)));
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            lobby.selectRoomRow(1); // roomId=2 PLAYING
            assertEquals("选中 PLAYING 行房间号 2", 2, lobby.getSelectedRoomId());
            assertTrue("选中 PLAYING 行加入按钮禁用", !lobby.getJoinButton().isEnabled(), "");
            lobby.selectRoomRow(2); // roomId=3 WAITING
            assertEquals("选中 WAITING 行房间号 3", 3, lobby.getSelectedRoomId());
            assertTrue("选中 WAITING 行加入按钮可用", lobby.getJoinButton().isEnabled(), "");
        });
        String list2 = "1,roomA,2,4,WAITING,7;2,roomB,3,4,PLAYING,8;3,roomC,1,4,WAITING,9";
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LIST, list2)));
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            assertEquals("刷新后选中房间号仍为 3", 3, lobby.getSelectedRoomId());
            assertEquals("刷新后选中行位置保持", 2, lobby.getRoomTable().getSelectedRow());
            assertEquals("刷新后人数更新", "2/4", lobby.getTableValueAt(0, 2));
            assertTrue("刷新后选中 WAITING 加入按钮仍可用", lobby.getJoinButton().isEnabled(), "");
        });
        String list3 = "1,roomA,2,4,WAITING,7;2,roomB,3,4,PLAYING,8";
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LIST, list3)));
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            assertTrue("选中房间消失后选择清空", lobby.getSelectedRoomId() == null, "");
            assertTrue("选择清空后加入按钮禁用", !lobby.getJoinButton().isEnabled(), "");
        });
        edtRun(frame::shutdown);
    }

    /** 创建/加入按钮可用性、请求期间禁用、ERROR req JOIN/CREATE_ROOM 中文提示并立即 LIST_ROOMS。 */
    private static void testJoinCreateButtonsAndErrors() {
        assertTrue("合法房间名", LobbyPanel.isValidRoomName("房间_1") && LobbyPanel.isValidRoomName("abc"));
        assertTrue("非法房间名拒绝",
                !LobbyPanel.isValidRoomName(null) && !LobbyPanel.isValidRoomName(" ")
                        && !LobbyPanel.isValidRoomName("a b") && !LobbyPanel.isValidRoomName("a|b")
                        && !LobbyPanel.isValidRoomName("abcdefghijklm"), "");

        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        FakeDialogService dialogs = new FakeDialogService();
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.getLobbyPanel().setDialogService(dialogs);
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LIST,
                "1,wait,1,4,WAITING,7;2,playing,2,4,PLAYING,8;3,result,0,4,RESULT,9")));

        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            // 未选中不能加入
            lobby.joinSelectedRoom();
            assertTrue("未选中给出提示", lobby.getMessage().contains("请先选择"), lobby.getMessage());
            assertEquals("未选中不发 JOIN", 0, client.sentOfType(MessageType.JOIN).size());
            // 选中 PLAYING 给出提示不发 JOIN
            lobby.selectRoomRow(1);
            assertTrue("PLAYING 行加入按钮禁用", !lobby.getJoinButton().isEnabled(), "");
            lobby.joinSelectedRoom();
            assertTrue("非 WAITING 房间给出提示", lobby.getMessage().contains("等待"), lobby.getMessage());
            assertEquals("非 WAITING 不发 JOIN", 0, client.sentOfType(MessageType.JOIN).size());
        });

        // 选中 WAITING 行加入：请求期间按钮禁用，收到 ERROR 412 后恢复并立即 LIST_ROOMS
        edtRun(() -> frame.getLobbyPanel().selectRoomRow(0));
        int listBefore = client.sentOfType(MessageType.LIST_ROOMS).size();
        edtRun(() -> frame.getLobbyPanel().getJoinButton().doClick());
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            assertEquals("发送 JOIN|1", "1", client.lastSent().getField(0));
            assertEquals("请求期间禁用创建/加入/刷新",
                    "false,false,false",
                    lobby.getCreateButton().isEnabled() + "," + lobby.getJoinButton().isEnabled()
                            + "," + lobby.getRefreshButton().isEnabled());
            lobby.joinSelectedRoom(); // 重复点击忽略
            assertEquals("请求期间不重复 JOIN", 1, client.sentOfType(MessageType.JOIN).size());
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "412", "JOIN", "房间已满")));
        edtRun(() -> {
            LobbyPanel lobby = frame.getLobbyPanel();
            assertEquals("ERROR 412 中文提示", "房间已满（最多 4 人）", lobby.getMessage());
            assertTrue("ERROR 后创建/刷新按钮恢复", lobby.getCreateButton().isEnabled() && lobby.getRefreshButton().isEnabled(), "");
            assertTrue("ERROR 后选中 WAITING 行加入按钮恢复", lobby.getJoinButton().isEnabled(), "");
            assertEquals("ERROR 后立即 LIST_ROOMS", listBefore + 1, client.sentOfType(MessageType.LIST_ROOMS).size());
        });

        // 其他错误码：411/413/400/410 中文提示并刷新列表
        int[] codes = {411, 413, 400, 410};
        String[] texts = {"房间不存在或已解散", "房间正在游戏中，暂时无法加入", "请求格式错误", "你已在房间中"};
        for (int i = 0; i < codes.length; i++) {
            final int code = codes[i];
            final String expected = texts[i];
            int joins = client.sentOfType(MessageType.JOIN).size();
            edtRun(() -> frame.getLobbyPanel().getJoinButton().doClick());
            assertEquals("再次加入发送 JOIN", joins + 1, client.sentOfType(MessageType.JOIN).size());
            int lists = client.sentOfType(MessageType.LIST_ROOMS).size();
            edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, String.valueOf(code), "JOIN", "x")));
            edtRun(() -> assertEquals("JOIN 错误码 " + code + " 中文", expected,
                    frame.getLobbyPanel().getMessage()));
            assertEquals("JOIN 错误码 " + code + " 后立即 LIST_ROOMS", lists + 1,
                    client.sentOfType(MessageType.LIST_ROOMS).size());
        }

        // CREATE_ROOM：非法输入在对话框提示且不发包；取消不发包；合法发送并禁用按钮；ERROR 恢复并刷新
        edtRun(() -> {
            dialogs.nextPrompt = "bad name";
            frame.getLobbyPanel().getCreateButton().doClick();
            assertEquals("非法房间名不发送 CREATE_ROOM", 0, client.sentOfType(MessageType.CREATE_ROOM).size());
            assertTrue("非法房间名在对话框内提示",
                    dialogs.lastMessage != null && dialogs.lastMessage.contains("房间名不合法"), String.valueOf(dialogs.lastMessage));
            assertTrue("非法输入后按钮仍可用", frame.getLobbyPanel().getCreateButton().isEnabled(), "");

            dialogs.nextPrompt = null; // 取消
            dialogs.lastMessage = null;
            frame.getLobbyPanel().getCreateButton().doClick();
            assertEquals("取消不发送 CREATE_ROOM", 0, client.sentOfType(MessageType.CREATE_ROOM).size());
            assertEquals("取消不弹错误提示", null, dialogs.lastMessage);

            dialogs.nextPrompt = "  newRoom ";
            frame.getLobbyPanel().getCreateButton().doClick();
            assertEquals("发送 CREATE_ROOM|newRoom（trim）", "newRoom", client.lastSent().getField(0));
            assertTrue("创建请求期间按钮禁用",
                    !frame.getLobbyPanel().getCreateButton().isEnabled()
                            && !frame.getLobbyPanel().getJoinButton().isEnabled(), "");
        });
        int listAfterCreate = client.sentOfType(MessageType.LIST_ROOMS).size();
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "400", "CREATE_ROOM", "x")));
        edtRun(() -> {
            assertEquals("CREATE_ROOM ERROR 400 中文", "请求格式错误", frame.getLobbyPanel().getMessage());
            assertTrue("CREATE_ROOM 错误后按钮恢复", frame.getLobbyPanel().getCreateButton().isEnabled(), "");
        });
        assertEquals("CREATE_ROOM 错误后立即 LIST_ROOMS", listAfterCreate + 1,
                client.sentOfType(MessageType.LIST_ROOMS).size());

        // ROOM_JOINED 由 MainFrame 切 ROOM 并停止大厅定时器
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "wait", "7", "7:alice:0")));
        edtRun(() -> {
            assertEquals("ROOM_JOINED 切 ROOM", MainFrame.Screen.ROOM, frame.getCurrentScreen());
            assertTrue("进入房间后大厅定时器停止", !frame.getLobbyPanel().isRefreshTimerRunning(), "");
        });
        edtRun(frame::shutdown);
    }

    /** 退出登录关闭连接并统一清理回 LOGIN；等待阶段离开大厅停定时器、reset 清理。 */
    private static void testLogoutAndLeaveLobbyStopsTimer() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_LIST, "1,roomA,1,4,WAITING,7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0"));
        });
        edtRun(() -> {
            assertTrue("进入房间停止大厅定时器", !frame.getLobbyPanel().isRefreshTimerRunning(), "");
            frame.onMessage(new Message(MessageType.ROOM_LEFT, "1"));
        });
        edtRun(() -> {
            assertEquals("ROOM_LEFT 回 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
            assertTrue("回到大厅重新启动定时器", frame.getLobbyPanel().isRefreshTimerRunning(), "");
            assertEquals("ROOM_LEFT 后大厅重置为空列表", 0, frame.getLobbyPanel().getTableRowCount());
            assertEquals("ROOM_LEFT 后立即 LIST_ROOMS",
                    MessageType.LIST_ROOMS, client.lastSent().getType());
            frame.getLobbyPanel().getLogoutButton().doClick();
        });
        edtRun(() -> {
            assertEquals("退出登录切回 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
            assertEquals("退出登录清理 playerId", 0, frame.getPlayerId());
            assertEquals("退出登录清理房间", 0, frame.getRoomId());
            assertEquals("退出登录停止大厅定时器", false, frame.getLobbyPanel().isRefreshTimerRunning());
            assertTrue("退出登录关闭连接（LOGOUT）", client.closeReasons.contains("LOGOUT"), client.closeReasons.toString());
        });
        edtRun(frame::shutdown);
    }

    // ---------------- 辅助 ----------------

    private static final class FakeDialogService implements LobbyPanel.DialogService {
        String nextPrompt;
        String lastPrompt;
        String lastMessage;

        @Override
        public String prompt(String title, String message, String initialValue) {
            lastPrompt = message;
            return nextPrompt;
        }

        @Override
        public void message(String title, String message) {
            lastMessage = message;
        }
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
