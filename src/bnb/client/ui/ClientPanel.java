package bnb.client.ui;

import javax.swing.JPanel;
import java.awt.LayoutManager;

/**
 * 客户端界面面板公共基类（C-02 ~ C-05）。
 *
 * <p>所有业务面板（登录/大厅/房间）与占位面板（游戏/结算）继承本类，统一提供
 * {@link #reset()}（每次切入界面前由 {@link MainFrame} 调用）、固定提示区
 * {@link #showMessage(String)}/{@link #getMessage()} 以及 reset 计数（测试观测）。
 * 面板只通过 {@link MainFrame} 获取会话/房间数据并回传用户操作，不自行注册网络监听器。
 */
public abstract class ClientPanel extends JPanel {

    /** reset() 被调用次数（测试观测界面切换是否调用了 reset）。 */
    private int resetCount = 0;

    protected ClientPanel() {
        super();
    }

    protected ClientPanel(LayoutManager layout) {
        super(layout);
    }

    /**
     * 切入该界面前调用：清理界面瞬时状态（各子类覆写时须先调用 {@code super.reset()} 递增计数）。
     */
    public void reset() {
        resetCount++;
    }

    /** 返回 reset() 被调用次数（测试观测）。 */
    public int getResetCount() {
        return resetCount;
    }

    /** 在面板固定提示区显示文本（默认空实现，子类覆写）。 */
    public void showMessage(String message) {
    }

    /** 返回当前固定提示区文本（默认空串，子类覆写）。 */
    public String getMessage() {
        return "";
    }
}
