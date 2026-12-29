package bnb.client.ui;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * C-03 {@link LoginPanel} 测试：默认参数、DocumentFilter 12 字符限制、本地校验、快速连点、
 * 连接+登录后台连接与失败重试、8 秒超时（注入短超时）、错误码文案/聚焦与清理计时、成功/断线返回保留输入。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.LoginPanelTest}。
 */
public final class LoginPanelTest {

    private static int passed = 0;
    private static int failed = 0;

    private LoginPanelTest() {
    }

    public static void main(String[] args) {
        try {
            testDefaultsAndDocumentFilter();
            testLocalValidationNoSend();
            testConnectedSendsLoginAndFastDoubleClick();
            testConnectFailureAndRetry();
            testLoginTimeoutShortRestoresControls();
            testLoginErrorsShowChineseAndClearTimer();
            testLoginSuccessAndDisconnectPreserveInputs();
        testSameAddressDirectLoginAndAddressChangeReconnect();
        testAddressChangeReconnectFailureAndFastDoubleClick();
        testAutoConnectFailureRestoresControlsAndReadableMessage();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] LoginPanelTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("LoginPanelTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------- 测试用例 ----------------

    /** 默认 host/port 与启动参数填充；昵称 DocumentFilter 限制 12 字符（输入与粘贴截断）。 */
    private static void testDefaultsAndDocumentFilter() {
        TestGameClient client = new TestGameClient();
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            assertEquals("默认 host 127.0.0.1", "127.0.0.1", panel.getHostInput());
            assertEquals("默认 port 9527", "9527", panel.getPortInput());
            assertEquals("默认昵称空", "", panel.getNicknameInput());
            panel.setNicknameInput("abcdefghijklm"); // 13 字符：截断为 12
            assertEquals("昵称输入截断为 12 字符", "abcdefghijkl", panel.getNicknameInput());
            panel.setNicknameInput("");
            panel.getNicknameField().setText("一二三四五六七八九十十一十二十三");
            assertEquals("中文昵称截断为 12 字符", 12, panel.getNicknameInput().length());
            // 通过 Document.insertString 模拟粘贴超长
            panel.setNicknameInput("");
            try {
                panel.getNicknameField().getDocument().insertString(0, "abcdefghijklmnopqrst", null);
            } catch (Exception e) {
                fail("DocumentFilter insertString 抛异常", e.toString());
            }
            assertEquals("粘贴超长截断为 12 字符", 12, panel.getNicknameInput().length());
        });
        edtRun(frame::shutdown);

        MainFrame custom = edt(() -> new MainFrame(new TestGameClient(), "10.0.0.8", 1234, false));
        edtRun(() -> {
            assertEquals("启动参数填充 host", "10.0.0.8", custom.getLoginPanel().getHostInput());
            assertEquals("启动参数填充 port", "1234", custom.getLoginPanel().getPortInput());
        });
        edtRun(custom::shutdown);
    }

