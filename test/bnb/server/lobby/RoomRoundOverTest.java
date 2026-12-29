package bnb.server.lobby;

import bnb.common.GameConfig;
import bnb.server.ServerMain;
import bnb.server.ServerTestSupport;
import bnb.server.ServerTestSupport.ClientSocket;
import bnb.server.game.GameRoom;
import bnb.server.game.GameScheduler;
import bnb.server.game.RoundResult;

import java.util.HashSet;
import java.util.Set;

/**
 * S-11 Room 侧最小接线测试：Room.onRoundOver（PLAYING → RESULT，清 returned，广播 GAME_OVER 一次，
 * 不广播 ROOM_UPDATE、不登记结算超时）与 Room.leave 在 PLAYING 阶段向 GameRoom 投递 PlayerLeft
 * （下一 tick 淘汰并经 OPPONENTS_LEFT 结算广播 GAME_OVER）。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.server.lobby.RoomRoundOverTest}。
 */
public final class RoomRoundOverTest {

    private static int passed = 0;
    private static int failed = 0;

    private RoomRoundOverTest() {
    }

    public static void main(String[] args) throws Exception {
        testOnRoundOverStateGameOverOnceNoRoomUpdate();
        testLeaveInPlayingDeliversPlayerLeftOpponentsLeft();

        System.out.println("========================================");
        System.out.println("RoomRoundOverTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** Room.onRoundOver：仅当前代次 PLAYING 生效，状态 RESULT、广播一次 GAME_OVER，不做 ROOM_UPDATE/超时重置。 */
    private static void testOnRoundOverStateGameOverOnceNoRoomUpdate() throws Exception {
        try (TestEnv env = new TestEnv()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Room room = env.lobby.createRoom(a, "r1");
            env.lobby.joinRoom(b, 1);
            room.setReady(b, true);
            env.drainAll();
            room.requestStart(a);
            assertEquals("A 收到 GAME_START", "GAME_START|3000|180000", env.read(a, 3000));
            assertEquals("B 收到 GAME_START", "GAME_START|3000|180000", env.read(b, 3000));
            assertEquals("开局后 PLAYING", RoomState.PLAYING, room.getState());

            RoundResult r = new RoundResult(RoundResult.LAST_SURVIVOR, 1, "1,3,120500,1;2,0,118300,0");
            room.onRoundOver(r);
            assertEquals("onRoundOver 后房间状态 RESULT", RoomState.RESULT, room.getState());
            String expected = "GAME_OVER|LAST_SURVIVOR|1|1,3,120500,1;2,0,118300,0";
            assertEquals("A 收到 GAME_OVER", expected, env.read(a, 3000));
            assertEquals("B 收到 GAME_OVER", expected, env.read(b, 3000));
            String expectedUpdate = "ROOM_UPDATE|1|r1|1|1:alice:0;2:bob:1";
            assertEquals("GAME_OVER 后立即广播 ROOM_UPDATE 同步成员（A）", expectedUpdate, env.read(a, 3000));
            assertEquals("GAME_OVER 后立即广播 ROOM_UPDATE 同步成员（B）", expectedUpdate, env.read(b, 3000));
            check("onRoundOver 不再发其他报文（A）", env.read(a, 150) == null, "");
            check("onRoundOver 不再发其他报文（B）", env.read(b, 150) == null, "");

            // 重复调用被忽略（每局只发一次 GAME_OVER）
            room.onRoundOver(new RoundResult(RoundResult.TIMEOUT, 0, "1,0,1,1;2,0,1,1"));
            assertEquals("重复 onRoundOver 不改变状态", RoomState.RESULT, room.getState());
            check("重复 onRoundOver 不重复广播（A）", env.read(a, 150) == null, "");
            check("重复 onRoundOver 不重复广播（B）", env.read(b, 150) == null, "");

            // 重置回 WAITING 后旧结果被忽略（非 PLAYING 且代次已失效）
            room.resetToWaiting();
            String reset = "ROOM_UPDATE|1|r1|1|1:alice:0;2:bob:0";
            assertEquals("重置后 A 收到 ROOM_UPDATE", reset, env.read(a, 3000));
            assertEquals("重置后 B 收到 ROOM_UPDATE", reset, env.read(b, 3000));
            assertEquals("重置后状态 WAITING", RoomState.WAITING, room.getState());
            room.onRoundOver(new RoundResult(RoundResult.ALL_DEAD, 0, "1,0,1,0;2,0,1,0"));
            check("重置后迟到结果被忽略（A）", env.read(a, 150) == null, "");
            check("重置后迟到结果被忽略（B）", env.read(b, 150) == null, "");
            assertEquals("状态保持 WAITING", RoomState.WAITING, room.getState());
        }
    }

    /** PLAYING 中离开：Room.leave 投递 PlayerLeft，下一 tick GameRoom 以 OPPONENTS_LEFT 结算并广播 GAME_OVER。 */
    private static void testLeaveInPlayingDeliversPlayerLeftOpponentsLeft() throws Exception {
        try (TestEnv env = new TestEnv()) {
            Session a = env.login("alice");
            Session b = env.login("bob");
            Room room = env.lobby.createRoom(a, "r2");
            env.lobby.joinRoom(b, 1);
            room.setReady(b, true);
            env.drainAll();
            room.requestStart(a);
            assertEquals("A 收到 GAME_START", "GAME_START|3000|180000", env.read(a, 3000));
            assertEquals("B 收到 GAME_START", "GAME_START|3000|180000", env.read(b, 3000));
            GameRoom game = room.getGameRoom();
            check("Room 持有 GameRoom", game != null, "");
            if (game == null) {
                return;
            }
            // 手动调度器推进 150 tick 进入 PLAYING（同时产生 COUNTDOWN 快照，稍后统一丢弃）
            for (int i = 0; i < 150; i++) {
                env.manual.tick();
            }
            assertEquals("GameRoom 进入 PLAYING", GameRoom.Phase.PLAYING, game.getPhase());
            env.drainAll();

            // A 在 PLAYING 阶段离开：仅投递 PlayerLeft，下一 tick 才结算
            env.lobby.leaveRoom(a);
            assertEquals("A 收到 ROOM_LEFT|1", "ROOM_LEFT|1", env.readNonState(a, 3000));
            assertEquals("B 收到成员变化 ROOM_UPDATE",
                    "ROOM_UPDATE|1|r2|2|2:bob:0", env.readNonState(b, 3000));
            assertEquals("离开后 Room 仍 PLAYING（尚未 tick）", RoomState.PLAYING, room.getState());
            check("离开后 GameRoom 尚未结束", !game.isRoundOver(), "");

            // 下一 tick（tick151，elapsed=20ms）：离开者 alive=0，剩 B 存活 → OPPONENTS_LEFT winner=B
            env.manual.tick();
            String expected = "GAME_OVER|OPPONENTS_LEFT|2|1,0,20,0;2,0,20,1";
            assertEquals("B 收到 OPPONENTS_LEFT GAME_OVER", expected, env.readNonState(b, 3000));
            assertEquals("GAME_OVER 后 B 收到 ROOM_UPDATE 同步剩余成员",
                    "ROOM_UPDATE|1|r2|2|2:bob:0", env.readNonState(b, 3000));
            assertEquals("Room 状态变为 RESULT", RoomState.RESULT, room.getState());
            check("GameRoom 已结束", game.isRoundOver() && game.getPhase() == GameRoom.Phase.OVER, "");
            check("GameRoom 从调度器注销", env.manual.activeRoomCount() == 0, "");
            check("离开玩家不发 DEAD/不补 STATE（A 无新消息）", env.read(a, 150) == null, "");
            check("ROOM_UPDATE 后无其他报文（B 无新消息）", env.read(b, 150) == null, "");
        }
    }

    // ---------------- 测试环境与辅助 ----------------

    /** 真实 ServerMain + 真实 TCP 客户端；对局推进使用注入的手动调度器（不真实等待）。 */
    private static final class TestEnv implements AutoCloseable {
        final LobbyManager lobby = new LobbyManager();
        final ServerMain server;
        final GameScheduler manual = new GameScheduler(() -> 0L);
        final java.util.List<ClientSocket> clients = new java.util.ArrayList<>();
        final java.util.Map<Session, ClientSocket> clientOf = new java.util.IdentityHashMap<>();
        final Set<Long> seen = new HashSet<>();

        TestEnv() throws Exception {
            server = new ServerMain(0, lobby, System::currentTimeMillis);
            server.start();
            lobby.setGameScheduler(manual);
            lobby.setGameSeedSupplier(() -> 4242L);
        }

        Session login(String name) throws Exception {
            ClientSocket client = new ClientSocket(server.getPort());
            clients.add(client);
            client.send("LOGIN|" + name + "\n");
            String ok = client.readLine(3000);
            check("login(" + name + ") 成功", ok != null && ok.startsWith("LOGIN_OK|"), "got=" + ok);
            Session session = lobby.findByName(name);
            check("findByName(" + name + ") 非空", session != null, "");
            if (session != null) {
                clientOf.put(session, client);
            }
            return session;
        }

        String read(Session s, long timeoutMs) {
            ClientSocket c = clientOf.get(s);
            return c == null ? null : c.readLine(timeoutMs);
        }

        /** 读取下一条非 STATE 报文（跳过对局期间持续广播的 STATE 快照）。 */
        String readNonState(Session s, long timeoutMs) {
            ClientSocket c = clientOf.get(s);
            if (c == null) {
                return null;
            }
            long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
            while (true) {
                long remainMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainMs <= 0) {
                    return null;
                }
                String line = c.readLine(remainMs);
                if (line == null) {
                    return null;
                }
                if (!line.startsWith("STATE|")) {
                    return line;
                }
            }
        }

        void drainAll() {
            for (ClientSocket c : clients) {
                while (c.readLine(120) != null) {
                    // 丢弃
                }
            }
        }

        @Override
        public void close() {
            for (ClientSocket c : clients) {
                c.close();
            }
            server.stop();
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
