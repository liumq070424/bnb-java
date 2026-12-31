package bnb.server;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.common.TileType;
import bnb.server.ServerTestSupport.MutableClock;
import bnb.server.game.GameMap;
import bnb.server.game.GameScheduler;
import bnb.server.game.GameRoom;
import bnb.server.lobby.LobbyManager;
import bnb.server.lobby.Room;
import bnb.server.lobby.RoomInfo;
import bnb.server.lobby.RoomState;
import bnb.server.lobby.Session;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * D-02 自动化端到端联调（真实 ServerMain + 真实 TCP 客户端 + 手动推进共享调度器）：
 * <ul>
 *   <li>2 客户端完整流程：登录→创建/加入→准备→开局→移动/放泡/爆炸/道具掉落与拾取→胜负→
 *       {@code GAME_OVER}→{@code BACK_TO_ROOM}→重置→再来一局（新地图/新属性）；</li>
 *   <li>3 客户端游戏中断线/主动离开→{@code OPPONENTS_LEFT}→房主转移→服务端关闭 {@code KICKED|SERVER_SHUTDOWN}；</li>
 *   <li>房间满 412 与游戏中加入 413；</li>
 *   <li>C-09 15 秒自动返回与服务端返回超时竞态（服务端已重置后迟到 BACK_TO_ROOM 返回 ERROR 417；
 *       最后返回先于超时仅重置一次、不重复广播）。</li>
 * </ul>
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.EndToEndFlowTest}。
 */
public final class EndToEndFlowTest {

    private static int passed = 0;
    private static int failed = 0;

    private EndToEndFlowTest() {
    }

