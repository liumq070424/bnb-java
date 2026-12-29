package bnb.client;

import bnb.common.GameConfig;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * C-01 {@link ClientMain} 参数解析测试：默认值、合法参数、非法端口回退默认并提示，不崩溃。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ClientMainTest}。
 */
public final class ClientMainTest {

    private static int passed = 0;
    private static int failed = 0;

    private ClientMainTest() {
    }

    public static void main(String[] args) {
        testDefaultsAndValidArgs();
        testInvalidArgsFallbackWithHint();

        System.out.println("========================================");
        System.out.println("ClientMainTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testDefaultsAndValidArgs() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(out, true, StandardCharsets.UTF_8);
        ClientMain.Options d = ClientMain.parseArgs(new String[0], err);
        assertEquals("默认 host", GameConfig.DEFAULT_HOST, d.host());
        assertEquals("默认 port", GameConfig.DEFAULT_PORT, d.port());
        assertEquals("默认无提示", "", out.toString(StandardCharsets.UTF_8));

        ClientMain.Options nullArgs = ClientMain.parseArgs(null, err);
        assertEquals("null 参数默认 host", GameConfig.DEFAULT_HOST, nullArgs.host());
        assertEquals("null 参数默认 port", GameConfig.DEFAULT_PORT, nullArgs.port());

        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        PrintStream err2 = new PrintStream(out2, true, StandardCharsets.UTF_8);
        ClientMain.Options v = ClientMain.parseArgs(new String[]{"10.0.0.5", "1234"}, err2);
        assertEquals("合法 host 保留", "10.0.0.5", v.host());
        assertEquals("合法 port 保留", 1234, v.port());
        assertEquals("合法参数无提示", "", out2.toString(StandardCharsets.UTF_8));

        ClientMain.Options onlyHost = ClientMain.parseArgs(new String[]{" 192.168.1.2 "}, err2);
        assertEquals("host 去首尾空白", "192.168.1.2", onlyHost.host());
        assertEquals("缺省 port 使用默认", GameConfig.DEFAULT_PORT, onlyHost.port());
    }

    private static void testInvalidArgsFallbackWithHint() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(out, true, StandardCharsets.UTF_8);
        ClientMain.Options nonNumeric = ClientMain.parseArgs(new String[]{"example.com", "abc"}, err);
        assertEquals("非数字端口回退 host", "example.com", nonNumeric.host());
        assertEquals("非数字端口回退默认端口", GameConfig.DEFAULT_PORT, nonNumeric.port());
        check("非数字端口打印提示", out.toString(StandardCharsets.UTF_8).contains("端口参数非法"), out.toString());

        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        PrintStream err2 = new PrintStream(out2, true, StandardCharsets.UTF_8);
        ClientMain.Options outOfRange = ClientMain.parseArgs(new String[]{"127.0.0.1", "70000"}, err2);
        assertEquals("越界端口回退默认端口", GameConfig.DEFAULT_PORT, outOfRange.port());
        check("越界端口打印提示", out2.toString(StandardCharsets.UTF_8).contains("端口超出范围"),
                out2.toString());

        ByteArrayOutputStream out3 = new ByteArrayOutputStream();
        PrintStream err3 = new PrintStream(out3, true, StandardCharsets.UTF_8);
        ClientMain.Options zero = ClientMain.parseArgs(new String[]{"127.0.0.1", "0"}, err3);
        assertEquals("端口 0 回退默认端口", GameConfig.DEFAULT_PORT, zero.port());
        check("端口 0 打印提示", out3.toString(StandardCharsets.UTF_8).contains("端口超出范围"),
                out3.toString());

        ByteArrayOutputStream out4 = new ByteArrayOutputStream();
        PrintStream err4 = new PrintStream(out4, true, StandardCharsets.UTF_8);
        ClientMain.Options blankHost = ClientMain.parseArgs(new String[]{"   ", "1", "extra"}, err4);
        assertEquals("空白 host 使用默认", GameConfig.DEFAULT_HOST, blankHost.host());
        assertEquals("端口 1 合法", 1, blankHost.port());
        String hint4 = out4.toString(StandardCharsets.UTF_8);
        check("多余参数打印提示", hint4.contains("参数过多"), hint4);
        check("null err 不抛异常", noThrow(() -> ClientMain.parseArgs(new String[]{"h", "bad"}, null)), "");
    }

    private static boolean noThrow(Runnable action) {
        try {
            action.run();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        check(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "  ->  " + detail);
        }
    }
}
