package bnb.client.ui;

import bnb.common.GameConfig;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.Timer;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionListener;
import java.util.regex.Pattern;

/**
 * 登录界面（C-03，接口约定 §8.2 / §10）。
 *
 * <p>提供服务器地址、端口与昵称输入，本地校验后通过 {@link MainFrame#requestLogin} 发起连接/登录；
 * 面板不直接注册网络监听器，只通过 {@link MainFrame} 回调恢复控件与显示结果：
 * <ul>
 *   <li>昵称输入用 {@link DocumentFilter} 限制最多 {@link GameConfig#MAX_NAME_LENGTH} 字符（输入与粘贴均截断）；</li>
 *   <li>“进入游戏”按钮与回车绑定；提交后禁用输入与按钮并显示“连接中…”；</li>
 *   <li>连接 + 登录总等待超过 8 秒未收到响应提示“连接超时”并恢复控件；</li>
 *   <li>收到 {@code LOGIN_OK}、{@code ERROR(req=LOGIN)}、连接失败或断线时清理计时器/重试状态；</li>
 *   <li>返回登录界面时保留上次 host/port/昵称输入并清空提示，昵称可编辑。</li>
 * </ul>
 */
public class LoginPanel extends ClientPanel {

    /** 登录响应总等待超时（毫秒，C-03：连接 + 登录总等待 8 秒）。 */
    public static final int LOGIN_RESPONSE_TIMEOUT_MS = 8000;

    private static final Pattern NAME_PATTERN = Pattern.compile(GameConfig.NAME_REGEX);

    private final MainFrame mainFrame;

    private final JTextField hostField = new JTextField(14);
    private final JTextField portField = new JTextField(6);
    private final JTextField nicknameField = new JTextField(14);
    private final JButton loginButton = new JButton("进入游戏");
    private final JLabel messageLabel = new JLabel("", JLabel.CENTER);
    private final Timer loginTimer;

    /** 当前是否处于登录等待中（连接中/已发 LOGIN 等待响应）。 */
    private volatile boolean pending = false;

    /** 当前登录尝试序号（用于丢弃超时/取消后迟到的连接失败回调）。 */
    private volatile int currentAttempt = 0;

    /** 登录响应等待超时（毫秒，可注入短超时测试用）。 */
    private int loginTimeoutMs = LOGIN_RESPONSE_TIMEOUT_MS;

    /**
     * 创建登录界面。
     *
     * @param mainFrame    主框架（网络连接/状态迁移由 MainFrame 负责）
     * @param defaultHost  默认服务器地址（来自启动参数或 127.0.0.1）
     * @param defaultPort  默认端口（来自启动参数或 9527）
     */
    public LoginPanel(MainFrame mainFrame, String defaultHost, int defaultPort) {
        super(new BorderLayout(8, 8));
        this.mainFrame = mainFrame;
        hostField.setText(defaultHost == null || defaultHost.trim().isEmpty()
                ? GameConfig.DEFAULT_HOST : defaultHost.trim());
        portField.setText(String.valueOf(defaultPort));
        ((AbstractDocument) nicknameField.getDocument())
                .setDocumentFilter(new MaxLengthDocumentFilter(GameConfig.MAX_NAME_LENGTH));

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(4, 4, 4, 4);
        gc.anchor = GridBagConstraints.WEST;
        addRow(form, gc, 0, "服务器地址", hostField);
        addRow(form, gc, 1, "端口", portField);
        addRow(form, gc, 2, "昵称", nicknameField);
        JLabel ruleLabel = new JLabel("1–12 位中文、字母、数字或下划线");
        gc.gridx = 1;
        gc.gridy = 3;
        gc.gridwidth = 2;
        form.add(ruleLabel, gc);

        add(form, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(4, 4));
        bottom.add(loginButton, BorderLayout.NORTH);
        bottom.add(messageLabel, BorderLayout.SOUTH);
        add(bottom, BorderLayout.SOUTH);

        ActionListener submit = e -> submitLogin();
        loginButton.addActionListener(submit);
        hostField.addActionListener(submit);
        portField.addActionListener(submit);
        nicknameField.addActionListener(submit);

        loginTimer = new Timer(loginTimeoutMs, e -> handleLoginTimeout());
        loginTimer.setRepeats(false);
    }

    private static void addRow(JPanel form, GridBagConstraints gc, int row, String label, JTextField field) {
        gc.gridwidth = 1;
        gc.gridx = 0;
        gc.gridy = row;
        form.add(new JLabel(label), gc);
        gc.gridx = 1;
        form.add(field, gc);
    }

    // ==================== 用户操作 ====================

    /**
     * “进入游戏”/回车提交：本地校验 → 禁用输入与按钮显示“连接中…” → 启动 8 秒计时 → 交给 MainFrame。
     * 快速连点在等待期间被忽略。
     */
    public void submitLogin() {
        if (pending) {
            return;
        }
        String host = hostField.getText() == null ? "" : hostField.getText().trim();
        String portRaw = portField.getText() == null ? "" : portField.getText().trim();
        String nickname = nicknameField.getText() == null ? "" : nicknameField.getText().trim();

        if (host.isEmpty()) {
            showMessage("主机地址不能为空");
            hostField.requestFocusInWindow();
            return;
        }
        Integer port = parsePort(portRaw);
        if (port == null) {
            showMessage("端口必须为 1–65535 的整数");
            portField.requestFocusInWindow();
            return;
        }
        if (nickname.isEmpty() || !NAME_PATTERN.matcher(nickname).matches()) {
            showMessage("昵称不合法：1–12 位中文、字母、数字或下划线");
            nicknameField.requestFocusInWindow();
            return;
        }

        int attemptId = ++currentAttempt;
        pending = true;
        setControlsEnabled(false);
        showMessage("连接中…");
        loginTimer.setInitialDelay(loginTimeoutMs);
        loginTimer.setDelay(loginTimeoutMs);
        loginTimer.restart();
        mainFrame.requestLogin(host, port, nickname, attemptId);
    }