    public static void main(String[] args) throws Exception {
        try {
            testFullRoundFlowAndSecondRound();
            testThreePlayersLeaveDisconnectOpponentsLeftAndShutdown();
            testRoomFullAndPlayingJoinRejected();
            testAutoReturnAndServerTimeoutRaceWithRealServer();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] EndToEndFlowTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("EndToEndFlowTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 2 客户端完整对局 + 道具掉落/拾取 + BACK_TO_ROOM 重置 + 再来一局。 */
    private static void testFullRoundFlowAndSecondRound() throws Exception {
        long seed1 = findSeedForBoxAndDrop(3, 1);
        long seed2 = findDifferentMapSeed(seed1);
        String map1 = GameMap.createDefault(seed1).encode();
        String map2 = GameMap.createDefault(seed2).encode();

        LobbyManager lobby = new LobbyManager();
        List<Long> seeds = List.of(seed1, seed2);
        AtomicInteger seedIndex = new AtomicInteger();
        lobby.setGameSeedSupplier(() -> seeds.get(seedIndex.getAndIncrement()));
        GameScheduler manual = new GameScheduler(() -> 0L);
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        lobby.setGameScheduler(manual);
        RawClient a = null;
        RawClient b = null;
        try {
            a = new RawClient(server.getPort());
            b = new RawClient(server.getPort());
            expectPrefix(a, request(a, "LOGIN|alice"), "LOGIN_OK|1", "alice 登录");
            expectPrefix(b, request(b, "LOGIN|bob"), "LOGIN_OK|2", "bob 登录");

            a.send("CREATE_ROOM|flow\n");
            expectPrefix(a, a.nextLine(3000), "ROOM_JOINED|1|flow|1|1:alice:0", "创建房间 ROOM_JOINED");
            expectPrefix(a, a.nextLine(3000), "ROOM_UPDATE|1|flow|1|1:alice:0", "创建房间 ROOM_UPDATE");
            b.send("JOIN|1\n");
            expectPrefix(b, b.nextLine(3000), "ROOM_JOINED|1|flow|1|1:alice:0;2:bob:0", "加入 ROOM_JOINED");
            expectPrefix(b, b.nextLine(3000), "ROOM_UPDATE|1|flow|1|1:alice:0;2:bob:0", "加入 ROOM_UPDATE");
            expectPrefix(a, a.nextLine(3000), "ROOM_UPDATE|1|flow|1|1:alice:0;2:bob:0", "A 收到加入更新");
            b.send("READY|1\n");
            String ready = "1:alice:0;2:bob:1";
            expectPrefix(a, a.nextLine(3000), "ROOM_UPDATE|1|flow|1|" + ready, "A 收到准备更新");
            expectPrefix(b, b.nextLine(3000), "ROOM_UPDATE|1|flow|1|" + ready, "B 收到准备更新");

            a.send("START_GAME\n");
            String gameStart = "GAME_START|" + GameConfig.COUNTDOWN_MS + "|" + GameConfig.ROUND_TIME_LIMIT_MS;
            expectPrefix(a, a.nextLine(3000), gameStart, "A 收到 GAME_START");
            expectPrefix(b, b.nextLine(3000), gameStart, "B 收到 GAME_START");
            assertEquals("开局后房间状态 PLAYING", RoomState.PLAYING, roomState(lobby));

            // 倒计时 150 tick → PLAYING
            ticks(manual, 150);
            check("A 首帧地图与 seed1 一致",
                    a.waitState(s -> stateFields(s)[4].equals(map1), 3000), a.lastState);
            check("倒计时结束进入 PLAYING",
                    a.waitState(s -> stateFields(s)[2].equals("1")
                            && stateFields(s)[3].equals("180000"), 3000), a.lastState);

            // A 移动到 (2,1)
            sendInput(a, lobby, "alice", "MOVE|R|1");
            manual.tick();
            sendInput(a, lobby, "alice", "MOVE|R|0");
            ticks(manual, 9);
            check("A 移动到 (2,1)",
                    a.waitState(s -> playerFields(s, 1) != null
                            && playerFields(s, 1)[1].equals("2000")
                            && playerFields(s, 1)[2].equals("1000"), 3000), a.lastState);

            // A 在 (2,1) 放泡后离开爆炸范围到 (1,2)
            sendInput(a, lobby, "alice", "BOMB");
            manual.tick(); // tick161 放置
            sendInput(a, lobby, "alice", "MOVE|L|1");
            manual.tick();
            sendInput(a, lobby, "alice", "MOVE|L|0");
            ticks(manual, 9); // (1,1)
            sendInput(a, lobby, "alice", "MOVE|D|1");
            manual.tick();
            sendInput(a, lobby, "alice", "MOVE|D|0");
            ticks(manual, 9); // (1,2)
            manual.tick(); // tick182（偶数快照点，确认落位）
            check("A 移动到安全格 (1,2)",
                    a.waitState(s -> playerFields(s, 1) != null
                            && playerFields(s, 1)[1].equals("1000")
                            && playerFields(s, 1)[2].equals("2000"), 3000), a.lastState);

            // 等待爆炸（tick310）：软箱 (3,1) 被毁并掉落道具；A 存活
            ticks(manual, 128);
            check("爆炸后 (3,1) 软箱消失并掉落道具",
                    a.waitState(s -> {
                        String[] f = stateFields(s);
                        return idx(f[4], 3, 1) == '0' && !f[8].isEmpty() && f[8].startsWith("3,1,");
                    }, 3000), a.lastState);
            check("爆炸后水柱存在且 A 存活",
                    a.waitState(s -> !stateFields(s)[7].isEmpty()
                            && playerFields(s, 1) != null && playerFields(s, 1)[4].equals("1"), 3000),
                    a.lastState);
            String itemCode = stateFields(a.lastState)[8].split(",")[2];
            int statIndex = switch (itemCode) {
                case "P" -> 5; // pl: id,fx,fy,dir,alive,power,maxBombs,speed,kills
                case "B" -> 6;
                case "S" -> 7;
                default -> -1;
            };
            check("道具类型合法（P/B/S）", statIndex > 0, "code=" + itemCode);

            // 等待水柱消失（20 tick 后）
            ticks(manual, 20);
            check("20 tick 后水柱消失且道具仍在地上",
                    a.waitState(s -> stateFields(s)[7].isEmpty() && stateFields(s)[8].startsWith("3,1,"), 3000),
                    a.lastState);

            // A 从 (1,2) → (1,1) → (2,1) → (3,1) 落位拾取道具
            sendInput(a, lobby, "alice", "MOVE|U|1");
            manual.tick();
            sendInput(a, lobby, "alice", "MOVE|U|0");
            ticks(manual, 9);
            sendInput(a, lobby, "alice", "MOVE|R|1");
            manual.tick();
            ticks(manual, 9); // 落 (2,1) 并继续走向 (3,1)
            sendInput(a, lobby, "alice", "MOVE|R|0");
            ticks(manual, 10); // 落 (3,1) 拾取
            check("A 落位 (3,1) 拾取道具且对应属性 +1",
                    a.waitState(s -> {
                        String[] pf = playerFields(s, 1);
                        return stateFields(s)[8].isEmpty() && pf != null
                                && pf[1].equals("3000") && pf[2].equals("1000")
                                && statIndex > 0 && pf[statIndex].equals("2");
                    }, 3000), a.lastState + " statIndex=" + statIndex);

            // B 在出生点 (13,1) 放泡自炸 → A 最后存活
            sendInput(b, lobby, "bob", "BOMB");
            manual.tick(); // tick361
            ticks(manual, 149); // tick510 爆炸
            String deadA = a.nextLine(3000);
            String deadB = b.nextLine(3000);
            expectPrefix(deadA, "DEAD|2|0", "A 收到 DEAD（B 自炸 killer=0）");
            expectPrefix(deadB, "DEAD|2|0", "B 收到 DEAD（B 自炸 killer=0）");
            String overA = a.nextLine(3000);
            String overB = b.nextLine(3000);
            expectPrefix(overA, "GAME_OVER|LAST_SURVIVOR|1|1,0,7200,1;2,0,7200,0", "A 收到 GAME_OVER");
            expectPrefix(overB, "GAME_OVER|LAST_SURVIVOR|1|1,0,7200,1;2,0,7200,0", "B 收到 GAME_OVER");
            expectPrefix(a.nextLine(3000), "ROOM_UPDATE|1|flow|1|1:alice:0;2:bob:1", "A 收到结算后 ROOM_UPDATE");
            expectPrefix(b.nextLine(3000), "ROOM_UPDATE|1|flow|1|1:alice:0;2:bob:1", "B 收到结算后 ROOM_UPDATE");
            check("最终 STATE phase 仍为 PLAYING 且 B alive=0",
                    stateFields(a.lastState)[2].equals("1")
                            && playerFields(a.lastState, 2) != null
                            && playerFields(a.lastState, 2)[4].equals("0"), a.lastState);
            assertEquals("房间进入 RESULT", RoomState.RESULT, roomState(lobby));

            // 双方 BACK_TO_ROOM → 重置 WAITING，ready 全 0
            a.send("BACK_TO_ROOM\n");
            b.send("BACK_TO_ROOM\n");
            String reset = "ROOM_UPDATE|1|flow|1|1:alice:0;2:bob:0";
            expectPrefix(a.nextLine(3000), reset, "A 收到重置 ROOM_UPDATE");
            expectPrefix(b.nextLine(3000), reset, "B 收到重置 ROOM_UPDATE");
            assertEquals("全员返回后房间 WAITING", RoomState.WAITING, roomState(lobby));

            // 再来一局：新 seed/新地图/新玩家属性
            b.send("READY|1\n");
            String readyAgain = "ROOM_UPDATE|1|flow|1|1:alice:0;2:bob:1";
            expectPrefix(a.nextLine(3000), readyAgain, "再开局 A 准备更新");
            expectPrefix(b.nextLine(3000), readyAgain, "再开局 B 准备更新");
            a.send("START_GAME\n");
            expectPrefix(a.nextLine(3000), gameStart, "再开局 A GAME_START");
            expectPrefix(b.nextLine(3000), gameStart, "再开局 B GAME_START");
            manual.tick();
            manual.tick();
            // 新局 GameRoom 重新从 snapshotTick=1 编号，首个快照字段 tick=1, phase=0, remain=2960
            check("再来一局使用新地图 seed2",
                    a.waitState(s -> stateFields(s)[0].equals("STATE")
                            && stateFields(s)[1].equals("1")
                            && stateFields(s)[2].equals("0")
                            && stateFields(s)[4].equals(map2), 3000), a.lastState);
            check("再来一局玩家属性与击杀全新",
                    ("1,1000,1000,D,1,1,1,1,0;2,13000,1000,D,1,1,1,1,0")
                            .equals(stateFields(a.lastState)[5]), stateFields(a.lastState)[5]);
        } finally {
            closeQuietly(a);
            closeQuietly(b);
            server.stop();
        }
    }

    /** 3 人游戏中：C 断线、A 主动离开 → OPPONENTS_LEFT 胜者 B；服务端关闭发送 KICKED|SERVER_SHUTDOWN。 */
    private static void testThreePlayersLeaveDisconnectOpponentsLeftAndShutdown() throws Exception {
        LobbyManager lobby = new LobbyManager();
        lobby.setGameSeedSupplier(() -> 4242L);
        MutableClock clock = new MutableClock(0L);
        GameScheduler manual = new GameScheduler(clock);
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        lobby.setGameScheduler(manual);
        RawClient a = null;
        RawClient b = null;
        RawClient c = null;
        try {
            a = new RawClient(server.getPort());
            b = new RawClient(server.getPort());
            c = new RawClient(server.getPort());
            expectPrefix(request(a, "LOGIN|alice"), "LOGIN_OK|1", "登录 alice");
            expectPrefix(request(b, "LOGIN|bob"), "LOGIN_OK|2", "登录 bob");
            expectPrefix(request(c, "LOGIN|carol"), "LOGIN_OK|3", "登录 carol");
            a.send("CREATE_ROOM|three\n");
            readUntilPrefix(a, "ROOM_JOINED|1|three|1|1:alice:0", 3000);
            drainNonState(a, 100);
            b.send("JOIN|1\n");
            readUntilPrefix(b, "ROOM_JOINED|1|three|1|1:alice:0;2:bob:0", 3000);
            drainNonState(b, 100);
            c.send("JOIN|1\n");
            readUntilPrefix(c, "ROOM_JOINED|1|three|1|1:alice:0;2:bob:0;3:carol:0", 3000);
            drainNonState(a, 100);
            drainNonState(b, 100);
            drainNonState(c, 100);
            b.send("READY|1\n");
            c.send("READY|1\n");
            drainNonState(a, 150);
            drainNonState(b, 150);
            drainNonState(c, 150);
            a.send("START_GAME\n");
            readUntilPrefix(a, "GAME_START|", 3000);
            readUntilPrefix(b, "GAME_START|", 3000);
            readUntilPrefix(c, "GAME_START|", 3000);
            ticks(manual, 150); // PLAYING
            check("倒计时后进入 PLAYING",
                    a.waitState(s -> stateFields(s)[2].equals("1"), 3000), a.lastState);

            // C 断线（direct close socket）
            c.close();
            c = null;
            check("C 断线后成员降为 2", waitUntil(() -> listRoom(lobby) != null
                    && listRoom(lobby).cur() == 2, 3000), "");
            manual.tick(); // tick151 处理 C 离开，剩 A/B 不结算
            check("剩 2 人未结算仍在 PLAYING",
                    roomState(lobby) == RoomState.PLAYING, String.valueOf(roomState(lobby)));

            // A 主动 LEAVE_ROOM（房主离开）→ A ROOM_LEFT、B 房主更新 ROOM_UPDATE；下 tick OPPONENTS_LEFT
            drainNonState(a, 150);
            drainNonState(b, 150);
            a.send("LEAVE_ROOM\n");
            String leftA = readUntilPrefix(a, "ROOM_LEFT|1", 3000);
            expectPrefix(leftA, "ROOM_LEFT|1", "A 主动离开收到 ROOM_LEFT");
            String hostUpdate = readUntilPrefix(b, "ROOM_UPDATE|1|three|2|2:bob:0", 3000);
            expectPrefix(hostUpdate, "ROOM_UPDATE|1|three|2|2:bob:0", "B 收到房主转移 ROOM_UPDATE");
            manual.tick(); // tick152 处理 A 离开，只剩 B 存活 → OPPONENTS_LEFT
            String gameOver = b.nextLine(3000);
            expectPrefix(gameOver, "GAME_OVER|OPPONENTS_LEFT|2|", "B 收到 OPPONENTS_LEFT GAME_OVER");
            expectPrefix(b.nextLine(3000), "ROOM_UPDATE|1|three|2|2:bob:0", "B 收到结算后 ROOM_UPDATE");
            assertEquals("房间进入 RESULT", RoomState.RESULT, roomState(lobby));

            // 服务端关闭：在线连接收到 KICKED|SERVER_SHUTDOWN
            server.stop();
            String kickedB = readUntilPrefix(b, "KICKED|SERVER_SHUTDOWN", 3000);
            check("服务端关闭时 B 收到 KICKED|SERVER_SHUTDOWN",
                    kickedB != null && kickedB.equals("KICKED|SERVER_SHUTDOWN"), "got=" + kickedB);
        } finally {
            closeQuietly(a);
            closeQuietly(b);
            closeQuietly(c);
            server.stop();
        }
    }

    /** 房间满 412（第 5 人）与游戏中加入 413。 */
    private static void testRoomFullAndPlayingJoinRejected() throws Exception {
        LobbyManager lobby = new LobbyManager();
        lobby.setGameSeedSupplier(() -> 5151L);
        GameScheduler manual = new GameScheduler(() -> 0L);
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        lobby.setGameScheduler(manual);
        List<RawClient> clients = new ArrayList<>();
        try {
            for (int i = 1; i <= 5; i++) {
                RawClient c = new RawClient(server.getPort());
                clients.add(c);
                expectPrefix(request(c, "LOGIN|user" + i), "LOGIN_OK|" + i, "登录 user" + i);
            }
            RawClient host = clients.get(0);
            host.send("CREATE_ROOM|full\n");
            readUntilPrefix(host, "ROOM_JOINED|1|full|", 3000);
            drainNonState(host, 100);
            for (int i = 1; i <= 3; i++) {
                RawClient c = clients.get(i);
                c.send("JOIN|1\n");
                readUntilPrefix(c, "ROOM_JOINED|1|full|", 3000);
            }
            drainNonState(host, 150);
            RawClient fifth = clients.get(4);
            fifth.send("JOIN|1\n");
            String fullErr = fifth.nextLine(3000);
            expectPrefix(fullErr, "ERROR|412|JOIN|", "第 5 人加入满员房间返回 412");

            for (int i = 1; i <= 3; i++) {
                clients.get(i).send("READY|1\n");
            }
            drainNonState(host, 200);
            host.send("START_GAME\n");
            readUntilPrefix(host, "GAME_START|", 3000);
            fifth.send("JOIN|1\n");
            String playingErr = fifth.nextLine(3000);
            expectPrefix(playingErr, "ERROR|413|JOIN|", "游戏中加入返回 413");
            assertEquals("房间状态 PLAYING", RoomState.PLAYING, roomState(lobby));
        } finally {
            for (RawClient c : clients) {
                closeQuietly(c);
            }
            server.stop();
        }
    }

    /** C-09 竞态：服务端先超时重置后迟到 BACK_TO_ROOM 返回 417；最后返回先于超时只重置一次、无重复广播。 */
    private static void testAutoReturnAndServerTimeoutRaceWithRealServer() throws Exception {
        LobbyManager lobby = new LobbyManager();
        lobby.setGameSeedSupplier(() -> 6262L);
        MutableClock clock = new MutableClock(0L);
        GameScheduler manual = new GameScheduler(clock);
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        lobby.setGameScheduler(manual);
        RawClient a = null;
        RawClient b = null;
        try {
            a = new RawClient(server.getPort());
            b = new RawClient(server.getPort());
            expectPrefix(request(a, "LOGIN|alice"), "LOGIN_OK|1", "登录 alice");
            expectPrefix(request(b, "LOGIN|bob"), "LOGIN_OK|2", "登录 bob");
            a.send("CREATE_ROOM|race\n");
            readUntilPrefix(a, "ROOM_JOINED|1|race|1|1:alice:0", 3000);
            drainNonState(a, 100);
            b.send("JOIN|1\n");
            readUntilPrefix(b, "ROOM_JOINED|1|race|1|1:alice:0;2:bob:0", 3000);
            drainNonState(a, 100);
            drainNonState(b, 100);

            // 第一局：B 自炸结束；无人返回 → 服务端 15s 超时重置 → 迟到的 BACK_TO_ROOM 收到 ERROR 417
            startSelfKillRound(a, b, lobby, manual);
            expectRoundOver(a, b, "DEAD|2|0", "GAME_OVER|LAST_SURVIVOR|1|1,0,3000,1;2,0,3000,0",
                    "ROOM_UPDATE|1|race|1|1:alice:0;2:bob:1");
            clock.advance(GameConfig.RETURN_TIMEOUT_MS);
            manual.tick(); // 服务端返回超时自动重置
            String reset1 = "ROOM_UPDATE|1|race|1|1:alice:0;2:bob:0";
            expectPrefix(a.nextLine(3000), reset1, "超时重置 A 收到 ROOM_UPDATE");
            expectPrefix(b.nextLine(3000), reset1, "超时重置 B 收到 ROOM_UPDATE");
            assertEquals("超时后房间 WAITING", RoomState.WAITING, roomState(lobby));
            // 客户端 15s 自动返回与超时同时触发：服务端已 WAITING → BACK_TO_ROOM 返回 417
            a.send("BACK_TO_ROOM\n");
            String err = a.nextLine(3000);
            expectPrefix(err, "ERROR|417|BACK_TO_ROOM|", "服务端已重置后迟到 BACK_TO_ROOM 返回 417");
            check("B 未收到多余广播", b.nextLine(200) == null, "");

            // 第二局：最后一名成员返回先于超时触发 → 只重置一次、无重复广播
            b.send("READY|1\n");
            drainNonState(a, 150);
            drainNonState(b, 150);
            a.send("START_GAME\n");
            readUntilPrefix(a, "GAME_START|", 3000);
            readUntilPrefix(b, "GAME_START|", 3000);
            ticks(manual, 150); // 进入 PLAYING
            startSelfKillFromPlaying(b, lobby, manual);
            expectRoundOver(a, b, "DEAD|2|0", "GAME_OVER|LAST_SURVIVOR|1|1,0,3000,1;2,0,3000,0",
                    "ROOM_UPDATE|1|race|1|1:alice:0;2:bob:1");
            // 已到达服务端超时时刻，但 B 在该 tick 之前先返回（returned 已含 A）→ 立即重置、取消超时任务
            a.send("BACK_TO_ROOM\n");
            clock.advance(GameConfig.RETURN_TIMEOUT_MS);
            b.send("BACK_TO_ROOM\n");
            expectPrefix(a.nextLine(3000), reset1, "最后返回先触发重置 A 收到 ROOM_UPDATE");
            expectPrefix(b.nextLine(3000), reset1, "最后返回先触发重置 B 收到 ROOM_UPDATE");
            manual.tick(); // 到期超时任务已取消
            check("超时任务取消后不再重复广播 A", a.nextLine(250) == null, "");
            check("超时任务取消后不再重复广播 B", b.nextLine(250) == null, "");
            assertEquals("房间仍 WAITING", RoomState.WAITING, roomState(lobby));
            assertEquals("服务端待处理超时任务为 0", 0, manual.pendingTimeoutCount());
        } finally {
            closeQuietly(a);
            closeQuietly(b);
            server.stop();
        }
    }

    // ---------------- 辅助 ----------------

    /** 开局并让 B 出生点自炸（用于第二局 PLAYING 已就绪场景）。 */
    private static void startSelfKillRound(RawClient a, RawClient b, LobbyManager lobby, GameScheduler manual) throws Exception {
        b.send("READY|1\n");
        readUntilPrefix(a, "ROOM_UPDATE|1|race|1|", 3000);
        readUntilPrefix(b, "ROOM_UPDATE|1|race|1|", 3000);
        a.send("START_GAME\n");
        readUntilPrefix(a, "GAME_START|", 3000);
        readUntilPrefix(b, "GAME_START|", 3000);
        ticks(manual, 150);
        startSelfKillFromPlaying(b, lobby, manual);
    }

    private static void startSelfKillFromPlaying(RawClient b, LobbyManager lobby, GameScheduler manual) throws Exception {
        sendInput(b, lobby, "bob", "BOMB");
        manual.tick(); // 放置
        ticks(manual, 149); // 3000ms 到期爆炸
    }

    private static void expectRoundOver(RawClient a, RawClient b, String dead, String gameOver,
                                        String roomUpdate) throws Exception {
        expectPrefix(a.nextLine(3000), dead, "A 收到 DEAD");
        expectPrefix(b.nextLine(3000), dead, "B 收到 DEAD");
        expectPrefix(a.nextLine(3000), gameOver, "A 收到 GAME_OVER");
        expectPrefix(b.nextLine(3000), gameOver, "B 收到 GAME_OVER");
        expectPrefix(a.nextLine(3000), roomUpdate, "A 收到结算后 ROOM_UPDATE");
        expectPrefix(b.nextLine(3000), roomUpdate, "B 收到结算后 ROOM_UPDATE");
    }

    /** 发送输入并等待服务端读线程将其放入当前 GameRoom 输入队列（避免手动 tick 抢先执行）。 */
    private static void sendInput(RawClient client, LobbyManager lobby, String playerName, String line)
            throws Exception {
        client.send(line + "\n");
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            Session s = lobby.findByName(playerName);
            Room room = s == null ? null : s.getRoom();
            GameRoom game = room == null ? null : room.getGameRoom();
            if (game == null || game.getPendingInputCount() > 0) {
                return;
            }
            Thread.sleep(2L);
        }
        throw new AssertionError("输入未在超时时间内进入 GameRoom 队列：" + line);
    }

    private static void ticks(GameScheduler scheduler, int count) {
        for (int i = 0; i < count; i++) {
            scheduler.tick();
        }
    }

    private static String request(RawClient client, String line) throws Exception {
        client.send(line + "\n");
        return client.nextLine(3000);
    }

    private static String[] stateFields(String stateLine) {
        return stateLine == null ? new String[]{""} : stateLine.split("\\|", -1);
    }

    private static String[] playerFields(String stateLine, int playerId) {
        String[] fields = stateFields(stateLine);
        if (fields.length < 6) {
            return null;
        }
        for (String entry : fields[5].split(";")) {
            if (entry.startsWith(playerId + ",")) {
                return entry.split(",", -1);
            }
        }
        return null;
    }

    private static char idx(String map, int x, int y) {
        int i = y * GameConfig.MAP_COLS + x;
        return i < map.length() ? map.charAt(i) : '?';
    }

    private static RoomInfo listRoom(LobbyManager lobby) {
        List<RoomInfo> rooms = lobby.listRooms();
        return rooms.isEmpty() ? null : rooms.get(0);
    }

    private static RoomState roomState(LobbyManager lobby) {
        RoomInfo info = listRoom(lobby);
        return info == null ? null : info.state();
    }

    private static long findSeedForBoxAndDrop(int boxX, int boxY) {
        for (long seed = 1; seed < 100000; seed++) {
            GameMap map = GameMap.createDefault(seed);
            if (map.tileAt(boxX, boxY) == TileType.BOX) {
                Random r = new Random(seed);
                if (r.nextInt(100) < 30) {
                    return seed;
                }
            }
        }
        throw new AssertionError("未找到满足 (3,1) 有软箱且首 roll 掉落的种子");
    }

    private static long findDifferentMapSeed(long seed1) {
        String map1 = GameMap.createDefault(seed1).encode();
        for (long seed = seed1 + 1; seed < seed1 + 10000; seed++) {
            if (!GameMap.createDefault(seed).encode().equals(map1)) {
                return seed;
            }
        }
        throw new AssertionError("未找到不同地图的种子");
    }

    private static void drainNonState(RawClient client, long waitMs) throws Exception {
        String line;
        long deadline = System.currentTimeMillis() + waitMs;
        while (System.currentTimeMillis() < deadline) {
            line = client.nextLine(Math.max(1, deadline - System.currentTimeMillis()));
            if (line == null) {
                return;
            }
        }
    }

    private static String readUntilPrefix(RawClient client, String prefix, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String line = client.nextLine(Math.max(1, deadline - System.currentTimeMillis()));
            if (line == null) {
                return null;
            }
            if (line.startsWith(prefix)) {
                return line;
            }
        }
        return null;
    }

