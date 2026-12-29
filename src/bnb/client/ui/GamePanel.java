package bnb.client.ui;

import bnb.client.state.ClientGameState;
import bnb.client.state.Effect;
import bnb.client.state.InputState;
import bnb.client.state.RenderFrame;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

/**
 * 游戏界面面板（C-06 / C-07）。
 *
 * <p>只读 {@link ClientGameState} 的渲染帧、特效与日志并通过 {@link BoardRenderer} 绘制；
 * 键盘事件交给 {@link InputState} 处理；不修改对局状态、不访问网络。
 * 面板可聚焦，失去焦点时调用 {@link InputState#releaseAll()} 清空按键状态并补发松开。
 * 由 {@link ClientGameState} 的渲染 Timer 驱动 repaint。
 */
public class GamePanel extends ClientPanel {

    private final ClientGameState state;
    private final InputState inputState;
    private final BoardRenderer renderer = new BoardRenderer();

    /**
     * 创建游戏面板。
     *
     * @param state      客户端对局状态（只读）
     * @param inputState 输入状态机（接收键盘事件）
     */
    public GamePanel(ClientGameState state, InputState inputState) {
        super(null);
        this.state = state;
        this.inputState = inputState;
        setFocusable(true);
        setPreferredSize(new Dimension(800, 600));
        setBackground(new java.awt.Color(26, 34, 48));

        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                inputState.keyPressed(e.getKeyCode());
            }

            @Override
            public void keyReleased(KeyEvent e) {
                inputState.keyReleased(e.getKeyCode());
            }
        });
        addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                inputState.releaseAll();
            }
        });
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
            }
        });
    }

    /** 请求游戏面板获得键盘焦点（MainFrame 进入 GAME 时调用）。 */
    public void requestGameFocus() {
        requestFocusInWindow();
    }

    /** 进入游戏/重置：仅刷新显示计数与重绘（对局数据由 ClientGameState.reset() 清理）。 */
    @Override
    public void reset() {
        super.reset();
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (!(g instanceof Graphics2D)) {
            return;
        }
        long now = state.nowMs();
        RenderFrame frame = state.sample(now);
        List<Effect> effects = state.getEffects(now);
        List<ClientGameState.EventLog> logs = state.getLogs(now);
        renderer.paint((Graphics2D) g, state, frame, effects, logs, getWidth(), getHeight(), now);
    }

    /** 返回内部绘制器（测试/观测）。 */
    public BoardRenderer getRenderer() {
        return renderer;
    }

    /** 返回只读对局状态引用。 */
    public ClientGameState getState() {
        return state;
    }

    /** 返回输入状态机引用。 */
    public InputState getInputState() {
        return inputState;
    }
}
