package bnb.client.ui;

import java.util.Objects;

/**
 * 背景音乐状态控制器（全局背景音开关与最后 5 秒降低音量）。
 *
 * <p>规则（线性振幅峰值）：
 * <ul>
 *   <li>滴声峰值 = {@link BackgroundMusicPlayer#BEEP_PEAK} = 0.35（不改变滴声音量）；</li>
 *   <li>背景音乐正常音量峰值 = 0.35 × 0.92 = 0.322；</li>
 *   <li>进入最后 5 秒（显示秒数 5~1、仅 PLAYING）后峰值 = 0.35 × 0.85 = 0.2975，仅降低音量不停止；</li>
 *   <li>离开最后 5 秒或对局结束后恢复 0.322。</li>
 * </ul>
 * 默认开启；开关状态在本客户端运行期间跨页面保持；关闭/重新开启不改变滴声。
 */
public final class BackgroundMusicController {

    private final BackgroundMusic player;
    private boolean enabled = true;
    private boolean ducked = false;
    private boolean sessionStarted = false;

    /**
     * 创建控制器。
     *
     * @param player 背景音乐播放器（测试可注入记录桩）
     */
    public BackgroundMusicController(BackgroundMusic player) {
        this.player = Objects.requireNonNull(player, "player");
    }

    /** 客户端启动后调用：开始循环播放（默认开启）；若已处于最后 5 秒则直接使用降低后的目标峰值。 */
    public synchronized void start() {
        sessionStarted = true;
        if (enabled && !player.isPlaying()) {
            player.setPeakVolume(currentTargetPeak());
            player.start();
        }
    }

    /** 全局开关：关闭时立即停止背景音乐；再次开启时按当前阶段（正常/最后 5 秒）目标峰值恢复播放。 */
    public synchronized boolean toggle() {
        enabled = !enabled;
        if (enabled) {
            if (sessionStarted) {
                player.setPeakVolume(currentTargetPeak());
                player.start();
            }
        } else {
            player.stop();
        }
        return enabled;
    }

    /**
     * 是否处于最后 5 秒降低音量阶段；只在目标值变化时通知播放器（约 200ms 淡入淡出由播放器实现）。
     *
     * @param ducked true 表示显示秒数 5~1 且 PLAYING
     */
    public synchronized void setDucked(boolean ducked) {
        if (this.ducked == ducked) {
            return;
        }
        this.ducked = ducked;
        if (sessionStarted && enabled) {
            player.setPeakVolume(currentTargetPeak());
        }
    }

    /** 窗口关闭/客户端退出：停止并释放音频资源（之后不再播放）。 */
    public synchronized void stop() {
        sessionStarted = false;
        player.stop();
    }

    /** 背景音开关是否开启（默认 true）。 */
    public synchronized boolean isEnabled() {
        return enabled;
    }

    /** 当前是否处于最后 5 秒降低音量阶段。 */
    public synchronized boolean isDucked() {
        return ducked;
    }

    /** 当前目标峰值：最后 5 秒 0.2975，否则 0.322。 */
    public synchronized double currentTargetPeak() {
        return ducked ? BackgroundMusicPlayer.DUCKED_PEAK : BackgroundMusicPlayer.NORMAL_PEAK;
    }
}