    /** 本地校验（host 空、端口非整数/越界、昵称空或非法）：面板提示且不发包/不连接。 */
    private static void testLocalValidationNoSend() {
        TestGameClient client = new TestGameClient();
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setHostInput("   ");
            panel.setPortInput("9527");
            panel.setNicknameInput("alice");
            panel.submitLogin();
            assertEquals("host 为空提示", "主机地址不能为空", panel.getMessage());
            assertEquals("host 为空不发包", 0, client.sentCount());
            assertEquals("host 为空不连接", 0, client.connectCalls.size());

            panel.setHostInput("127.0.0.1");
            panel.setPortInput("abc");
            panel.submitLogin();
            assertTrue("非法端口提示", panel.getMessage().contains("端口"), panel.getMessage());
            assertEquals("非法端口不发包", 0, client.sentCount());

            panel.setPortInput("70000");
            panel.submitLogin();
            assertTrue("越界端口提示", panel.getMessage().contains("端口"), panel.getMessage());
            assertEquals("越界端口不发包", 0, client.sentCount());

            panel.setPortInput("0");
            panel.submitLogin();
            assertTrue("端口 0 提示", panel.getMessage().contains("端口"), panel.getMessage());

            panel.setPortInput("9527");
            panel.setNicknameInput("   ");
            panel.submitLogin();
            assertEquals("空昵称提示", "昵称不合法：1–12 位中文、字母、数字或下划线", panel.getMessage());

            panel.setNicknameInput("a b");
            panel.submitLogin();
            assertEquals("含空格昵称提示", "昵称不合法：1–12 位中文、字母、数字或下划线", panel.getMessage());
            panel.setNicknameInput("张三!");
            panel.submitLogin();
            assertTrue("含非法字符昵称提示", panel.getMessage().startsWith("昵称不合法"), panel.getMessage());
            assertEquals("校验失败均不发包", 0, client.sentCount());
            assertTrue("校验失败控件仍可用", panel.getLoginButton().isEnabled() && panel.getNicknameField().isEnabled(), "");
        });
        edtRun(frame::shutdown);
    }

    /** 已连接时回车/按钮提交发送 LOGIN；快速连点只发送一次；Enter 绑定生效。 */
    private static void testConnectedSendsLoginAndFastDoubleClick() throws Exception {
        TestGameClient client = new TestGameClient();
        client.setConnectedTo("127.0.0.1", 9527);
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setNicknameInput("alice");
            panel.submitLogin();
            panel.submitLogin(); // 快速连点被忽略
            assertEquals("只发送 1 条 LOGIN", 1, client.sentOfType(MessageType.LOGIN).size());
            assertEquals("LOGIN 字段为昵称", "alice", client.lastSent().getField(0));
            assertEquals("等待中提示连接中…", "连接中…", panel.getMessage());
            assertTrue("等待中按钮禁用", !panel.getLoginButton().isEnabled(), "");
            assertTrue("等待中输入禁用", !panel.getHostField().isEnabled() && !panel.getNicknameField().isEnabled(), "");
            assertTrue("等待中 pending", panel.isPending(), "");
        });
        // 复位后测试 Enter 绑定（昵称框回车）
        edtRun(() -> {
            panel.cancelPending();
            panel.setNicknameInput("bob");
            // 已发送 LOGIN 计数重置观察：再次回车发送第二条（新尝试）
        });
        edtRun(() -> panel.getNicknameField().postActionEvent());
        assertEquals("昵称框回车触发提交", 2, client.sentOfType(MessageType.LOGIN).size());
        assertEquals("第二条 LOGIN 昵称为 bob", "bob", client.lastSent().getField(0));
        edtRun(frame::shutdown);
    }

    /** 未连接时后台 connect：失败显示可读原因并恢复控件，可重试成功发送 LOGIN。 */
    private static void testConnectFailureAndRetry() throws Exception {
        TestGameClient client = new TestGameClient();
        client.connected = false;
        client.connectFailure = new IOException("无法连接服务器：127.0.0.1:9527（连接被拒绝）");
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setHostInput("127.0.0.1");
            panel.setPortInput("9527");
            panel.setNicknameInput("alice");
            panel.submitLogin();
        });
        assertTrue("连接失败后恢复可重试状态", waitUntil(() -> edtGet(() -> !panel.isPending()), 3000));
        edtRun(() -> {
            assertTrue("连接失败显示可读原因",
                    panel.getMessage() != null && panel.getMessage().contains("无法连接服务器"),
                    panel.getMessage());
            assertTrue("连接失败后控件恢复",
                    panel.getLoginButton().isEnabled() && panel.getNicknameField().isEnabled(), "");
            assertEquals("连接失败不发送 LOGIN", 0, client.sentOfType(MessageType.LOGIN).size());
            assertEquals("后台连接使用输入的 host:port", List.of("127.0.0.1:9527"), client.connectCalls);
        });
        client.connectFailure = null;
        edtRun(() -> panel.submitLogin());
        assertTrue("重试成功发送 LOGIN",
                waitUntil(() -> !client.sentOfType(MessageType.LOGIN).isEmpty(), 3000));
        edtRun(() -> assertEquals("重试发送 LOGIN|alice",
                "alice", client.sentOfType(MessageType.LOGIN).get(0).getField(0)));
        edtRun(frame::shutdown);
    }

    /** 8 秒总等待超时（使用短超时注入，不真实等待）：提示“连接超时”并恢复控件可重试。 */
    private static void testLoginTimeoutShortRestoresControls() throws Exception {
        TestGameClient client = new TestGameClient();
        client.setConnectedTo("127.0.0.1", 9527); // 已连接但服务器不响应 LOGIN
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setLoginTimeoutMs(80);
            panel.setNicknameInput("alice");
            panel.submitLogin();
            assertTrue("提交后进入等待", panel.isPending(), "");
        });
        assertTrue("超时后停止等待", waitUntil(() -> edtGet(() -> !panel.isPending()), 3000));
        edtRun(() -> {
            assertEquals("超时提示连接超时", "连接超时", panel.getMessage());
            assertTrue("超时后按钮恢复可用", panel.getLoginButton().isEnabled() && panel.getNicknameField().isEnabled(), "");
            assertEquals("超时前只发送 1 条 LOGIN", 1, client.sentOfType(MessageType.LOGIN).size());
            panel.submitLogin(); // 可重试
            assertEquals("重试再次发送 LOGIN", 2, client.sentOfType(MessageType.LOGIN).size());
        });
        edtRun(frame::shutdown);
    }

    /** 登录失败 ERROR：显示中文文案、清理计时/等待状态并可重试；未知错误码格式；错误后不再触发超时。 */
    private static void testLoginErrorsShowChineseAndClearTimer() throws Exception {
        TestGameClient client = new TestGameClient();
        client.setConnectedTo("127.0.0.1", 9527);
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setLoginTimeoutMs(120);
            panel.setNicknameInput("alice");
            panel.submitLogin();
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "403", "LOGIN", "昵称已被占用，请更换")));
        edtRun(() -> {
            assertTrue("403 后 pending=false 且按钮恢复", !panel.isPending() && panel.getLoginButton().isEnabled(), "");
            assertEquals("403 中文文案", "昵称已被占用，请更换", panel.getMessage());
            assertEquals("错误不切界面", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
        });
        Thread.sleep(200); // 超过注入超时时间：计时器应已取消，不覆盖错误文案
        edtRun(() -> assertEquals("错误后计时器已清理（不变成超时）", "昵称已被占用，请更换", panel.getMessage()));

        edtRun(() -> {
            panel.setNicknameInput("alice");
            panel.submitLogin();
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "402", "LOGIN", "昵称不合法")));
        edtRun(() -> assertEquals("402 中文文案", "昵称不合法：1–12 位中文、字母、数字或下划线", panel.getMessage()));

        edtRun(() -> panel.submitLogin());
        edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, "999", "LOGIN", "未知")));
        edtRun(() -> assertEquals("未知错误码文案", "未知错误（999）", panel.getMessage()));

        // 400/404/500 等按第 10 节映射
        int[] codes = {400, 404, 405, 410, 417, 500};
        String[] texts = {"请求格式错误", "你已登录", "消息内容不合法或超过 100 字", "你已在房间中",
                "当前状态无法执行该操作", "服务器内部错误，请稍后重试"};
        for (int i = 0; i < codes.length; i++) {
            final int code = codes[i];
            final String expected = texts[i];
            edtRun(() -> panel.submitLogin());
            edtRun(() -> frame.onMessage(new Message(MessageType.ERROR, String.valueOf(code), "LOGIN", "x")));
            edtRun(() -> assertEquals("错误码 " + code + " 中文文案", expected, panel.getMessage()));
        }
        edtRun(frame::shutdown);
    }

    /** 登录成功由 MainFrame 切 LOBBY/保存会话；返回/断线保留输入、清空旧错误、昵称可编辑。 */
    private static void testLoginSuccessAndDisconnectPreserveInputs() throws Exception {
        TestGameClient client = new TestGameClient();
        client.setConnectedTo("192.168.1.9", 12345);
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setHostInput("192.168.1.9");
            panel.setPortInput("12345");
            panel.setNicknameInput("alice");
            panel.submitLogin();
        });
        assertEquals("发送 LOGIN|alice", "alice", client.lastSent().getField(0));
        edtRun(() -> frame.onMessage(new Message(MessageType.LOGIN_OK, "9")));
        edtRun(() -> {
            assertEquals("登录成功切 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
            assertEquals("MainFrame 保存 playerId", 9, frame.getPlayerId());
            assertEquals("MainFrame 保存昵称", "alice", frame.getPlayerName());
            assertEquals("进入大厅发送 LIST_ROOMS", MessageType.LIST_ROOMS, client.lastSent().getType());
            assertTrue("LOGIN 面板恢复控件", panel.getLoginButton().isEnabled() && !panel.isPending(), "");
        });
        // 断线返回登录界面：中文原因、保留输入、清空旧提示可编辑
        edtRun(() -> frame.onDisconnected("SERVER_CLOSED"));
        edtRun(() -> {
            assertEquals("断线回 LOGIN", MainFrame.Screen.LOGIN, frame.getCurrentScreen());
            assertEquals("保留 host", "192.168.1.9", panel.getHostInput());
            assertEquals("保留 port", "12345", panel.getPortInput());
            assertEquals("保留昵称", "alice", panel.getNicknameInput());
            assertEquals("断线显示中文原因", "连接已断开", panel.getMessage());
            assertTrue("昵称可编辑且控件可用",
                    panel.getNicknameField().isEnabled() && panel.getLoginButton().isEnabled(), "");
        });
        edtRun(frame::shutdown);
    }

    /** 已连接且目标地址一致：直接发 LOGIN 不再 connect；改了 host/port：先 close 旧连接再后台连接新地址。 */
    private static void testSameAddressDirectLoginAndAddressChangeReconnect() throws Exception {
        TestGameClient client = new TestGameClient();
        client.setConnectedTo("127.0.0.1", 9527);
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setNicknameInput("alice");
            panel.submitLogin();
            assertEquals("同地址已连接直接发送 LOGIN", 1, client.sentOfType(MessageType.LOGIN).size());
            assertEquals("同地址不再次 connect", 0, client.connectCalls.size());
            assertEquals("同地址不关闭旧连接", 0, client.closeReasons.size());
            assertTrue("直接发送后进入等待", panel.isPending(), "");
        });

        // 取消等待后修改 host/port：先 close 旧连接，再后台连接新地址并发送 LOGIN
        edtRun(panel::cancelPending);
        edtRun(() -> {
            panel.setHostInput("10.0.0.2");
            panel.setPortInput("1234");
            panel.setNicknameInput("bob");
            panel.submitLogin();
            assertTrue("改地址先 close 旧连接（RECONNECT）",
                    client.closeReasons.contains("RECONNECT"), client.closeReasons.toString());
            assertTrue("改地址后等待中禁用控件",
                    !panel.getLoginButton().isEnabled() && !panel.getHostField().isEnabled(), "");
        });
        assertTrue("后台连接新地址并发送 LOGIN",
                waitUntil(() -> client.sentOfType(MessageType.LOGIN).size() >= 2
                        && client.connectCalls.contains("10.0.0.2:1234"), 3000));
        edtRun(() -> {
            assertEquals("地址变更只 connect 新地址一次", List.of("10.0.0.2:1234"), client.connectCalls);
            assertEquals("新地址 LOGIN 昵称为 bob", "bob",
                    client.sentOfType(MessageType.LOGIN).get(1).getField(0));
            assertTrue("连接地址已切换为新地址", client.isConnectedTo("10.0.0.2", 1234), "");
        });
        // 旧连接关闭回调 RECONNECT 到达：忽略，不打断新的登录等待
        edtRun(() -> frame.onDisconnected("RECONNECT"));
        edtRun(() -> {
            assertTrue("RECONNECT 回调不取消等待/不禁用控件状态被破坏",
                    panel.isPending() && !panel.getLoginButton().isEnabled(), "");
            assertEquals("RECONNECT 不覆盖连接中提示", "连接中…", panel.getMessage());
        });
        edtRun(() -> frame.onMessage(new Message(MessageType.LOGIN_OK, "12")));
        edtRun(() -> {
            assertEquals("新地址登录成功切 LOBBY", MainFrame.Screen.LOBBY, frame.getCurrentScreen());
            assertEquals("保存新地址登录 playerId", 12, frame.getPlayerId());
        });
        edtRun(frame::shutdown);
    }

    /** 地址变更重连失败：先 close 旧连接、快速连点只触发一次连接、失败恢复控件并显示可读原因、可重试。 */
    private static void testAddressChangeReconnectFailureAndFastDoubleClick() throws Exception {
        TestGameClient client = new TestGameClient();
        client.setConnectedTo("127.0.0.1", 9527);
        client.connectFailure = new IOException("无法连接服务器：10.0.0.3:5555（连接被拒绝）");
        client.connectDelayMs = 80;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setHostInput("10.0.0.3");
            panel.setPortInput("5555");
            panel.setNicknameInput("alice");
            panel.submitLogin();
            panel.submitLogin(); // 快速连点
            panel.submitLogin();
            assertTrue("地址变更先关闭旧连接", client.closeReasons.contains("RECONNECT"), client.closeReasons.toString());
            assertTrue("快速连点期间控件禁用",
                    !panel.getLoginButton().isEnabled() && !panel.getHostField().isEnabled(), "");
            assertEquals("等待中显示连接中…", "连接中…", panel.getMessage());
        });
        assertTrue("地址变更重连失败后结束等待",
                waitUntil(() -> edtGet(() -> !panel.isPending()), 3000));
        edtRun(() -> {
            assertEquals("快速连点只触发一次 connect", List.of("10.0.0.3:5555"), client.connectCalls);
            assertEquals("重连失败不发送 LOGIN", 0, client.sentOfType(MessageType.LOGIN).size());
            assertTrue("重连失败原因可读",
                    panel.getMessage() != null && panel.getMessage().contains("无法连接服务器"),
                    panel.getMessage());
            assertTrue("重连失败后按钮与输入控件恢复",
                    panel.getLoginButton().isEnabled() && panel.getHostField().isEnabled()
                            && panel.getPortField().isEnabled() && panel.getNicknameField().isEnabled(), "");
            assertTrue("重连失败后等待状态清零", !panel.isPending(), "");
        });

        // 失败后可重试成功
        client.connectFailure = null;
        client.connectDelayMs = 0;
        edtRun(() -> panel.submitLogin());
        assertTrue("重试成功发送 LOGIN",
                waitUntil(() -> client.sentOfType(MessageType.LOGIN).size() == 1, 3000));
        edtRun(() -> {
            assertEquals("重试再次 connect", 2, client.connectCalls.size());
            assertEquals("重试 LOGIN 昵称", "alice", client.sentOfType(MessageType.LOGIN).get(0).getField(0));
        });
        edtRun(frame::shutdown);
    }

    /** 启动自动连接失败回调（showLoginMessage）：恢复按钮与输入控件并显示可读原因。 */
    private static void testAutoConnectFailureRestoresControlsAndReadableMessage() {
        TestGameClient client = new TestGameClient();
        client.setConnectedTo("127.0.0.1", 9527);
        MainFrame frame = edt(() -> new MainFrame(client, false));
        LoginPanel panel = edt(() -> frame.getLoginPanel());
        edtRun(() -> {
            panel.setLoginTimeoutMs(5000);
            panel.setNicknameInput("alice");
            panel.submitLogin();
            assertTrue("先处于等待状态", panel.isPending() && !panel.getLoginButton().isEnabled(), "");
        });
        edtRun(() -> frame.showLoginMessage("无法连接服务器：127.0.0.1:9527（连接被拒绝）"));
        edtRun(() -> {
            assertTrue("自动连接失败后等待状态清理", !panel.isPending(), "");
            assertTrue("自动连接失败后按钮/输入控件恢复",
                    panel.getLoginButton().isEnabled() && panel.getHostField().isEnabled()
                            && panel.getPortField().isEnabled() && panel.getNicknameField().isEnabled(), "");
            assertEquals("自动连接失败显示可读原因",
                    "无法连接服务器：127.0.0.1:9527（连接被拒绝）", panel.getMessage());
        });
        edtRun(frame::shutdown);
    }

    // ---------------- 辅助（注意：等待与 EDT 操作分离，避免阻塞 EDT 导致 Timer 不触发） ----------------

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

    private static <T> T edtGet(java.util.concurrent.Callable<T> action) {
        return edt(action);
    }

    private static boolean waitUntil(BooleanSupplier condition, long timeoutMs) {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(5L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return condition.getAsBoolean();
            }
        }
        return condition.getAsBoolean();
    }

    private static void assertTrue(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "  ->  " + detail);
        }
    }

    private static void assertTrue(String name, boolean ok) {
        assertTrue(name, ok, "");
    }

    private static void fail(String name, String detail) {
        assertTrue(name, false, detail);
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        assertTrue(name, expected == null ? actual == null : expected.equals(actual),
                "期望=" + expected + "，实际=" + actual);
    }
}
