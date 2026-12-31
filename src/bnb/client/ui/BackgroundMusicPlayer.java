package bnb.client.ui;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * 纯 JDK 背景音乐播放器（C-06，{@code javax.sound.sampled}）。
 *
 * <p>从项目相对路径 {@code music/summer_limited.wav} 读取 16-bit PCM WAV（22050Hz 单声道，已归一化峰值 1.0），
 * 在后台守护线程中循环播放；支持线性振幅目标峰值与约 200ms 淡入淡出，禁止削波。
 * 文件不存在或没有音频设备时记录一次日志后静默，不崩溃；不依赖桌面路径，不在运行时引用 MP3。
 */
public final class BackgroundMusicPlayer implements BackgroundMusic {

    private static final Logger LOGGER = Logger.getLogger(BackgroundMusicPlayer.class.getName());

    /** 滴声峰值（线性振幅，背景音乐不改变滴声）。 */
    public static final double BEEP_PEAK = 0.35;
    /** 正常背景音乐相对滴声的线性振幅比例（比滴声小 8%）。 */
    public static final double NORMAL_VOLUME_RATIO = 0.92;
    /** 最后 5 秒背景音乐相对滴声的线性振幅比例（比滴声小 15%）。 */
    public static final double DUCKED_VOLUME_RATIO = 0.85;
    /** 正常背景音乐峰值：0.35 × 0.92 = 0.322。 */
    public static final double NORMAL_PEAK = BEEP_PEAK * NORMAL_VOLUME_RATIO;
    /** 最后 5 秒背景音乐峰值：0.35 × 0.85 = 0.2975。 */
    public static final double DUCKED_PEAK = BEEP_PEAK * DUCKED_VOLUME_RATIO;
    /** 音量切换淡入/淡出时长（毫秒）。 */
    public static final int FADE_MS = 200;
    /** 默认相对路径（仓库根目录/工作目录相对）。 */
    public static final String DEFAULT_RELATIVE_PATH = "music/summer_limited.wav";

    private static final AtomicBoolean WARNED = new AtomicBoolean(false);

    private final Path wavPath;
    private final Object lifecycleLock = new Object();
    private volatile boolean running = false;
    private volatile double targetPeak = NORMAL_PEAK;
    private volatile SourceDataLine line;
    private volatile Thread playbackThread;

    /** 使用默认相对路径解析 WAV 文件（兼容仓库根目录与 IDEA/out 工作目录）。 */
    public BackgroundMusicPlayer() {
        this(resolveDefaultWav());
    }

    /**
     * 使用指定 WAV 路径创建播放器。
     *
     * @param wavPath WAV 文件路径
     */
    public BackgroundMusicPlayer(Path wavPath) {
        this.wavPath = wavPath;
    }

