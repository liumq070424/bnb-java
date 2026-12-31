package bnb.client.ui;

import bnb.common.GameConfig;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/**
 * 结算界面（C-09，接口约定 §5.4 / §8.2 / §8.4）。
 *
 * <p>不注册 {@link bnb.client.net.ClientListener}；结果数据由 {@link MainFrame} 在收到 GAME_OVER 后
 * 通过 {@link #setResult(String, int, String, int, Map)} 传入。展示：
 * <ul>
 *   <li>标题：winner!=0 时自己获胜“胜利！”、他人获胜“[昵称] 获胜”（缺失“玩家#id”）；
 *       winner==0 时 ALL_DEAD 为“平局”，TIMEOUT 按自己 alive 区分（阵亡“失败”、存活“平局”），
 *       stats 无自己或未知原因兜底“平局”；</li>
 *   <li>副标题：{@code LAST_SURVIVOR→最后存活}、{@code TIMEOUT→时间耗尽}、{@code ALL_DEAD→同归于尽}、
 *       {@code OPPONENTS_LEFT→对手全部离开}，未知原因原样显示；</li>
 *   <li>统计表 5 列，按 stats 原始顺序显示昵称（本人标“(你)”并高亮）、击杀数、存活时长（1 位小数 + “ 秒”）、
 *       存活状态（存活/阵亡）、赛果（胜利/失败/平局）；标题/赛果与 stats 存活状态自洽：声明的胜者在表格中已阵亡
 *       或全部玩家阵亡时不显示“获胜/胜利”，按平局处理；</li>
 *   <li>进入界面启动 15 秒返回倒计时（可注入短时间测试），每秒更新状态文字；到 0 时若尚未发送则自动发送
 *       {@code BACK_TO_ROOM} 并禁用按钮；已点击返回不会自动重复发送；</li>
 *   <li>“返回房间”发送 {@code BACK_TO_ROOM} 并禁用；“离开房间”发送 {@code LEAVE_ROOM} 并禁用、停止倒计时。</li>
 * </ul>
 * 本版全局字号再 +2 后标题采用 31pt、统计表行高 32，按钮/标签字体随 {@link UiFonts} 统一放大。
 */
public class ResultPanel extends ClientPanel {

    private static final Logger LOGGER = Logger.getLogger(ResultPanel.class.getName());

    /** 默认自动返回倒计时秒数（与服务端 RETURN_TIMEOUT_MS=15000 对应）。 */
    public static final int RETURN_COUNTDOWN_SECONDS = (int) (GameConfig.RETURN_TIMEOUT_MS / 1000);

    /**
     * stats 行解析结果。
     *
     * @param id         玩家编号
     * @param kills      击杀数
     * @param survivedMs 存活毫秒
     * @param alive      是否存活
     */
    public record StatRow(int id, int kills, int survivedMs, boolean alive) {
    }

    private final MainFrame mainFrame;

