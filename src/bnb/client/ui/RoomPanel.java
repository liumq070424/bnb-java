package bnb.client.ui;

import bnb.common.GameConfig;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.List;

/**
 * 房间界面（C-05，接口约定 §8.2 / §10）。
 *
 * <p>顶部显示“房间：房间名（#房间号）”；固定 4 个玩家槽位按 members 顺序显示昵称、房主标记与准备状态，
 * 空槽位显示“等待加入…”。房主显示“开始游戏”并仅在人数 ≥2 且所有非房主已准备时可用（否则在提示区显示原因）；
 * 非房主显示“准备/取消准备”按钮，点击只发送 READY 并等待服务器 ROOM_UPDATE（不做乐观更新）。
 * 首次进入房间时自动显示赛前“游戏规则”卡片（{@link GameRulesPanel}），必须点击“我已知晓”后才可准备/开始；
 * 同一房间从结算返回不重复弹出，离开房间或加入新房间重新显示。
 * 聊天区只读显示历史“[昵称] 内容”，输入过滤/拒绝 {@code |} 与控制字符并限制 100 字符，发送后清空输入框，
 * 不在本地回显，只在收到服务端 CHAT 广播后追加一次。面板不直接注册 ClientListener。
 */
public class RoomPanel extends ClientPanel {

    private final MainFrame mainFrame;

    private final JLabel headerLabel = new JLabel("", JLabel.CENTER);
    private final JLabel[] slotLabels = new JLabel[GameConfig.MAX_PLAYERS_PER_ROOM];
    private final JLabel hintLabel = new JLabel("", JLabel.CENTER);
    private final JLabel messageLabel = new JLabel("", JLabel.CENTER);
    private final JButton startButton = new JButton("开始游戏");
    private final JButton readyButton = new JButton("准备");
    private final JButton leaveButton = new JButton("离开房间");
    private final JButton sendButton = new JButton("发送");
    private final JTextArea chatArea = new JTextArea();
    private final JTextField chatInput = new JTextField(24);
    private final CardLayout contentLayout = new CardLayout();
    private final JPanel contentCards = new JPanel(contentLayout);
    private final GameRulesPanel rulesPanel = new GameRulesPanel();

    private int roomId = 0;
    private String roomName = "";
    private int hostId = 0;
    private int selfId = 0;
    private List<MainFrame.RoomPlayer> players = List.of();
    private boolean selfReady = false;
    private boolean leavePending = false;
    /** 已确认规则介绍的房间号（同一房间从结算返回不重复弹出；离开房间时清零）。 */
    private int rulesAcknowledgedRoomId = 0;
    /** 规则介绍卡片当前是否显示。 */
    private boolean rulesVisible = false;

    /**
     * 创建房间界面。
     *
     * @param mainFrame 主框架（房间数据与操作均经 MainFrame）
     */
    public RoomPanel(MainFrame mainFrame) {
        super(new BorderLayout());
        this.mainFrame = mainFrame;
        JPanel base = new JPanel(new BorderLayout(8, 8));

        base.add(headerLabel, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(4, 4));
        JPanel slotsPanel = new JPanel(new GridLayout(GameConfig.MAX_PLAYERS_PER_ROOM, 1, 4, 4));
        for (int i = 0; i < slotLabels.length; i++) {
            slotLabels[i] = new JLabel("等待加入…");
            slotsPanel.add(slotLabels[i]);
        }
        center.add(slotsPanel, BorderLayout.NORTH);
        chatArea.setEditable(false);
        chatArea.setLineWrap(true);
        chatArea.setWrapStyleWord(true);
        // 字号 +1 后增加聊天区内边距，保证多行聊天行距与可读性
        chatArea.setMargin(new java.awt.Insets(8, 10, 8, 10));
        center.add(new JScrollPane(chatArea), BorderLayout.CENTER);
        base.add(center, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(4, 4));
        JPanel actionRow = new JPanel(new FlowLayout(FlowLayout.CENTER));
        actionRow.add(startButton);
        actionRow.add(readyButton);
        actionRow.add(leaveButton);
        south.add(actionRow, BorderLayout.NORTH);

        JPanel labels = new JPanel(new GridLayout(2, 1));
        labels.add(hintLabel);
        labels.add(messageLabel);
        south.add(labels, BorderLayout.CENTER);

        JPanel chatRow = new JPanel(new BorderLayout(4, 4));
        chatRow.add(chatInput, BorderLayout.CENTER);
        chatRow.add(sendButton, BorderLayout.EAST);
        south.add(chatRow, BorderLayout.SOUTH);
        base.add(south, BorderLayout.SOUTH);

        rulesPanel.setOnAcknowledged(this::onRulesAcknowledged);
        contentCards.add(base, "room");
        contentCards.add(rulesPanel, "rules");
        add(contentCards, BorderLayout.CENTER);
        contentLayout.show(contentCards, "room");

        ((AbstractDocument) chatInput.getDocument())
                .setDocumentFilter(new ChatInputDocumentFilter(GameConfig.MAX_CHAT_LENGTH));

        startButton.addActionListener(e -> submitStart());
        readyButton.addActionListener(e -> submitReady());
        leaveButton.addActionListener(e -> submitLeave());
        sendButton.addActionListener(e -> submitChat());
        chatInput.addActionListener(e -> submitChat());

        resetState();
    }

