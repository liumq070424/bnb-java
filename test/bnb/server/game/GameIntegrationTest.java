package bnb.server.game;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.ServerMain;
import bnb.server.ServerTestSupport;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.lobby.LobbyManager;
import bnb.server.lobby.Room;
import bnb.server.lobby.RoomInfo;
import bnb.server.lobby.RoomState;
import bnb.server.lobby.Session;
import bnb.server.net.ClientConnection;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * S-06 集成测试：ServerMain / LobbyManager / Room 与共享 {@link GameScheduler}、{@link GameRoom} 的真实接线。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.game.GameIntegrationTest}。
 * 覆盖：默认构造与注入 LobbyManager 构造均接入同一个共享调度器；真实 TCP 开局后 STATE 通过 Room 回调广播、
 * 首个快照字段与注入种子地图；Room.deliverInput 转交 GameRoom 输入队列、倒计时丢弃与 PLAYING 消费；
 * 房间变空取消 GameRoom 后无迟到广播。
 */
public final class GameIntegrationTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameIntegrationTest() {
    }

    public static void main(String[] args) throws Exception {
        testServerMainSharesSingleSchedulerForDefaultAndInjectedLobby();
        testRealStartBroadcastsStateWithInjectedSeed();
        testRoomDeliverInputWithManualSchedulerAndCleanup();

        System.out.println("========================================");
        System.out.println("GameIntegrationTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 默认构造与注入 LobbyManager 的构造都把房间接到同一个共享 GameScheduler；关闭后调度器停止。 */
    private static void testServerMainSharesSingleSchedulerForDefaultAndInjectedLobby() throws Exception {
        ServerMain defaultServer = new ServerMain(0);
        defaultServer.start();
        try {
            GameScheduler scheduler = defaultServer.getGameScheduler();
            check("默认构造创建并启动共享 GameScheduler",
                    scheduler != null && scheduler.isRunning(), "");
            check("默认构造的 LobbyManager 接入同一调度器",
                    defaultServer.getLobbyManager() != null
                            && defaultServer.getLobbyManager().getGameScheduler() == scheduler, "");
        } finally {
            defaultServer.stop();
        }
        check("ServerMain.stop 后默认调度器停止",
                defaultServer.getGameScheduler() != null && !defaultServer.getGameScheduler().isRunning(), "");

        LobbyManager injectedLobby = new LobbyManager();
        ServerMain injectedServer = new ServerMain(0, injectedLobby, System::currentTimeMillis);
        injectedServer.start();
        try {
            GameScheduler scheduler = injectedServer.getGameScheduler();
            check("注入 LobbyManager 构造创建共享调度器", scheduler != null && scheduler.isRunning(), "");
            check("注入的 LobbyManager 与 ServerMain 共用同一调度器",
                    injectedLobby.getGameScheduler() == scheduler, "");
        } finally {
            injectedServer.stop();
        }
        check("stop 后注入构造的调度器停止",
                injectedServer.getGameScheduler() != null && !injectedServer.getGameScheduler().isRunning(), "");
    }

    /** 真实 TCP：登录 → 建房/加入 → 准备 → 开局 → 两个客户端收到 GAME_START 与 STATE（注入种子 4242）。 */
    private static void testRealStartBroadcastsStateWithInjectedSeed() throws Exception {
        LobbyManager lobby = new LobbyManager();
        lobby.setGameSeedSupplier(() -> 4242L);
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        try (ClientSocket c1 = new ClientSocket(server.getPort());
             ClientSocket c2 = new ClientSocket(server.getPort())) {
            assertEquals("c1 登录", "LOGIN_OK|1", request(c1, "LOGIN|alice"));
            assertEquals("c2 登录", "LOGIN_OK|2", request(c2, "LOGIN|bob"));

            c1.send("CREATE_ROOM|demo\n");
            assertEquals("创建房间 ROOM_JOINED", "ROOM_JOINED|1|demo|1|1:alice:0", c1.readLine(3000));
            assertEquals("创建房间 ROOM_UPDATE", "ROOM_UPDATE|1|demo|1|1:alice:0", c1.readLine(3000));

            c2.send("JOIN|1\n");
            String players2 = "1:alice:0;2:bob:0";
            assertEquals("加入 ROOM_JOINED", "ROOM_JOINED|1|demo|1|" + players2, c2.readLine(3000));
            assertEquals("加入 ROOM_UPDATE", "ROOM_UPDATE|1|demo|1|" + players2, c2.readLine(3000));
            assertEquals("c1 收到加入更新", "ROOM_UPDATE|1|demo|1|" + players2, c1.readLine(3000));

            c2.send("READY|1\n");
            String ready = "1:alice:0;2:bob:1";
            assertEquals("准备更新 c1", "ROOM_UPDATE|1|demo|1|" + ready, c1.readLine(3000));
            assertEquals("准备更新 c2", "ROOM_UPDATE|1|demo|1|" + ready, c2.readLine(3000));

            c1.send("START_GAME\n");
            String start = "GAME_START|" + GameConfig.COUNTDOWN_MS + "|" + GameConfig.ROUND_TIME_LIMIT_MS;
            assertEquals("c1 收到 GAME_START", start, c1.readLine(3000));
            assertEquals("c2 收到 GAME_START", start, c2.readLine(3000));

            String first1 = c1.readLine(3000);
            String first2 = c2.readLine(3000);
            assertEquals("两个客户端收到同一首个 STATE", first1, first2);
            assertStateFields("首个", first1, "1", "0", "2960",
                    GameMap.createDefault(4242L).encode(),
                    "1,1000,1000,D,1,1,1,1,0;2,13000,1000,D,1,1,1,1,0");

            String second1 = c1.readLine(3000);
            String second2 = c2.readLine(3000);
            assertEquals("两个客户端收到同一第二个 STATE", second1, second2);
            String[] f2 = splitState("第二个", second1);
            if (f2 != null) {
                assertEquals("第二个 STATE tick=2", "2", f2[1]);
                assertEquals("第二个 STATE phase=0", "0", f2[2]);
                assertEquals("第二个 STATE remain=2920", "2920", f2[3]);
            }

            RoomInfo info = lobby.listRooms().get(0);
            assertEquals("房间状态 PLAYING", RoomState.PLAYING, info.state());
            assertEquals("共享调度器有 1 个活动对局", 1, server.getGameScheduler().activeRoomCount());
            check("ServerMain.getGameScheduler 与 LobbyManager 一致",
                    server.getGameScheduler() == lobby.getGameScheduler(), "");
        } finally {
            server.stop();
        }
        assertEquals("关闭服务端后活动对局清空", 0, server.getGameScheduler().activeRoomCount());
    }

    /** 手动调度器（不真实等待）：Room 接入共享调度器、种子注入、deliverInput 转交、倒计时丢弃、空房间取消。 */
    private static void testRoomDeliverInputWithManualSchedulerAndCleanup() throws Exception {
        LobbyManager lobby = new LobbyManager();
        ServerMain server = new ServerMain(0, lobby, System::currentTimeMillis);
        server.start();
        ClientSocket c1 = null;
        ClientSocket c2 = null;
        try {
            Set<Long> seen = new HashSet<>();
            // 逐个建立连接并等待登记，确保会话与客户端 socket 一一对应
            c1 = new ClientSocket(server.getPort());
            ClientConnection conn1 = awaitNewConnection(server, seen);
            Session a = lobby.login(conn1, "alice");
            assertEquals("alice LOGIN_OK|1", "LOGIN_OK|1", c1.readLine(3000));
            c2 = new ClientSocket(server.getPort());
            ClientConnection conn2 = awaitNewConnection(server, seen);
            Session b = lobby.login(conn2, "bob");
            assertEquals("bob LOGIN_OK|2", "LOGIN_OK|2", c2.readLine(3000));

            GameScheduler manual = new GameScheduler(() -> 0L);
            lobby.setGameScheduler(manual);
            lobby.setGameSeedSupplier(() -> 7777L);

            Room room = lobby.createRoom(a, "seeded");
            lobby.joinRoom(b, room.getRoomId());
            room.setReady(b, true);
            drainAll(c1, c2);

            room.requestStart(a);
            assertEquals("c1 收到 GAME_START", "GAME_START|3000|180000", c1.readLine(3000));
            assertEquals("c2 收到 GAME_START", "GAME_START|3000|180000", c2.readLine(3000));

            GameRoom game = room.getGameRoom();
            check("Room 开局创建并持有 GameRoom", game != null, "");
            if (game == null) {
                return;
            }
            assertEquals("注入种子 7777 生效", 7777L, game.getSeed());
            assertEquals("地图由注入种子生成", GameMap.createDefault(7777L).encode(), game.getMap().encode());
            assertEquals("GameRoom 注册到共享调度器", 1, manual.activeRoomCount());
            assertEquals("初始阶段 COUNTDOWN", GameRoom.Phase.COUNTDOWN, game.getPhase());

            // 倒计时阶段经 Room.deliverInput 投递 → 队列暂存 → 下一次 tick 丢弃
            room.deliverInput(a.getPlayerId(), new Message(MessageType.MOVE, "U", "1"));
            assertEquals("Room.deliverInput 转入 GameRoom 队列", 1, game.getPendingInputCount());
            manual.tick(); // tick1 COUNTDOWN
            assertEquals("倒计时输入被丢弃", 0, game.getPendingInputCount());
            assertEquals("倒计时输入未被处理", 0, game.getProcessedInputCount());

            for (int i = 0; i < 148; i++) {
                manual.tick(); // ticks 2..149
            }
            assertEquals("tick149 仍 COUNTDOWN", GameRoom.Phase.COUNTDOWN, game.getPhase());
            room.deliverInput(b.getPlayerId(), new Message(MessageType.BOMB));
            assertEquals("切入 PLAYING 前输入入队", 1, game.getPendingInputCount());
            manual.tick(); // tick150：同 tick 切入 PLAYING 并广播第 1 个 STATE
            assertEquals("tick150 切 PLAYING", GameRoom.Phase.PLAYING, game.getPhase());
            assertEquals("切入同 tick 丢弃倒计时输入", 0, game.getProcessedInputCount());
            assertEquals("输入队列清空", 0, game.getPendingInputCount());

            // 倒计时阶段偶数 tick 2..150 共产生 75 个快照，全部排队在客户端；取最后一个（tick150）断言
            String state1c1 = readNSnapshots(c1, 75);
            String state1c2 = readNSnapshots(c2, 75);
            assertEquals("Room 回调把 STATE 广播给全体成员（c1/c2 一致）", state1c1, state1c2);
            String[] s1 = splitState("tick150 STATE", state1c1);
            if (s1 != null) {
                assertEquals("tick150 STATE tick=75", "75", s1[1]);
                assertEquals("tick150 STATE phase=1", "1", s1[2]);
                assertEquals("tick150 STATE remain=180000", "180000", s1[3]);
                assertEquals("STATE map 与注入种子地图一致", GameMap.createDefault(7777L).encode(), s1[4]);
            }

            // PLAYING 阶段输入被消费
            room.deliverInput(a.getPlayerId(), new Message(MessageType.MOVE, "R", "1"));
            room.deliverInput(b.getPlayerId(), new Message(MessageType.BOMB));
            assertEquals("PLAYING 输入入队", 2, game.getPendingInputCount());
            manual.tick(); // tick151
            assertEquals("PLAYING 输入被消费", 2, game.getProcessedInputCount());
            assertEquals("队列清空", 0, game.getPendingInputCount());
            room.deliverInput(a.getPlayerId(), new Message(MessageType.MOVE, "R", "0"));
            manual.tick(); // tick152 广播第 76 个 STATE
            assertEquals("PLAYING 第 3 个输入被消费", 3, game.getProcessedInputCount());
            String state2c1 = c1.readLine(3000);
            String state2c2 = c2.readLine(3000);
            assertEquals("第二个 STATE 广播 c1/c2 一致", state2c1, state2c2);
            String[] s2 = splitState("tick152 STATE", state2c1);
            if (s2 != null) {
                assertEquals("tick152 STATE tick=76", "76", s2[1]);
                assertEquals("tick152 STATE phase=1", "1", s2[2]);
                assertEquals("tick152 STATE remain=179960", "179960", s2[3]);
            }

            // 离开 PLAYING 房间：非空房间继续保留对局；最后一人离开后取消 GameRoom 并从房间表移除
            lobby.leaveRoom(a);
            assertEquals("A 收到 ROOM_LEFT|1", "ROOM_LEFT|1", c1.readLine(3000));
            assertEquals("B 收到 ROOM_UPDATE", "ROOM_UPDATE|1|seeded|2|2:bob:0", c2.readLine(3000));
            assertEquals("非空房间仍保留 GameRoom", 1, manual.activeRoomCount());
            check("room.getGameRoom 仍非 null", room.getGameRoom() != null, "");

            lobby.leaveRoom(b);
            assertEquals("B 最后离开收到 ROOM_LEFT|1", "ROOM_LEFT|1", c2.readLine(3000));
            check("房间销毁并移出列表", room.isDestroyed() && lobby.listRooms().isEmpty(), "");
            check("空房间取消 GameRoom 并注销调度", room.getGameRoom() == null && manual.activeRoomCount() == 0, "");
            check("取消后 GameRoom 标记 finished", game.isCancelled() && game.isFinished(), "");

            manual.tick();
            manual.tick();
            check("取消后不再向成员广播迟到 STATE", c2.readLine(150) == null, "收到迟到报文");
        } finally {
            if (c1 != null) {
                c1.close();
            }
            if (c2 != null) {
                c2.close();
            }
            server.stop();
        }
    }

    // ---------------- 辅助 ----------------

    private static String request(ClientSocket client, String line) throws IOException {
        client.send(line + "\n");
        return client.readLine(3000);
    }

    private static void drainAll(ClientSocket... clients) {
        for (ClientSocket client : clients) {
            while (client.readLine(100) != null) {
                // 丢弃
            }
        }
    }

    /** 按顺序读取 n 个 STATE 快照并返回最后一个；任一读取失败返回 null。 */
    private static String readNSnapshots(ClientSocket client, int n) {
        String last = null;
        for (int i = 0; i < n; i++) {
            String line = client.readLine(3000);
            if (line == null) {
                return null;
            }
            last = line;
        }
        return last;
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

    private static void assertStateFields(String label, String line, String tick, String phase, String remain,
                                          String expectedMap, String expectedPlayers) {
        String[] f = splitState(label + " STATE", line);
        if (f == null) {
            return;
        }
        assertEquals(label + " STATE tick=" + tick, tick, f[1]);
        assertEquals(label + " STATE phase=" + phase, phase, f[2]);
        assertEquals(label + " STATE remain=" + remain, remain, f[3]);
        assertEquals(label + " STATE map 为注入种子地图编码", expectedMap, f[4]);
        assertEquals(label + " STATE pl 初始状态按 id 升序", expectedPlayers, f[5]);
        assertEquals(label + " STATE bm 空字段", "", f[6]);
        assertEquals(label + " STATE bl 空字段", "", f[7]);
        assertEquals(label + " STATE it 空字段", "", f[8]);
    }

    /** 拆分 STATE 行（含类型共 9 段：STATE + 8 字段，末尾空字段保留）。 */
    private static String[] splitState(String label, String line) {
        if (line == null) {
            check(label + " 非 null", false, "收到 null（超时/断开）");
            return null;
        }
        String[] parts = line.split("\\|", -1);
        check(label + " 为 STATE 且 8 个字段完整", parts.length == 9 && "STATE".equals(parts[0]),
                "line=" + line);
        return parts.length == 9 && "STATE".equals(parts[0]) ? parts : null;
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
