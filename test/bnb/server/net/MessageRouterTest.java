package bnb.server.net;

import bnb.common.GameConfig;
import bnb.common.MessageType;
import bnb.server.ServerMain;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.lobby.LobbyManager;

import java.io.IOException;

/**
 * S-05 {@link MessageRouter} 消息路由与错误处理测试（真实 TCP，纯 Java main 断言）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.net.MessageRouterTest}。
 * 覆盖：登录→建房/加入→准备→开局→聊天→离开完整链路；未登录 401；LOGIN/READY/MOVE 等字段缺失或非法 400；
 * CHAT 字段缺失 400、空/超长/含控制字符 405；未知类型与解码错误 400；服务端专用消息类型由客户端发送 400；
 * PING 缺字段/非法 t 回 400 且计畸形；连续 5 条畸形行收到 KICKED|PROTOCOL_ERROR 并断开、
 * 中间穿插合法消息计数清零、畸形计数按连接隔离；处理器内部 RuntimeException 回 500 且连接仍可用。
 */
public final class MessageRouterTest {

    private static int passed = 0;
    private static int failed = 0;

    private MessageRouterTest() {
    }

    public static void main(String[] args) throws Exception {
        testFullFlowCreateJoinReadyStartChatLeave();
        testUnloggedOtherMessagesReturn401AndLoginRouting();
        testFieldValidationAndExtraFieldsIgnored();
        testBusinessErrorCodes();
        testChatValidation405();
        testPingAndMalformedKick();
        testServerOnlyAndDecodeErrors400();
        testRuntimeExceptionReturns500AndConnectionStaysUsable();

        System.out.println("========================================");
        System.out.println("MessageRouterTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 完整链路：登录 → 建房/加入 → 准备 → 开局 → PLAYING 下 MOVE/BOMB 忽略 → 聊天 → BACK_TO_ROOM 417 → 离开。 */
    private static void testFullFlowCreateJoinReadyStartChatLeave() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort())) {
            assertEquals("c1 登录 alice → LOGIN_OK|1", "LOGIN_OK|1", request(c1, "LOGIN|alice"));
            assertEquals("c2 登录 bob → LOGIN_OK|2", "LOGIN_OK|2", request(c2, "LOGIN|bob"));

            assertEquals("空列表 LIST_ROOMS → ROOM_LIST|", "ROOM_LIST|", request(c1, "LIST_ROOMS"));

            c1.send("CREATE_ROOM| 好友房 \n");
            assertEquals("创建者收到 ROOM_JOINED", "ROOM_JOINED|1|好友房|1|1:alice:0", c1.readLine(3000));
            assertEquals("创建者收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|1:alice:0", c1.readLine(3000));

            assertEquals("c2 LIST_ROOMS 看到房间", "ROOM_LIST|1,好友房,1,4,WAITING,1",
                    request(c2, "LIST_ROOMS"));

            c2.send("JOIN|1\n");
            String players2 = "1:alice:0;2:bob:0";
            assertEquals("加入者收到 ROOM_JOINED", "ROOM_JOINED|1|好友房|1|" + players2, c2.readLine(3000));
            assertEquals("加入者收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + players2, c2.readLine(3000));
            assertEquals("房间内其他成员收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + players2, c1.readLine(3000));

            c2.send("READY|1\n");
            String ready2 = "1:alice:0;2:bob:1";
            assertEquals("READY|1 后 c1 收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + ready2, c1.readLine(3000));
            assertEquals("READY|1 后 c2 收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + ready2, c2.readLine(3000));

            c2.send("READY|0\n");
            assertEquals("READY|0 后 c1 收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + players2, c1.readLine(3000));
            assertEquals("READY|0 后 c2 收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + players2, c2.readLine(3000));

            c2.send("READY|1\n");
            assertEquals("再次 READY|1 后 c1 收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + ready2, c1.readLine(3000));
            assertEquals("再次 READY|1 后 c2 收到 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|1|" + ready2, c2.readLine(3000));

            String nonHostStart = request(c2, "START_GAME");
            assertError("非房主 START_GAME → 415", nonHostStart, "415", "START_GAME");
            assertNoMessage(c1, "非房主开局失败不广播");

            c1.send("START_GAME\n");
            String start = "GAME_START|" + GameConfig.COUNTDOWN_MS + "|" + GameConfig.ROUND_TIME_LIMIT_MS;
            assertEquals("房主 START_GAME → c1 收到 GAME_START", start, c1.readLine(3000));
            assertEquals("房主 START_GAME → c2 收到 GAME_START", start, c2.readLine(3000));

            // PLAYING 阶段 MOVE / BOMB 交给 Room.deliverInput（当前 GameRoom 空处理）；STATE 会持续到达，
            // 断言“没有非 STATE 的应答报文”且连接保持可用
            c1.send("MOVE|U|1\n");
            c1.send("MOVE|D|0\n");
            c2.send("BOMB\n");
            assertNoNonStateMessage(c1, "PLAYING 下合法 MOVE 不产生非 STATE 回包");
            assertNoNonStateMessage(c2, "PLAYING 下 BOMB 不产生非 STATE 回包");
            assertEquals("输入后 PING 仍正常（c1）", "PONG|1", requestNonState(c1, "PING|1"));
            assertEquals("输入后 PING 仍正常（c2）", "PONG|2", requestNonState(c2, "PING|2"));

            c1.send("CHAT|大家好\n");
            assertEquals("聊天广播 c1", "CHAT|1|alice|大家好", readNonState(c1, 3000));
            assertEquals("聊天广播 c2", "CHAT|1|alice|大家好", readNonState(c2, 3000));

            c2.send("CHAT|hi there\n");
            assertEquals("聊天广播（发送者本人）", "CHAT|2|bob|hi there", readNonState(c2, 3000));
            assertEquals("聊天广播（其他成员）", "CHAT|2|bob|hi there", readNonState(c1, 3000));

            assertError("PLAYING 中 BACK_TO_ROOM → 417", requestNonState(c1, "BACK_TO_ROOM"), "417", "BACK_TO_ROOM");
            assertError("PLAYING 中 READY → 417", requestNonState(c2, "READY|1"), "417", "READY");
            assertEquals("PLAYING 房间列表", "ROOM_LIST|1,好友房,2,4,PLAYING,1", requestNonState(c1, "LIST_ROOMS"));

            c1.send("LEAVE_ROOM\n");
            assertEquals("c1 主动离开收到 ROOM_LEFT", "ROOM_LEFT|1", readNonState(c1, 3000));
            assertEquals("c2 收到房主转移 ROOM_UPDATE", "ROOM_UPDATE|1|好友房|2|2:bob:0", readNonState(c2, 3000));

            c2.send("LEAVE_ROOM\n");
            assertEquals("最后一人 c2 收到 ROOM_LEFT", "ROOM_LEFT|1", readNonState(c2, 3000));
            assertEquals("房间销毁后列表为空", "ROOM_LIST|", requestNonState(c1, "LIST_ROOMS"));
            assertEquals("离开房间后连接仍可用", "PONG|3", requestNonState(c2, "PING|3"));
        } finally {
            server.stop();
        }
    }

    /** 未登录时除 LOGIN/PING 外一律 401；LOGIN 缺字段 400、402/403/404 错误码路由正确。 */
    private static void testUnloggedOtherMessagesReturn401AndLoginRouting() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort())) {
            String[][] protectedMessages = {
                    {"LIST_ROOMS", "LIST_ROOMS"},
                    {"CREATE_ROOM|r", "CREATE_ROOM"},
                    {"JOIN|1", "JOIN"},
                    {"LEAVE_ROOM", "LEAVE_ROOM"},
                    {"READY|1", "READY"},
                    {"START_GAME", "START_GAME"},
                    {"MOVE|U|1", "MOVE"},
                    {"BOMB", "BOMB"},
                    {"CHAT|hi", "CHAT"},
                    {"BACK_TO_ROOM", "BACK_TO_ROOM"},
                    {"ROOM_UPDATE|1|r|1|1:a:0", "ROOM_UPDATE"}
            };
            for (String[] pair : protectedMessages) {
                String resp = request(c1, pair[0]);
                assertError("未登录 " + pair[1] + " → 401", resp, "401", pair[1]);
                check("401 说明含请先登录（" + pair[1] + "）", resp != null && resp.contains("请先登录"), "resp=" + resp);
            }

            assertError("LOGIN 缺少 name 字段 → 400", request(c1, "LOGIN"), "400", "LOGIN");
            assertError("LOGIN 非法昵称 → 402", request(c1, "LOGIN|bad name"), "402", "LOGIN");
            assertEquals("未登录 PING 在任何位置均可用", "PONG|8", request(c1, "PING|8"));
            assertEquals("LOGIN 多余字段忽略（取第 0 字段）", "LOGIN_OK|1", request(c1, "LOGIN|alice|extra"));

            assertError("重名 LOGIN → 403", request(c2, "LOGIN|alice"), "403", "LOGIN");
            assertError("已登录再次 LOGIN → 404", request(c1, "LOGIN|bob"), "404", "LOGIN");
            assertEquals("登录失败后更正昵称成功", "LOGIN_OK|2", request(c2, "LOGIN|bob"));
        } finally {
            server.stop();
        }
    }

    /** 字段缺失/取值非法 400；多余字段忽略。 */
    private static void testFieldValidationAndExtraFieldsIgnored() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort())) {
            assertEquals("c1 登录", "LOGIN_OK|1", request(c1, "LOGIN|alice"));
            assertEquals("c2 登录", "LOGIN_OK|2", request(c2, "LOGIN|bob"));

            assertError("CREATE_ROOM 缺字段 → 400", request(c1, "CREATE_ROOM"), "400", "CREATE_ROOM");
            assertError("JOIN 缺字段 → 400", request(c1, "JOIN"), "400", "JOIN");
            assertError("JOIN 非整数 → 400", request(c1, "JOIN|abc"), "400", "JOIN");
            assertError("JOIN 小数 → 400", request(c1, "JOIN|1.0"), "400", "JOIN");
            assertError("JOIN 空字段 → 400", request(c1, "JOIN|"), "400", "JOIN");
            assertError("JOIN 溢出 int → 400", request(c1, "JOIN|99999999999"), "400", "JOIN");
            assertError("READY 缺字段 → 400", request(c1, "READY"), "400", "READY");
            assertError("READY|2 → 400", request(c1, "READY|2"), "400", "READY");
            assertError("READY|01 → 400", request(c1, "READY|01"), "400", "READY");
            assertError("READY|空 → 400", request(c1, "READY|"), "400", "READY");
            assertError("READY|true → 400", request(c1, "READY|true"), "400", "READY");

            String[] badMoves = {
                    "MOVE", "MOVE|U", "MOVE||1", "MOVE|X|1", "MOVE|UU|1", "MOVE|u|1",
                    "MOVE|U|2", "MOVE|U|", "MOVE|U|true", "MOVE|UP|1"
            };
            for (String line : badMoves) {
                assertError("非法 MOVE[" + line + "] → 400", request(c1, line), "400", "MOVE");
            }
            assertError("CHAT 缺字段 → 400", request(c1, "CHAT"), "400", "CHAT");

            // 多余字段忽略：CREATE_ROOM/JOIN/READY/MOVE/CHAT 均只取约定个数
            c1.send("CREATE_ROOM|roomA|extra\n");
            assertEquals("CREATE_ROOM 多余字段忽略（ROOM_JOINED）", "ROOM_JOINED|1|roomA|1|1:alice:0", c1.readLine(3000));
            assertEquals("CREATE_ROOM 多余字段忽略（ROOM_UPDATE）", "ROOM_UPDATE|1|roomA|1|1:alice:0", c1.readLine(3000));
            c2.send("JOIN|1|extra\n");
            String players = "1:alice:0;2:bob:0";
            assertEquals("JOIN 多余字段忽略（ROOM_JOINED）", "ROOM_JOINED|1|roomA|1|" + players, c2.readLine(3000));
            assertEquals("JOIN 多余字段忽略（ROOM_UPDATE）", "ROOM_UPDATE|1|roomA|1|" + players, c2.readLine(3000));
            assertEquals("c1 收到加入更新", "ROOM_UPDATE|1|roomA|1|" + players, c1.readLine(3000));

            c2.send("READY|1|extra\n");
            String ready = "1:alice:0;2:bob:1";
            assertEquals("READY 多余字段忽略（c1）", "ROOM_UPDATE|1|roomA|1|" + ready, c1.readLine(3000));
            assertEquals("READY 多余字段忽略（c2）", "ROOM_UPDATE|1|roomA|1|" + ready, c2.readLine(3000));

            // WAITING 下合法 MOVE/BOMB 被静默忽略，无回包
            c1.send("MOVE|U|1|extra\n");
            c1.send("BOMB|extra\n");
            assertNoMessage(c1, "WAITING 下 MOVE/BOMB 无回包");
            assertEquals("忽略后连接仍可用", "PONG|1", request(c1, "PING|1"));
        } finally {
            server.stop();
        }
    }