    // ==================== MainFrame 数据/事件回调 ====================

    /**
     * 更新房间槽位、房主/准备状态与按钮可用性（由 MainFrame 在 ROOM_JOINED / ROOM_UPDATE 后调用）。
     *
     * @param roomId   房间号
     * @param roomName 房间名
     * @param hostId   房主编号
     * @param players  成员列表（按加入顺序）
     * @param selfId   本客户端 playerId
     */
    public void updateRoom(int roomId, String roomName, int hostId,
                           List<MainFrame.RoomPlayer> players, int selfId) {
        this.roomId = roomId;
        this.roomName = roomName == null ? "" : roomName;
        this.hostId = hostId;
        this.selfId = selfId;
        this.players = players == null ? List.of() : List.copyOf(players);

        headerLabel.setText("房间：" + this.roomName + "（#" + roomId + "）");
        for (int i = 0; i < slotLabels.length; i++) {
            if (i < this.players.size()) {
                MainFrame.RoomPlayer p = this.players.get(i);
                StringBuilder sb = new StringBuilder(p.name());
                if (p.id() == hostId) {
                    sb.append(" [房主]");
                }
                sb.append(" - ").append(p.ready() ? "已准备" : "未准备");
                slotLabels[i].setText(sb.toString());
            } else {
                slotLabels[i].setText("等待加入…");
            }
        }
        MainFrame.RoomPlayer self = findPlayer(this.players, selfId);
        selfReady = self != null && self.ready();
        if (roomId != 0 && rulesAcknowledgedRoomId != roomId) {
            if (!rulesVisible) {
                showRulesForCurrentRoom();
            }
        } else if (rulesVisible) {
            hideRules();
        }
        applyControls();
    }

    /** 收到服务端 {@code CHAT|from|name|text} 广播（MainFrame 分发）：追加一条到只读聊天区并滚动到底。 */
    public void appendChat(int fromId, String name, String text) {
        chatArea.append("[" + (name == null ? "" : name) + "] " + (text == null ? "" : text) + "\n");
        chatArea.setCaretPosition(chatArea.getDocument().getLength());
    }

    /** 收到 ERROR（READY/START_GAME/CHAT/LEAVE_ROOM，MainFrame 分发）：恢复请求状态并显示中文原因。 */
    public void onServerError(int code, String req) {
        if ("LEAVE_ROOM".equals(req)) {
            leavePending = false;
        }
        applyControls();
        showMessage(MainFrame.describeErrorCode(code));
    }