    private static void expectPrefix(String actual, String expectedPrefix, String name) {
        check(name + "（期望前缀 " + expectedPrefix + "）",
                actual != null && actual.startsWith(expectedPrefix), "实际=" + actual);
    }

    private static void expectPrefix(RawClient client, String actual, String expectedPrefix, String name) {
        expectPrefix(actual, expectedPrefix, name);
    }

    private static void closeQuietly(RawClient client) {
        if (client != null) {
            client.close();
        }
    }

    /** 真实 TCP 客户端：后台 daemon 读线程把非 STATE 报文放入队列，STATE 记录最后一条。 */
    private static final class RawClient implements Closeable {
        final Socket socket;
        final BufferedWriter out;
        final BlockingQueue<String> nonState = new LinkedBlockingQueue<>();
        volatile String lastState;

        RawClient(int port) throws IOException {
            socket = new Socket("127.0.0.1", port);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(0);
            out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            Thread reader = new Thread(() -> {
                try {
                    String line;
                    while ((line = in.readLine()) != null) {
                        if (line.startsWith("STATE|")) {
                            lastState = line;
                        } else {
                            nonState.offer(line);
                        }
                    }
                } catch (IOException ignored) {
                    // 连接关闭
                }
            }, "e2e-client-reader");
            reader.setDaemon(true);
            reader.start();
        }

        void send(String text) throws IOException {
            synchronized (out) {
                out.write(text);
                out.flush();
            }
        }

        String nextLine(long timeoutMs) throws InterruptedException {
            return nonState.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }

        boolean waitState(Predicate<String> predicate, long timeoutMs) {
            return waitUntil(() -> {
                String s = lastState;
                return s != null && predicate.test(s);
            }, timeoutMs);
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 忽略
            }
        }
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

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "  ->  " + detail);
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }
}
