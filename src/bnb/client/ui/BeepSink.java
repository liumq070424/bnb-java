package bnb.client.ui;

/**
 * 提示音播放接口（最后 5 秒“滴”音）。
 *
 * <p>将“是否需要响铃”的判断与真实音频输出分离，便于测试注入记录桩而不打开音频设备。
 */
@FunctionalInterface
public interface BeepSink {

    /** 播放一次短促提示音（实现应非阻塞，不在 EDT 中同步等待）。 */
    void beep();
}