    private void applyControls() {
        boolean isHost = selfId != 0 && hostId == selfId;
        boolean rulesOpen = rulesVisible;
        if (isHost) {
            startButton.setVisible(true);
            readyButton.setVisible(false);
            int count = players.size();
            boolean allOthersReady = true;
            for (MainFrame.RoomPlayer p : players) {
                if (p.id() != hostId && !p.ready()) {
                    allOthersReady = false;
                    break;
                }
            }
            boolean canStart = !rulesOpen && count >= GameConfig.MIN_PLAYERS_TO_START && allOthersReady;
            startButton.setEnabled(canStart);
            if (rulesOpen) {
                hintLabel.setText("请先阅读并确认游戏规则");
            } else if (count < GameConfig.MIN_PLAYERS_TO_START) {
                hintLabel.setText("至少需要 2 名玩家");
            } else if (!allOthersReady) {
                hintLabel.setText("还有玩家未准备");
            } else {
                hintLabel.setText("");
            }
        } else {
            startButton.setVisible(false);
            readyButton.setVisible(true);
            readyButton.setText(selfReady ? "取消准备" : "准备");
            readyButton.setEnabled(!rulesOpen);
            hintLabel.setText(rulesOpen ? "请先阅读并确认游戏规则" : "");
        }
        leaveButton.setVisible(true);
        leaveButton.setEnabled(!leavePending);
        sendButton.setEnabled(!rulesOpen);
        chatInput.setEnabled(!rulesOpen);
    }

    // ==================== 赛前规则介绍 ====================

    private void showRulesForCurrentRoom() {
        rulesVisible = true;
        contentLayout.show(contentCards, "rules");
        rulesPanel.showRules();
        applyControls();
    }

    private void hideRules() {
        rulesPanel.hideRules();
        rulesVisible = false;
        contentLayout.show(contentCards, "room");
    }

    private void onRulesAcknowledged() {
        if (!rulesVisible) {
            return;
        }
        rulesAcknowledgedRoomId = roomId;
        hideRules();
        applyControls();
    }

    /** 离开房间（ROOM_LEFT / 411 / 回大厅 / 断线）：清除规则确认状态并停止动画，加入新房间时重新显示。 */
    public void onRoomLeft() {
        rulesAcknowledgedRoomId = 0;
        hideRules();
    }

    /** 离开房间界面（切入 GAME 等）：仅关闭规则卡片并停止动画，不清除已确认房间号（结算返回不重复显示）。 */
    public void onLeave() {
        hideRules();
    }

    /** 规则介绍卡片当前是否显示（测试观测）。 */
    public boolean isRulesVisible() {
        return rulesVisible;
    }

    /** 返回规则介绍卡片（测试观测/点击“我已知晓”）。 */
    public GameRulesPanel getRulesPanel() {
        return rulesPanel;
    }

    // ==================== 用户操作 ====================

    /** 非房主切换准备：只发送 READY|1/0，等待服务器 ROOM_UPDATE 更新界面（不乐观更新）。 */
    public void submitReady() {
        if (rulesVisible || !readyButton.isVisible() || !readyButton.isEnabled()) {
            return;
        }
        mainFrame.sendReady(!selfReady);
    }

    /** 房主开始游戏（按钮不可用时忽略）。 */
    public void submitStart() {
        if (rulesVisible || !startButton.isVisible() || !startButton.isEnabled()) {
            return;
        }
        mainFrame.sendStartGame();
    }

    /** 离开房间：发送 LEAVE_ROOM 并禁用离开按钮，直到收到 ROOM_LEFT/ERROR 或重置。 */
    public void submitLeave() {
        if (leavePending) {
            return;
        }
        leavePending = true;
        leaveButton.setEnabled(false);
        mainFrame.sendLeaveRoom();
    }

    /** 发送聊天：本地校验合法后发送 CHAT 并清空输入框（不在本地回显）。 */
    public void submitChat() {
        if (rulesVisible) {
            return;
        }
        String text = chatInput.getText();
        if (!isValidChatText(text)) {
            showMessage("消息内容不合法或超过 100 字");
            return;
        }
        mainFrame.sendChat(text);
        chatInput.setText("");
    }

