package bnb.client.ui;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * 纯 JDK 合成提示音（C-06 最后 5 秒“滴”音）。
 *
 * <p>在后台守护线程中用 {@link AudioSystem} 播放约 80ms、900Hz、带短衰减的单音，不依赖外部音频文件；
 * 无音频设备或驱动不可用时捕获异常并只记录一次日志，后续静默忽略，不影响游戏。
 */
public final class SynthBeepSink implements BeepSink {

    private static final Logger LOGGER = Logger.getLogger(SynthBeepSink.class.getName());

    /** 采样率。 */
    static final float SAMPLE_RATE = 44100f;
    /** 单音时长（毫秒，60~100ms）。 */
    static final int DURATION_MS = 80;
    /** 单音频率（Hz，880~1000Hz）。 */
    static final double FREQUENCY_HZ = 900.0;
    /** 峰值音量（0~1，适中）。 */
    static final double VOLUME = 0.35;

    private static final AtomicBoolean WARNED = new AtomicBoolean(false);

    @Override
    public void beep() {
        Thread thread = new Thread(this::playTone, "bnb-beep-player");
        thread.setDaemon(true);
        thread.start();
    }

    private void playTone() {
        try {
            AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);
            byte[] pcm = synthesizeTone();
            try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                line.open(format);
                line.start();
                line.write(pcm, 0, pcm.length);
                line.drain();
                line.stop();
            }
        } catch (Throwable t) {
            if (WARNED.compareAndSet(false, true)) {
                LOGGER.warning("提示音播放不可用（无音频设备或驱动不可用），后续静默忽略：" + t);
            }
        }
    }

    /**
     * 合成 16-bit 小端单声道 PCM 单音样本（带短衰减包络）。
     *
     * @return PCM 字节数组
     */
    static byte[] synthesizeTone() {
        int samples = (int) Math.round(SAMPLE_RATE * DURATION_MS / 1000.0);
        byte[] data = new byte[samples * 2];
        int attackSamples = Math.max(1, (int) Math.round(SAMPLE_RATE * 0.004));
        for (int i = 0; i < samples; i++) {
            double progress = i / (double) samples;
            double decay = 1.0 - progress;
            double attack = Math.min(1.0, i / (double) attackSamples);
            double envelope = decay * attack;
            double value = Math.sin(2.0 * Math.PI * FREQUENCY_HZ * i / SAMPLE_RATE) * VOLUME * envelope;
            short sample = (short) Math.round(value * Short.MAX_VALUE);
            data[i * 2] = (byte) (sample & 0xFF);
            data[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return data;
    }
}
