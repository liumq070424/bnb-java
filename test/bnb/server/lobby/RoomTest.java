package bnb.server.lobby;

import bnb.common.GameConfig;
import bnb.server.ServerMain;
import bnb.server.ServerTestSupport;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.net.ClientConnection;
import bnb.server.net.RequestException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * S-04 大厅与房间管理测试（{@link LobbyManager} / {@link Room} / {@link Session#getRoom()} 直接 API 测试）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.lobby.RoomTest}。
 * 不依赖 S-05 路由：通过真实 TCP 连接建立 {@link ClientConnection} 与会话后直接调用
 * {@link LobbyManager} / {@link Room} 方法，再从真实客户端 socket 读取服务端实际发出的报文内容。
 * 覆盖 S-04 验收场景：3 人依次创建/加入、准备与开局、未准备/人数不足不能开、非房主不能开、
 * 房主不能 READY、房主离开转移、最后一人离开房间销毁与 ID 不复用、满员 412、重复创建/加入 410、
 * 加入不存在/已解散房间 411、离开后房间从列表消失、并发加入满员临界、房间列表排序、
 * 房间名校验 400、聊天广播与非法文本 405、logout/真实断线清理房间、backToRoom/PLAYING 离开入口。
 */
public final class RoomTest {

    private static int passed = 0;
    private static int failed = 0;

    private RoomTest() {
    }

    public static void main(String[] args) throws Exception {
        testThreePlayersSequentialCreateAndJoin();
        testReadyAndStartFlow();
        testStartConditionsAndFourPlayers();
        testHostLeaveTransfersAndLastLeaveDestroys();
        testRoomIdsNotReusedAndListSorted();
        testErrorCodes();
        testChatBroadcastAndValidation();
        testLogoutRemovesFromRoomAndDestroysEmptyRoom();
        testRealDisconnectCleansRoom();
        testBackToRoomAndLeaveInPlaying();
        testConcurrentJoinNeverExceedsCapacity();
        testConcurrentCreateAndJoinSameSessionNoDoubleRoom();

        System.out.println("========================================");
        System.out.println("RoomTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 3 人依次创建/加入：ID、房间名 trim、成员顺序、ROOM_JOINED/ROOM_UPDATE 报文与列表格式。 */
    private static void testThreePlayersSequentialCreateAndJoin() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Session c = env.login("carol");

            Room room = env.lobby.createRoom(a, " 好友房 ");
            assertEquals("房间号从 1 开始", 1, room.getRoomId());
            assertEquals("房间名已 trim", "好友房", room.getRoomName());
            assertEquals("初始状态 WAITING", RoomState.WAITING, room.getState());
            assertEquals("创建者成为房主", a.getPlayerId(), room.getHostId());
            assertEquals("创建者已在房间中", 1, room.getMemberCount());
            check("创建者 session.room 指向新房间", a.getRoom() == room, "");
            assertEquals("创建者收到 ROOM_JOINED",
                    "ROOM_JOINED|1|好友房|1|1:alice:0", env.read(a, 3000));
            assertEquals("创建者收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|好友房|1|1:alice:0", env.read(a, 3000));
            env.assertNoMessage(a, "创建后无多余报文");

            List<RoomInfo> info = env.lobby.listRooms();
            assertEquals("房间列表 1 项", 1, info.size());
            assertEquals("列表项字段格式", "1,好友房,1,4,WAITING,1", info.get(0).encode());

            Room joinedByB = env.lobby.joinRoom(b, 1);
            check("joinRoom 返回同一房间", joinedByB == room, "");
            check("B.session.room 指向房间", b.getRoom() == room, "");
            String players2 = "1:alice:0;2:bob:0";
            assertEquals("B 收到 ROOM_JOINED",
                    "ROOM_JOINED|1|好友房|1|" + players2, env.read(b, 3000));
            assertEquals("B 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|好友房|1|" + players2, env.read(b, 3000));
            assertEquals("A 收到 B 加入后的 ROOM_UPDATE",
                    "ROOM_UPDATE|1|好友房|1|" + players2, env.read(a, 3000));
            env.assertNoMessage(c, "C 未加入时不应收到任何报文");

            Room joinedByC = env.lobby.joinRoom(c, 1);
            check("C 加入同一房间", joinedByC == room, "");
            String players3 = "1:alice:0;2:bob:0;3:carol:0";
            assertEquals("C 收到 ROOM_JOINED",
                    "ROOM_JOINED|1|好友房|1|" + players3, env.read(c, 3000));
            assertEquals("C 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|好友房|1|" + players3, env.read(c, 3000));
            assertEquals("A 收到 C 加入后的 ROOM_UPDATE",
                    "ROOM_UPDATE|1|好友房|1|" + players3, env.read(a, 3000));
            assertEquals("B 收到 C 加入后的 ROOM_UPDATE",
                    "ROOM_UPDATE|1|好友房|1|" + players3, env.read(b, 3000));

            List<Session> members = room.getMembers();
            check("成员按加入顺序排列 A→B→C",
                    members.size() == 3 && members.get(0) == a && members.get(1) == b && members.get(2) == c,
                    "members=" + members);
            assertEquals("encodePlayers 与广播字段一致", players3, room.encodePlayers());
            assertEquals("列表 cur=3", "1,好友房,3,4,WAITING,1", env.lobby.listRooms().get(0).encode());
        }
    }

    /** 准备与开局流程：房主不能 READY、非房主不能开、未准备 416、成功后 GAME_START 与 PLAYING 状态。 */
    private static void testReadyAndStartFlow() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Session c = env.login("carol");
            Room room = env.lobby.createRoom(a, "room1");
            env.lobby.joinRoom(b, 1);
            env.lobby.joinRoom(c, 1);
            env.drainAll();

            AtomicReference<Room> startedRoom = new AtomicReference<>();
            room.setGameStartListener(startedRoom::set);

            expectCode("房主 READY → 417", 417, () -> room.setReady(a, true));
            env.assertNoMessage(a, "房主 READY 失败不广播");
            expectCode("非房主 START_GAME → 415", 415, () -> room.requestStart(c));
            assertEquals("失败后仍为 WAITING", RoomState.WAITING, room.getState());
            env.assertNoMessage(c, "非房主 START_GAME 失败不广播");

            expectCode("有非房主未准备时 START_GAME → 416", 416, () -> room.requestStart(a));
            assertEquals("416 后仍为 WAITING", RoomState.WAITING, room.getState());
            env.assertNoMessage(a, "416 不广播");

            String playersBReady = "1:alice:0;2:bob:1;3:carol:0";
            room.setReady(b, true);
            assertEquals("B 准备后 A 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|room1|1|" + playersBReady, env.read(a, 3000));
            assertEquals("B 准备后 B 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|room1|1|" + playersBReady, env.read(b, 3000));
            assertEquals("B 准备后 C 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|room1|1|" + playersBReady, env.read(c, 3000));
            check("room.isReady(B)=true", room.isReady(b), "");
            check("room.isReady(C)=false", !room.isReady(c), "");
            expectCode("仍有人未准备时 START_GAME → 416", 416, () -> room.requestStart(a));
            env.assertNoMessage(a, "仍缺准备时 416 不广播");

            String playersAllReady = "1:alice:0;2:bob:1;3:carol:1";
            room.setReady(c, true);
            assertEquals("C 准备后 A 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|room1|1|" + playersAllReady, env.read(a, 3000));
            assertEquals("C 准备后 B 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|room1|1|" + playersAllReady, env.read(b, 3000));
            assertEquals("C 准备后 C 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|room1|1|" + playersAllReady, env.read(c, 3000));

            room.requestStart(a);
            String expectedStart = "GAME_START|" + GameConfig.COUNTDOWN_MS + "|" + GameConfig.ROUND_TIME_LIMIT_MS;
            assertEquals("开局广播 GAME_START|3000|180000（A）", expectedStart, env.read(a, 3000));
            assertEquals("开局广播 GAME_START|3000|180000（B）", expectedStart, env.read(b, 3000));
            assertEquals("开局广播 GAME_START|3000|180000（C）", expectedStart, env.read(c, 3000));
            assertEquals("状态切为 PLAYING", RoomState.PLAYING, room.getState());
            check("对局启动钩子被回调", startedRoom.get() == room, "");
            assertEquals("列表中状态为 PLAYING", "1,room1,3,4,PLAYING,1",
                    env.lobby.listRooms().get(0).encode());

            expectCode("PLAYING 中房主再次 START_GAME → 417", 417, () -> room.requestStart(a));
            expectCode("PLAYING 中非房主 START_GAME → 415", 415, () -> room.requestStart(b));
            expectCode("PLAYING 中 setReady → 417", 417, () -> room.setReady(b, false));
            expectCode("PLAYING 中 BACK_TO_ROOM → 417", 417, () -> room.backToRoom(a));
            env.assertNoNonStateMessage(a, "PLAYING 中非法操作不广播非 STATE 指令");

            Session d = env.login("dave");
            expectCode("PLAYING 中第 4 人加入 → 413", 413, () -> env.lobby.joinRoom(d, 1));
            check("被拒绝的 d 未进入房间", d.getRoom() == null, "");
            env.assertNoMessage(d, "413 不向加入者发送报文");
        }
    }

    /** 人数不足 416；4 人全部准备后可正常开局。 */
    private static void testStartConditionsAndFourPlayers() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Room room = env.lobby.createRoom(a, "team");
            env.drainAll();
            expectCode("仅 1 人时 START_GAME → 416", 416, () -> room.requestStart(a));
            assertEquals("人数不足失败后仍 WAITING", RoomState.WAITING, room.getState());
            env.assertNoMessage(a, "人数不足失败不广播");

            Session b = env.login("bob");
            Session c = env.login("carol");
            Session d = env.login("dave");
            env.lobby.joinRoom(b, 1);
            env.lobby.joinRoom(c, 1);
            env.lobby.joinRoom(d, 1);
            env.drainAll();

            expectCode("4 人但均未准备 START_GAME → 416", 416, () -> room.requestStart(a));
            room.setReady(b, true);
            room.setReady(c, true);
            room.setReady(d, true);
            env.drainAll();
            assertEquals("4 人全部准备 players 字段", "1:alice:0;2:bob:1;3:carol:1;4:dave:1",
                    room.encodePlayers());

            room.requestStart(a);
            String expectedStart = "GAME_START|3000|180000";
            assertEquals("4 人开局 A 收到 GAME_START", expectedStart, env.read(a, 3000));
            assertEquals("4 人开局 B 收到 GAME_START", expectedStart, env.read(b, 3000));
            assertEquals("4 人开局 C 收到 GAME_START", expectedStart, env.read(c, 3000));
            assertEquals("4 人开局 D 收到 GAME_START", expectedStart, env.read(d, 3000));
            assertEquals("状态 PLAYING", RoomState.PLAYING, room.getState());
        }
    }

    /** 房主离开后最早加入者接任（准备清零）；最后一人离开房间销毁并从列表移除；旧房间号加入 411。 */
    private static void testHostLeaveTransfersAndLastLeaveDestroys() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Session c = env.login("carol");
            Room room = env.lobby.createRoom(a, "team");
            env.lobby.joinRoom(b, 1);
            env.lobby.joinRoom(c, 1);
            room.setReady(b, true);
            env.drainAll();
            check("离开前 B 已准备", room.isReady(b), "");

            env.lobby.leaveRoom(a);
            assertEquals("A 收到 ROOM_LEFT|1", "ROOM_LEFT|1", env.read(a, 3000));
            check("A.session.room 已清空", a.getRoom() == null, "");
            env.assertNoMessage(a, "A 离开后无多余报文");
            assertEquals("房主转移给最早加入者 B", b.getPlayerId(), room.getHostId());
            assertEquals("剩余成员数 2", 2, room.getMemberCount());
            check("B 成为房主", room.isHost(b), "");
            check("B 接任房主后准备状态清零", !room.isReady(b), "");
            String remainingBc = "2:bob:0;3:carol:0";
            assertEquals("B 收到房主转移 ROOM_UPDATE",
                    "ROOM_UPDATE|1|team|2|" + remainingBc, env.read(b, 3000));
            assertEquals("C 收到房主转移 ROOM_UPDATE",
                    "ROOM_UPDATE|1|team|2|" + remainingBc, env.read(c, 3000));
            assertEquals("房间列表中房主已更新", "1,team,2,4,WAITING,2",
                    env.lobby.listRooms().get(0).encode());
            expectCode("新房主 READY → 417", 417, () -> room.setReady(b, true));

            env.lobby.leaveRoom(b);
            assertEquals("B 收到 ROOM_LEFT|1", "ROOM_LEFT|1", env.read(b, 3000));
            check("B.session.room 已清空", b.getRoom() == null, "");
            assertEquals("C 成为最后成员与房主", "3:carol:0", room.encodePlayers());
            assertEquals("C 收到 ROOM_UPDATE",
                    "ROOM_UPDATE|1|team|3|3:carol:0", env.read(c, 3000));
            assertEquals("C 成为房主", c.getPlayerId(), room.getHostId());

            env.lobby.leaveRoom(c);
            assertEquals("最后一人 C 收到 ROOM_LEFT|1", "ROOM_LEFT|1", env.read(c, 3000));
            check("C.session.room 已清空", c.getRoom() == null, "");
            check("房间已销毁", room.isDestroyed(), "");
            check("房间列表为空", env.lobby.listRooms().isEmpty(), "");
            env.assertNoMessage(c, "房间销毁后无多余报文");

            Session d = env.login("dave");
            expectCode("加入已销毁房间 1 → 411", 411, () -> env.lobby.joinRoom(d, 1));
            check("被拒绝的 d 未进入房间", d.getRoom() == null, "");

            Room newRoom = env.lobby.createRoom(d, "new");
            assertEquals("销毁后新房间号不复用（从 2 继续）", 2, newRoom.getRoomId());
            env.assertNoMessage(a, "无关会话不收到房间事件");
        }
    }

    /** 房间号从 1 自增不复用；房间名不要求唯一；房间列表按房间号升序且离开后消失。 */
    private static void testRoomIdsNotReusedAndListSorted() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Session c = env.login("carol");
            Session d = env.login("dave");

            Room r1 = env.lobby.createRoom(a, "同名");
            Room r2 = env.lobby.createRoom(b, "同名");
            Room r3 = env.lobby.createRoom(c, "r3");
            assertEquals("房间号依次 1/2/3 且同名允许", "1,2,3",
                    r1.getRoomId() + "," + r2.getRoomId() + "," + r3.getRoomId());
            List<RoomInfo> list = env.lobby.listRooms();
            assertEquals("列表按房间号升序 1,2,3", "1,2,3",
                    list.get(0).roomId() + "," + list.get(1).roomId() + "," + list.get(2).roomId());
            assertEquals("列表项 1 格式", "1,同名,1,4,WAITING,1", list.get(0).encode());
            assertEquals("列表项 2 格式", "2,同名,1,4,WAITING,2", list.get(1).encode());
            assertEquals("列表项 3 格式", "3,r3,1,4,WAITING,3", list.get(2).encode());
            env.drainAll();

            env.lobby.leaveRoom(a);
            assertEquals("A 收到 ROOM_LEFT|1", "ROOM_LEFT|1", env.read(a, 3000));
            list = env.lobby.listRooms();
            assertEquals("离开后房间 1 从列表消失，剩 2 项", 2, list.size());
            assertEquals("剩余房间号 2,3", "2,3", list.get(0).roomId() + "," + list.get(1).roomId());
            check("r1 已销毁", r1.isDestroyed(), "");

            Room r4 = env.lobby.createRoom(d, "r4");
            assertEquals("销毁后新房号为 4（不复用 1）", 4, r4.getRoomId());
            list = env.lobby.listRooms();
            assertEquals("列表顺序 2,3,4", "2,3,4",
                    list.get(0).roomId() + "," + list.get(1).roomId() + "," + list.get(2).roomId());
            assertEquals("列表项 4 格式", "4,r4,1,4,WAITING,4", list.get(2).encode());
        }
    }

    /** 错误码：房间名 400、重复创建/加入 410、不存在 411、满员 412、PLAYING 加入 413、不在房间 414、开局条件 416。 */
    private static void testErrorCodes() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Session c = env.login("carol");
            Session d = env.login("dave");
            Session e = env.login("erin");

            String[] illegalNames = {
                    null, "", "   ", "abcdefghijklm", "a b", "a|b", "a;b", "a=b", "a:b", "a,b",
                    "\uFF41\uFF42\uFF43", "a\uD83D\uDE00", "a\nb", "张三!"
            };
            for (String raw : illegalNames) {
                expectCode("非法房间名 " + describe(raw) + " → 400", 400,
                        () -> env.lobby.createRoom(a, raw));
                check("非法房间名后未加入房间（" + describe(raw) + "）", a.getRoom() == null, "");
            }
            Room room = env.lobby.createRoom(a, " ok ");
            assertEquals("非法房间名失败不消耗房间号（首个成功创建为 1）", 1, room.getRoomId());
            assertEquals("房间名 trim 为 ok", "ok", room.getRoomName());
            env.drainAll();

            expectCode("已在房间时 CREATE_ROOM → 410", 410, () -> env.lobby.createRoom(a, "again"));
            expectCode("已在房间时 JOIN 已有房间 → 410", 410, () -> env.lobby.joinRoom(a, 1));
            expectCode("已在房间时 JOIN 不存在房间 → 410", 410, () -> env.lobby.joinRoom(a, 999));
            env.assertNoMessage(a, "410 不发送报文");

            expectCode("加入不存在的房间 999 → 411", 411, () -> env.lobby.joinRoom(b, 999));
            expectCode("加入非法房间号 -1 → 411", 411, () -> env.lobby.joinRoom(b, -1));
            check("失败后 b 未进入任何房间", b.getRoom() == null, "");
            env.assertNoMessage(b, "411 不发送报文");

            env.lobby.joinRoom(b, 1);
            env.lobby.joinRoom(c, 1);
            env.lobby.joinRoom(d, 1);
            env.drainAll();
            assertEquals("房间满 4 人", 4, room.getMemberCount());
            expectCode("满员后第 5 人 JOIN → 412", 412, () -> env.lobby.joinRoom(e, 1));
            check("被拒绝的 e 未进入房间", e.getRoom() == null, "");
            assertEquals("成员数仍为 4", 4, room.getMemberCount());
            env.assertNoMessage(e, "412 不向第 5 人发送报文");

            expectCode("不在房间时 LEAVE_ROOM → 414", 414, () -> env.lobby.leaveRoom(e));
            expectCode("不在房间时 READY → 414", 414, () -> room.setReady(e, true));
            expectCode("不在房间时 START_GAME → 414", 414, () -> room.requestStart(e));
            expectCode("不在房间时 CHAT → 414", 414, () -> room.broadcastChat(e, "hi"));
            expectCode("不在房间时 BACK_TO_ROOM → 414", 414, () -> room.backToRoom(e));

            Room other = env.lobby.createRoom(e, "other");
            assertEquals("e 创建第二个房间 id=2", 2, other.getRoomId());
            env.drainAll();
            expectCode("已在其他房间时 JOIN 房间 1 → 410", 410, () -> env.lobby.joinRoom(e, 1));
            expectCode("跨房间 READY → 414", 414, () -> room.setReady(e, true));
            expectCode("跨房间 START_GAME → 414", 414, () -> room.requestStart(e));
            expectCode("跨房间 CHAT → 414", 414, () -> room.broadcastChat(e, "hi"));
            env.assertNoMessage(e, "跨房间操作失败不发送报文");

            // 4 人开局条件：未准备 416；全部非房主准备后可开局
            expectCode("满员但未准备 START_GAME → 416", 416, () -> room.requestStart(a));
            room.setReady(b, true);
            room.setReady(c, true);
            room.setReady(d, true);
            env.drainAll();
            room.requestStart(a);
            String expectedStart = "GAME_START|3000|180000";
            assertEquals("4 人开局 A 收到 GAME_START", expectedStart, env.read(a, 3000));
            assertEquals("4 人开局 B 收到 GAME_START", expectedStart, env.read(b, 3000));
            assertEquals("4 人开局 C 收到 GAME_START", expectedStart, env.read(c, 3000));
            assertEquals("4 人开局 D 收到 GAME_START", expectedStart, env.read(d, 3000));

            Session f = env.login("frank");
            expectCode("PLAYING 时加入满员房间优先返回 413", 413, () -> env.lobby.joinRoom(f, 1));
            check("f 未进入房间", f.getRoom() == null, "");
        }
    }

    /** 聊天广播：所有成员含发送者收到 CHAT|from|name|text；非法文本 405 且不广播；PLAYING 中仍可聊天。 */
    private static void testChatBroadcastAndValidation() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Room room = env.lobby.createRoom(a, "chat");
            env.lobby.joinRoom(b, 1);
            env.drainAll();

            room.broadcastChat(a, "大家好");
            assertEquals("A 收到自己发送的 CHAT", "CHAT|1|alice|大家好", env.read(a, 3000));
            assertEquals("B 收到 A 的 CHAT", "CHAT|1|alice|大家好", env.read(b, 3000));

            room.broadcastChat(b, "hello 世界");
            assertEquals("B 收到自己发送的 CHAT", "CHAT|2|bob|hello 世界", env.read(b, 3000));
            assertEquals("A 收到 B 的 CHAT", "CHAT|2|bob|hello 世界", env.read(a, 3000));

            String hundred = "字".repeat(GameConfig.MAX_CHAT_LENGTH);
            room.broadcastChat(a, hundred);
            assertEquals("100 字合法（A 收到）", "CHAT|1|alice|" + hundred, env.read(a, 3000));
            assertEquals("100 字合法（B 收到）", "CHAT|1|alice|" + hundred, env.read(b, 3000));

            String tooLong = "a".repeat(GameConfig.MAX_CHAT_LENGTH + 1);
            String[] illegalTexts = {
                    null, "", "   ", tooLong, "a|b", "a\nb", "a\rb", "a\tb", "\u0001", "\u007F", "a\u0085b"
            };
            for (String text : illegalTexts) {
                expectCode("非法聊天文本 " + describe(text) + " → 405", 405,
                        () -> room.broadcastChat(a, text));
            }
            env.assertNoMessage(a, "非法聊天不向发送者广播");
            env.assertNoMessage(b, "非法聊天不向其他成员广播");

            room.broadcastChat(a, "恢复合法");
            assertEquals("非法文本后仍可正常聊天（A）", "CHAT|1|alice|恢复合法", env.read(a, 3000));
            assertEquals("非法文本后仍可正常聊天（B）", "CHAT|1|alice|恢复合法", env.read(b, 3000));

            // PLAYING 阶段仍可聊天（期间 STATE 快照持续广播，按非 STATE 报文断言）
            room.setReady(b, true);
            env.drainAll();
            room.requestStart(a);
            assertEquals("PLAYING 中 A 收到 GAME_START", "GAME_START|3000|180000", env.read(a, 3000));
            assertEquals("PLAYING 中 B 收到 GAME_START", "GAME_START|3000|180000", env.read(b, 3000));
            room.broadcastChat(b, "游戏中");
            assertEquals("PLAYING 中 A 收到聊天", "CHAT|2|bob|游戏中", env.readNonState(a, 3000));
            assertEquals("PLAYING 中 B 收到聊天", "CHAT|2|bob|游戏中", env.readNonState(b, 3000));
        }
    }

    /** logout：断线清理把玩家从房间移除、房主转移、清空 session.room；最后一人 logout 房间销毁并移出列表。 */
    private static void testLogoutRemovesFromRoomAndDestroysEmptyRoom() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Room room = env.lobby.createRoom(a, "logout");
            env.lobby.joinRoom(b, 1);
            env.drainAll();

            env.lobby.logout(a);
            check("logout 后 A.session.room 为 null", a.getRoom() == null, "");
            check("logout 后 A 连接会话已解绑", a.getConnection().getSession() == null, "");
            check("logout 后 A 不在房间成员中", !room.isMember(a), "");
            assertEquals("剩 1 名成员", 1, room.getMemberCount());
            assertEquals("房主转移给 B", b.getPlayerId(), room.getHostId());
            assertEquals("在线人数 1", 1, env.lobby.onlineCount());
            assertEquals("B 收到 ROOM_UPDATE", "ROOM_UPDATE|1|logout|2|2:bob:0", env.read(b, 3000));
            env.assertNoMessage(a, "断线者不收到 ROOM_LEFT");

            env.lobby.logout(b);
            check("logout 后 B.session.room 为 null", b.getRoom() == null, "");
            check("房间已销毁", room.isDestroyed(), "");
            check("房间列表为空", env.lobby.listRooms().isEmpty(), "");
            assertEquals("在线人数 0", 0, env.lobby.onlineCount());
            env.assertNoMessage(b, "断线者不发 ROOM_LEFT");
            env.lobby.logout(b);
            env.lobby.logout(null);
            check("重复 logout 幂等不抛异常", env.lobby.listRooms().isEmpty(), "");
        }
    }

    /** 真实 TCP 断线经 MessageRouter → LobbyManager.logout 清理房间：剩余成员收到 ROOM_UPDATE，断线者不在房间。 */
    private static void testRealDisconnectCleansRoom() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Room room = env.lobby.createRoom(a, "disconnect");
            env.lobby.joinRoom(b, 1);
            env.drainAll();

            env.closeClient(b);
            check("断线后在线人数降为 1",
                    ServerTestSupport.waitUntil(() -> env.lobby.onlineCount() == 1, 3000),
                    "onlineCount=" + env.lobby.onlineCount());
            check("断线后房间成员变为 1",
                    ServerTestSupport.waitUntil(() -> room.getMemberCount() == 1, 3000),
                    "memberCount=" + room.getMemberCount());
            check("断线者 session.room 已清空", b.getRoom() == null, "");
            check("断线者不在成员列表", !room.isMember(b), "");
            assertEquals("房主仍为 A", a.getPlayerId(), room.getHostId());
            assertEquals("剩余 A 收到 ROOM_UPDATE", "ROOM_UPDATE|1|disconnect|1|1:alice:0",
                    env.read(a, 3000));
            check("房间仍在列表中", env.lobby.listRooms().size() == 1, "");
        }
    }

    /** backToRoom 在非 RESULT 状态 417；PLAYING 中离开入口完成成员清理、房主转移与空房间销毁。 */
    private static void testBackToRoomAndLeaveInPlaying() throws Exception {
        try (Env env = new Env()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Room room = env.lobby.createRoom(a, "playing");
            env.lobby.joinRoom(b, 1);
            room.setReady(b, true);
            env.drainAll();
            room.requestStart(a);
            assertEquals("PLAYING 中 A 收到 GAME_START", "GAME_START|3000|180000", env.read(a, 3000));
            assertEquals("PLAYING 中 B 收到 GAME_START", "GAME_START|3000|180000", env.read(b, 3000));
            assertEquals("已进入 PLAYING", RoomState.PLAYING, room.getState());

            expectCode("PLAYING 中房主 BACK_TO_ROOM → 417", 417, () -> room.backToRoom(a));
            expectCode("PLAYING 中成员 BACK_TO_ROOM → 417", 417, () -> room.backToRoom(b));

            env.lobby.leaveRoom(a);
            assertEquals("A 主动离开收到 ROOM_LEFT|1", "ROOM_LEFT|1", env.readNonState(a, 3000));
            check("A.session.room 清空", a.getRoom() == null, "");
            check("B 成为房主", room.isHost(b) && room.getHostId() == b.getPlayerId(), "");
            assertEquals("B 收到成员变化 ROOM_UPDATE",
                    "ROOM_UPDATE|1|playing|2|2:bob:0", env.readNonState(b, 3000));
            assertEquals("房间仍保留且成员 1 人", 1, room.getMemberCount());
            assertEquals("列表仍显示 PLAYING", "1,playing,1,4,PLAYING,2",
                    env.lobby.listRooms().get(0).encode());

            env.lobby.leaveRoom(b);
            assertEquals("最后一人 B 收到 ROOM_LEFT|1", "ROOM_LEFT|1", env.readNonState(b, 3000));
            check("房间销毁并移出列表", room.isDestroyed() && env.lobby.listRooms().isEmpty(), "");
        }
    }

    /** 并发加入同一满员临界房间：成员数从不超过 4，恰好 3 人成功，其余 412。 */
    private static void testConcurrentJoinNeverExceedsCapacity() throws Exception {
        try (Env env = new Env()) {
            Session host = env.login("host");
            Room room = env.lobby.createRoom(host, "race");
            env.drainAll();

            int racers = 8;
            List<Session> sessions = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                sessions.add(env.login("p" + i));
            }

            CyclicBarrier barrier = new CyclicBarrier(racers);
            AtomicInteger success = new AtomicInteger();
            AtomicInteger fail412 = new AtomicInteger();
            AtomicInteger otherErrors = new AtomicInteger();
            AtomicBoolean exceeded = new AtomicBoolean(false);
            List<Session> winners = Collections.synchronizedList(new ArrayList<>());

            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                final Session racer = sessions.get(i);
                Thread t = new Thread(() -> {
                    try {
                        barrier.await();
                        env.lobby.joinRoom(racer, 1);
                        success.incrementAndGet();
                        winners.add(racer);
                    } catch (RequestException ex) {
                        if (ex.getCode() == 412) {
                            fail412.incrementAndGet();
                        } else {
                            otherErrors.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        otherErrors.incrementAndGet();
                    }
                    if (room.getMemberCount() > GameConfig.MAX_PLAYERS_PER_ROOM) {
                        exceeded.set(true);
                    }
                }, "race-join-" + i);
                threads.add(t);
                t.start();
            }
            for (Thread t : threads) {
                t.join(5000);
            }

            assertEquals("并发加入成功人数 = 3（加房主共 4）", 3, success.get());
            assertEquals("其余 5 人均为 412", 5, fail412.get());
            assertEquals("无其他异常", 0, otherErrors.get());
            check("成员数从未超过 4", !exceeded.get() && room.getMemberCount() <= 4, "count=" + room.getMemberCount());
            assertEquals("最终成员数 4", 4, room.getMemberCount());
            check("房主仍在房间且身份不变", room.isHost(host) && host.getRoom() == room, "");
            assertEquals("列表 cur=4", "1,race,4,4,WAITING,1", env.lobby.listRooms().get(0).encode());
            for (Session s : sessions) {
                if (winners.contains(s)) {
                    check("成功加入者 " + s.getName() + " 的 room 指向房间", s.getRoom() == room, "");
                } else {
                    check("被拒绝者 " + s.getName() + " 的 room 为 null", s.getRoom() == null, "");
                }
            }
        }
    }

    /** 同一会话并发重复 JOIN：只有一个成功，其余 410，且只在一个房间中。 */
    private static void testConcurrentCreateAndJoinSameSessionNoDoubleRoom() throws Exception {
        try (Env env = new Env()) {
            Session host = env.login("host");
            env.lobby.createRoom(host, "r1");
            Session other = env.login("other");
            env.lobby.createRoom(other, "r2");
            Session target = env.login("target");
            env.drainAll();

            int threadsCount = 6;
            CyclicBarrier barrier = new CyclicBarrier(threadsCount);
            AtomicInteger success = new AtomicInteger();
            AtomicInteger fail410 = new AtomicInteger();
            AtomicInteger otherErrors = new AtomicInteger();
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < threadsCount; i++) {
                final int roomId = (i % 2 == 0) ? 1 : 2;
                Thread t = new Thread(() -> {
                    try {
                        barrier.await();
                        env.lobby.joinRoom(target, roomId);
                        success.incrementAndGet();
                    } catch (RequestException ex) {
                        if (ex.getCode() == 410) {
                            fail410.incrementAndGet();
                        } else {
                            otherErrors.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        otherErrors.incrementAndGet();
                    }
                }, "dup-join-" + i);
                threads.add(t);
                t.start();
            }
            for (Thread t : threads) {
                t.join(5000);
            }
            assertEquals("同一会话并发 JOIN 仅 1 次成功", 1, success.get());
            assertEquals("其余均返回 410", threadsCount - 1, fail410.get());
            assertEquals("无其他异常", 0, otherErrors.get());
            check("target 只在一个房间中", target.getRoom() != null
                    && (target.getRoom().getRoomId() == 1 || target.getRoom().getRoomId() == 2), "");
            int totalMembers = 0;
            for (RoomInfo info : env.lobby.listRooms()) {
                totalMembers += info.cur();
            }
            assertEquals("两房间总人数 = 3（host + other + target）", 3, totalMembers);
        }
    }

    // ---------------- 测试环境与辅助 ----------------

    /** 每个测试独立的服务端环境：真实 ServerMain + 真实 TCP 客户端，直接调用 LobbyManager/Room。 */
    private static final class Env implements AutoCloseable {
        final LobbyManager lobby = new LobbyManager();
        final ServerMain server;
        final List<ClientSocket> clients = new ArrayList<>();
        final Map<Session, ClientSocket> clientOf = new IdentityHashMap<>();
        final Set<Long> seen = new HashSet<>();

        Env() throws IOException {
            server = new ServerMain(0, lobby, System::currentTimeMillis);
            server.start();
        }

        /** 建立真实 TCP 连接并直接调用 lobby.login 登录，读取 LOGIN_OK 后返回会话。 */
        Session login(String name) throws IOException {
            ClientSocket client = new ClientSocket(server.getPort());
            clients.add(client);
            ClientConnection conn = awaitNewConnection(server, seen);
            Session session = lobby.login(conn, name);
            String ok = client.readLine(3000);
            assertEquals("login(" + name + ") 收到 LOGIN_OK|" + session.getPlayerId(),
                    "LOGIN_OK|" + session.getPlayerId(), ok);
            clientOf.put(session, client);
            return session;
        }

        String read(Session s, long timeoutMs) {
            ClientSocket client = clientOf.get(s);
            if (client == null) {
                return null;
            }
            return client.readLine(timeoutMs);
        }

        /** 读取下一条非 STATE 报文（对局开始后 STATE 每 40ms 持续广播，按需跳过）。 */
        String readNonState(Session s, long timeoutMs) {
            ClientSocket client = clientOf.get(s);
            if (client == null) {
                return null;
            }
            long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
            while (true) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0) {
                    return null;
                }
                String line = client.readLine(remainingMs);
                if (line == null) {
                    return null;
                }
                if (!line.startsWith("STATE|")) {
                    return line;
                }
            }
        }

        void assertNoNonStateMessage(Session s, String label) {
            String extra = readNonState(s, 200);
            check(label, extra == null, "收到非 STATE 报文: " + extra);
        }

        void assertNoMessage(Session s, String label) {
            String extra = read(s, 120);
            check(label, extra == null, "收到多余报文: " + extra);
        }

        void drainAll() {
            for (ClientSocket client : clients) {
                while (client.readLine(120) != null) {
                    // 丢弃
                }
            }
        }

        void closeClient(Session s) {
            ClientSocket client = clientOf.get(s);
            if (client != null) {
                client.close();
            }
        }

        @Override
        public void close() {
            for (ClientSocket client : clients) {
                client.close();
            }
            server.stop();
        }
    }

    private static ClientConnection awaitNewConnection(ServerMain server, Set<Long> seen) {
        boolean ok = ServerTestSupport.waitUntil(() -> {
            for (ClientConnection c : server.getRegistry().snapshot()) {
                if (!seen.contains(c.getId())) {
                    return true;
                }
            }
            return false;
        }, 3000);
        if (!ok) {
            throw new AssertionError("等待新连接登记超时");
        }
        for (ClientConnection c : server.getRegistry().snapshot()) {
            if (!seen.contains(c.getId())) {
                seen.add(c.getId());
                return c;
            }
        }
        throw new AssertionError("未找到新连接");
    }

    private static void expectCode(String name, int expectedCode, Runnable action) {
        try {
            action.run();
            check(name, false, "未抛出 RequestException");
        } catch (RequestException e) {
            check(name, e.getCode() == expectedCode,
                    "期望 code=" + expectedCode + "，实际 code=" + e.getCode() + " msg=" + e.getMessage());
        }
    }

    private static String describe(String raw) {
        if (raw == null) {
            return "null";
        }
        String s = raw.length() > 20 ? raw.substring(0, 20) + "…(共" + raw.length() + "字)" : raw;
        return "\"" + s.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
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