    /**
     * 聊天文本校验：非空白、字符数不超过 {@link GameConfig#MAX_CHAT_LENGTH}、不含 {@code '|'} 与控制字符。
     *
     * @param text 聊天文本
     * @return 合法返回 true
     */
    public static boolean isValidChatText(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        if (text.codePointCount(0, text.length()) > GameConfig.MAX_CHAT_LENGTH) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '|' || Character.isISOControl(ch)) {
                return false;
            }
        }
        return true;
    }

    // ==================== 界面重置/提示 ====================

    /** 进入房间/重置：清空聊天记录、输入、提示、槽位与按钮禁用状态。 */
    @Override
    public void reset() {
        super.reset();
        resetState();
    }

    private void resetState() {
        roomId = 0;
        roomName = "";
        hostId = 0;
        selfId = 0;
        players = List.of();
        selfReady = false;
        leavePending = false;
        headerLabel.setText("");
        for (JLabel slot : slotLabels) {
            slot.setText("等待加入…");
        }
        hintLabel.setText("");
        messageLabel.setText("");
        chatArea.setText("");
        chatInput.setText("");
        startButton.setVisible(false);
        startButton.setEnabled(false);
        readyButton.setVisible(false);
        readyButton.setEnabled(false);
        leaveButton.setVisible(true);
        leaveButton.setEnabled(true);
        sendButton.setEnabled(true);
        chatInput.setEnabled(true);
        rulesVisible = false;
        rulesPanel.hideRules();
        contentLayout.show(contentCards, "room");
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

    private static MainFrame.RoomPlayer findPlayer(List<MainFrame.RoomPlayer> players, int id) {
        for (MainFrame.RoomPlayer p : players) {
            if (p.id() == id) {
                return p;
            }
        }
        return null;
    }

    public String getHeaderText() {
        return headerLabel.getText();
    }

    public String getSlotText(int index) {
        return slotLabels[index].getText();
    }

    public String getHintText() {
        return hintLabel.getText();
    }

    public boolean isStartButtonVisible() {
        return startButton.isVisible();
    }

    public boolean isStartButtonEnabled() {
        return startButton.isEnabled();
    }

    public boolean isReadyButtonVisible() {
        return readyButton.isVisible();
    }

    public boolean isReadyButtonEnabled() {
        return readyButton.isEnabled();
    }

    public String getReadyButtonText() {
        return readyButton.getText();
    }

    public boolean isLeaveButtonEnabled() {
        return leaveButton.isEnabled();
    }

    public String getChatText() {
        return chatArea.getText();
    }

    public String getChatInputText() {
        return chatInput.getText();
    }

    /** 设置聊天输入（仍会经过 DocumentFilter 过滤/截断）。 */
    public void setChatInput(String text) {
        chatInput.setText(text == null ? "" : text);
    }

    public JTextField getChatInputField() {
        return chatInput;
    }

    public JButton getStartButton() {
        return startButton;
    }

    public JButton getReadyButton() {
        return readyButton;
    }

    public JButton getLeaveButton() {
        return leaveButton;
    }

    public JButton getSendButton() {
        return sendButton;
    }

    /** 聊天输入 DocumentFilter：过滤 {@code |} 与控制字符，并限制最大字符数（粘贴超长截断）。 */
    private static final class ChatInputDocumentFilter extends DocumentFilter {
        private final int maxLength;

        ChatInputDocumentFilter(int maxLength) {
            this.maxLength = maxLength;
        }

        @Override
        public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr)
                throws BadLocationException {
            String clean = sanitize(string);
            int allowed = maxLength - fb.getDocument().getLength();
            if (allowed <= 0 || clean.isEmpty()) {
                return;
            }
            if (clean.length() > allowed) {
                clean = clean.substring(0, allowed);
            }
            super.insertString(fb, offset, clean, attr);
        }

        @Override
        public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs)
                throws BadLocationException {
            String clean = sanitize(text);
            int remaining = maxLength - (fb.getDocument().getLength() - length);
            if (remaining < 0) {
                remaining = 0;
            }
            if (clean.length() > remaining) {
                clean = clean.substring(0, remaining);
            }
            super.replace(fb, offset, length, clean, attrs);
        }

        private static String sanitize(String text) {
            if (text == null || text.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder(text.length());
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == '|' || Character.isISOControl(ch)) {
                    continue;
                }
                sb.append(ch);
            }
            return sb.toString();
        }
    }
}
