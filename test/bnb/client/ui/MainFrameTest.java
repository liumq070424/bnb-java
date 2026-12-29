package bnb.client.ui;

import bnb.client.net.ClientListener;
import bnb.client.net.GameClient;
import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * C-02 {@link MainFrame} 不依赖真实显示的状态机测试（windowed=false，不创建 JFrame / 不显示窗口）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.MainFrameTest}。
 * 覆盖：五界面迁移、面板单例与 reset 调用、RESULT 返回判断、ROOM 自身不在成员列表回大厅、
 * idToName 更新、断线/KICKED 清理与中文原因、重复/乱序/不适用消息忽略、窗口关闭先 close。
 */
public final class MainFrameTest {

    private static int passed = 0;
    private static int failed = 0;

    private MainFrameTest() {
    }

    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            testInitialStateAndFullFiveScreenFlow();
            testResultReturnDecisionAndRoomSelfMissing();
            testDuplicateOutOfOrderAndInapplicableMessagesIgnored();
            testGameRoomUpdateIdToNameAndDisconnectCleanup();
            testKickedAndDisconnectedReasonsAndReLogin();
            testShowLoginMessageAndShutdown();
        });

        System.out.println("========================================");
        System.out.println("MainFrameTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 启动显示 LOGIN；按 LOGIN→LOBBY→ROOM→GAME→RESULT→ROOM→GAME→LOBBY→LOGIN 全流程迁移，面板单例复用且切入前 reset。 */
    private static void testInitialStateAndFullFiveScreenFlow() {
        RecordingGameClient client = new RecordingGameClient();
        MainFrame frame = new MainFrame(client, false);
        ClientPanel login = frame.getPanel(MainFrame.Screen.LOGIN);
        ClientPanel lobby = frame.getPanel(MainFrame.Screen.LOBBY);
        ClientPanel room = frame.getPanel(MainFrame.Screen.ROOM);
        ClientPanel game = frame.getPanel(MainFrame.Screen.GAME);
        ClientPanel result = frame.getPanel(MainFrame.Screen.RESULT);
        check("五个界面面板单例非空且互不相同",
                login != null && lobby != null && room != null && game != null && result != null
                        && login != lobby && lobby != room && room != game && game != result, "");
        assertEquals("启动显示 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        assertEquals("启动 LOGIN reset 1 次", 1, login.getResetCount());
        assertEquals("其他面板未 reset", 0, lobby.getResetCount() + room.getResetCount()
                + game.getResetCount() + result.getResetCount());
        assertEquals("初始 playerId=0", 0, frame.getPlayerId());
        assertEquals("初始未发送消息", 0, client.sent.size());

        // LOGIN_OK → 保存 playerId/昵称、切 LOBBY、发送 LIST_ROOMS
        frame.setNickname("alice");
        frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
        assertEquals("LOGIN_OK 切 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
        assertEquals("保存 playerId=7", 7, frame.getPlayerId());
        assertEquals("保存昵称 alice", "alice", frame.getPlayerName());
        assertEquals("进入 LOBBY reset 1 次", 1, lobby.getResetCount());
        assertEquals("发送 1 条消息", 1, client.sent.size());
        assertEquals("发送 LIST_ROOMS", MessageType.LIST_ROOMS, client.sent.get(0).getType());

        // ROOM_JOINED → 保存房间/idToName、切 ROOM
        String players2 = "7:alice:0;8:bob:0";
        frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", players2));
        assertEquals("ROOM_JOINED 切 ROOM", MainFrame.Screen.ROOM, frame.getCurrentScreen());
        assertEquals("保存 roomId=1", 1, frame.getRoomId());
        assertEquals("保存 roomName=roomA", "roomA", frame.getRoomName());
        assertEquals("保存 hostId=7", 7, frame.getHostId());
        assertEquals("ROOM 成员 2 人", 2, frame.getRoomPlayers().size());
        assertEquals("idToName 2 项", Map.of(7, "alice", 8, "bob"), frame.getIdToName());
        assertEquals("进入 ROOM reset 1 次", 1, room.getResetCount());

        // ROOM_UPDATE → 更新 idToName/房间信息，不切界面不 reset
        frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:1;8:bob:0;9:carol:0"));
        assertEquals("ROOM_UPDATE 停留 ROOM", MainFrame.Screen.ROOM, frame.getCurrentScreen());
        assertEquals("idToName 更新为 3 人", Map.of(7, "alice", 8, "bob", 9, "carol"), frame.getIdToName());
        assertEquals("成员更新为 3 人", 3, frame.getRoomPlayers().size());
        check("alic ready=1 更新", frame.getRoomPlayers().get(0).ready(), "");
        assertEquals("同一界面更新不重复 reset", 1, room.getResetCount());
        assertEquals("ROOM_UPDATE 不发送额外消息", 1, client.sent.size());

        // GAME_START → 保存房间/对局信息、切 GAME 并 reset
        frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
        assertEquals("GAME_START 切 GAME", MainFrame.Screen.GAME, frame.getCurrentScreen());
        assertEquals("保存 countdown=3000", 3000, frame.getCountdownMs());
        assertEquals("保存 limit=180000", 180000, frame.getLimitMs());
        assertEquals("进入 GAME reset 1 次", 1, game.getResetCount());
        assertEquals("GAME 中房间信息保留", "roomA", frame.getRoomName());

        // GAME_OVER → 保存 reason/winner/stats、切 RESULT
        String stats = "7,2,120500,1;8,0,118300,0";
        frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "7", stats));
        assertEquals("GAME_OVER 切 RESULT", MainFrame.Screen.RESULT, frame.getCurrentScreen());
        assertEquals("保存 gameOverReason", "LAST_SURVIVOR", frame.getGameOverReason());
        assertEquals("保存 winner", 7, frame.getWinnerId());
        assertEquals("保存 stats", stats, frame.getStats());
        assertEquals("进入 RESULT reset 1 次", 1, result.getResetCount());
        check("未发送 BACK_TO_ROOM", !frame.hasSentBackToRoom(), "");

        // RESULT 收到 ROOM_UPDATE 但未发送 BACK_TO_ROOM → 仅更新 idToName，停留 RESULT
        frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7",
                "7:alice:0;8:bob:0;10:dave:0"));
        assertEquals("未发送 BACK_TO_ROOM 停留 RESULT", MainFrame.Screen.RESULT, frame.getCurrentScreen());
        assertEquals("停留 RESULT 时仍更新 idToName", "dave", frame.getIdToName().get(10));
        assertEquals("RESULT 不重复 reset", 1, result.getResetCount());
        check("未发送 BACK_TO_ROOM 标志仍 false", !frame.hasSentBackToRoom(), "");

        // 发送 BACK_TO_ROOM 后收到包含自己的 ROOM_UPDATE → 切回 ROOM 并 reset
        frame.sendBackToRoom();
        check("sendBackToRoom 设置标志", frame.hasSentBackToRoom(), "");
        assertEquals("发送 BACK_TO_ROOM", MessageType.BACK_TO_ROOM,
                client.sent.get(client.sent.size() - 1).getType());
        frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7", "7:alice:0;8:bob:0"));
        assertEquals("已返回且自己在成员中 → 切回 ROOM", MainFrame.Screen.ROOM, frame.getCurrentScreen());
        check("切回 ROOM 后清除返回标志", !frame.hasSentBackToRoom(), "");
        assertEquals("ROOM 再次进入 reset 2 次", 2, room.getResetCount());

        // 再开一局 → GAME reset 2；ROOM_LEFT → 清空房间、切 LOBBY、发送 LIST_ROOMS
        frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
        assertEquals("再次 GAME_START 切 GAME", MainFrame.Screen.GAME, frame.getCurrentScreen());
        assertEquals("GAME 再次进入 reset 2 次", 2, game.getResetCount());
        frame.onMessage(new Message(MessageType.ROOM_LEFT, "1"));
        assertEquals("ROOM_LEFT 切 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
        assertEquals("进入 LOBBY 再次 reset 2 次", 2, lobby.getResetCount());
        assertEquals("ROOM_LEFT 清空 roomId", 0, frame.getRoomId());
        assertEquals("ROOM_LEFT 清空 roomName", "", frame.getRoomName());
        assertEquals("ROOM_LEFT 清空 idToName", 0, frame.getIdToName().size());
        assertEquals("ROOM_LEFT 后发送 LIST_ROOMS", MessageType.LIST_ROOMS,
                client.sent.get(client.sent.size() - 1).getType());
        check("面板单例复用未重建",
                frame.getPanel(MainFrame.Screen.LOGIN) == login
                        && frame.getPanel(MainFrame.Screen.LOBBY) == lobby
                        && frame.getPanel(MainFrame.Screen.ROOM) == room
                        && frame.getPanel(MainFrame.Screen.GAME) == game
                        && frame.getPanel(MainFrame.Screen.RESULT) == result, "");

        // 断线 → 清理全部会话状态、切 LOGIN 并显示中文原因
        frame.onDisconnected("SERVER_SHUTDOWN");
        assertEquals("断线切 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        assertEquals("LOGIN 再次进入 reset 2 次", 2, login.getResetCount());
        assertEquals("断线清理 playerId", 0, frame.getPlayerId());
        assertEquals("断线清理昵称", "", frame.getPlayerName());
        assertEquals("断线清理房间", 0, frame.getRoomId());
        assertEquals("断线清理 idToName", 0, frame.getIdToName().size());
        assertEquals("断线清理 GAME_OVER 数据", "", frame.getGameOverReason());
        assertEquals("断线显示中文原因", "服务器已关闭", login.getMessage());
    }

    /** RESULT：已发送 BACK_TO_ROOM 但自己不在成员列表仍停留 RESULT；ROOM 中自己不在成员列表回 LOBBY 并 LIST_ROOMS。 */
    private static void testResultReturnDecisionAndRoomSelfMissing() {
        // RESULT 已发送 BACK_TO_ROOM 但 ROOM_UPDATE 中没有自己 → 停留 RESULT
        RecordingGameClient client = new RecordingGameClient();
        MainFrame frame = new MainFrame(client, false);
        gotoResult(frame);
        frame.sendBackToRoom();
        frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7", "8:bob:0;9:carol:0"));
        assertEquals("已返回但自己不在成员中 → 停留 RESULT", MainFrame.Screen.RESULT, frame.getCurrentScreen());
        check("仍保留返回标志", frame.hasSentBackToRoom(), "");
        assertEquals("RESULT 未重复 reset", 1, frame.getPanel(MainFrame.Screen.RESULT).getResetCount());
        assertEquals("idToName 仍先更新", "carol", frame.getIdToName().get(9));

        // ROOM 中收到 ROOM_UPDATE 且自己不在成员列表 → 回 LOBBY、发送 LIST_ROOMS、清空房间状态
        RecordingGameClient client2 = new RecordingGameClient();
        MainFrame frame2 = new MainFrame(client2, false);
        gotoRoom(frame2);
        int sentBefore = client2.sent.size();
        frame2.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "8", "8:bob:0"));
        assertEquals("ROOM 中自己不在成员 → 回 LOBBY", MainFrame.Screen.LOBBY, frame2.getCurrentScreen());
        assertEquals("LOBBY reset 2 次（登录+被移出）", 2,
                frame2.getPanel(MainFrame.Screen.LOBBY).getResetCount());
        assertEquals("清空房间状态", 0, frame2.getRoomId());
        assertEquals("清空 idToName", 0, frame2.getIdToName().size());
        assertEquals("发送 LIST_ROOMS", sentBefore + 1, client2.sent.size());
        assertEquals("最后一条为 LIST_ROOMS", MessageType.LIST_ROOMS,
                client2.sent.get(client2.sent.size() - 1).getType());
    }

    /** 重复/乱序/不适用消息与字段缺失消息均忽略并记录，不抛异常、不重复创建面板/重复切换。 */
    private static void testDuplicateOutOfOrderAndInapplicableMessagesIgnored() {
        RecordingGameClient client = new RecordingGameClient();
        MainFrame frame = new MainFrame(client, false);
        ClientPanel login = frame.getPanel(MainFrame.Screen.LOGIN);
        ClientPanel lobby = frame.getPanel(MainFrame.Screen.LOBBY);

        // LOGIN 状态下各种不适用消息
        check("LOGIN 中 STATE 不抛异常", noThrow(() -> frame.onMessage(
                new Message(MessageType.STATE, "1", "0", "2960", "map", "", "", "", ""))), "");
        check("LOGIN 中 PONG 不抛异常", noThrow(() -> frame.onMessage(new Message(MessageType.PONG, "1"))), "");
        check("LOGIN 中 ROOM_JOINED 不抛异常", noThrow(() -> frame.onMessage(
                new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0"))), "");
        check("LOGIN 中 GAME_START 不抛异常", noThrow(() -> frame.onMessage(
                new Message(MessageType.GAME_START, "3000", "180000"))), "");
        check("LOGIN 中 GAME_OVER 不抛异常", noThrow(() -> frame.onMessage(
                new Message(MessageType.GAME_OVER, "TIMEOUT", "0", "1,0,1,1"))), "");
        check("LOGIN 中 ROOM_LEFT 不抛异常", noThrow(() -> frame.onMessage(
                new Message(MessageType.ROOM_LEFT, "1"))), "");
        check("LOGIN 中 ROOM_UPDATE 不抛异常", noThrow(() -> frame.onMessage(
                new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7", "7:alice:0"))), "");
        check("LOGIN 中非法 LOGIN_OK 被忽略", noThrow(() -> frame.onMessage(
                new Message(MessageType.LOGIN_OK, "not-int"))), "");
        assertEquals("以上消息均不切界面", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        assertEquals("不产生发送", 0, client.sent.size());
        assertEquals("LOGIN 不重复 reset", 1, login.getResetCount());
        assertEquals("未登录", 0, frame.getPlayerId());

        // 正常登录
        frame.setNickname("alice");
        frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
        assertEquals("登录后 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
        assertEquals("LOGIN_OK 发送 LIST_ROOMS", 1, client.sent.size());

        // 重复 LOGIN_OK、乱序房间/对局消息在 LOBBY 均忽略
        frame.onMessage(new Message(MessageType.LOGIN_OK, "99"));
        assertEquals("重复 LOGIN_OK 不覆盖 playerId", 7, frame.getPlayerId());
        assertEquals("重复 LOGIN_OK 不重复发送", 1, client.sent.size());
        assertEquals("重复 LOGIN_OK 不重复 reset LOBBY", 1, lobby.getResetCount());
        frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
        frame.onMessage(new Message(MessageType.GAME_OVER, "TIMEOUT", "0", "1,0,1,1"));
        frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7", "7:alice:0"));
        frame.onMessage(new Message(MessageType.ROOM_LEFT, "1"));
        assertEquals("LOBBY 中不适用消息不切界面", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
        assertEquals("GAME 面板未 reset", 0, frame.getPanel(MainFrame.Screen.GAME).getResetCount());
        assertEquals("RESULT 面板未 reset", 0, frame.getPanel(MainFrame.Screen.RESULT).getResetCount());
        assertEquals("idToName 未被 LOBBY 的 ROOM_UPDATE 污染", 0, frame.getIdToName().size());

        // 字段非法 ROOM_JOINED 忽略，合法进入 ROOM
        frame.onMessage(new Message(MessageType.ROOM_JOINED, "bad", "roomA", "7", "7:alice:0"));
        assertEquals("非法 ROOM_JOINED 被忽略", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
        frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
        assertEquals("合法 ROOM_JOINED 进入 ROOM", MainFrame.Screen.ROOM, frame.getCurrentScreen());
        ClientPanel room = frame.getPanel(MainFrame.Screen.ROOM);
        assertEquals("ROOM reset 1", 1, room.getResetCount());

        // 重复 ROOM_JOINED 忽略；ROOM 中 GAME_OVER/STATE 忽略；非法 ROOM_UPDATE 不破坏状态
        frame.onMessage(new Message(MessageType.ROOM_JOINED, "2", "roomB", "7", "7:alice:0"));
        assertEquals("重复 ROOM_JOINED 不切换/不覆盖", 1, frame.getRoomId());
        assertEquals("重复 ROOM_JOINED 不重复 reset", 1, room.getResetCount());
        frame.onMessage(new Message(MessageType.GAME_OVER, "TIMEOUT", "0", "1,0,1,1"));
        frame.onMessage(new Message(MessageType.STATE, "1", "0", "1", "m", "", "", "", ""));
        frame.onMessage(new Message(MessageType.CHAT, "8", "bob", "hi"));
        assertEquals("ROOM 中不适用消息不切界面", MainFrame.Screen.ROOM, frame.getCurrentScreen());
        frame.onMessage(new Message(MessageType.ROOM_UPDATE, "bad", "roomA", "7", "7:alice:0"));
        assertEquals("非法 ROOM_UPDATE 不破坏房间信息", 1, frame.getRoomId());
        assertEquals("非法 ROOM_UPDATE 不破坏 idToName", 2, frame.getIdToName().size());
        assertEquals("非法 ROOM_UPDATE 不切界面", MainFrame.Screen.ROOM, frame.getCurrentScreen());

        // 通用 ERROR 在当前面板显示中文提示，不切界面
        frame.onMessage(new Message(MessageType.ERROR, "417", "", "当前状态无法执行该操作"));
        assertEquals("ERROR 不切界面", MainFrame.Screen.ROOM, frame.getCurrentScreen());
        assertEquals("ERROR 显示中文文案", "当前状态无法执行该操作", room.getMessage());
    }

    /** GAME 中 ROOM_UPDATE 仅更新 idToName 保持画面；断线清理全部状态并保留可再次登录。 */
    private static void testGameRoomUpdateIdToNameAndDisconnectCleanup() {
        RecordingGameClient client = new RecordingGameClient();
        MainFrame frame = new MainFrame(client, false);
        gotoGame(frame);
        ClientPanel game = frame.getPanel(MainFrame.Screen.GAME);
        frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "8",
                "7:alice:0;8:bobby:0;9:carol:1"));
        assertEquals("GAME 中 ROOM_UPDATE 保持 GAME", MainFrame.Screen.GAME, frame.getCurrentScreen());
        assertEquals("GAME 中 ROOM_UPDATE 更新 idToName", "bobby", frame.getIdToName().get(8));
        assertEquals("GAME 中 ROOM_UPDATE 更新成员", 3, frame.getRoomPlayers().size());
        assertEquals("GAME 中更新不 reset", 1, game.getResetCount());

        frame.onDisconnected("SERVER_CLOSED");
        assertEquals("GAME 断线回 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        assertEquals("断线清理 playerId", 0, frame.getPlayerId());
        assertEquals("断线清理房间", 0, frame.getRoomId());
        assertEquals("断线清理成员", 0, frame.getRoomPlayers().size());
        assertEquals("断线清理 idToName", 0, frame.getIdToName().size());
        assertEquals("断线清理 gameOver", "", frame.getGameOverReason());
        assertEquals("SERVER_CLOSED 中文提示", "连接已断开",
                frame.getPanel(MainFrame.Screen.LOGIN).getMessage());

        // 断线后可再次登录
        frame.setNickname("alice");
        frame.onMessage(new Message(MessageType.LOGIN_OK, "21"));
        assertEquals("断线后可再次登录进 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
        assertEquals("再次登录 playerId=21", 21, frame.getPlayerId());
    }

    /** KICKED 与 onDisconnected 原因中文映射、清理幂等不重复 reset、重复/乱序不崩溃。 */
    private static void testKickedAndDisconnectedReasonsAndReLogin() {
        RecordingGameClient client = new RecordingGameClient();
        MainFrame frame = new MainFrame(client, false);
        gotoGame(frame);
        ClientPanel login = frame.getPanel(MainFrame.Screen.LOGIN);
        int loginResetBefore = login.getResetCount();

        frame.onMessage(new Message(MessageType.KICKED, "HEARTBEAT_TIMEOUT"));
        assertEquals("KICKED 切回 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        assertEquals("KICKED 清理 playerId", 0, frame.getPlayerId());
        assertEquals("KICKED 清理 idToName", 0, frame.getIdToName().size());
        assertEquals("KICKED 显示中文原因", "连接超时，请检查网络", login.getMessage());
        assertEquals("KICKED 切入 LOGIN reset +1", loginResetBefore + 1, login.getResetCount());

        // GameClient 随后回调 onDisconnected(同一 reason)：已处于 LOGIN，不再重复 reset
        frame.onDisconnected("HEARTBEAT_TIMEOUT");
        assertEquals("重复断线不重复 reset", loginResetBefore + 1, login.getResetCount());
        assertEquals("中文原因保持", "连接超时，请检查网络", login.getMessage());
        assertEquals("仍 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());

        // 原因中文映射
        assertEquals("PROTOCOL_ERROR 中文", "通信异常，连接已断开",
                MainFrame.describeDisconnectReason("PROTOCOL_ERROR"));
        assertEquals("HEARTBEAT_TIMEOUT 中文", "连接超时，请检查网络",
                MainFrame.describeDisconnectReason("HEARTBEAT_TIMEOUT"));
        assertEquals("SERVER_SHUTDOWN 中文", "服务器已关闭",
                MainFrame.describeDisconnectReason("SERVER_SHUTDOWN"));
        assertEquals("SERVER_CLOSED 中文", "连接已断开",
                MainFrame.describeDisconnectReason("SERVER_CLOSED"));
        assertEquals("TIMEOUT 中文", "连接超时，请检查网络",
                MainFrame.describeDisconnectReason("TIMEOUT"));
        assertEquals("null 原因默认中文", "连接已断开",
                MainFrame.describeDisconnectReason(null));

        // 再次登录后从 ROOM 收到 KICKED PROTOCOL_ERROR
        frame.setNickname("alice");
        frame.onMessage(new Message(MessageType.LOGIN_OK, "30"));
        assertEquals("再次登录 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
        frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "30", "30:alice:0"));
        frame.onMessage(new Message(MessageType.KICKED, "PROTOCOL_ERROR"));
        assertEquals("ROOM 中被 KICKED 回 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        assertEquals("PROTOCOL_ERROR 中文提示", "通信异常，连接已断开", login.getMessage());
        assertEquals("KICKED 清理房间", 0, frame.getRoomId());
    }

    /** showLoginMessage 切换/提示；shutdown 先调用 gameClient.close("WINDOW_CLOSED")。 */
    private static void testShowLoginMessageAndShutdown() {
        RecordingGameClient client = new RecordingGameClient();
        MainFrame frame = new MainFrame(client, false);
        ClientPanel login = frame.getPanel(MainFrame.Screen.LOGIN);
        frame.showLoginMessage("无法连接服务器：127.0.0.1:9527（连接被拒绝）");
        assertEquals("LOGIN 显示连接失败提示", "无法连接服务器：127.0.0.1:9527（连接被拒绝）", login.getMessage());
        assertEquals("原 LOGIN 不重复 reset", 1, login.getResetCount());

        gotoLobby(frame);
        frame.showLoginMessage("连接已断开");
        assertEquals("非 LOGIN 调用 showLoginMessage 切回 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        assertEquals("切换后显示提示", "连接已断开", login.getMessage());
        assertEquals("切入 LOGIN reset +1", 2, login.getResetCount());

        frame.shutdown();
        assertEquals("关闭窗口先 close WINDOW_CLOSED", List.of("WINDOW_CLOSED"), client.closeReasons);
    }

    // ---------------- 辅助 ----------------

    private static final class RecordingGameClient extends GameClient {
        final List<Message> sent = new ArrayList<>();
        final List<String> closeReasons = new ArrayList<>();

        RecordingGameClient() {
            super(new ClientListener() {
                @Override
                public void onConnected() {
                }

                @Override
                public void onMessage(Message msg) {
                }

                @Override
                public void onDisconnected(String reason) {
                }
            });
        }

        @Override
        public void send(Message msg) {
            sent.add(msg);
        }

        @Override
        public void close(String reason) {
            closeReasons.add(reason);
        }
    }

    private static void gotoLobby(MainFrame frame) {
        frame.setNickname("alice");
        frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
    }

    private static void gotoRoom(MainFrame frame) {
        gotoLobby(frame);
        frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
    }

    private static void gotoGame(MainFrame frame) {
        gotoRoom(frame);
        frame.onMessage(new Message(MessageType.GAME_START, String.valueOf(GameConfig.COUNTDOWN_MS),
                String.valueOf(GameConfig.ROUND_TIME_LIMIT_MS)));
    }

    private static void gotoResult(MainFrame frame) {
        gotoGame(frame);
        frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "7", "7,1,100,1;8,0,80,0"));
    }

    private static boolean noThrow(Runnable action) {
        try {
            action.run();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "  ->  " + detail);
        }
    }
}