    /** 解析默认背景音乐文件：优先当前工作目录相对路径，其次按 class 代码源位置（out/）向上查找仓库根目录。 */
    public static Path resolveDefaultWav() {
        Path direct = Paths.get(DEFAULT_RELATIVE_PATH);
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        try {
            URL loc = BackgroundMusicPlayer.class.getProtectionDomain().getCodeSource().getLocation();
            if (loc != null) {
                Path codeSource = Paths.get(loc.toURI());
                List<Path> bases = new ArrayList<>();
                if (Files.isDirectory(codeSource)) {
                    bases.add(codeSource);
                    if (codeSource.getParent() != null) {
                        bases.add(codeSource.getParent());
                    }
                } else if (codeSource.getParent() != null) {
                    bases.add(codeSource.getParent());
                }
                for (Path base : bases) {
                    Path candidate = base.resolve(DEFAULT_RELATIVE_PATH);
                    if (Files.isRegularFile(candidate)) {
                        return candidate;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 回退默认相对路径
        }
        return direct;
    }

    /** 当前使用的 WAV 路径（测试/日志观测）。 */
    public Path getWavPath() {
        return wavPath;
    }

    @Override
    public void start() {
        synchronized (lifecycleLock) {
            if (running) {
                return;
            }
            running = true;
            Thread thread = new Thread(this::playLoop, "bnb-bgm-player");
            thread.setDaemon(true);
            playbackThread = thread;
            thread.start();
        }
    }

    @Override
    public void stop() {
        SourceDataLine currentLine;
        synchronized (lifecycleLock) {
            running = false;
            currentLine = line;
            line = null;
            playbackThread = null;
        }
        if (currentLine != null) {
            try {
                currentLine.stop();
                currentLine.flush();
                currentLine.close();
            } catch (Throwable ignored) {
                // 资源已不可用/已关闭
            }
        }
    }

    @Override
    public void setPeakVolume(double peak) {
        if (Double.isNaN(peak)) {
            return;
        }
        targetPeak = Math.max(0.0, Math.min(1.0, peak));
    }

    @Override
    public boolean isPlaying() {
        return running;
    }

    private void playLoop() {
        SourceDataLine currentLine = null;
        try {
            if (!running) {
                return;
            }
            Path path = wavPath;
            if (path == null || !Files.isRegularFile(path)) {
                warnOnce("背景音乐文件不存在，背景音乐将静默：" + path);
                running = false;
                return;
            }
            short[] samples;
            AudioFormat outFormat;
            try (AudioInputStream ais = AudioSystem.getAudioInputStream(path.toFile())) {
                AudioFormat srcFormat = ais.getFormat();
                if (srcFormat.getEncoding() != AudioFormat.Encoding.PCM_SIGNED
                        || srcFormat.getSampleSizeInBits() != 16
                        || srcFormat.getChannels() != 1) {
                    warnOnce("背景音乐 WAV 格式不受支持（需要 16-bit PCM 单声道）：" + srcFormat);
                    running = false;
                    return;
                }
                byte[] raw = readAllBytes(ais);
                samples = new short[raw.length / 2];
                for (int i = 0; i < samples.length; i++) {
                    samples[i] = (short) ((raw[i * 2] & 0xFF) | (raw[i * 2 + 1] << 8));
                }
                outFormat = new AudioFormat(srcFormat.getSampleRate(), 16, 1, true, false);
            }
            if (samples.length == 0) {
                warnOnce("背景音乐 WAV 为空，背景音乐将静默：" + path);
                running = false;
                return;
            }

            DataLine.Info info = new DataLine.Info(SourceDataLine.class, outFormat);
            currentLine = (SourceDataLine) AudioSystem.getLine(info);
            synchronized (lifecycleLock) {
                if (!running) {
                    closeQuietly(currentLine);
                    return;
                }
                line = currentLine;
            }
            currentLine.open(outFormat, 2048);
            currentLine.start();

            int chunkSamples = 1024;
            byte[] outBuffer = new byte[chunkSamples * 2];
            int pos = 0;
            double currentPeak = 0.0;
            double fadeTarget = -1.0;
            double fadeStart = 0.0;
            long fadeTotal = 1L;
            long fadeRemaining = 0L;
            double sampleRate = outFormat.getSampleRate();
            while (running) {
                double target = targetPeak;
                if (Double.compare(target, fadeTarget) != 0) {
                    fadeStart = currentPeak;
                    fadeTarget = target;
                    fadeTotal = Math.max(1L, Math.round(FADE_MS / 1000.0 * sampleRate));
                    fadeRemaining = fadeTotal;
                }
                int count = Math.min(chunkSamples, samples.length - pos);
                for (int i = 0; i < count; i++) {
                    if (fadeRemaining > 0L) {
                        double progress = 1.0 - (fadeRemaining / (double) fadeTotal);
                        currentPeak = fadeStart + (fadeTarget - fadeStart) * progress;
                        fadeRemaining--;
                    } else {
                        currentPeak = fadeTarget;
                    }
                    // WAV 已归一化峰值 1.0（±32767），直接乘目标线性峰值增益并钳制避免削波
                    int out = (int) Math.round(samples[pos + i] * currentPeak);
                    if (out > Short.MAX_VALUE) {
                        out = Short.MAX_VALUE;
                    } else if (out < Short.MIN_VALUE) {
                        out = Short.MIN_VALUE;
                    }
                    outBuffer[i * 2] = (byte) (out & 0xFF);
                    outBuffer[i * 2 + 1] = (byte) ((out >> 8) & 0xFF);
                }
                pos += count;
                if (pos >= samples.length) {
                    pos = 0; // 循环播放
                }
                currentLine.write(outBuffer, 0, count * 2);
            }
        } catch (Throwable t) {
            if (running && !(t instanceof IllegalStateException)) {
                warnOnce("背景音乐播放不可用（无音频设备或文件/驱动异常），将静默：" + t);
            }
        } finally {
            running = false;
            SourceDataLine toClose = currentLine;
            synchronized (lifecycleLock) {
                if (line == toClose) {
                    line = null;
                }
                playbackThread = null;
            }
            closeQuietly(toClose);
        }
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        return in.readAllBytes();
    }

    private static void closeQuietly(SourceDataLine l) {
        if (l != null) {
            try {
                l.stop();
                l.flush();
                l.close();
            } catch (Throwable ignored) {
                // 忽略关闭异常
            }
        }
    }

    private static void warnOnce(String message) {
        if (WARNED.compareAndSet(false, true)) {
            LOGGER.warning(message);
        }
    }
}
