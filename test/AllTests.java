import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * D-01 统一测试入口：依次调用全部测试类的 main 与公共自测入口，汇总通过/失败统计；
 * 任一失败时进程退出码为 1。纯 JDK，无第三方依赖。
 *
 * <p>用法（仓库根目录）：{@code java -Dfile.encoding=UTF-8 -cp "out;out-test" AllTests}。
 * 每个测试在独立子 JVM 中执行（各测试类失败时会自行 System.exit(1)），隔离并发/网络/静态状态。
 */
public final class AllTests {

    private static final String[] TEST_CLASSES = {
            "bnb.common.GameConfigTest",
            "bnb.common.MessageTest",
            "bnb.common.MapCodecTest",
            "bnb.server.net.ClientConnectionTest",
            "bnb.server.net.ConnectionRegistryTest",
            "bnb.server.net.MessageRouterTest",
            "bnb.server.ServerMainTest",
            "bnb.server.lobby.LobbyManagerTest",
            "bnb.server.lobby.LoginFlowTest",
            "bnb.server.lobby.RoomTest",
            "bnb.server.lobby.RoomRoundOverTest",
            "bnb.server.game.GameMapTest",
            "bnb.server.game.GameRoomTest",
            "bnb.server.game.GameSchedulerTest",
            "bnb.server.game.GameIntegrationTest",
            "bnb.server.game.PlayerMovementTest",
            "bnb.server.game.BombManagerTest",
            "bnb.server.game.ExplosionSystemTest",
            "bnb.server.game.ItemManagerTest",
            "bnb.server.game.RoundJudgeTest",
            "bnb.server.game.GameOverTest",
            "bnb.client.ClientMainTest",
            "bnb.client.net.GameClientTest",
            "bnb.client.state.ClientGameStateTest",
            "bnb.client.state.InputStateTest",
            "bnb.client.ui.MainFrameTest",
            "bnb.client.ui.MainFrameGameStateTest",
            "bnb.client.ui.LoginPanelTest",
            "bnb.client.ui.LobbyPanelTest",
            "bnb.client.ui.RoomPanelTest",
            "bnb.client.ui.GamePanelTest",
            "bnb.client.ui.ResultPanelTest",
            "bnb.client.ui.MainFrameResultTest",
            "bnb.client.ui.UiFontsTest",
            "bnb.client.ui.BoardRendererTest",
            "bnb.client.ui.GameBeepControllerTest",
            "bnb.client.ui.GameRulesPanelTest",
            "bnb.client.ui.PickupHighlightTest",
            "bnb.client.ui.BackgroundMusicTest",
            "bnb.server.EndToEndFlowTest"
    };

    private static final String[] SELF_TEST_MAINS = {
            "bnb.common.Message",
            "bnb.common.MapCodec"
    };

    private static final Pattern SUMMARY = Pattern.compile("通过\\s*(\\d+)\\s*项[，,]\\s*失败\\s*(\\d+)\\s*项");

    private AllTests() {
    }

    public static void main(String[] args) throws Exception {
        String javaBin = javaExecutable();
        String classpath = System.getProperty("java.class.path");
        List<String> targets = new ArrayList<>();
        for (String t : TEST_CLASSES) {
            targets.add(t);
        }
        for (String t : SELF_TEST_MAINS) {
            targets.add(t);
        }

        int passedEntries = 0;
        int failedEntries = 0;
        long totalAssertionsPassed = 0;
        long totalAssertionsFailed = 0;
        List<String> failedNames = new ArrayList<>();

        for (String target : targets) {
            RunResult result = runTarget(javaBin, classpath, target);
            long[] counts = parseCounts(result.output);
            totalAssertionsPassed += counts[0];
            totalAssertionsFailed += counts[1];
            if (result.exitCode == 0 && counts[1] == 0) {
                passedEntries++;
                System.out.println("[PASS] " + target + "（通过 " + counts[0] + " 项）");
            } else {
                failedEntries++;
                failedNames.add(target);
                System.out.println("[FAIL] " + target + "（exit=" + result.exitCode
                        + "，通过 " + counts[0] + " 项，失败 " + counts[1] + " 项）");
                System.out.println("---- " + target + " 输出 ----");
                System.out.println(result.output);
                System.out.println("---- 输出结束 ----");
            }
        }

        System.out.println("========================================");
        System.out.println("AllTests 汇总：执行 " + targets.size() + " 个入口，通过 " + passedEntries
                + " 个，失败 " + failedEntries + " 个");
        System.out.println("断言统计：通过 " + totalAssertionsPassed + " 项，失败 " + totalAssertionsFailed + " 项");
        if (!failedNames.isEmpty()) {
            System.out.println("失败入口：" + failedNames);
        }
        System.out.println("========================================");
        if (failedEntries > 0 || totalAssertionsFailed > 0) {
            System.exit(1);
        }
    }

    private static String javaExecutable() {
        String home = System.getProperty("java.home");
        String exe = File.separatorChar == '\\' ? "java.exe" : "java";
        File candidate = new File(new File(home, "bin"), exe);
        return candidate.isFile() ? candidate.getAbsolutePath() : "java";
    }

    private static RunResult runTarget(String javaBin, String classpath, String target) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(javaBin, "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", classpath, target);
        pb.directory(new File("."));
        pb.redirectErrorStream(true);
        Process process = pb.start();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (InputStream in = process.getInputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                buffer.write(buf, 0, n);
            }
        }
        boolean finished = process.waitFor(180, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return new RunResult(-1, buffer.toString(StandardCharsets.UTF_8) + "\n[超时] 子进程 180 秒未结束");
        }
        return new RunResult(process.exitValue(), buffer.toString(StandardCharsets.UTF_8));
    }

    /** 从输出末尾解析“通过 X 项，失败 Y 项”汇总统计（取最后一次匹配）。 */
    private static long[] parseCounts(String output) {
        long[] counts = new long[]{0, 0};
        Matcher m = SUMMARY.matcher(output);
        while (m.find()) {
            try {
                counts[0] = Long.parseLong(m.group(1));
                counts[1] = Long.parseLong(m.group(2));
            } catch (NumberFormatException ignored) {
                // 忽略
            }
        }
        return counts;
    }

    private static final class RunResult {
        final int exitCode;
        final String output;

        RunResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }
}