    /** 业务错误码经路由层原样转换为 ERROR|code|req|message。 */
    private static void testBusinessErrorCodes() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort());
             ClientSocket c3 = new ClientSocket(server.getPort());
             ClientSocket c4 = new ClientSocket(server.getPort());
             ClientSocket c5 = new ClientSocket(server.getPort())) {
            assertEquals("c1 登录", "LOGIN_OK|1", request(c1, "LOGIN|alice"));
            assertEquals("c2 登录", "LOGIN_OK|2", request(c2, "LOGIN|bob"));
            assertEquals("c3 登录", "LOGIN_OK|3", request(c3, "LOGIN|carol"));
            assertEquals("c4 登录", "LOGIN_OK|4", request(c4, "LOGIN|dave"));
            assertEquals("c5 登录", "LOGIN_OK|5", request(c5, "LOGIN|erin"));

            // 不在房间
            assertError("不在房间 LEAVE_ROOM → 414", request(c1, "LEAVE_ROOM"), "414", "LEAVE_ROOM");
            assertError("不在房间 READY → 414", request(c1, "READY|1"), "414", "READY");
            assertError("不在房间 START_GAME → 414", request(c1, "START_GAME"), "414", "START_GAME");
            assertError("不在房间 BACK_TO_ROOM → 414", request(c1, "BACK_TO_ROOM"), "414", "BACK_TO_ROOM");
            assertError("不在房间 CHAT → 414", request(c1, "CHAT|hello"), "414", "CHAT");
            c1.send("MOVE|U|1\n");
            c1.send("BOMB\n");
            assertNoMessage(c1, "不在房间 MOVE/BOMB 静默忽略");

            // 房间名校验与不存在房间
            assertError("非法房间名（空格）→ 400", request(c2, "CREATE_ROOM|bad name"), "400", "CREATE_ROOM");
            assertError("空房间名 → 400", request(c2, "CREATE_ROOM|"), "400", "CREATE_ROOM");
            assertError("加入不存在房间 → 411", request(c2, "JOIN|99"), "411", "JOIN");

            // 创建并加入
            c1.send("CREATE_ROOM|r1\n");
            assertEquals("创建房间 ROOM_JOINED", "ROOM_JOINED|1|r1|1|1:alice:0", c1.readLine(3000));
            assertEquals("创建房间 ROOM_UPDATE", "ROOM_UPDATE|1|r1|1|1:alice:0", c1.readLine(3000));
            assertError("已在房间 CREATE_ROOM → 410", request(c1, "CREATE_ROOM|r2"), "410", "CREATE_ROOM");
            assertError("已在房间 JOIN → 410", request(c1, "JOIN|1"), "410", "JOIN");
            assertError("房主 READY → 417", request(c1, "READY|1"), "417", "READY");
            assertError("仅 1 人 START_GAME → 416", request(c1, "START_GAME"), "416", "START_GAME");

            // 满员 4 人（逐个等待加入报文，确保加入顺序确定为 c2→c3→c4）
            c2.send("JOIN|1\n");
            assertEquals("c2 加入 ROOM_JOINED", "ROOM_JOINED|1|r1|1|1:alice:0;2:bob:0", c2.readLine(3000));
            c3.send("JOIN|1\n");
            assertEquals("c3 加入 ROOM_JOINED", "ROOM_JOINED|1|r1|1|1:alice:0;2:bob:0;3:carol:0", c3.readLine(3000));
            c4.send("JOIN|1\n");
            assertEquals("c4 加入 ROOM_JOINED", "ROOM_JOINED|1|r1|1|1:alice:0;2:bob:0;3:carol:0;4:dave:0",
                    c4.readLine(3000));
            drainAll(c1, c2, c3, c4);
            assertEquals("满员后房间列表 cur=4", "ROOM_LIST|1,r1,4,4,WAITING,1",
                    request(c5, "LIST_ROOMS"));
            assertError("满员后第 5 人 JOIN → 412", request(c5, "JOIN|1"), "412", "JOIN");

            assertError("非房主 START_GAME → 415", request(c2, "START_GAME"), "415", "START_GAME");
            assertError("有人未准备 START_GAME → 416", request(c1, "START_GAME"), "416", "START_GAME");

            c2.send("READY|1\n");
            c3.send("READY|1\n");
            c4.send("READY|1\n");
            drainAll(c1, c2, c3, c4);
            c1.send("START_GAME\n");
            String start = "GAME_START|3000|180000";
            assertEquals("开局 c1 收到 GAME_START", start, c1.readLine(3000));
            assertEquals("开局 c2 收到 GAME_START", start, c2.readLine(3000));
            assertEquals("开局 c3 收到 GAME_START", start, c3.readLine(3000));
            assertEquals("开局 c4 收到 GAME_START", start, c4.readLine(3000));

            assertError("PLAYING 中第 5 人 JOIN → 413", requestNonState(c5, "JOIN|1"), "413", "JOIN");
            assertError("PLAYING 中房主再次 START_GAME → 417", requestNonState(c1, "START_GAME"), "417", "START_GAME");
            assertError("PLAYING 中 READY → 417", requestNonState(c2, "READY|0"), "417", "READY");

            assertEquals("房间列表包含 r1（PLAYING，4 人）", "ROOM_LIST|1,r1,4,4,PLAYING,1",
                    requestNonState(c5, "LIST_ROOMS"));

            // c2 主动离开 → ROOM_UPDATE 广播；房主仍为 c1（期间穿插的 STATE 由 readNonState 跳过）
            c2.send("LEAVE_ROOM\n");
            assertEquals("c2 收到 ROOM_LEFT", "ROOM_LEFT|1", readNonState(c2, 3000));
            String afterLeave = "1:alice:0;3:carol:1;4:dave:1";
            assertEquals("c1 收到成员变化", "ROOM_UPDATE|1|r1|1|" + afterLeave, readNonState(c1, 3000));
            assertEquals("c3 收到成员变化", "ROOM_UPDATE|1|r1|1|" + afterLeave, readNonState(c3, 3000));
            assertEquals("c4 收到成员变化", "ROOM_UPDATE|1|r1|1|" + afterLeave, readNonState(c4, 3000));

            // c1 离开 → 房主转移给最早加入的 c3（新主机准备状态清零，c4 保持已准备）
            c1.send("LEAVE_ROOM\n");
            assertEquals("c1 收到 ROOM_LEFT", "ROOM_LEFT|1", readNonState(c1, 3000));
            String afterHostLeave = "3:carol:0;4:dave:1";
            assertEquals("c3 收到房主转移", "ROOM_UPDATE|1|r1|3|" + afterHostLeave, readNonState(c3, 3000));
            assertEquals("c4 收到房主转移", "ROOM_UPDATE|1|r1|3|" + afterHostLeave, readNonState(c4, 3000));

            // c5 创建第二个房间，列表按房间号排序；已在房间时 JOIN 1 → 410
            c5.send("CREATE_ROOM|r2\n");
            assertEquals("c5 创建 r2 ROOM_JOINED", "ROOM_JOINED|2|r2|5|5:erin:0", c5.readLine(3000));
            assertEquals("c5 创建 r2 ROOM_UPDATE", "ROOM_UPDATE|2|r2|5|5:erin:0", c5.readLine(3000));
            assertError("已在房间 JOIN 1 → 410", request(c5, "JOIN|1"), "410", "JOIN");
            assertEquals("房间列表按房间号升序",
                    "ROOM_LIST|1,r1,2,4,PLAYING,3;2,r2,1,4,WAITING,5", requestNonState(c5, "LIST_ROOMS"));
            c5.send("LEAVE_ROOM\n");
            assertEquals("c5 离开 r2 收到 ROOM_LEFT", "ROOM_LEFT|2", c5.readLine(3000));
        } finally {
            server.stop();
        }
    }

    /** CHAT 校验：缺字段 400；空/纯空白/超长/控制字符 405；非法文本不广播；合法文本双方收到；多余字段忽略。 */
    private static void testChatValidation405() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort())) {
            assertEquals("c1 登录", "LOGIN_OK|1", request(c1, "LOGIN|alice"));
            assertEquals("c2 登录", "LOGIN_OK|2", request(c2, "LOGIN|bob"));

            assertError("CHAT 缺字段 → 400", request(c1, "CHAT"), "400", "CHAT");
            // 字段取值 405 优先于成员关系 414
            assertError("不在房间但 CHAT 文本为空 → 405", request(c1, "CHAT|"), "405", "CHAT");
            assertError("不在房间但 CHAT 含控制字符 → 405", request(c1, "CHAT|a\tb"), "405", "CHAT");
            assertError("不在房间且文本合法 CHAT → 414", request(c1, "CHAT|hi"), "414", "CHAT");

            c1.send("CREATE_ROOM|chat\n");
            c1.readLine(3000);
            c1.readLine(3000);
            c2.send("JOIN|1\n");
            drainAll(c1, c2);

            String overlong = "a".repeat(GameConfig.MAX_CHAT_LENGTH + 1);
            String[] invalidTexts = {"", "   ", overlong, "a\tb", "hi\u0001", "\u007F"};
            for (String text : invalidTexts) {
                assertError("非法聊天文本[" + describe(text) + "] → 405", request(c1, "CHAT|" + text), "405", "CHAT");
            }
            assertNoMessage(c1, "非法聊天不向发送者广播");
            assertNoMessage(c2, "非法聊天不向其他成员广播");

            String hundred = "字".repeat(GameConfig.MAX_CHAT_LENGTH);
            c1.send("CHAT|" + hundred + "\n");
            assertEquals("100 字合法（c1）", "CHAT|1|alice|" + hundred, c1.readLine(3000));
            assertEquals("100 字合法（c2）", "CHAT|1|alice|" + hundred, c2.readLine(3000));

            // 多余字段忽略：只取第 0 字段作为 text
            c2.send("CHAT|hi|extra\n");
            assertEquals("CHAT 多余字段忽略（c2）", "CHAT|2|bob|hi", c2.readLine(3000));
            assertEquals("CHAT 多余字段忽略（c1）", "CHAT|2|bob|hi", c1.readLine(3000));
        } finally {
            server.stop();
        }
    }

    /** PING 校验与畸形计数：非法 PING 计畸形、连续 5 条畸形踢出、合法消息清零、按连接隔离。 */
    private static void testPingAndMalformedKick() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket a = new ClientSocket(server.getPort());
             ClientSocket b = new ClientSocket(server.getPort());
             ClientSocket c = new ClientSocket(server.getPort())) {
            // 合法 PING（含边界 long，原值回显）
            assertEquals("PING|123 → PONG|123", "PONG|123", request(a, "PING|123"));
            assertEquals("PING|-5 → PONG|-5", "PONG|-5", request(a, "PING|-5"));
            assertEquals("PING|001 原值回显", "PONG|001", request(a, "PING|001"));
            assertEquals("PING|Long.MAX_VALUE", "PONG|9223372036854775807",
                    request(a, "PING|9223372036854775807"));
            assertEquals("PING 多余字段忽略", "PONG|42", request(a, "PING|42|extra"));

            // 非法 PING：400 + 计一次畸形
            assertError("PING 缺字段 → 400", request(a, "PING"), "400", "PING");
            assertError("PING 非数字 → 400", request(a, "PING|abc"), "400", "PING");
            assertError("PING 空字段 → 400", request(a, "PING|"), "400", "PING");
            assertError("PING 溢出 long → 400", request(a, "PING|9223372036854775808"), "400", "PING");
            assertEquals("合法 PING 清零畸形计数", "PONG|7", request(a, "PING|7"));

            // 连接 a 与 b 各发送 4 条解码失败的畸形行（分别累计到 4，均未触发踢出）
            for (int i = 1; i <= 4; i++) {
                assertDecodeError("连接 a 第 " + i + " 条畸形行 → 400", request(a, "NOPE_A" + i), "NOPE_A" + i);
            }
            for (int i = 1; i <= 4; i++) {
                assertDecodeError("连接 b 第 " + i + " 条畸形行 → 400", request(b, "NOPE_B" + i), "NOPE_B" + i);
            }
            assertEquals("连接 a 计满 4 条后仍存活（PING 合法）", "PONG|8", request(a, "PING|8"));

            // 连接 b 再发第 5 条 → 回 400 后收到 KICKED|PROTOCOL_ERROR 并断开
            b.send("NOPE_B5\n");
            assertDecodeError("连接 b 第 5 条畸形行 → 400", b.readLine(3000), "NOPE_B5");
            assertEquals("连接 b 收到 KICKED|PROTOCOL_ERROR", "KICKED|PROTOCOL_ERROR", b.readLine(3000));
            check("连接 b 随后 EOF", b.expectEof(3000), "应读到 EOF");

            // a 未被 b 踢出影响；穿插合法 PING 清零零后不会在 4 条时被踢
            for (int i = 1; i <= 4; i++) {
                assertDecodeError("连接 a 清零后第 " + i + " 条畸形行 → 400", request(a, "BAD_A" + i), "BAD_A" + i);
            }
            assertEquals("连接 a 清零后再发 4 条仍存活", "PONG|9", request(a, "PING|9"));

            // 连接 a 连续 5 条畸形行 → 第 5 条后 ERROR + KICKED + EOF
            for (int i = 1; i <= 4; i++) {
                assertDecodeError("连接 a 连续畸形第 " + i + " 条 → 400", request(a, "KILL_A" + i), "KILL_A" + i);
            }
            a.send("KILL_A5\n");
            assertDecodeError("连接 a 连续畸形第 5 条 → 400", a.readLine(3000), "KILL_A5");
            assertEquals("连接 a 收到 KICKED|PROTOCOL_ERROR", "KICKED|PROTOCOL_ERROR", a.readLine(3000));
            check("连接 a 随后 EOF", a.expectEof(3000), "应读到 EOF");

            // 非法 PING 计入畸形：c 先发 1 条非法 PING（计数 1），再发 4 条畸形行，第 4 条时达到 5 被踢出
            assertError("连接 c 非法 PING → 400 并计畸形", request(c, "PING|bad"), "400", "PING");
            for (int i = 1; i <= 3; i++) {
                assertDecodeError("连接 c 随后第 " + i + " 条畸形行 → 400", request(c, "PING_C" + i), "PING_C" + i);
            }
            c.send("PING_C4\n");
            assertDecodeError("连接 c 第 4 条畸形行（累计 5）→ 400", c.readLine(3000), "PING_C4");
            assertEquals("连接 c 达到 5 条畸形后收到 KICKED|PROTOCOL_ERROR", "KICKED|PROTOCOL_ERROR", c.readLine(3000));
            check("连接 c 随后 EOF", c.expectEof(3000), "应读到 EOF");
        } finally {
            server.stop();
        }
    }

    /** 未登录/解码错误 400（req 为空）；登录后客户端发送服务端专用消息类型 → 400（req 为类型名）。 */
    private static void testServerOnlyAndDecodeErrors400() throws Exception {
        ServerMain server = new ServerMain(0);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            String unknownType = request(client, "X_FOO|a");
            assertError("未知消息类型 → 400|空 req", unknownType, "400", "");
            check("未知类型错误说明含未知消息类型：X_FOO",
                    unknownType != null && unknownType.contains("未知消息类型") && unknownType.contains("X_FOO"),
                    "resp=" + unknownType);
            String missingType = request(client, "|a");
            assertError("缺少消息类型 → 400|空 req", missingType, "400", "");
            check("缺少类型说明", missingType != null && missingType.contains("缺少消息类型"), "resp=" + missingType);

            assertEquals("登录成功", "LOGIN_OK|1", request(client, "LOGIN|alice"));

            MessageType[] serverOnly = {
                    MessageType.LOGIN_OK, MessageType.ROOM_LIST, MessageType.ROOM_JOINED,
                    MessageType.ROOM_UPDATE, MessageType.ROOM_LEFT, MessageType.GAME_START,
                    MessageType.STATE, MessageType.DEAD, MessageType.GAME_OVER,
                    MessageType.ERROR, MessageType.KICKED, MessageType.PONG
            };
            for (MessageType type : serverOnly) {
                String resp = request(client, type.name());
                assertError("客户端发送服务端专用类型 " + type + " → 400", resp, "400", type.name());
            }
            assertEquals("连续 400 后连接仍可用", "PONG|1", request(client, "PING|1"));
        } finally {
            server.stop();
        }
    }

    /** 处理器内部 RuntimeException → ERROR|500|<req>|服务器内部错误，记录日志且连接保持可用。 */
    private static void testRuntimeExceptionReturns500AndConnectionStaysUsable() throws Exception {
        LobbyManager lobby = new LobbyManager();
        MessageRouter router = new MessageRouter(lobby);
        ServerMain server = new ServerMain(0, router, System::currentTimeMillis);
        server.start();
        try (ClientSocket client = new ClientSocket(server.getPort())) {
            assertEquals("登录成功", "LOGIN_OK|1", request(client, "LOGIN|alice"));

            router.setTestHook(type -> {
                if (type == MessageType.LIST_ROOMS) {
                    throw new IllegalStateException("测试注入的处理器异常");
                }
            });

            String resp = request(client, "LIST_ROOMS");
            assertError("处理器 RuntimeException → 500", resp, "500", "LIST_ROOMS");
            assertEquals("500 说明为服务器内部错误", "ERROR|500|LIST_ROOMS|服务器内部错误", resp);

            assertEquals("500 后连接仍可用（PING）", "PONG|7", request(client, "PING|7"));
            String again = request(client, "LIST_ROOMS");
            assertEquals("500 后再次请求仍回 500（连接未断开）", "ERROR|500|LIST_ROOMS|服务器内部错误", again);

            router.setTestHook(null);
            assertEquals("清除钩子后 LIST_ROOMS 正常", "ROOM_LIST|", request(client, "LIST_ROOMS"));
            assertEquals("500 恢复后连接仍可用", "PONG|8", request(client, "PING|8"));
        } finally {
            server.stop();
        }
    }

    // ---------------- 辅助方法 ----------------

    private static String request(ClientSocket client, String line) throws IOException {
        client.send(line + "\n");
        return client.readLine(3000);
    }

    /** 发送请求并返回下一条非 STATE 报文（对局开始后 STATE 每 40ms 持续广播，按需跳过）。 */
    private static String requestNonState(ClientSocket client, String line) throws IOException {
        client.send(line + "\n");
        return readNonState(client, 3000);
    }

    /** 读取下一条非 STATE 报文；超时或连接关闭返回 null。 */
    private static String readNonState(ClientSocket client, long timeoutMs) {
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

    private static void assertNoNonStateMessage(ClientSocket client, String label) {
        String extra = readNonState(client, 200);
        check(label, extra == null, "收到非 STATE 报文: " + extra);
    }

    private static void assertNoMessage(ClientSocket client, String label) {
        String extra = client.readLine(150);
        check(label, extra == null, "收到多余报文: " + extra);
    }

    private static void drainAll(ClientSocket... clients) {
        for (ClientSocket client : clients) {
            while (client.readLine(120) != null) {
                // 丢弃
            }
        }
    }

    private static void assertDecodeError(String name, String actual, String typeName) {
        boolean ok = actual != null && actual.startsWith("ERROR|400||") && actual.contains(typeName);
        check(name, ok, "实际=" + actual);
    }

    /** 断言为 ERROR|code|req|非空说明。 */
    private static void assertError(String name, String actual, String code, String req) {
        boolean ok = false;
        String detail = "实际=" + actual;
        if (actual != null) {
            String[] parts = actual.split("\\|", 4);
            ok = parts.length == 4 && "ERROR".equals(parts[0]) && code.equals(parts[1])
                    && req.equals(parts[2]) && !parts[3].isEmpty();
        }
        check(name, ok, detail);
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
