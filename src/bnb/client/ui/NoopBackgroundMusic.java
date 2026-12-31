package bnb.client.ui;

/**
 * 无操作背景音乐播放器（headless 测试/无界面环境默认使用，不打开音频设备）。
 */
public final class NoopBackgroundMusic implements BackgroundMusic {

    private volatile boolean playing = false;

    @Override
    public void start() {
        playing = true;
    }

    @Override
    public void stop() {
        playing = false;
    }

    @Override
    public void setPeakVolume(double peak) {
        // 无音频输出
    }

    @Override
    public boolean isPlaying() {
        return playing;
    }
}
