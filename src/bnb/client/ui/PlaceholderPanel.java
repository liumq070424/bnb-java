package bnb.client.ui;

import javax.swing.JLabel;
import javax.swing.SwingConstants;
import java.awt.BorderLayout;

/**
 * 最小占位面板：GAME / RESULT 界面在 C-06 ~ C-09 完成前作为可 reset 的占位界面。
 *
 * <p>提供 {@link #reset()}（每次切入界面前调用，清空提示并计数）与 {@link #showMessage(String)}
 * （状态/错误提示区），不包含游戏/结算界面的完整逻辑。
 */
public class PlaceholderPanel extends ClientPanel {

    /** 界面标识名称（即 {@link MainFrame.Screen} 枚举名）。 */
    private final String title;

    /** 提示文本标签。 */
    private final JLabel messageLabel = new JLabel("", SwingConstants.CENTER);

    /**
     * 创建占位面板。
     *
     * @param title 面板标题/界面名
     */
    public PlaceholderPanel(String title) {
        super(new BorderLayout());
        this.title = title;
        JLabel titleLabel = new JLabel(title, SwingConstants.CENTER);
        add(titleLabel, BorderLayout.CENTER);
        add(messageLabel, BorderLayout.SOUTH);
    }

    /** 返回面板标题。 */
    public String getTitle() {
        return title;
    }

    @Override
    public void reset() {
        super.reset();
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
}
