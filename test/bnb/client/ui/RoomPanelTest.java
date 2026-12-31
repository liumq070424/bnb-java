package bnb.client.ui;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.util.concurrent.atomic.AtomicReference;

/**
 * C-05 {@link RoomPanel} 测试：players 解析顺序与房主标记、4 槽位/空槽位、开始按钮可用性
 * （1 人/有人未准备/全员准备）、非房主 ready 状态与不乐观更新、聊天校验/过滤/不本地回显、
 * 离开按钮禁用与 ERROR 恢复、ROOM_LEFT/重新进入 reset 清空、ERROR 411 由 MainFrame 统一回大厅。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.RoomPanelTest}。
 */
public final class RoomPanelTest {

    private static int passed = 0;
    private static int failed = 0;

    private RoomPanelTest() {
    }

    public static void main(String[] args) {
        try {
            testSlotsOrderHostMarkerAndStartButtonAvailability();
            testNonHostReadyNoOptimisticUpdateAndHostTransfer();
            testChatValidationFilteringAndNoLocalEcho();
            testLeaveErrorRecoveryResetAndError411();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] RoomPanelTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("RoomPanelTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 4 槽位顺序/房主标记/准备状态/空槽位；开始按钮仅在人数≥2 且非房主全准备时可用并显示原因。 */
    private static void testSlotsOrderHostMarkerAndStartButtonAvailability() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0"));
            acknowledgeRules(frame);
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("顶部房间标题", "房间：roomA（#1）", room.getHeaderText());
            assertEquals("槽位 0 显示房主与未准备", "alice [房主] - 未准备", room.getSlotText(0));
            assertEquals("槽位 1 空槽位", "等待加入…", room.getSlotText(1));
            assertEquals("槽位 2 空槽位", "等待加入…", room.getSlotText(2));
            assertEquals("槽位 3 空槽位", "等待加入…", room.getSlotText(3));
            assertTrue("房主显示开始按钮", room.isStartButtonVisible(), "");
            assertTrue("房主隐藏准备按钮", !room.isReadyButtonVisible(), "");
            assertTrue("1 人时开始按钮禁用", !room.isStartButtonEnabled(), "");
            assertEquals("1 人时提示", "至少需要 2 名玩家", room.getHintText());
            room.submitStart();
            assertEquals("按钮禁用时不发 START_GAME", 0, client.sentOfType(MessageType.START_GAME).size());
        });

        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:0")));
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("槽位 1 显示 bob 未准备", "bob - 未准备", room.getSlotText(1));
            assertTrue("有人未准备开始按钮禁用", !room.isStartButtonEnabled(), "");
            assertEquals("有人未准备提示", "还有玩家未准备", room.getHintText());
            room.getStartButton().doClick();
            assertEquals("禁用时点击不发 START_GAME", 0, client.sentOfType(MessageType.START_GAME).size());
        });

        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:1;9:carol:0")));
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("槽位 2 按顺序显示 carol", "carol - 未准备", room.getSlotText(2));
            assertEquals("槽位 3 仍为空", "等待加入…", room.getSlotText(3));
            assertEquals("加入第三位未准备玩家仍提示未准备", "还有玩家未准备", room.getHintText());
            assertTrue("仍不可开始", !room.isStartButtonEnabled(), "");
        });

        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:1;9:carol:1")));
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertTrue("人数≥2 且非房主全准备开始按钮可用", room.isStartButtonEnabled(), "");
            assertEquals("全员准备后无提示", "", room.getHintText());
            room.getStartButton().doClick();
            assertEquals("房主点击发送 START_GAME", 1, client.sentOfType(MessageType.START_GAME).size());
        });
        edtRun(frame::shutdown);
    }

    /** 非房主 ready 状态按钮文字随 ROOM_UPDATE 更新，点击只发送 READY 不乐观更新；房主转移后显示准备按钮。 */
    private static void testNonHostReadyNoOptimisticUpdateAndHostTransfer() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("bob");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "8"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7",
                    "7:alice:0;8:bob:0"));
            acknowledgeRules(frame);
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertTrue("非房主隐藏开始按钮", !room.isStartButtonVisible(), "");
            assertTrue("非房主显示准备按钮", room.isReadyButtonVisible(), "");
            assertEquals("初始准备按钮文字", "准备", room.getReadyButtonText());
            room.getReadyButton().doClick();
            assertEquals("点击发送 READY|1", "1", client.lastSent().getField(0));
            assertEquals("未收到 ROOM_UPDATE 前不做乐观更新（仍显示准备）", "准备", room.getReadyButtonText());
            room.submitReady();
            assertEquals("重复发送仍按当前状态 READY|1", "1", client.lastSent().getField(0));
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:1")));
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("收到 ROOM_UPDATE 后按钮变取消准备", "取消准备", room.getReadyButtonText());
            room.submitReady();
            assertEquals("点击取消准备发送 READY|0", "0", client.lastSent().getField(0));
            assertEquals("未收到 ROOM_UPDATE 前仍显示取消准备", "取消准备", room.getReadyButtonText());
        });
        // 房主变为 bob：显示开始按钮、隐藏准备按钮；alice 变成普通成员未准备
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "8",
                "8:bob:1;7:alice:0")));
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("槽位 0 为新房主 bob", "bob [房主] - 已准备", room.getSlotText(0));
            assertEquals("槽位 1 为普通成员 alice", "alice - 未准备", room.getSlotText(1));
            assertTrue("新房主显示开始按钮并隐藏准备", room.isStartButtonVisible() && !room.isReadyButtonVisible(), "");
            assertTrue("非房主 alice 未准备不可开始", !room.isStartButtonEnabled(), "");
            assertEquals("提示有人未准备", "还有玩家未准备", room.getHintText());
        });
        edtRun(frame::shutdown);
    }

    /** 聊天文本校验、输入过滤/100 字符限制、发送清空/不本地回显、服务端 CHAT 广播追加一次。 */
    private static void testChatValidationFilteringAndNoLocalEcho() {
        assertTrue("聊天合法文本", RoomPanel.isValidChatText("hello 世界")
                && RoomPanel.isValidChatText("字".repeat(100)));
        assertTrue("聊天非法文本拒绝",
                !RoomPanel.isValidChatText(null) && !RoomPanel.isValidChatText("   ")
                        && !RoomPanel.isValidChatText("字".repeat(101))
                        && !RoomPanel.isValidChatText("a|b") && !RoomPanel.isValidChatText("a\nb")
                        && !RoomPanel.isValidChatText("a\tb"), "");

        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
            acknowledgeRules(frame);
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            // 输入过滤：拒绝 | 与控制字符；超过 100 字符截断
            room.setChatInput("a|b\nc\td");
            assertEquals("输入过滤 | 与控制字符", "abcd", room.getChatInputText());
            room.setChatInput("x".repeat(120));
            assertEquals("输入最多 100 字符", 100, room.getChatInputText().length());
            room.setChatInput("");
            room.setChatInput("   ");
            room.submitChat();
            assertEquals("空白聊天不发送并提示", 0, client.sentOfType(MessageType.CHAT).size());
            assertEquals("空白聊天提示", "消息内容不合法或超过 100 字", room.getMessage());

            room.setChatInput("hello");
            room.submitChat();
            assertEquals("发送 CHAT|hello", "hello", client.lastSent().getField(0));
            assertEquals("发送后清空输入框", "", room.getChatInputText());
            assertEquals("不在本地回显", "", room.getChatText());
        });
        // 服务端广播（他人）
        edtRun(() -> frame.onMessage(new Message(MessageType.CHAT, "8", "bob", "大家好")));
        edtRun(() -> assertEquals("他人聊天追加一次", "[bob] 大家好\n", frame.getRoomPanel().getChatText()));
        // 自己发送后等待服务端广播（含自己）才追加一次
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            room.setChatInput("我来了");
            room.getSendButton().doClick();
            assertEquals("发送自己聊天", "我来了", client.lastSent().getField(0));
            assertEquals("自己发送后仍不本地回显", "[bob] 大家好\n", room.getChatText());
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.CHAT, "7", "alice", "我来了")));
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("服务端广播含自己后追加一次", "[bob] 大家好\n[alice] 我来了\n", room.getChatText());
            room.setChatInput("按回车发送");
            room.getChatInputField().postActionEvent();
            assertEquals("聊天输入框回车发送", "按回车发送", client.lastSent().getField(0));
            assertEquals("回车发送后清空输入框", "", room.getChatInputText());
        });
        edtRun(frame::shutdown);
    }

    /** 离开按钮禁用、ERROR 恢复、ROOM_LEFT 回大厅、重新进入 reset 清空、ERROR 411 统一回大厅并刷新。 */
    private static void testLeaveErrorRecoveryResetAndError411() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("bob");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "8"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
            acknowledgeRules(frame);
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            room.appendChat(7, "alice", "旧消息");
            room.setChatInput("草稿");
            room.showMessage("旧错误");
            assertTrue("初始离开按钮可用", room.isLeaveButtonEnabled(), "");
            room.getLeaveButton().doClick();
            assertEquals("离开发送 LEAVE_ROOM", MessageType.LEAVE_ROOM, client.lastSent().getType());
            assertTrue("离开请求后按钮禁用", !room.isLeaveButtonEnabled(), "");
            room.submitLeave();
            assertEquals("请求期间不重复 LEAVE_ROOM", 1, client.sentOfType(MessageType.LEAVE_ROOM).size());
        });
        // 即使收到 ROOM_UPDATE，离开请求未恢复前按钮仍禁用
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:1")));
        edtRun(() -> assertTrue("离开等待期间 ROOM_UPDATE 不禁用状态", !frame.getRoomPanel().isLeaveButtonEnabled(), ""));
        // ERROR LEAVE_ROOM：恢复按钮并显示中文原因
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "417", "LEAVE_ROOM", "x")));
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("LEAVE_ROOM ERROR 中文", "当前状态无法执行该操作", room.getMessage());
            assertTrue("ERROR 后离开按钮恢复", room.isLeaveButtonEnabled(), "");
            room.submitLeave();
            assertEquals("ERROR 后可再次发送 LEAVE_ROOM", 2, client.sentOfType(MessageType.LEAVE_ROOM).size());
        });
        // 其他 Room 错误码显示在提示区并恢复按钮
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "417", "READY", "x")));
        edtRun(() -> {
            assertEquals("READY ERROR 中文", "当前状态无法执行该操作", frame.getRoomPanel().getMessage());
            assertTrue("READY ERROR 后准备按钮仍可用", frame.getRoomPanel().isReadyButtonEnabled(), "");
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "415", "START_GAME", "x")));
        edtRun(() -> assertEquals("START_GAME ERROR 中文", "只有房主可以开始游戏", frame.getRoomPanel().getMessage()));
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "405", "CHAT", "x")));
        edtRun(() -> assertEquals("CHAT ERROR 中文",
                "消息内容不合法或超过 100 字", frame.getRoomPanel().getMessage()));

        // ROOM_LEFT：MainFrame 切 LOBBY；重新进入房间 reset 清空聊天/输入/提示/按钮状态
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LEFT, "1")));
        edtRun(() -> {
            assertEquals("ROOM_LEFT 回 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
            assertEquals("回到大厅发送 LIST_ROOMS", MessageType.LIST_ROOMS, client.lastSent().getType());
        });
        edtRun(() -> {
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "2", "roomB", "7",
                    "7:alice:0;8:bob:0"));
            acknowledgeRules(frame);
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("重新进入房间标题更新", "房间：roomB（#2）", room.getHeaderText());
            assertEquals("reset 清空聊天记录", "", room.getChatText());
            assertEquals("reset 清空聊天输入", "", room.getChatInputText());
            assertEquals("reset 清空错误提示", "", room.getMessage());
            assertTrue("reset 恢复离开按钮可用", room.isLeaveButtonEnabled(), "");
            assertEquals("新房间槽位 2 空", "等待加入…", room.getSlotText(2));
            assertTrue("新房间 ready 面板状态正确", room.isReadyButtonVisible() && !room.isStartButtonVisible(), "");
        });

        // ERROR 411：MainFrame 统一清空房间回大厅并立即 LIST_ROOMS，大厅显示中文原因
        int listsBefore = client.sentOfType(MessageType.LIST_ROOMS).size();
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "411", "LEAVE_ROOM", "房间不存在或已解散")));
        edtRun(() -> {
            assertEquals("ERROR 411 回 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
            assertEquals("ERROR 411 清空 roomId", 0, frame.getRoomId());
            assertEquals("ERROR 411 清空 idToName", 0, frame.getIdToName().size());
            assertEquals("ERROR 411 大厅显示中文原因", "房间不存在或已解散", frame.getLobbyPanel().getMessage());
            assertEquals("ERROR 411 立即 LIST_ROOMS", listsBefore + 1, client.sentOfType(MessageType.LIST_ROOMS).size());
        });
        edtRun(frame::shutdown);
    }

    // ---------------- 辅助 ----------------

    /** 点击规则页“我已知晓”关闭赛前规则卡片（原有房间操作测试先确认规则）。 */
    private static void acknowledgeRules(MainFrame frame) {
        RoomPanel room = frame.getRoomPanel();
        if (room.isRulesVisible()) {
            room.getRulesPanel().getAcknowledgeButton().doClick();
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