    // ==================== MainFrame 回调 ====================

    /** 登录成功（MainFrame 已保存 playerId/昵称并切到 LOBBY）：停止计时并恢复控件。 */
    public void onLoginSuccess() {
        cancelPending();
        messageLabel.setText("");
    }

    /**
     * 收到 {@code ERROR|code|LOGIN|...}：停止计时、恢复控件并显示中文错误。
     * 402/403 聚焦昵称框；未知错误码显示“未知错误（code）”。
     */
    public void onLoginError(int code) {
        cancelPending();
        showMessage(MainFrame.describeErrorCode(code));
        if (code == 402 || code == 403) {
            nicknameField.requestFocusInWindow();
        }
    }

    /** 后台连接失败回调（在 EDT 调用）：若仍为当前尝试则停止计时、恢复控件并显示可读原因。 */
    public void onConnectFailed(int attemptId, String message) {
        if (attemptId != currentAttempt || !pending) {
            return;
        }
        cancelPending();
        showMessage(message == null || message.trim().isEmpty() ? "无法连接服务器" : message);
    }

    /** 断线/踢出时清理等待状态（中文原因由 MainFrame 显示）。 */
    public void onDisconnected() {
        cancelPending();
    }

    /** 离开登录界面时清理计时器/等待状态。 */
    public void onLeave() {
        cancelPending();
    }

    /** 供 MainFrame 后台连接线程检查该次登录尝试是否仍有效。 */
    public boolean isAttemptActive(int attemptId) {
        return pending && attemptId == currentAttempt;
    }

    /** 当前是否等待登录响应（测试观测）。 */
    public boolean isPending() {
        return pending;
    }

    /** 取消等待与计时器、恢复控件并递增尝试序号（幂等）。 */
    public void cancelPending() {
        pending = false;
        currentAttempt++;
        loginTimer.stop();
        setControlsEnabled(true);
    }

    private void handleLoginTimeout() {
        if (!pending) {
            return;
        }
        cancelPending();
        showMessage("连接超时");
    }

    private void setControlsEnabled(boolean enabled) {
        hostField.setEnabled(enabled);
        portField.setEnabled(enabled);
        nicknameField.setEnabled(enabled);
        loginButton.setEnabled(enabled);
    }

    // ==================== 界面重置与提示 ====================

    /**
     * 进入登录界面：停止计时、清理等待状态、清空提示并恢复控件；保留上次 host/port/昵称输入（可编辑）。
     */
    @Override
    public void reset() {
        super.reset();
        cancelPending();
        messageLabel.setText("");
    }

    @Override
    public void showMessage(String message) {
        messageLabel.setText(message == null ? "" : message);
    }

    @Override
    public String getMessage() {
        return messageLabel.getText();
    }

    // ==================== 测试/外部访问辅助 ====================

    /** 设置登录响应超时（毫秒；测试可设短超时避免真实等待 8 秒）。 */
    public void setLoginTimeoutMs(int timeoutMs) {
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("超时时间必须为正数");
        }
        this.loginTimeoutMs = timeoutMs;
    }

    public String getHostInput() {
        return hostField.getText();
    }

    public String getPortInput() {
        return portField.getText();
    }

    public String getNicknameInput() {
        return nicknameField.getText();
    }

    public void setHostInput(String host) {
        hostField.setText(host == null ? "" : host);
    }

    public void setPortInput(String port) {
        portField.setText(port == null ? "" : port);
    }

    public void setNicknameInput(String nickname) {
        nicknameField.setText(nickname == null ? "" : nickname);
    }

    public JTextField getHostField() {
        return hostField;
    }

    public JTextField getPortField() {
        return portField;
    }

    public JTextField getNicknameField() {
        return nicknameField;
    }

    public JButton getLoginButton() {
        return loginButton;
    }

    private static Integer parsePort(String raw) {
        try {
            int port = Integer.parseInt(raw);
            return port >= 1 && port <= 65535 ? port : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 限制文本最大长度的 DocumentFilter：输入与粘贴超长部分截断。 */
    private static final class MaxLengthDocumentFilter extends DocumentFilter {
        private final int maxLength;

        MaxLengthDocumentFilter(int maxLength) {
            this.maxLength = maxLength;
        }

        @Override
        public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr)
                throws BadLocationException {
            String text = string == null ? "" : string;
            int allowed = maxLength - fb.getDocument().getLength();
            if (allowed <= 0 || text.isEmpty()) {
                return;
            }
            if (text.length() > allowed) {
                text = text.substring(0, allowed);
            }
            super.insertString(fb, offset, text, attr);
        }

        @Override
        public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs)
                throws BadLocationException {
            String replacement = text == null ? "" : text;
            int remaining = maxLength - (fb.getDocument().getLength() - length);
            if (remaining < 0) {
                remaining = 0;
            }
            if (replacement.length() > remaining) {
                replacement = replacement.substring(0, remaining);
            }
            super.replace(fb, offset, length, replacement, attrs);
        }
    }
}
