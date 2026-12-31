package bnb.client.ui;

import bnb.client.net.ClientListener;
import bnb.client.net.GameClient;
import bnb.client.state.ClientGameState;
import bnb.client.state.InputState;
import bnb.client.state.RenderFrame;
import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * 客户端主窗口与界面切换框架（C-02 ~ C-05，接口约定 §8.2 / §8.4）。
 *
 * <p>JFrame + CardLayout 管理五个单例界面（LOGIN / LOBBY / ROOM / GAME / RESULT），启动显示 LOGIN：
 * LOGIN/LOBBY/ROOM/GAME/RESULT 均为正式界面
 * （{@link LoginPanel}/{@link LobbyPanel}/{@link RoomPanel}/{@link GamePanel}/{@link ResultPanel}）。
 * 本类实现 {@link ClientListener} 并统一负责全部状态迁移、消息分发、会话与房间数据维护；
 * 面板只通过本类获取会话/房间数据并回传用户操作，不自行注册监听器。
 *
 * <p>状态迁移（接口约定 §8.2）：
 * <ul>
 *   <li>{@code LOGIN_OK} → 保存 playerId / 昵称，切 LOBBY 并发送 {@code LIST_ROOMS}；</li>
 *   <li>{@code ROOM_JOINED} → 保存房间信息与 {@code idToName}，切 ROOM；</li>
 *   <li>{@code ROOM_UPDATE} → 更新 idToName/房间信息；ROOM 中自己不在成员列表则回 LOBBY 并请求列表；
 *       RESULT 中仅当已发送 {@code BACK_TO_ROOM} 且自己仍在成员列表才切 ROOM，否则停留 RESULT；GAME 中仅更新映射；</li>
 *   <li>{@code GAME_START} → 保存房间/对局信息，切 GAME 并 reset；</li>
 *   <li>{@code GAME_OVER} → 保存 reason/winner/stats，切 RESULT；</li>
 *   <li>{@code ROOM_LEFT} → 清空房间信息，切 LOBBY 并发送 {@code LIST_ROOMS}；</li>
 *   <li>{@code KICKED} / {@code onDisconnected} → 清理全部会话状态，切 LOGIN 并显示中文原因；</li>
 *   <li>{@code ROOM_LIST} → 分发给 LobbyPanel 刷新列表；{@code CHAT} → 分发给 RoomPanel 追加聊天；</li>
 *   <li>{@code ERROR} → 按当前界面与 req 分发给对应面板显示中文文案，411 在房间/对局/结算阶段统一回大厅并请求列表。</li>
 * </ul>
 * 不适用当前界面的消息忽略并记录日志；每次切入界面前调用该面板的 {@code reset()}；面板单例复用不重复创建。
 * 根容器顶部栏右侧为全页面可见的固定尺寸背景音开关按钮（不抢键盘焦点），由 {@link BackgroundMusicController}
 * 控制默认开启循环播放、最后 5 秒降低音量、对局结束恢复与窗口关闭停止释放。
 *
 * <p>为便于不依赖真实显示的状态机测试，提供 {@link #MainFrame(GameClient, boolean)} 等构造器：
 * {@code windowed=false} 时不创建 JFrame，仅创建 CardLayout 容器与面板。
 */
public class MainFrame implements ClientListener {

    /** 字号整体再 +2 并加入全局背景音按钮后主窗口最小尺寸（宽）。 */
    public static final int MIN_WINDOW_WIDTH = 920;
    /** 字号整体再 +2 并加入全局背景音按钮后主窗口最小尺寸（高）。 */
    public static final int MIN_WINDOW_HEIGHT = 700;
    /** 全局背景音按钮固定尺寸（所有页面一致）。 */
    public static final int MUSIC_BUTTON_WIDTH = 160;
    public static final int MUSIC_BUTTON_HEIGHT = 42;
    /** 背景音按钮文案。 */
    public static final String MUSIC_ON_TEXT = "关闭背景音";
    public static final String MUSIC_OFF_TEXT = "开启背景音";

    private static final Logger LOGGER = Logger.getLogger(MainFrame.class.getName());

    /** 五个界面标识（CardLayout 名称即枚举名）。 */
    public enum Screen {
        LOGIN, LOBBY, ROOM, GAME, RESULT
    }

    /**
     * 房间成员信息（由 ROOM_JOINED / ROOM_UPDATE 的 players 字段解析）。
     *
     * @param id    玩家编号
     * @param name  昵称
     * @param ready 是否已准备
     */
    public record RoomPlayer(int id, String name, boolean ready) {
    }

    /** 网络层客户端（发送与关闭）。 */
    private final GameClient gameClient;

    /** 顶层窗口（测试/headless 模式下为 null）。 */
    private final JFrame frame;

    /** 卡片容器与布局。 */
    private final JPanel cardPanel;
    private final CardLayout cardLayout;
    /** 根容器：顶部全局背景音按钮栏 + 中央页面卡片。 */
    private final JPanel rootPanel;
    private final JButton musicButton;

    /** 五个单例界面（按 Screen 索引）。 */
    private final Map<Screen, ClientPanel> panels = new EnumMap<>(Screen.class);

    private final LoginPanel loginPanel;
    private final LobbyPanel lobbyPanel;
    private final RoomPanel roomPanel;
    private final ClientGameState gameState;
    private final InputState inputState;
    private final GamePanel gamePanel;
    private final ResultPanel resultPanel;
    private final GameBeepController beepController;
    private final BackgroundMusicController musicController;

    /** 当前界面（启动前为 null）。 */
    private Screen currentScreen;

    /** 当前登录玩家编号（0 表示未登录）。 */
    private int playerId = 0;

    /** 当前登录玩家昵称（空串表示未登录/已清理）。 */
    private String playerName = "";

    /** 当前房间号（0 表示不在房间）。 */
    private int roomId = 0;

    /** 当前房间名。 */
    private String roomName = "";

    /** 当前房主编号。 */
    private int hostId = 0;

    /** 当前房间成员快照（按加入顺序）。 */
    private List<RoomPlayer> roomPlayers = List.of();

    /** playerId → 昵称映射（供游戏/结算界面显示昵称；离开房间/断线时清空）。 */
    private final Map<Integer, String> idToName = new LinkedHashMap<>();

    /** 最近一次 GAME_START 的倒计时/限时（毫秒）。 */
    private int countdownMs = GameConfig.COUNTDOWN_MS;
    private int limitMs = GameConfig.ROUND_TIME_LIMIT_MS;

    /** 最近一次 GAME_OVER 的结算数据。 */
    private String gameOverReason = "";
    private int winnerId = 0;
    private String stats = "";

    /** 本客户端是否已发送 BACK_TO_ROOM（用于 RESULT 收到 ROOM_UPDATE 时判断是否切回 ROOM）。 */
    private boolean backToRoomSent = false;

    /**
     * 创建带真实窗口的主界面（默认服务器地址/端口）。
     *
     * @param gameClient 网络层客户端（不能为 null）
     */
    public MainFrame(GameClient gameClient) {
        this(gameClient, GameConfig.DEFAULT_HOST, GameConfig.DEFAULT_PORT, true);
    }

    /**
     * 创建主界面（默认服务器地址/端口；可关闭真实窗口用于无显示测试）。
     *
     * @param gameClient 网络层客户端
     * @param windowed   true 创建 JFrame；false 仅创建 CardLayout 容器与面板
     */
    public MainFrame(GameClient gameClient, boolean windowed) {
        this(gameClient, GameConfig.DEFAULT_HOST, GameConfig.DEFAULT_PORT, windowed);
    }

    /**
     * 创建带真实窗口的主界面（启动参数传入默认服务器地址/端口填充登录界面）。
     *
     * @param gameClient 网络层客户端
     * @param defaultHost 登录界面默认 host
     * @param defaultPort 登录界面默认 port
     */
    public MainFrame(GameClient gameClient, String defaultHost, int defaultPort) {
        this(gameClient, defaultHost, defaultPort, true);
    }

    /**
     * 创建主界面。
     *
     * @param gameClient  网络层客户端（不能为 null）
     * @param defaultHost 登录界面默认 host
     * @param defaultPort 登录界面默认 port
     * @param windowed    true 创建 JFrame；false 仅创建 CardLayout 容器与面板（测试/headless 用）
     */
    public MainFrame(GameClient gameClient, String defaultHost, int defaultPort, boolean windowed) {
        this(gameClient, defaultHost, defaultPort, windowed, new SynthBeepSink());
    }

    /**
     * 创建主界面（可注入提示音播放器；测试注入记录桩避免打开真实音频设备）。
     *
     * @param gameClient  网络层客户端（不能为 null）
     * @param defaultHost 登录界面默认 host
     * @param defaultPort 登录界面默认 port
     * @param windowed    true 创建 JFrame；false 仅创建 CardLayout 容器与面板（测试/headless 用）
     * @param beepSink    最后 5 秒提示音播放器（null 时使用 {@link SynthBeepSink}）
     */
    public MainFrame(GameClient gameClient, String defaultHost, int defaultPort, boolean windowed,
                     BeepSink beepSink) {
        this(gameClient, defaultHost, defaultPort, windowed, beepSink, defaultBackgroundMusic(windowed));
    }

    /**
     * 创建主界面（可注入提示音与背景音乐播放器；测试注入记录桩/假播放器，不打开真实音频设备）。
     *
     * @param gameClient     网络层客户端（不能为 null）
     * @param defaultHost    登录界面默认 host
     * @param defaultPort    登录界面默认 port
     * @param windowed       true 创建 JFrame；false 仅创建容器与面板（测试/headless 用）
     * @param beepSink       最后 5 秒提示音播放器（null 时使用 {@link SynthBeepSink}）
     * @param backgroundMusic 背景音乐播放器（null 时使用 {@link NoopBackgroundMusic}）
     */
    public MainFrame(GameClient gameClient, String defaultHost, int defaultPort, boolean windowed,
                     BeepSink beepSink, BackgroundMusic backgroundMusic) {
        UiFonts.install();
        this.beepController = new GameBeepController(beepSink == null ? new SynthBeepSink() : beepSink);
        this.musicController = new BackgroundMusicController(
                backgroundMusic == null ? new NoopBackgroundMusic() : backgroundMusic);
        this.gameClient = Objects.requireNonNull(gameClient, "gameClient");
        this.cardLayout = new CardLayout();
        this.cardPanel = new JPanel(cardLayout);
        this.gameState = new ClientGameState();
        this.inputState = new InputState(gameState, gameClient::send, gameClient::isConnected);
        this.inputState.setActive(false);
        this.loginPanel = new LoginPanel(this,
                defaultHost == null || defaultHost.trim().isEmpty() ? GameConfig.DEFAULT_HOST : defaultHost,
                defaultPort >= 1 && defaultPort <= 65535 ? defaultPort : GameConfig.DEFAULT_PORT);
        this.lobbyPanel = new LobbyPanel(this);
        this.roomPanel = new RoomPanel(this);
        this.gamePanel = new GamePanel(gameState, inputState);
        this.gameState.setRepaintCallback(gamePanel::repaint);
        this.resultPanel = new ResultPanel(this);
        putPanel(Screen.LOGIN, loginPanel);
        putPanel(Screen.LOBBY, lobbyPanel);
        putPanel(Screen.ROOM, roomPanel);
        putPanel(Screen.GAME, gamePanel);
        putPanel(Screen.RESULT, resultPanel);

        // 全局背景音开关按钮：固定尺寸、不抢键盘焦点；置于所有页面之上（顶部栏右侧，不与页面内容/HUD 重叠）
        this.musicButton = new JButton();
        this.musicButton.setFocusable(false);
        this.musicButton.setRequestFocusEnabled(false);
        this.musicButton.setPreferredSize(new Dimension(MUSIC_BUTTON_WIDTH, MUSIC_BUTTON_HEIGHT));
        this.musicButton.setMargin(new Insets(6, 12, 6, 12));
        this.musicButton.addActionListener(e -> onMusicToggleClicked());
        this.rootPanel = new JPanel(new BorderLayout());
        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 4));
        topBar.add(musicButton);
        rootPanel.add(topBar, BorderLayout.NORTH);
        rootPanel.add(cardPanel, BorderLayout.CENTER);
        updateMusicButtonText();

        boolean createFrame = windowed && !GraphicsEnvironment.isHeadless();
        if (createFrame) {
            JFrame f = new JFrame("泡泡堂");
            f.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            f.setMinimumSize(new Dimension(MIN_WINDOW_WIDTH, MIN_WINDOW_HEIGHT));
            f.setSize(1100, 820);
            f.setLocationRelativeTo(null);
            f.setContentPane(rootPanel);
            f.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    shutdown();
                }
            });
            this.frame = f;
        } else {
            this.frame = null;
            if (windowed) {
                LOGGER.warning("当前环境不支持图形界面（headless），跳过创建窗口");
            }
        }
        switchTo(Screen.LOGIN);
        // 主窗口创建完成后立即开始循环播放背景音乐（默认开启，跨页面持续播放）
        musicController.start();
    }

    private static BackgroundMusic defaultBackgroundMusic(boolean windowed) {
        if (windowed && !GraphicsEnvironment.isHeadless()) {
            return new BackgroundMusicPlayer();
        }
        return new NoopBackgroundMusic();
    }

    private void onMusicToggleClicked() {
        musicController.toggle();
        updateMusicButtonText();
    }

    private void updateMusicButtonText() {
        musicButton.setText(musicController.isEnabled() ? MUSIC_ON_TEXT : MUSIC_OFF_TEXT);
    }

    private void putPanel(Screen screen, ClientPanel panel) {
        panels.put(screen, panel);
        cardPanel.add(panel, screen.name());
    }

    // ==================== 窗口与对外状态查询 ====================

    /** 显示主窗口（headless/测试模式无窗口时为空操作）。 */
    public void showWindow() {
        JFrame f = frame;
        if (f != null) {
            f.setVisible(true);
            f.toFront();
        }
    }

    /** 返回顶层窗口（测试/headless 模式为 null）。 */
    public JFrame getFrame() {
        return frame;
    }

    /**
     * 关闭窗口：停止界面定时器/等待状态，先通知网络层 {@code gameClient.close("WINDOW_CLOSED")}，再释放窗口资源。
     */
    public void shutdown() {
        gameState.stop();
        inputState.setActive(false);
        beepController.stop();
        musicController.stop();
        resultPanel.onLeave();
        roomPanel.onLeave();
        lobbyPanel.onLeave();
        loginPanel.cancelPending();
        gameClient.close("WINDOW_CLOSED");
        JFrame f = frame;
        if (f != null) {
            f.dispose();
        }
    }

    /** 当前界面。 */
    public Screen getCurrentScreen() {
        return currentScreen;
    }

    /** 当前登录玩家编号（未登录为 0）。 */
    public int getPlayerId() {
        return playerId;
    }

    /** 当前登录玩家昵称（未登录为空串）。 */
    public String getPlayerName() {
        return playerName;
    }

    /** 当前房间号（不在房间为 0）。 */
    public int getRoomId() {
        return roomId;
    }

    /** 当前房间名。 */
    public String getRoomName() {
        return roomName;
    }

    /** 当前房主编号（不在房间为 0）。 */
    public int getHostId() {
        return hostId;
    }

    /** 当前房间成员快照（不可变列表）。 */
    public List<RoomPlayer> getRoomPlayers() {
        return roomPlayers;
    }

    /** 当前 playerId → 昵称映射的不可变副本。 */
    public Map<Integer, String> getIdToName() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(idToName));
    }

    /** 最近一次 GAME_START 的倒计时毫秒。 */
    public int getCountdownMs() {
        return countdownMs;
    }

    /** 最近一次 GAME_START 的回合限时毫秒。 */
    public int getLimitMs() {
        return limitMs;
    }

    /** 最近一次 GAME_OVER 的结束原因（无则空串）。 */
    public String getGameOverReason() {
        return gameOverReason;
    }

    /** 最近一次 GAME_OVER 的胜者编号（无则 0）。 */
    public int getWinnerId() {
        return winnerId;
    }

    /** 最近一次 GAME_OVER 的 stats 字段（无则空串）。 */
    public String getStats() {
        return stats;
    }

    /** 本客户端是否已发送 {@code BACK_TO_ROOM}。 */
    public boolean hasSentBackToRoom() {
        return backToRoomSent;
    }

    /** 指定界面的单例面板（测试观测 reset 次数/提示文本用）。 */
    public ClientPanel getPanel(Screen screen) {
        return panels.get(screen);
    }

    public LoginPanel getLoginPanel() {
        return loginPanel;
    }

    public LobbyPanel getLobbyPanel() {
        return lobbyPanel;
    }

    public RoomPanel getRoomPanel() {
        return roomPanel;
    }

    public GamePanel getGamePanel() {
        return gamePanel;
    }

    public ResultPanel getResultPanel() {
        return resultPanel;
    }

    public ClientGameState getGameState() {
        return gameState;
    }

    public InputState getInputState() {
        return inputState;
    }

    /** 返回最后 5 秒提示音控制器（测试观测）。 */
    public GameBeepController getBeepController() {
        return beepController;
    }

    /** 返回全局背景音开关按钮（所有页面可见，固定尺寸、不可获得键盘焦点）。 */
    public JButton getMusicButton() {
        return musicButton;
    }

    /** 返回背景音乐控制器（测试观测）。 */
    public BackgroundMusicController getMusicController() {
        return musicController;
    }

    /** 返回包含顶部背景音按钮栏与页面卡片的根容器（测试观测）。 */
    public JPanel getRootPanel() {
        return rootPanel;
    }

    /** 网络层当前是否已连接（供 LoginPanel 判断是否直接发送 LOGIN）。 */
    public boolean isConnected() {
        return gameClient.isConnected();
    }

    /**
     * 记录本地输入的昵称（登录前由界面/测试设置；收到 LOGIN_OK 后作为当前昵称保存）。
     *
     * @param nickname 昵称（null 视为空串）
     */
    public void setNickname(String nickname) {
        this.playerName = nickname == null ? "" : nickname.trim();
    }

    /**
     * 在 LOGIN 界面显示提示文本（如连接失败原因）；若当前不在 LOGIN 先切回 LOGIN。
     *
     * @param message 提示文本
     */
    public void showLoginMessage(String message) {
        if (currentScreen != Screen.LOGIN) {
            switchTo(Screen.LOGIN);
        }
        // 连接失败（如启动自动连接失败）后恢复按钮与输入控件并显示可读原因
        loginPanel.cancelPending();
        loginPanel.showMessage(message);
    }

    // ==================== 面板操作回调（由面板调用，转交网络层） ====================

    /**
     * 登录提交（LoginPanel 调用）：若尚未连接则在后台线程 connect（不阻塞 EDT），
     * 连接成功后发送 {@code LOGIN|<昵称>}；连接失败经 EDT 回调 LoginPanel。
     *
     * @param host      服务器地址
     * @param port      端口
     * @param nickname  已 trim 的昵称
     * @param attemptId LoginPanel 的登录尝试序号（用于丢弃超时/取消后的迟到回调）
     */
    public void requestLogin(String host, int port, String nickname, int attemptId) {
        this.playerName = nickname == null ? "" : nickname.trim();
        final String targetHost = host == null ? "" : host.trim();
        final int targetPort = port;
        final String finalName = this.playerName;

        // 已连接且目标地址一致：直接发送 LOGIN，不再 connect（避免“客户端已连接”异常）
        if (gameClient.isConnectedTo(targetHost, targetPort)) {
            gameClient.send(new Message(MessageType.LOGIN, finalName));
            return;
        }
        // 已连接但地址已变更：先关闭旧连接，再在后台线程连接新地址
        if (gameClient.isConnected()) {
            gameClient.close("RECONNECT");
        }

        Thread connector = new Thread(
                () -> connectAndLogin(targetHost, targetPort, finalName, attemptId),
                "client-login-connect");
        connector.setDaemon(true);
        connector.start();
    }

    /** 后台连接并在连接成功后发送 LOGIN（连接失败经 EDT 回调 LoginPanel 恢复控件）。 */
    private void connectAndLogin(String host, int port, String nickname, int attemptId) {
        try {
            if (!loginPanel.isAttemptActive(attemptId)) {
                LOGGER.info("登录尝试已取消/超时，不再发起连接");
                return;
            }
            try {
                gameClient.connect(host, port);
            } catch (IllegalStateException alreadyConnected) {
                // 启动自动连接等并发连接已先完成：地址一致则直接复用，否则关闭旧连接重连目标地址
                if (!gameClient.isConnectedTo(host, port)) {
                    gameClient.close("RECONNECT");
                    gameClient.connect(host, port);
                }
            }
            if (!loginPanel.isAttemptActive(attemptId)) {
                LOGGER.info("登录尝试已取消/超时，不再发送 LOGIN");
                return;
            }
            gameClient.send(new Message(MessageType.LOGIN, nickname));
        } catch (IOException e) {
            String message = e.getMessage() == null || e.getMessage().isEmpty()
                    ? "无法连接服务器" : e.getMessage();
            LOGGER.warning(() -> "连接服务器失败：" + message);
            SwingUtilities.invokeLater(() -> loginPanel.onConnectFailed(attemptId, message));
        } catch (RuntimeException e) {
            LOGGER.warning(() -> "连接服务器异常：" + e);
            String message = e.getMessage() == null || e.getMessage().isEmpty()
                    ? "无法连接服务器" : e.getMessage();
            SwingUtilities.invokeLater(() -> loginPanel.onConnectFailed(attemptId, message));
        }
    }

    /** 发送 LIST_ROOMS（LobbyPanel 定时刷新 / 进入大厅 / 错误后刷新）。 */
    public void sendListRooms() {
        gameClient.send(new Message(MessageType.LIST_ROOMS));
    }

    /** 发送 CREATE_ROOM|<房间名>（LobbyPanel 创建房间）。 */
    public void sendCreateRoom(String roomName) {
        gameClient.send(new Message(MessageType.CREATE_ROOM, roomName));
    }

    /** 发送 JOIN|<roomId>（LobbyPanel 加入房间）。 */
    public void sendJoinRoom(int roomId) {
        gameClient.send(new Message(MessageType.JOIN, String.valueOf(roomId)));
    }

    /** 发送 READY|1/0（RoomPanel 非房主准备切换）。 */
    public void sendReady(boolean ready) {
        gameClient.send(new Message(MessageType.READY, ready ? "1" : "0"));
    }

    /** 发送 START_GAME（RoomPanel 房主开始）。 */
    public void sendStartGame() {
        gameClient.send(new Message(MessageType.START_GAME));
    }

    /** 发送 LEAVE_ROOM（RoomPanel 离开房间）。 */
    public void sendLeaveRoom() {
        gameClient.send(new Message(MessageType.LEAVE_ROOM));
    }

    /** 发送 CHAT|<文本>（RoomPanel 聊天）。 */
    public void sendChat(String text) {
        gameClient.send(new Message(MessageType.CHAT, text));
    }

    /**
     * 在 RESULT 界面发送 {@code BACK_TO_ROOM} 并记录已发送标志（C-09 结算界面调用；非 RESULT 忽略）。
     */
    public void sendBackToRoom() {
        if (currentScreen != Screen.RESULT) {
            LOGGER.warning(() -> "当前界面非 RESULT，忽略 BACK_TO_ROOM（screen=" + currentScreen + "）");
            return;
        }
        backToRoomSent = true;
        gameClient.send(new Message(MessageType.BACK_TO_ROOM));
    }

    /**
     * 退出登录（LobbyPanel 调用）：关闭连接并统一清理全部会话状态、回到 LOGIN（保留登录输入）。
     */
    public void logout() {
        clearAllSessionState();
        if (currentScreen != Screen.LOGIN) {
            switchTo(Screen.LOGIN);
        } else {
            loginPanel.reset();
        }
        gameClient.close("LOGOUT");
    }

    // ==================== ClientListener（均在 EDT 回调） ====================

    @Override
    public void onConnected() {
        LOGGER.info("已连接服务器");
    }

    @Override
    public void onMessage(Message msg) {
        if (msg == null) {
            return;
        }
        switch (msg.getType()) {
            case LOGIN_OK -> handleLoginOk(msg);
            case ROOM_LIST -> handleRoomList(msg);
            case ROOM_JOINED -> handleRoomJoined(msg);
            case ROOM_UPDATE -> handleRoomUpdate(msg);
            case GAME_START -> handleGameStart(msg);
            case STATE -> handleState(msg);
            case GAME_OVER -> handleGameOver(msg);
            case ROOM_LEFT -> handleRoomLeft(msg);
            case CHAT -> handleChat(msg);
            case KICKED -> {
                String reason = field(msg, 0);
                handleDisconnected(reason == null ? "" : reason);
            }
            case ERROR -> handleError(msg);
            default -> LOGGER.fine(() -> "当前界面（" + currentScreen + "）忽略不适用消息：" + msg.getType());
        }
    }

    @Override
    public void onDisconnected(String reason) {
        handleDisconnected(reason);
    }

    // ==================== 消息处理 ====================

    private void handleLoginOk(Message msg) {
        if (currentScreen != Screen.LOGIN || playerId != 0) {
            LOGGER.warning("忽略不适用/重复的 LOGIN_OK（screen=" + currentScreen + "）");
            return;
        }
        Integer id = parseInt(field(msg, 0));
        if (id == null || id <= 0) {
            LOGGER.warning("忽略字段非法的 LOGIN_OK");
            return;
        }
        playerId = id;
        loginPanel.onLoginSuccess();
        switchTo(Screen.LOBBY);
        sendListRooms();
    }

    private void handleRoomList(Message msg) {
        if (currentScreen != Screen.LOBBY || playerId == 0) {
            LOGGER.fine("忽略不适用/重复的 ROOM_LIST（screen=" + currentScreen + "）");
            return;
        }
        lobbyPanel.onRoomList(field(msg, 0));
    }

    private void handleRoomJoined(Message msg) {
        if (currentScreen != Screen.LOBBY || playerId == 0) {
            LOGGER.warning("忽略不适用/重复的 ROOM_JOINED（screen=" + currentScreen + "）");
            return;
        }
        Integer rid = parseInt(field(msg, 0));
        String name = field(msg, 1);
        Integer hid = parseInt(field(msg, 2));
        String playersRaw = field(msg, 3);
        if (rid == null || name == null || hid == null || playersRaw == null) {
            LOGGER.warning("忽略字段缺失/非法的 ROOM_JOINED");
            return;
        }
        List<RoomPlayer> parsed = parsePlayers(playersRaw);
        idToName.clear();
        applyRoomInfo(rid, name, hid, parsed);
        backToRoomSent = false;
        switchTo(Screen.ROOM);
    }

    private void handleRoomUpdate(Message msg) {
        if (playerId == 0 || (currentScreen != Screen.ROOM
                && currentScreen != Screen.GAME && currentScreen != Screen.RESULT)) {
            LOGGER.warning("忽略不适用/重复的 ROOM_UPDATE（screen=" + currentScreen + "）");
            return;
        }
        Integer rid = parseInt(field(msg, 0));
        String name = field(msg, 1);
        Integer hid = parseInt(field(msg, 2));
        String playersRaw = field(msg, 3);
        if (rid == null || name == null || hid == null || playersRaw == null) {
            LOGGER.warning("忽略字段缺失/非法的 ROOM_UPDATE");
            return;
        }
        List<RoomPlayer> parsed = parsePlayers(playersRaw);
        // 先更新 idToName / 房间信息
        applyRoomInfo(rid, name, hid, parsed);
        boolean selfInRoom = containsPlayer(parsed, playerId);

        if (currentScreen == Screen.ROOM) {
            if (!selfInRoom) {
                // ROOM 中自己不在成员列表：清空房间状态，回大厅并请求列表
                clearRoomState();
                switchTo(Screen.LOBBY);
                sendListRooms();
            } else {
                roomPanel.updateRoom(roomId, roomName, hostId, roomPlayers, playerId);
            }
        } else if (currentScreen == Screen.RESULT) {
            // RESULT：仅当已发送 BACK_TO_ROOM 且自己仍在成员列表中才切回 ROOM
            if (backToRoomSent && selfInRoom) {
                backToRoomSent = false;
                switchTo(Screen.ROOM);
            }
        } else if (currentScreen == Screen.GAME) {
            // GAME：更新 idToName / 房间信息，并让状态/面板刷新昵称（保持当前画面）
            gameState.setIdToName(idToName);
            gamePanel.repaint();
        }
    }

    private void handleState(Message msg) {
        if (playerId == 0 || currentScreen != Screen.GAME) {
            LOGGER.fine(() -> "当前界面（" + currentScreen + "）忽略不适用消息：STATE");
            return;
        }
        gameState.onMessage(msg);
        inputState.onSnapshot();
        // 提示音判断与绘制分离：只根据最新快照的显示秒数变化触发（同一秒去重由控制器负责）
        RenderFrame latest = gameState.getLatestSnapshot();
        beepController.onFrame(latest);
        // 最后 5 秒（显示秒数 5~1、仅 PLAYING）降低背景音乐音量，不停止
        musicController.setDucked(BoardRenderer.hudTimeStage(latest) == BoardRenderer.HudTimeStage.FINAL_FIVE);
    }

    private void handleGameStart(Message msg) {
        if (playerId == 0 || currentScreen != Screen.ROOM) {
            LOGGER.warning("忽略不适用/重复的 GAME_START（screen=" + currentScreen + "）");
            return;
        }
        Integer countdown = parseInt(field(msg, 0));
        Integer limit = parseInt(field(msg, 1));
        if (countdown == null || limit == null) {
            LOGGER.warning("忽略字段缺失/非法的 GAME_START");
            return;
        }
        countdownMs = countdown;
        limitMs = limit;
        backToRoomSent = false;
        gameState.setSelfId(playerId);
        gameState.setIdToName(idToName);
        gameState.onMessage(msg); // GAME_START：清零全部缓冲/特效/日志/计时状态并停表
        beepController.resetForGame();
        musicController.setDucked(false);
        switchTo(Screen.GAME);
        inputState.reset();
        inputState.setActive(true);
        gameState.start();
        gamePanel.requestGameFocus();
    }

    private void handleGameOver(Message msg) {
        if (playerId == 0 || currentScreen != Screen.GAME) {
            LOGGER.warning("忽略不适用/重复的 GAME_OVER（screen=" + currentScreen + "）");
            return;
        }
        String reason = field(msg, 0);
        Integer winner = parseInt(field(msg, 1));
        String newStats = field(msg, 2);
        if (reason == null || winner == null || newStats == null) {
            LOGGER.warning("忽略字段缺失/非法的 GAME_OVER");
            return;
        }
        gameOverReason = reason;
        winnerId = winner;
        stats = newStats;
        backToRoomSent = false;
        gameState.onMessage(msg); // GAME_OVER：先停止渲染 Timer 并保留最后状态
        inputState.setActive(false);
        beepController.stop();
        musicController.setDucked(false);
        // 将结果数据与当前 playerId/idToName 一并交给 ResultPanel，再切到 RESULT
        resultPanel.setResult(gameOverReason, winnerId, stats, playerId, idToName);
        switchTo(Screen.RESULT);
    }

    private void handleRoomLeft(Message msg) {
        if (playerId == 0 || (currentScreen != Screen.ROOM
                && currentScreen != Screen.GAME && currentScreen != Screen.RESULT)) {
            LOGGER.warning("忽略不适用/重复的 ROOM_LEFT（screen=" + currentScreen + "）");
            return;
        }
        clearRoomState();
        gameOverReason = "";
        winnerId = 0;
        stats = "";
        switchTo(Screen.LOBBY);
        sendListRooms();
    }

    private void handleChat(Message msg) {
        if (currentScreen != Screen.ROOM || playerId == 0) {
            LOGGER.fine("忽略不适用/重复的 CHAT（screen=" + currentScreen + "）");
            return;
        }
        Integer from = parseInt(field(msg, 0));
        String name = field(msg, 1);
        String text = field(msg, 2);
        if (from == null || name == null || text == null) {
            LOGGER.warning("忽略字段缺失/非法的 CHAT");
            return;
        }
        roomPanel.appendChat(from, name, text);
    }

    private void handleError(Message msg) {
        Integer code = parseInt(field(msg, 0));
        String req = field(msg, 1);
        String text = code == null ? "服务器返回错误" : describeErrorCode(code);
        LOGGER.warning(() -> "收到 ERROR：" + msg.encode().trim());

        if (currentScreen == Screen.LOGIN) {
            if ("LOGIN".equals(req)) {
                if (code == null) {
                    loginPanel.cancelPending();
                    loginPanel.showMessage(text);
                } else {
                    loginPanel.onLoginError(code);
                }
            } else {
                loginPanel.showMessage(text);
            }
            return;
        }
        // RESULT 中收到 417 BACK_TO_ROOM：视为服务端返回超时已重置，切回 ROOM 且不弹错误提示
        if (currentScreen == Screen.RESULT && code != null && code == 417 && "BACK_TO_ROOM".equals(req)) {
            resultPanel.stopCountdown();
            backToRoomSent = false;
            resetLocalRoomReadyFlags();
            switchTo(Screen.ROOM);
            return;
        }
        // ERROR 411：MainFrame 统一回大厅并请求列表（房间不存在/已解散）
        if (code != null && code == 411
                && (currentScreen == Screen.ROOM || currentScreen == Screen.GAME || currentScreen == Screen.RESULT)) {
            clearRoomState();
            gameOverReason = "";
            winnerId = 0;
            stats = "";
            switchTo(Screen.LOBBY);
            lobbyPanel.showMessage(describeErrorCode(411));
            sendListRooms();
            return;
        }
        if (currentScreen == Screen.LOBBY) {
            if ("JOIN".equals(req) || "CREATE_ROOM".equals(req)) {
                lobbyPanel.onRequestError(code == null ? -1 : code);
                sendListRooms();
            } else {
                lobbyPanel.showMessage(text);
            }
            return;
        }
        if (currentScreen == Screen.ROOM) {
            if ("READY".equals(req) || "START_GAME".equals(req)
                    || "CHAT".equals(req) || "LEAVE_ROOM".equals(req)) {
                roomPanel.onServerError(code == null ? -1 : code, req);
            } else {
                roomPanel.showMessage(text);
            }
            return;
        }
        if (currentScreen == Screen.RESULT) {
            resultPanel.onServerError(code == null ? -1 : code, req);
            return;
        }
        ClientPanel panel = currentScreen == null ? null : panels.get(currentScreen);
        if (panel != null) {
            panel.showMessage(text);
        }
    }

    private void handleDisconnected(String rawReason) {
        String reason = rawReason == null ? "" : rawReason;
        if ("RECONNECT".equals(reason)) {
            // 地址变更主动关闭旧连接引发的回调：忽略，不影响新的连接/登录等待状态
            LOGGER.fine("忽略地址变更重连关闭旧连接的断开回调");
            return;
        }
        boolean isLogout = "LOGOUT".equals(reason);
        clearAllSessionState();
        if (currentScreen != Screen.LOGIN) {
            switchTo(Screen.LOGIN);
        } else {
            loginPanel.cancelPending();
        }
        if (isLogout) {
            return;
        }
        loginPanel.cancelPending();
        loginPanel.showMessage(describeDisconnectReason(reason));
        LOGGER.info(() -> "连接断开（reason=" + reason + "），已回到登录界面");
    }

    // ==================== 内部辅助 ====================

    /** 切入指定界面：离开旧界面时停止其定时器，先调用目标面板的 reset()，再显示该卡片并填充数据。 */
    private void switchTo(Screen screen) {
        if (currentScreen == Screen.GAME && screen != Screen.GAME) {
            gameState.stop();
            inputState.setActive(false);
            beepController.stop();
            musicController.setDucked(false);
        }
        if (currentScreen == Screen.ROOM && screen != Screen.ROOM) {
            roomPanel.onLeave();
        }
        if (currentScreen == Screen.RESULT && screen != Screen.RESULT) {
            resultPanel.onLeave();
        }
        if (currentScreen == Screen.LOBBY && screen != Screen.LOBBY) {
            lobbyPanel.onLeave();
        }
        if (currentScreen == Screen.LOGIN && screen != Screen.LOGIN) {
            loginPanel.onLeave();
        }
        ClientPanel panel = panels.get(screen);
        panel.reset();
        cardLayout.show(cardPanel, screen.name());
        currentScreen = screen;
        if (screen == Screen.LOBBY) {
            lobbyPanel.updatePlayer(playerId, playerName);
            lobbyPanel.onEnter();
        } else if (screen == Screen.ROOM) {
            roomPanel.updateRoom(roomId, roomName, hostId, roomPlayers, playerId);
        } else if (screen == Screen.RESULT) {
            resultPanel.onEnter();
        }
    }

    /** 服务端已重置回 WAITING 时本地同步：所有成员 ready=false（房主/昵称保持）。 */
    private void resetLocalRoomReadyFlags() {
        List<RoomPlayer> reset = new ArrayList<>(roomPlayers.size());
        for (RoomPlayer p : roomPlayers) {
            reset.add(new RoomPlayer(p.id(), p.name(), false));
        }
        roomPlayers = List.copyOf(reset);
    }

    /** 应用房间信息并更新 idToName（ROOM_UPDATE 累加更新昵称映射，保留历史昵称供结算展示）。 */
    private void applyRoomInfo(int rid, String name, int hid, List<RoomPlayer> parsed) {
        this.roomId = rid;
        this.roomName = name;
        this.hostId = hid;
        this.roomPlayers = List.copyOf(parsed);
        for (RoomPlayer p : parsed) {
            idToName.put(p.id(), p.name());
        }
        gameState.setIdToName(idToName);
    }

    /** 清空当前房间相关状态。 */
    private void clearRoomState() {
        roomPanel.onRoomLeft();
        roomId = 0;
        roomName = "";
        hostId = 0;
        roomPlayers = List.of();
        idToName.clear();
        backToRoomSent = false;
        gameState.setIdToName(idToName);
    }

    /** 清空全部会话状态（断线/KICKED/退出登录回登录界面时调用）。 */
    private void clearAllSessionState() {
        beepController.stop();
        playerId = 0;
        playerName = "";
        clearRoomState();
        countdownMs = GameConfig.COUNTDOWN_MS;
        limitMs = GameConfig.ROUND_TIME_LIMIT_MS;
        gameOverReason = "";
        winnerId = 0;
        stats = "";
    }

    private static List<RoomPlayer> parsePlayers(String raw) {
        List<RoomPlayer> result = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String item : raw.split(";")) {
            if (item.isEmpty()) {
                continue;
            }
            String[] parts = item.split(":", -1);
            if (parts.length < 3) {
                LOGGER.warning(() -> "忽略格式非法的 players 项：" + item);
                continue;
            }
            Integer id = parseInt(parts[0]);
            if (id == null || id <= 0) {
                LOGGER.warning(() -> "忽略非法 playerId 的 players 项：" + item);
                continue;
            }
            boolean ready = "1".equals(parts[2]);
            result.add(new RoomPlayer(id, parts[1], ready));
        }
        return result;
    }

    private static boolean containsPlayer(List<RoomPlayer> players, int id) {
        for (RoomPlayer p : players) {
            if (p.id() == id) {
                return true;
            }
        }
        return false;
    }

    private static String field(Message msg, int index) {
        if (msg == null || index < 0 || index >= msg.getFieldCount()) {
            return null;
        }
        return msg.getField(index);
    }

    private static Integer parseInt(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 断线/KICKED 原因到中文提示的映射（接口约定 §10 与 C-02 边界）。
     *
     * @param reason 断开原因（可为 null/空串）
     * @return 可展示的中文原因
     */
    public static String describeDisconnectReason(String reason) {
        if (reason == null) {
            return "连接已断开";
        }
        return switch (reason) {
            case "PROTOCOL_ERROR" -> "通信异常，连接已断开";
            case "HEARTBEAT_TIMEOUT" -> "连接超时，请检查网络";
            case "SERVER_SHUTDOWN" -> "服务器已关闭";
            case "SERVER_CLOSED" -> "连接已断开";
            case "TIMEOUT" -> "连接超时，请检查网络";
            case "WINDOW_CLOSED" -> "已断开连接";
            case "CONNECTION_ERROR" -> "连接异常，已断开";
            case "LOGOUT" -> "已退出登录";
            case "RECONNECT" -> "正在重新连接";
            default -> reason.isEmpty() ? "连接已断开" : "连接已断开（" + reason + "）";
        };
    }

    /**
     * 错误码到中文文案的映射（接口约定 §10；未知错误码显示“未知错误（code）”）。
     *
     * @param code 错误码
     * @return 中文提示
     */
    public static String describeErrorCode(int code) {
        return switch (code) {
            case 400 -> "请求格式错误";
            case 401 -> "请先登录";
            case 402 -> "昵称不合法：1–12 位中文、字母、数字或下划线";
            case 403 -> "昵称已被占用，请更换";
            case 404 -> "你已登录";
            case 405 -> "消息内容不合法或超过 100 字";
            case 410 -> "你已在房间中";
            case 411 -> "房间不存在或已解散";
            case 412 -> "房间已满（最多 4 人）";
            case 413 -> "房间正在游戏中，暂时无法加入";
            case 414 -> "你不在任何房间中";
            case 415 -> "只有房主可以开始游戏";
            case 416 -> "无法开始：至少 2 人且所有其他玩家都已准备";
            case 417 -> "当前状态无法执行该操作";
            case 500 -> "服务器内部错误，请稍后重试";
            default -> "未知错误（" + code + "）";
        };
    }
}
