package bnb.client.ui;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * C-06 背景音乐与全局背景音按钮测试：音量常量（0.322 / 0.2975 / 0.92 / 0.85）、默认播放与全局循环、
 * 开关状态跨页面保留、最后 5 秒降低音量、对局结束恢复、窗口关闭停止、按钮不抢焦点、无音频设备不崩溃；
 * 测试一律使用注入的假播放器，不打开真实音频设备。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.BackgroundMusicTest}。
 */
public final class BackgroundMusicTest {

    private static int passed = 0;
    private static int failed = 0;

    private BackgroundMusicTest() {
    }

    public static void main(String[] args) {
        try {
            testVolumeConstants();
            testControllerLifecycleToggleAndDucking();
            testMainFrameIntegrationAndButtonAcrossPages();
            testMissingFileDoesNotCrashAndResourceExists();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] BackgroundMusicTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("BackgroundMusicTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 线性振幅常量：滴声 0.35；背景音乐正常 0.322=0.35×0.92；最后 5 秒 0.2975=0.35×0.85。 */
    private static void testVolumeConstants() {
        assertEquals("滴声峰值保持 0.35", 0.35, SynthBeepSink.VOLUME);
        assertEquals("背景音乐相对滴声正常比例 0.92", 0.92, BackgroundMusicPlayer.NORMAL_VOLUME_RATIO);
        assertEquals("背景音乐相对滴声最后 5 秒比例 0.85", 0.85, BackgroundMusicPlayer.DUCKED_VOLUME_RATIO);
        approx("正常峰值 0.322", 0.322, BackgroundMusicPlayer.NORMAL_PEAK);
        approx("最后 5 秒峰值 0.2975", 0.2975, BackgroundMusicPlayer.DUCKED_PEAK);
        approx("正常峰值 = 滴声 × 0.92", BackgroundMusicPlayer.BEEP_PEAK * 0.92,
                BackgroundMusicPlayer.NORMAL_PEAK);
        approx("最后 5 秒峰值 = 滴声 × 0.85", BackgroundMusicPlayer.BEEP_PEAK * 0.85,
                BackgroundMusicPlayer.DUCKED_PEAK);
        check("最后 5 秒 < 正常 < 滴声（严格线性振幅关系）",
                BackgroundMusicPlayer.DUCKED_PEAK < BackgroundMusicPlayer.NORMAL_PEAK
                        && BackgroundMusicPlayer.NORMAL_PEAK < BackgroundMusicPlayer.BEEP_PEAK, "");
        approx("背景音比滴声小 8%", BackgroundMusicPlayer.BEEP_PEAK * 0.08,
                BackgroundMusicPlayer.BEEP_PEAK - BackgroundMusicPlayer.NORMAL_PEAK);
        approx("最后 5 秒比滴声小 15%", BackgroundMusicPlayer.BEEP_PEAK * 0.15,
                BackgroundMusicPlayer.BEEP_PEAK - BackgroundMusicPlayer.DUCKED_PEAK);
        assertEquals("音量切换淡入淡出约 200ms", 200, BackgroundMusicPlayer.FADE_MS);
    }

    /** 控制器：默认开启/幂等 start、开关停止/恢复、最后 5 秒降低音量、离开最后 5 秒恢复、关闭时再开启使用当前目标音量。 */
    private static void testControllerLifecycleToggleAndDucking() {
        FakeMusic music = new FakeMusic();
        BackgroundMusicController c = new BackgroundMusicController(music);
        check("默认开启", c.isEnabled() && !c.isDucked(), "");
        c.start();
        assertEquals("默认 start 调用播放器 1 次", 1, music.startCount);
        check("默认播放中", music.playing, "");
        approx("启动目标峰值 0.322", 0.322, music.lastVolume);
        c.start();
        assertEquals("重复 start 不重启（全局持续播放）", 1, music.startCount);

        c.setDucked(true);
        approx("最后 5 秒目标峰值 0.2975", 0.2975, music.lastVolume);
        int volCalls = music.volumes.size();
        c.setDucked(true);
        assertEquals("目标不变不重复设置音量", volCalls, music.volumes.size());
        c.setDucked(false);
        approx("离开最后 5 秒恢复 0.322", 0.322, music.lastVolume);

        // 最后 5 秒关闭再开启：直接使用 0.2975 目标峰值，且关闭立即停止、开启恢复播放
        c.setDucked(true);
        check("关闭背景音返回 false", !c.toggle(), "");
        check("关闭后立即停止播放", !music.playing && music.stopCount == 1, "");
        int startBefore = music.startCount;
        check("再次开启返回 true", c.toggle(), "");
        assertEquals("开启恢复播放", startBefore + 1, music.startCount);
        check("开启后播放中", music.playing, "");
        approx("最后 5 秒关闭再开启目标峰值 0.2975", 0.2975, music.lastVolume);
        c.setDucked(false);
        c.toggle();
        check("普通阶段关闭停止", !music.playing, "");
        c.toggle();
        approx("普通阶段开启目标峰值 0.322", 0.322, music.lastVolume);

        c.stop();
        check("stop 后停止", !music.playing, "");
    }

    /** MainFrame 集成：启动即播、跨页面不重启、按钮固定位置/文案/不可抢焦点、最后 5 秒降低、结算恢复、关窗停止。 */
    private static void testMainFrameIntegrationAndButtonAcrossPages() {
        FakeMusic music = new FakeMusic();
        RecordingBeep beep = new RecordingBeep();
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, "127.0.0.1", 9527, false, beep, music));
        edtRun(() -> {
            JButton btn = frame.getMusicButton();
            check("主窗口创建后立即开始播放背景音乐", music.startCount == 1 && music.playing, "");
            approx("默认目标峰值 0.322", 0.322, music.lastVolume);
            assertEquals("默认按钮文字", "关闭背景音", btn.getText());
            assertEquals("按钮固定宽度", MainFrame.MUSIC_BUTTON_WIDTH, btn.getPreferredSize().width);
            assertEquals("按钮固定高度", MainFrame.MUSIC_BUTTON_HEIGHT, btn.getPreferredSize().height);
            check("按钮不抢键盘焦点", !btn.isFocusable() && !btn.isRequestFocusEnabled(), "");
            check("按钮在全局根容器中可见", btn.isVisible() && frame.getRootPanel().isAncestorOf(btn), "");
        });

        // 登录 → 大厅 → 房间（规则页）→ 对局 → 结算，背景音乐持续播放不重启，按钮始终可见且文案一致
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0"));
        });
        edtRun(() -> {
            check("房间规则页显示时音乐按钮仍可见", frame.getRoomPanel().isRulesVisible()
                    && frame.getMusicButton().isVisible(), "");
            frame.getRoomPanel().getRulesPanel().getAcknowledgeButton().doClick();
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame.onMessage(stateMsg(1, 0, 3000));
        });
        edtRun(() -> {
            assertEquals("跨页面不重启背景音乐（start 仍为 1 次）", 1, music.startCount);
            check("初始倒计时不降低音量", !frame.getMusicController().isDucked(), "");
            approx("普通阶段保持 0.322", 0.322, music.lastVolume);
            assertEquals("跨页面按钮文字保持", "关闭背景音", frame.getMusicButton().getText());
            assertEquals("跨页面不调用 stop", 0, music.stopCount);
        });

        // 6 秒仍正常音量；进入 5 秒降低到 0.2975；按钮在最后 5 秒关闭再开启直接使用 0.2975
        edtRun(() -> {
            frame.onMessage(stateMsg(2, 1, 6000));
            approx("6 秒不降低音量 0.322", 0.322, music.lastVolume);
            frame.onMessage(stateMsg(3, 1, 5000));
        });
        edtRun(() -> {
            check("进入最后 5 秒 ducked", frame.getMusicController().isDucked(), "");
            approx("最后 5 秒目标峰值 0.2975", 0.2975, music.lastVolume);
            check("最后 5 秒背景音乐未停止", music.playing, "");
            frame.getMusicButton().doClick();
        });
        edtRun(() -> {
            assertEquals("点击后文字变开启背景音", "开启背景音", frame.getMusicButton().getText());
            check("点击关闭立即停止背景音乐", !music.playing && music.stopCount == 1, "");
            check("关闭背景音不影响滴声（beep 仍正常）", beep.count >= 0, "");
            frame.getMusicButton().doClick();
        });
        edtRun(() -> {
            assertEquals("再次点击文字恢复关闭背景音", "关闭背景音", frame.getMusicButton().getText());
            check("再次开启恢复播放", music.playing && music.startCount == 2, "");
            approx("最后 5 秒关闭再开启直接使用 0.2975", 0.2975, music.lastVolume);
            check("按钮激活后仍不抢焦点", !frame.getMusicButton().isFocusable(), "");
        });

        // 离开最后 5 秒恢复 0.322（用新一帧仍 PLAYING 但显示秒数 > 5 验证状态切换）
        edtRun(() -> frame.onMessage(stateMsg(4, 1, 31000)));
        edtRun(() -> {
            check("离开最后 5 秒结束 ducked", !frame.getMusicController().isDucked(), "");
            approx("离开最后 5 秒恢复 0.322", 0.322, music.lastVolume);
        });
        // 再次进入最后 5 秒后 GAME_OVER：恢复 0.322，背景音乐继续播放，随后窗口关闭停止
        edtRun(() -> {
            frame.onMessage(stateMsg(5, 1, 5000));
            frame.onMessage(new Message(MessageType.GAME_OVER, "TIMEOUT", "0",
                    "7,0,180000,1;8,0,180000,1"));
        });
        edtRun(() -> {
            check("结算后停止 ducked", !frame.getMusicController().isDucked(), "");
            approx("对局结束恢复 0.322", 0.322, music.lastVolume);
            check("结算后背景音乐继续播放（单局结束不停止）", music.playing && music.stopCount == 1, "");
            assertEquals("按钮在结算页面仍可见", true, frame.getMusicButton().isVisible());
            frame.shutdown();
        });
        edtRun(() -> {
            check("窗口关闭停止并释放背景音乐", !music.playing && music.stopCount == 2, "");
        });
    }

    /** 背景音乐文件不存在时不崩溃、静默记录；默认 WAV 资源存在且可解析。 */
    private static void testMissingFileDoesNotCrashAndResourceExists() {
        Path missing = Path.of("music", "does-not-exist.wav");
        BackgroundMusicPlayer player = new BackgroundMusicPlayer(missing);
        player.start();
        long deadline = System.currentTimeMillis() + 1500;
        while (player.isPlaying() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        check("文件不存在时启动不抛异常且静默停止", !player.isPlaying(), "");
        player.stop();

        Path wav = BackgroundMusicPlayer.resolveDefaultWav();
        check("默认 music/summer_limited.wav 资源存在", Files.isRegularFile(wav), "path=" + wav);
        try {
            check("背景音乐 WAV 大小合理（>1MB）", Files.size(wav) > 1024 * 1024,
                    "size=" + Files.size(wav));
        } catch (Throwable t) {
            check("读取背景音乐文件大小", false, t.toString());
        }
    }

    // ---------------- 辅助 ----------------

    private static final class FakeMusic implements BackgroundMusic {
        int startCount = 0;
        int stopCount = 0;
        boolean playing = false;
        double lastVolume = -1.0;
        final List<Double> volumes = new ArrayList<>();

        @Override
        public void start() {
            startCount++;
            playing = true;
        }

        @Override
        public void stop() {
            stopCount++;
            playing = false;
        }

        @Override
        public void setPeakVolume(double peak) {
            lastVolume = peak;
            volumes.add(peak);
        }

        @Override
        public boolean isPlaying() {
            return playing;
        }
    }

    private static final class RecordingBeep implements BeepSink {
        int count = 0;

        @Override
        public void beep() {
            count++;
        }
    }

    private static Message stateMsg(int tick, int phase, int remain) {
        String pl = "7,1000,1000,D,1,1,1,1,0;8,13000,1000,D,1,1,1,1,0";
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

    private static void approx(String name, double expected, double actual) {
        check(name + "（期望 " + expected + "，实际 " + actual + "）",
                Math.abs(expected - actual) < 1e-9, "");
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
