package bnb.client.ui;

import bnb.common.GameConfig;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.Timer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.logging.Logger;

/**
 * 大厅界面（C-04，接口约定 §8.2 / §10）。
 *
 * <p>顶部显示当前玩家与“退出登录”；中部房间表格（房间号/房间名/人数/状态，按房间号升序，空列表提示）；
 * 进入大厅立即由 MainFrame 发送 {@code LIST_ROOMS}，本面板用 {@link Timer} 每
 * {@link GameConfig#ROOM_LIST_REFRESH_MS}=2000ms 通过 MainFrame 自动刷新，离开/重置时停止；
 * 提供创建房间（输入对话框 + 房间名校验）与加入选中等待中房间；请求期间禁用按钮，
 * 收到 {@code ROOM_JOINED} 由 MainFrame 切界面，收到 {@code ERROR} 由 MainFrame 回调恢复并刷新列表。
 * 面板不直接注册 ClientListener，只通过 {@link MainFrame} 收发操作与数据。
 */
public class LobbyPanel extends ClientPanel {

    private static final Logger LOGGER = Logger.getLogger(LobbyPanel.class.getName());
    private static final Pattern NAME_PATTERN = Pattern.compile(GameConfig.NAME_REGEX);

    /**
     * 房间列表项（{@code ROOM_LIST} 复合字段的一行）。
     *
     * @param roomId   房间号
     * @param roomName 房间名
     * @param cur      当前人数
     * @param max      最大人数
     * @param state    状态字符串 WAITING/PLAYING/RESULT
     * @param hostId   房主玩家编号
     */
    public record RoomRow(int roomId, String roomName, int cur, int max, String state, int hostId) {

        /** 房间状态中文显示。 */
        public String stateLabel() {
            return switch (state) {
                case "WAITING" -> "等待中";
                case "PLAYING" -> "游戏中";
                case "RESULT" -> "结算中";
                default -> state;
            };
        }

        /** 是否处于等待阶段（可加入）。 */
        public boolean isWaiting() {
            return "WAITING".equals(state);
        }
    }

    /** 对话框服务接口（默认 Swing 模态对话框；测试可注入桩避免真实弹窗）。 */
    public interface DialogService {
        /** 弹出文本输入框；取消返回 null。 */
        String prompt(String title, String message, String initialValue);

        /** 弹出提示对话框。 */
        void message(String title, String message);
    }

    /** 默认 Swing 对话框实现。 */
    public static final class SwingDialogService implements DialogService {
        @Override
        public String prompt(String title, String message, String initialValue) {
            Object result = JOptionPane.showInputDialog(null, message, title,
                    JOptionPane.PLAIN_MESSAGE, null, null, initialValue);
            return result == null ? null : String.valueOf(result);
        }

        @Override
        public void message(String title, String message) {
            JOptionPane.showMessageDialog(null, message, title, JOptionPane.WARNING_MESSAGE);
        }
    }

    private final MainFrame mainFrame;

