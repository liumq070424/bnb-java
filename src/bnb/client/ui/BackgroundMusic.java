package bnb.client.ui;

/**
 * 背景音乐播放器接口（C-06 全局背景音乐）。
 *
 * <p>生产实现为纯 JDK 的 {@link BackgroundMusicPlayer}；测试可注入记录桩，不打开真实音频设备。
 */
public interface BackgroundMusic {

    /** 开始循环播放（幂等；非阻塞，实际播放应在后台线程进行）。 */
    void start();

    /** 立即停止播放并释放音频资源（幂等）。 */
    void stop();

    /**
     * 设置目标峰值音量（相对满刻度 1.0 的线性振幅）；实现应在约 200ms 内平滑过渡。
     *
     * @param peak 目标峰值（0~1）
     */
    void setPeakVolume(double peak);

    /** 当前是否处于播放状态。 */
    boolean isPlaying();
}