    private final JLabel titleLabel = new JLabel("", SwingConstants.CENTER);
    private final JLabel subtitleLabel = new JLabel("", SwingConstants.CENTER);
    private final JLabel statusLabel = new JLabel("", SwingConstants.CENTER);
    private final JLabel messageLabel = new JLabel("", SwingConstants.CENTER);
    private final JButton backButton = new JButton("返回房间");
    private final JButton leaveButton = new JButton("离开房间");
    private final DefaultTableModel tableModel = new DefaultTableModel(
            new Object[]{"昵称", "击杀数", "存活时长", "存活状态", "赛果"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable statsTable = new JTable(tableModel);

    private String reason = "";
    private int winnerId = 0;
    private String statsRaw = "";
    private int selfId = 0;
    private Map<Integer, String> idToName = new LinkedHashMap<>();
    private List<StatRow> rows = List.of();
    private int selfRowIndex = -1;

    private boolean backSent = false;
    private boolean leavePending = false;

    /** 自动返回倒计时秒数（可注入短时间用于测试）。 */
    private int countdownSeconds = RETURN_COUNTDOWN_SECONDS;
    /** 倒计时 Timer 周期毫秒（默认 1000ms；测试可注入短周期）。 */
    private int countdownTickMs = 1000;
    private int remainingSeconds = RETURN_COUNTDOWN_SECONDS;
    private Timer countdownTimer;

    /**
     * 创建结算界面。
     *
     * @param mainFrame 主框架（结果数据来源与用户操作回调）
     */
    public ResultPanel(MainFrame mainFrame) {
        super(new BorderLayout(8, 8));
        this.mainFrame = mainFrame;

        JPanel top = new JPanel(new GridLayout(2, 1));
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 31f));
        top.add(titleLabel);
        top.add(subtitleLabel);
        add(top, BorderLayout.NORTH);

        statsTable.setRowHeight(32);
        statsTable.setFillsViewportHeight(true);
        statsTable.setDefaultRenderer(Object.class, new SelfHighlightRenderer());
        statsTable.getColumnModel().getColumn(0).setPreferredWidth(250);
        statsTable.getColumnModel().getColumn(1).setPreferredWidth(90);
        statsTable.getColumnModel().getColumn(2).setPreferredWidth(140);
        statsTable.getColumnModel().getColumn(3).setPreferredWidth(120);
        statsTable.getColumnModel().getColumn(4).setPreferredWidth(100);
        add(new JScrollPane(statsTable), BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(4, 4));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER));
        buttons.add(backButton);
        buttons.add(leaveButton);
        bottom.add(buttons, BorderLayout.NORTH);
        JPanel labels = new JPanel(new GridLayout(2, 1));
        labels.add(statusLabel);
        labels.add(messageLabel);
        bottom.add(labels, BorderLayout.SOUTH);
        add(bottom, BorderLayout.SOUTH);

        backButton.addActionListener(e -> onBackToRoomClicked());
        leaveButton.addActionListener(e -> onLeaveRoomClicked());

        resetState();
    }

    // ==================== MainFrame 数据/生命周期回调 ====================

    /**
     * 设置本局结算数据（MainFrame 在切到 RESULT 前调用）：更新标题、副标题与统计表。
     *
     * @param reason   结束原因
     * @param winnerId 胜者编号（0 平局）
     * @param stats    stats 原始字段
     * @param selfId   本客户端 playerId
     * @param idToName 玩家编号→昵称映射（可为 null）
     */
    public void setResult(String reason, int winnerId, String stats, int selfId, Map<Integer, String> idToName) {
        this.reason = reason == null ? "" : reason;
        this.winnerId = winnerId;
        this.statsRaw = stats == null ? "" : stats;
        this.selfId = selfId;
        this.idToName = idToName == null ? new LinkedHashMap<>() : new LinkedHashMap<>(idToName);

        rows = parseStats(this.statsRaw);
        StatRow selfStat = null;
        StatRow winnerStat = null;
        boolean anyAlive = false;
        for (StatRow row : rows) {
            if (row.id() == selfId) {
                selfStat = row;
            }
            if (row.id() == winnerId) {
                winnerStat = row;
            }
            if (row.alive()) {
                anyAlive = true;
            }
        }
        boolean allDead = !rows.isEmpty() && !anyAlive;
        String displayReason = allDead ? "ALL_DEAD" : this.reason;

        // 结算展示自洽校验：只有 stats 中确实存活（或 stats 为空无法核对）的胜者才按胜者展示；
        // 若声明的胜者在表格中为阵亡、或所有玩家均已阵亡，则不能显示“获胜/胜利”，按平局处理。
        boolean declaredWinnerAlive = winnerId != 0
                && (rows.isEmpty() || (winnerStat != null && winnerStat.alive()));
        int effectiveWinnerId = declaredWinnerAlive ? winnerId : 0;

        if (effectiveWinnerId == 0) {
            if (allDead) {
                titleLabel.setText("平局");
            } else if ("TIMEOUT".equals(displayReason) && selfStat != null && !selfStat.alive()) {
                // TIMEOUT 且多人存活由服务端判 winner=0；客户端按自己是否存活区分“失败/平局”
                titleLabel.setText("失败");
            } else {
                titleLabel.setText("平局");
            }
        } else if (selfId != 0 && effectiveWinnerId == selfId) {
            titleLabel.setText("胜利！");
        } else {
            titleLabel.setText("[" + nameOf(effectiveWinnerId) + "] 获胜");
        }
        subtitleLabel.setText(reasonText(displayReason));

        tableModel.setRowCount(0);
        selfRowIndex = -1;
        for (int i = 0; i < rows.size(); i++) {
            StatRow row = rows.get(i);
            String name = nameOf(row.id());
            if (row.id() == selfId) {
                selfRowIndex = i;
                name = name + " (你)";
            }
            String survived = String.format(Locale.ROOT, "%.1f 秒", row.survivedMs() / 1000.0);
            tableModel.addRow(new Object[]{name, row.kills(), survived,
                    row.alive() ? "存活" : "阵亡", outcomeText(displayReason, effectiveWinnerId, row)});
        }
        statsTable.repaint();
    }

    /** 进入 RESULT 界面（MainFrame 切界面后调用）：重置按钮状态并启动 15 秒自动返回倒计时。 */
    public void onEnter() {
        startCountdown();
    }

    /** 离开 RESULT 界面（MainFrame 切界面时调用）：停止倒计时 Timer。 */
    public void onLeave() {
        stopCountdown();
    }

    /** 收到 ERROR（MainFrame 在 RESULT 界面分发）：停止倒计时并显示中文原因。 */
    public void onServerError(int code, String req) {
        stopCountdown();
        if ("LEAVE_ROOM".equals(req)) {
            leavePending = false;
            leaveButton.setEnabled(true);
        }
        showMessage(MainFrame.describeErrorCode(code));
    }

    // ==================== 倒计时与用户操作 ====================

    /** 启动自动返回倒计时（每秒更新状态文字；到 0 时若尚未发送则自动发送 BACK_TO_ROOM）。 */
    public void startCountdown() {
        stopCountdown();
        remainingSeconds = Math.max(0, countdownSeconds);
        updateStatus();
        if (remainingSeconds <= 0) {
            onCountdownExpired();
            return;
        }
        countdownTimer = new Timer(countdownTickMs, e -> tickCountdown());
        countdownTimer.setRepeats(true);
        countdownTimer.start();
    }

    /** 停止倒计时 Timer（幂等）。 */
    public void stopCountdown() {
        if (countdownTimer != null) {
            countdownTimer.stop();
            countdownTimer = null;
        }
    }

    private void tickCountdown() {
        if (remainingSeconds > 0) {
            remainingSeconds--;
        }
        if (remainingSeconds <= 0) {
            remainingSeconds = 0;
            onCountdownExpired();
            return;
        }
        updateStatus();
    }

    private void onCountdownExpired() {
        stopCountdown();
        if (!backSent) {
            backSent = true;
            backButton.setEnabled(false);
            mainFrame.sendBackToRoom();
        }
        statusLabel.setText("等待其他玩家…");
    }

    private void onBackToRoomClicked() {
        if (backSent) {
            return;
        }
        backSent = true;
        backButton.setEnabled(false);
        mainFrame.sendBackToRoom();
        updateStatus();
    }

    private void onLeaveRoomClicked() {
        if (leavePending) {
            return;
        }
        leavePending = true;
        leaveButton.setEnabled(false);
        stopCountdown();
        mainFrame.sendLeaveRoom();
    }

    private void updateStatus() {
        if (backSent) {
            statusLabel.setText("等待其他玩家…（" + remainingSeconds + " 秒后自动返回）");
        } else {
            statusLabel.setText("将在 " + remainingSeconds + " 秒后自动返回");
        }
    }

    // ==================== reset / 提示 ====================

    /**
     * 进入结算界面/重置：停止倒计时、恢复按钮状态并清空提示（保留由 setResult 设置的结算数据与表格）。
     */
    @Override
    public void reset() {
        super.reset();
        resetState();
    }

    private void resetState() {
        stopCountdown();
        backSent = false;
        leavePending = false;
        backButton.setEnabled(true);
        leaveButton.setEnabled(true);
        statusLabel.setText("");
        messageLabel.setText("");
        remainingSeconds = countdownSeconds;
    }

    @Override
    public void showMessage(String message) {
        messageLabel.setText(message == null ? "" : message);
    }

    @Override
    public String getMessage() {
        return messageLabel.getText();
    }

    // ==================== 解析与文案（静态可单测） ====================

    /**
     * 解析 stats 原始字段为行列表（保持原始顺序；格式异常行跳过并记录）。
     *
     * @param statsRaw {@code id,kills,survivedMs,alive;...}（可为 null/空串）
     * @return 统计行列表
     */
    public static List<StatRow> parseStats(String statsRaw) {
        List<StatRow> result = new ArrayList<>();
        if (statsRaw == null || statsRaw.isEmpty()) {
            return result;
        }
        for (String item : statsRaw.split(";")) {
            if (item.isEmpty()) {
                continue;
            }
            String[] p = item.split(",", -1);
            if (p.length < 4) {
                LOGGER.warning("跳过格式异常的 stats 项：" + item);
                continue;
            }
            try {
                int id = Integer.parseInt(p[0].trim());
                int kills = Integer.parseInt(p[1].trim());
                int survivedMs = Integer.parseInt(p[2].trim());
                String aliveRaw = p[3].trim();
                boolean alive;
                if ("1".equals(aliveRaw)) {
                    alive = true;
                } else if ("0".equals(aliveRaw)) {
                    alive = false;
                } else {
                    LOGGER.warning("跳过 alive 非法的 stats 项：" + item);
                    continue;
                }
                result.add(new StatRow(id, kills, survivedMs, alive));
            } catch (NumberFormatException e) {
                LOGGER.warning("跳过数字非法的 stats 项：" + item);
            }
        }
        return result;
    }

    /**
     * 计算统计表“赛果”列文本：winner!=0 时胜者“胜利”、其余“失败”；winner==0 且 ALL_DEAD 全部“平局”；
     * winner==0 且 TIMEOUT 时存活者“平局”、阵亡者“失败”；其他 winner==0 情况兜底“平局”。
     *
     * @param reason   结束原因
     * @param winnerId 胜者编号（0 表示无唯一胜者）
     * @param row      统计行
     * @return 赛果文本
     */
    public static String outcomeText(String reason, int winnerId, StatRow row) {
        if (row == null) {
            return "";
        }
        if (winnerId != 0) {
            return row.id() == winnerId ? "胜利" : "失败";
        }
        if ("ALL_DEAD".equals(reason)) {
            return "平局";
        }
        if ("TIMEOUT".equals(reason)) {
            return row.alive() ? "平局" : "失败";
        }
        return "平局";
    }

    /** 结束原因到中文副标题的映射；未知原因原样返回。 */
    public static String reasonText(String reason) {
        if (reason == null) {
            return "";
        }
        return switch (reason) {
            case "LAST_SURVIVOR" -> "最后存活";
            case "TIMEOUT" -> "时间耗尽";
            case "ALL_DEAD" -> "同归于尽";
            case "OPPONENTS_LEFT" -> "对手全部离开";
            default -> reason;
        };
    }

    private String nameOf(int playerId) {
        String name = idToName.get(playerId);
        return name == null || name.isEmpty() ? "玩家#" + playerId : name;
    }

    // ==================== 测试/观测辅助 ====================

    /** 设置倒计时参数（倒计时秒数与 Tick 周期毫秒；测试注入短时间用；下次 startCountdown 生效）。 */
    public void setCountdownForTest(int seconds, int tickIntervalMs) {
        if (seconds < 0 || tickIntervalMs <= 0) {
            throw new IllegalArgumentException("倒计时参数非法");
        }
        this.countdownSeconds = seconds;
        this.countdownTickMs = tickIntervalMs;
        this.remainingSeconds = seconds;
    }

    public String getTitleText() {
        return titleLabel.getText();
    }

    public String getSubtitleText() {
        return subtitleLabel.getText();
    }

    public String getStatusText() {
        return statusLabel.getText();
    }

    public int getRemainingSeconds() {
        return remainingSeconds;
    }

    public boolean isCountdownRunning() {
        return countdownTimer != null && countdownTimer.isRunning();
    }

    public boolean isBackSent() {
        return backSent;
    }

    public boolean isBackButtonEnabled() {
        return backButton.isEnabled();
    }

    public boolean isLeaveButtonEnabled() {
        return leaveButton.isEnabled();
    }

    public int getRowCount() {
        return tableModel.getRowCount();
    }

    public Object getTableValueAt(int row, int column) {
        return tableModel.getValueAt(row, column);
    }

    public int getSelfRowIndex() {
        return selfRowIndex;
    }

    public List<StatRow> getStatsRows() {
        return rows;
    }

    public JButton getBackButton() {
        return backButton;
    }

    public JButton getLeaveButton() {
        return leaveButton;
    }

    public JTable getStatsTable() {
        return statsTable;
    }

    /** 表格渲染器：本人行高亮。 */
    private final class SelfHighlightRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            Component comp = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (row == selfRowIndex) {
                comp.setBackground(new Color(255, 244, 196));
                comp.setFont(comp.getFont().deriveFont(Font.BOLD));
            } else {
                comp.setBackground(table.getBackground());
                comp.setFont(table.getFont());
            }
            return comp;
        }
    }
}