    private final JLabel playerLabel = new JLabel("");
    private final JButton logoutButton = new JButton("退出登录");
    private final JButton refreshButton = new JButton("刷新");
    private final JButton createButton = new JButton("创建房间");
    private final JButton joinButton = new JButton("加入房间");
    private final JLabel messageLabel = new JLabel("", JLabel.CENTER);
    private final JLabel emptyLabel = new JLabel("暂无房间，点击创建房间开始游戏", JLabel.CENTER);
    private final CardLayout tableCardsLayout = new CardLayout();
    private final JPanel tableCards = new JPanel(tableCardsLayout);
    private final DefaultTableModel tableModel = new DefaultTableModel(
            new Object[]{"房间号", "房间名", "人数", "状态"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable roomTable = new JTable(tableModel);
    private Timer refreshTimer;

    private List<RoomRow> rows = List.of();
    private boolean requestPending = false;
    private DialogService dialogService = new SwingDialogService();

    /**
     * 创建大厅界面。
     *
     * @param mainFrame 主框架
     */
    public LobbyPanel(MainFrame mainFrame) {
        super(new BorderLayout(8, 8));
        this.mainFrame = mainFrame;

        JPanel top = new JPanel(new BorderLayout());
        top.add(playerLabel, BorderLayout.WEST);
        top.add(logoutButton, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);

        roomTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        roomTable.setRowHeight(30);
        tableCards.add(new JScrollPane(roomTable), "table");
        tableCards.add(emptyLabel, "empty");
        add(tableCards, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER));
        buttons.add(refreshButton);
        buttons.add(createButton);
        buttons.add(joinButton);
        bottom.add(buttons, BorderLayout.NORTH);
        bottom.add(messageLabel, BorderLayout.SOUTH);
        add(bottom, BorderLayout.SOUTH);

        logoutButton.addActionListener(e -> mainFrame.logout());
        refreshButton.addActionListener(e -> {
            if (!requestPending) {
                mainFrame.sendListRooms();
            }
        });
        createButton.addActionListener(e -> onCreateRoomClicked());
        joinButton.addActionListener(e -> joinSelectedRoom());
        roomTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updateControls();
            }
        });
        roomTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && e.getButton() == MouseEvent.BUTTON1) {
                    int viewRow = roomTable.rowAtPoint(e.getPoint());
                    if (viewRow >= 0 && viewRow < rows.size()) {
                        roomTable.setRowSelectionInterval(viewRow, viewRow);
                        joinSelectedRoom();
                    }
                }
            }
        });
        showTableCard();
        updateControls();
    }

    // ==================== 生命周期（MainFrame 调用） ====================

    /** 进入大厅：启动 2000ms 自动刷新定时器（立即 LIST_ROOMS 由 MainFrame 在切换后发送）。 */
    public void onEnter() {
        stopRefreshTimer();
        if (refreshTimer == null) {
            refreshTimer = new Timer(GameConfig.ROOM_LIST_REFRESH_MS, e -> {
                if (mainFrame != null) {
                    mainFrame.sendListRooms();
                }
            });
            refreshTimer.setRepeats(true);
        }
        refreshTimer.setInitialDelay(GameConfig.ROOM_LIST_REFRESH_MS);
        refreshTimer.setDelay(GameConfig.ROOM_LIST_REFRESH_MS);
        refreshTimer.start();
    }

    /** 离开大厅（进入房间/游戏/结算/退出登录/断线）：停止自动刷新定时器。 */
    public void onLeave() {
        stopRefreshTimer();
    }

    private void stopRefreshTimer() {
        if (refreshTimer != null) {
            refreshTimer.stop();
        }
    }

    @Override
    public void reset() {
        super.reset();
        stopRefreshTimer();
        requestPending = false;
        rows = List.of();
        tableModel.setRowCount(0);
        roomTable.clearSelection();
        playerLabel.setText("");
        messageLabel.setText("");
        showTableCard();
        updateControls();
    }

    // ==================== MainFrame 数据/事件回调 ====================

    /** 更新顶部当前玩家显示：“当前玩家：昵称（ID）”。 */
    public void updatePlayer(int playerId, String nickname) {
        playerLabel.setText("当前玩家：" + (nickname == null ? "" : nickname) + "（" + playerId + "）");
    }

    /**
     * 处理 {@code ROOM_LIST} 字段（MainFrame 分发）：解析并刷新表格，按房间号保持原选中行。
     *
     * @param raw {@code rooms} 复合字段（{@code roomId,roomName,cur,max,state,hostId;...}，可为空串）
     */
    public void onRoomList(String raw) {
        Integer selectedRoomId = getSelectedRoomId();
        List<RoomRow> parsed = parseRoomList(raw);
        rows = parsed;
        tableModel.setRowCount(0);
        for (RoomRow row : parsed) {
            tableModel.addRow(new Object[]{
                    row.roomId(), row.roomName(),
                    row.cur() + "/" + row.max(),
                    row.stateLabel()
            });
        }
        if (selectedRoomId != null) {
            int index = indexOfRoom(selectedRoomId);
            if (index >= 0) {
                roomTable.setRowSelectionInterval(index, index);
            } else {
                roomTable.clearSelection();
            }
        } else {
            roomTable.clearSelection();
        }
        if (parsed.isEmpty()) {
            tableCardsLayout.show(tableCards, "empty");
        } else {
            tableCardsLayout.show(tableCards, "table");
        }
        updateControls();
    }

    /** 收到 ERROR 且 req 为 JOIN/CREATE_ROOM（MainFrame 回调）：恢复按钮并显示中文原因。 */
    public void onRequestError(int code) {
        requestPending = false;
        updateControls();
        showMessage(MainFrame.describeErrorCode(code));
    }

    // ==================== 用户操作 ====================

    /** “创建房间”：弹出输入框，房间名非法时在对话框内提示且不发包；合法则发送 CREATE_ROOM。 */
    public void onCreateRoomClicked() {
        if (requestPending) {
            return;
        }
        String input = dialogService.prompt("创建房间",
                "请输入房间名（1–12 位中文、字母、数字或下划线）", "");
        if (input == null) {
            return;
        }
        String name = input.trim();
        if (!isValidRoomName(name)) {
            dialogService.message("创建房间", "房间名不合法：1–12 位中文、字母、数字或下划线");
            return;
        }
        requestPending = true;
        updateControls();
        mainFrame.sendCreateRoom(name);
    }

    /** “加入房间”/双击行：仅选中 WAITING 房间可加入；请求期间禁用按钮。 */
    public void joinSelectedRoom() {
        if (requestPending) {
            return;
        }
        RoomRow selected = getSelectedRoom();
        if (selected == null) {
            showMessage("请先选择一个房间");
            return;
        }
        if (!selected.isWaiting()) {
            showMessage("只有等待中的房间可以加入");
            return;
        }
        requestPending = true;
        updateControls();
        mainFrame.sendJoinRoom(selected.roomId());
    }

    // ==================== 解析与校验（静态可单测） ====================

    /**
     * 解析 {@code ROOM_LIST} 的 rooms 字段：按房间号升序；格式异常的行跳过并记录日志。
     *
     * @param raw rooms 字段（可为 null/空串）
     * @return 解析后的房间列表
     */
    public static List<RoomRow> parseRoomList(String raw) {
        List<RoomRow> result = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String item : raw.split(";")) {
            if (item.isEmpty()) {
                continue;
            }
            String[] parts = item.split(",", -1);
            if (parts.length < 6) {
                LOGGER.warning(() -> "跳过格式异常的 ROOM_LIST 行：" + item);
                continue;
            }
            try {
                int roomId = Integer.parseInt(parts[0].trim());
                String roomName = parts[1];
                int cur = Integer.parseInt(parts[2].trim());
                int max = Integer.parseInt(parts[3].trim());
                String state = parts[4].trim();
                int hostId = Integer.parseInt(parts[5].trim());
                if (roomId <= 0 || cur < 0 || max <= 0
                        || (!"WAITING".equals(state) && !"PLAYING".equals(state) && !"RESULT".equals(state))) {
                    LOGGER.warning(() -> "跳过取值非法的 ROOM_LIST 行：" + item);
                    continue;
                }
                result.add(new RoomRow(roomId, roomName, cur, max, state, hostId));
            } catch (NumberFormatException e) {
                LOGGER.warning(() -> "跳过数字字段非法的 ROOM_LIST 行：" + item);
            }
        }
        result.sort(Comparator.comparingInt(RoomRow::roomId));
        return result;
    }

    /** 房间名校验：trim 后匹配昵称同款正则（1–12 位中文、字母、数字或下划线）。 */
    public static boolean isValidRoomName(String rawName) {
        if (rawName == null) {
            return false;
        }
        return NAME_PATTERN.matcher(rawName.trim()).matches();
    }

    // ==================== 内部辅助 ====================

    private void showTableCard() {
        tableCardsLayout.show(tableCards, rows.isEmpty() ? "empty" : "table");
    }

    private void updateControls() {
        createButton.setEnabled(!requestPending);
        refreshButton.setEnabled(!requestPending);
        RoomRow selected = getSelectedRoom();
        joinButton.setEnabled(!requestPending && selected != null && selected.isWaiting());
    }

    private RoomRow getSelectedRoom() {
        int viewRow = roomTable.getSelectedRow();
        if (viewRow < 0 || viewRow >= rows.size()) {
            return null;
        }
        return rows.get(viewRow);
    }

    private int indexOfRoom(int roomId) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).roomId() == roomId) {
                return i;
            }
        }
        return -1;
    }

    /** 返回当前选中行房间号；无选中返回 null（测试/刷新保持选中用）。 */
    public Integer getSelectedRoomId() {
        RoomRow row = getSelectedRoom();
        return row == null ? null : row.roomId();
    }

    // ==================== 提示区与测试访问辅助 ====================

    @Override
    public void showMessage(String message) {
        messageLabel.setText(message == null ? "" : message);
    }

    @Override
    public String getMessage() {
        return messageLabel.getText();
    }

    /** 设置对话框服务（测试注入桩实现，避免弹出真实对话框）。 */
    public void setDialogService(DialogService dialogService) {
        this.dialogService = dialogService == null ? new SwingDialogService() : dialogService;
    }

    public DialogService getDialogService() {
        return dialogService;
    }

    /** 选择指定表格行（测试辅助；无效索引清空选择）。 */
    public void selectRoomRow(int viewRow) {
        if (viewRow >= 0 && viewRow < rows.size()) {
            roomTable.setRowSelectionInterval(viewRow, viewRow);
        } else {
            roomTable.clearSelection();
        }
        updateControls();
    }

    public List<RoomRow> getRoomRows() {
        return rows;
    }

    public int getTableRowCount() {
        return tableModel.getRowCount();
    }

    public Object getTableValueAt(int row, int column) {
        return tableModel.getValueAt(row, column);
    }

    public JTable getRoomTable() {
        return roomTable;
    }

    public JButton getCreateButton() {
        return createButton;
    }

    public JButton getJoinButton() {
        return joinButton;
    }

    public JButton getRefreshButton() {
        return refreshButton;
    }

    public JButton getLogoutButton() {
        return logoutButton;
    }

    public String getPlayerLabelText() {
        return playerLabel.getText();
    }

    public String getEmptyHintText() {
        return emptyLabel.getText();
    }

    public boolean isEmptyHintVisible() {
        return emptyLabel.isVisible();
    }

    public boolean isRequestPending() {
        return requestPending;
    }

    public boolean isRefreshTimerRunning() {
        return refreshTimer != null && refreshTimer.isRunning();
    }
}
