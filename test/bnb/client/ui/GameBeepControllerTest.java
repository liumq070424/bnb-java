package bnb.client.ui;

import bnb.client.state.RenderFrame;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * C-06 最后 5 秒“滴”音测试：{@link GameBeepController} 判定与显示秒数去重、
 * {@link SynthBeepSink} 纯 JDK 合成样本、以及 MainFrame 在 GAME_START/STATE/GAME_OVER/离开 GAME/断线/关窗时的接入。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.GameBeepControllerTest}。
 */
public final class GameBeepControllerTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameBeepControllerTest() {
    }

    public static void main(String[] args) {
        try {
            testControllerFiveFourThreeTwoOneOnce();
            testControllerBoundariesNoBeepAndStop();
            testSynthToneSamples();
            testMainFrameIntegration();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] GameBeepControllerTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("GameBeepControllerTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 5/4/3/2/1 各触发一次；同秒重复帧、跨多秒快照、网络延迟停滞不重复/不补响；0 不触发。 */
    private static void testControllerFiveFourThreeTwoOneOnce() {
        RecordingSink sink = new RecordingSink();
        GameBeepController controller = new GameBeepController(sink);
        controller.resetForGame();

        // 30~6 秒不触发
        check("30 秒不响", !controller.onFrame(playing(30000)), "");
        check("10 秒不响", !controller.onFrame(playing(10000)), "");
        check("6 秒不响", !controller.onFrame(playing(6000)), "");
        check("5001ms(ceil=6) 不响", !controller.onFrame(playing(5001)), "");
        assertEquals("30~6 秒后 0 次响铃", 0, sink.count);

        // 5 秒：进入即响一次；同秒内重复帧不再响
        check("进入 5 秒响铃", controller.onFrame(playing(5000)), "");
        check("5 秒重复帧不响", !controller.onFrame(playing(5000)), "");
        check("5 秒内 4999ms 不响", !controller.onFrame(playing(4999)), "");
        // 网络延迟导致 remainMs 停滞：仍为同一显示秒，不反复响
        check("网络延迟 remain=5000 重复不响", !controller.onFrame(playingDelay(5000)), "");
        assertEquals("5 秒仅响 1 次", 1, sink.count);
        assertEquals("记录最近响铃秒=5", 5, controller.getLastBeepedSecond());

        // 4/3/2/1 各一次
        check("进入 4 秒响铃", controller.onFrame(playing(4000)), "");
        check("4 秒重复不响", !controller.onFrame(playing(3900)), "");
        check("进入 3 秒响铃", controller.onFrame(playing(3000)), "");
        check("进入 2 秒响铃", controller.onFrame(playing(2000)), "");
        check("进入 1 秒响铃", controller.onFrame(playing(1000)), "");
        check("1 秒内 999ms 不响", !controller.onFrame(playing(999)), "");
        check("1 秒内 1ms 不响", !controller.onFrame(playing(1)), "");
        assertEquals("5 个整秒共响 5 次", 5, sink.count);

        // 进入 0 秒不触发
        check("进入 0 秒不响", !controller.onFrame(playing(0)), "");
        assertEquals("0 秒后仍 5 次", 5, sink.count);

        // 跨秒快照：5 → 3 只响当前显示秒 3 一次，不补响 4
        controller.resetForGame();
        sink.count = 0;
        check("新局 5 秒响", controller.onFrame(playing(5000)), "");
        check("跨过 4 秒到 3 秒只响一次", controller.onFrame(playing(3000)), "");
        assertEquals("跨多秒只响当前显示秒一次（累计 2 次）", 2, sink.count);
        assertEquals("跨多秒后记录秒=3", 3, controller.getLastBeepedSecond());

        // 重复 onFrame 相同帧（模拟多次重绘/重复 STATE）不重复
        RenderFrame same = playing(2000);
        check("2 秒首次响", controller.onFrame(same), "");
        check("同一帧重复调用不响", !controller.onFrame(same), "");
        check("同一帧第三次调用不响", !controller.onFrame(same), "");
        assertEquals("累计 3 次", 3, sink.count);
    }

    /** 未激活/倒计时/同步中/phase=2/stop 后不触发；resetForGame 重置已播放秒数。 */
    private static void testControllerBoundariesNoBeepAndStop() {
        RecordingSink sink = new RecordingSink();
        GameBeepController controller = new GameBeepController(sink);
        check("resetForGame 前不响", !controller.onFrame(playing(5000)), "");
        check("未激活时 isActive=false", !controller.isActive(), "");

        controller.resetForGame();
        check("初始倒计时 3 秒不响", !controller.onFrame(frame(RenderFrame.PHASE_COUNTDOWN, 3000, false, false)), "");
        check("倒计时 1 秒不响", !controller.onFrame(frame(RenderFrame.PHASE_COUNTDOWN, 1000, false, false)), "");
        check("同步中帧不响", !controller.onFrame(RenderFrame.syncing()), "");
        check("phase=2 不响", !controller.onFrame(frame(RenderFrame.PHASE_OVER, 0, false, false)), "");
        check("null 帧不响", !controller.onFrame(null), "");
        check("倒计时阶段 remain=5000 也不响",
                !controller.onFrame(frame(RenderFrame.PHASE_COUNTDOWN, 5000, false, false)), "");
        check("同步中 remain=5000 也不响",
                !controller.onFrame(frame(RenderFrame.PHASE_PLAYING, 5000, false, true)), "");
        assertEquals("以上均未响铃", 0, sink.count);

        // 网络延迟但 phase 仍 PLAYING：按 remainMs 判断
        check("网络延迟 PLAYING 5000 响铃", controller.onFrame(playingDelay(5000)), "");
        check("网络延迟 PLAYING 同秒不重复", !controller.onFrame(playingDelay(5000)), "");

        // stop 后不再响；重新 resetForGame 后可再次从新局触发
        controller.stop();
        check("stop 后 isActive=false", !controller.isActive(), "");
        check("stop 后 4 秒不响", !controller.onFrame(playing(4000)), "");
        assertEquals("stop 后计数不变", 1, sink.count);
        controller.resetForGame();
        check("重新开局重置已播放秒数：4 秒可再次触发", controller.onFrame(playing(4000)), "");
        assertEquals("重新开局后计数 2", 2, sink.count);

        // 倒计时/结算/离开等非 PLAYING 不影响已响秒数，但也不触发
        check("resetForGame 后 5 秒响", controller.onFrame(playing(5000)), "");
        check("重复 5 秒不响", !controller.onFrame(playing(5000)), "");
        assertEquals("最终 3 次", 3, sink.count);
        controller.stop();
    }

    /** 纯 JDK 合成单音：约 80ms、16-bit 单声道样本，带短衰减，不打开音频设备。 */
    private static void testSynthToneSamples() {
        byte[] pcm = SynthBeepSink.synthesizeTone();
        int expectedSamples = (int) Math.round(SynthBeepSink.SAMPLE_RATE * SynthBeepSink.DURATION_MS / 1000.0);
        assertEquals("PCM 长度=采样数×2", expectedSamples * 2, pcm.length);
        check("时长 60~100ms", SynthBeepSink.DURATION_MS >= 60 && SynthBeepSink.DURATION_MS <= 100, "");
        check("频率 880~1000Hz", SynthBeepSink.FREQUENCY_HZ >= 880 && SynthBeepSink.FREQUENCY_HZ <= 1000, "");
        int maxEarly = 0;
        int maxLate = 0;
        for (int i = 0; i < expectedSamples; i++) {
            int sample = (pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8);
            int amp = Math.abs((short) sample);
            if (i < expectedSamples / 3) {
                maxEarly = Math.max(maxEarly, amp);
            } else if (i >= expectedSamples * 2 / 3) {
                maxLate = Math.max(maxLate, amp);
            }
        }
        check("合成单音非静音", maxEarly > 1000, "maxEarly=" + maxEarly);
        check("单音带短衰减（末段弱于前段）", maxEarly > maxLate, "early=" + maxEarly + " late=" + maxLate);
    }

    /** MainFrame 接入：GAME_START 重置、STATE 驱动、GAME_OVER/ROOM_LEFT/断线/关窗停止、重复 STATE 不重复响。 */
    private static void testMainFrameIntegration() {
        RecordingSink sink = new RecordingSink();
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, "127.0.0.1", 9527, false, sink));
        String pl = "7,1000,1000,D,1,1,1,1,0;8,13000,1000,D,1,1,1,1,0";
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame.onMessage(stateMsg(1, 0, 3000, pl)); // 初始倒计时
            frame.onMessage(stateMsg(2, 1, 6000, pl)); // 6 秒 BLINK
        });
        edtRun(() -> assertEquals("集成：倒计时与 6 秒不响", 0, sink.count));

        edtRun(() -> {
            frame.onMessage(stateMsg(3, 1, 5000, pl)); // 5 秒
            frame.onMessage(stateMsg(4, 1, 4950, pl)); // 同秒重复 STATE
            frame.onMessage(stateMsg(5, 1, 4000, pl)); // 4 秒
            frame.onMessage(stateMsg(6, 1, 3000, pl)); // 3 秒
            frame.onMessage(stateMsg(7, 1, 2000, pl)); // 2 秒
            frame.onMessage(stateMsg(8, 1, 1000, pl)); // 1 秒
            frame.onMessage(stateMsg(9, 1, 900, pl)); // 同秒重复
            frame.onMessage(stateMsg(10, 1, 0, pl)); // 0 秒
        });
        edtRun(() -> assertEquals("集成：5/4/3/2/1 各响一次共 5 次（重复 STATE/0 秒不响）", 5, sink.count));

        // GAME_OVER 后停止；重新回房间开新局 GAME_START 重置已播放秒数
        edtRun(() -> frame.onMessage(new Message(MessageType.GAME_OVER, "TIMEOUT", "0",
                "7,0,180000,1;8,0,180000,1")));
        edtRun(() -> {
            check("GAME_OVER 后 beep 控制器停用", !frame.getBeepController().isActive(), "");
            frame.sendBackToRoom();
            frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7", "7:alice:0;8:bob:0"));
        });
        edtRun(() -> {
            assertEquals("结算返回房间", MainFrame.Screen.ROOM, frame.getCurrentScreen());
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame.onMessage(stateMsg(1, 1, 5000, pl)); // 新局重新从 5 秒开始应再次响
        });
        edtRun(() -> assertEquals("新局 GAME_START 重置后可再次响铃（累计 6 次）", 6, sink.count));

        // 离开 GAME（ROOM_LEFT）后停止，后续帧不再触发
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LEFT, "1")));
        edtRun(() -> {
            assertEquals("ROOM_LEFT 回大厅", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
            check("离开 GAME 后 beep 控制器停用", !frame.getBeepController().isActive(), "");
            boolean played = frame.getBeepController().onFrame(playing(4000));
            check("离开 GAME 后不再触发提示音", !played, "");
        });
        edtRun(() -> assertEquals("离开 GAME 后计数不变", 6, sink.count));
        edtRun(frame::shutdown);

        // 断线 / 关窗停止
        RecordingSink sink2 = new RecordingSink();
        TestGameClient client2 = new TestGameClient();
        client2.connected = true;
        MainFrame frame2 = edt(() -> new MainFrame(client2, "127.0.0.1", 9527, false, sink2));
        edtRun(() -> {
            frame2.setNickname("alice");
            frame2.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame2.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
            frame2.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame2.onMessage(stateMsg(1, 1, 5000, pl));
        });
        edtRun(() -> assertEquals("断线前 5 秒响 1 次", 1, sink2.count));
        edtRun(() -> frame2.onDisconnected("SERVER_CLOSED"));
        edtRun(() -> {
            check("断线后 beep 控制器停用", !frame2.getBeepController().isActive(), "");
            check("断线后 4 秒不响", !frame2.getBeepController().onFrame(playing(4000)), "");
        });
        edtRun(() -> assertEquals("断线后计数不变", 1, sink2.count));
        edtRun(frame2::shutdown);

        RecordingSink sink3 = new RecordingSink();
        TestGameClient client3 = new TestGameClient();
        client3.connected = true;
        MainFrame frame3 = edt(() -> new MainFrame(client3, "127.0.0.1", 9527, false, sink3));
        edtRun(() -> {
            frame3.setNickname("alice");
            frame3.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame3.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
            frame3.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame3.onMessage(stateMsg(1, 1, 5000, pl));
            frame3.shutdown();
        });
        edtRun(() -> {
            check("关窗后 beep 控制器停用", !frame3.getBeepController().isActive(), "");
            check("关窗后不再响", !frame3.getBeepController().onFrame(playing(4000)), "");
            assertEquals("关窗后计数不变", 1, sink3.count);
        });
    }

    // ---------------- 辅助 ----------------

    private static final class RecordingSink implements BeepSink {
        int count = 0;
        final List<Long> times = new ArrayList<>();

        @Override
        public void beep() {
            count++;
            times.add(System.nanoTime());
        }
    }

    private static RenderFrame playing(int remainMs) {
        return frame(RenderFrame.PHASE_PLAYING, remainMs, false, false);
    }

    private static RenderFrame playingDelay(int remainMs) {
        return frame(RenderFrame.PHASE_PLAYING, remainMs, true, false);
    }

    private static RenderFrame frame(int phase, int remainMs, boolean networkDelay, boolean syncing) {
        return new RenderFrame(1, phase, remainMs, "", List.of(), List.of(), List.of(), List.of(),
                1000L, syncing, networkDelay, -1L);
    }

    private static Message stateMsg(int tick, int phase, int remain, String pl) {
        return new Message(MessageType.STATE, String.valueOf(tick), String.valueOf(phase),
                String.valueOf(remain), "", pl, "", "", "");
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

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + (detail.isEmpty() ? "" : " -> " + detail));
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "：期望 " + expected + "，实际 " + actual);
        }
    }
}
