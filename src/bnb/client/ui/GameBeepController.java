package bnb.client.ui;

import bnb.client.state.RenderFrame;

import java.util.Objects;

/**
 * 最后 5 秒“滴”音控制器（C-06）：与画面绘制分离，由 {@link MainFrame} 在收到 STATE 时驱动。
 *
 * <p>仅在处于对局（由 {@link #resetForGame()} 激活）且渲染帧非同步、{@code phase == PLAYING}、
 * 显示秒数（向上取整）为 5、4、3、2、1 时，每进入一个新的显示秒数播放一次短音；同一秒因重复 STATE、
 * 多次重绘或网络延迟快照停滞不会重复播放；一次快照跨过多个整秒时只响当前显示秒数一次。
 * 初始 3/2/1 倒计时、同步中、0 秒、GAME_OVER、离开 GAME、断线/关窗均不播放。
 */
public final class GameBeepController {

    /** 最后响铃的显示秒数（1~5），-1 表示本局尚未响铃。 */
    private int lastBeepedSecond = -1;

    /** 是否处于对局激活状态（GAME_START 后为 true；离开 GAME/结算/断线/关窗后为 false）。 */
    private boolean active = false;

    private final BeepSink sink;

    /**
     * 创建控制器。
     *
     * @param sink 提示音播放器（测试可注入记录桩）
     */
    public GameBeepController(BeepSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    /** GAME_START/重新开局：重置已播放秒数并激活提示音。 */
    public void resetForGame() {
        lastBeepedSecond = -1;
        active = true;
    }

    /** 停用：离开 GAME、结算、断线、关窗时调用，之后不再播放提示音。 */
    public void stop() {
        active = false;
    }

    /** 当前是否激活（测试观测）。 */
    public boolean isActive() {
        return active;
    }

    /** 最近一次响铃的显示秒数（-1 表示尚未响铃，测试观测）。 */
    public int getLastBeepedSecond() {
        return lastBeepedSecond;
    }

    /**
     * 根据最新渲染帧判断是否需要播放提示音（不访问绘制逻辑）。
     *
     * @param frame 最新渲染帧（可为 null）
     * @return 本次调用是否触发了一次提示音
     */
    public boolean onFrame(RenderFrame frame) {
        if (!active) {
            return false;
        }
        if (BoardRenderer.hudTimeStage(frame) != BoardRenderer.HudTimeStage.FINAL_FIVE) {
            return false;
        }
        int seconds = BoardRenderer.displayedRemainSeconds(frame);
        if (seconds < 1 || seconds > 5) {
            return false;
        }
        if (seconds == lastBeepedSecond) {
            return false;
        }
        lastBeepedSecond = seconds;
        sink.beep();
        return true;
    }
}
