package bnb.client.ui;

import javax.swing.UIManager;
import javax.swing.plaf.FontUIResource;
import java.awt.Font;
import java.awt.Insets;

/**
 * 客户端 UI 字体统一初始化（C-03 ~ C-09 全体 Swing 界面）。
 *
 * <p>在创建任何 Swing 组件之前调用 {@link #install()}：在上一版整体 +1pt 的基础上，本版再统一放大
 * {@link #ADDITIONAL_DELTA}（+2pt），即相对 UIManager 初始默认字体累计 {@link #FONT_DELTA}（+3pt）；
 * 覆盖标签、按钮、输入框、表格、聊天区、列表、页签、菜单与对话框等，并同步放大按钮/输入框内边距，
 * 避免只改某一页字号。重复调用幂等（只执行一次）。{@link BoardRenderer}/{@link ResultPanel}/
 * {@link GameRulesPanel} 的自定义绘制字体已在各自绘制处同步再 +2；对局左下角玩家信息块为唯一例外，
 * 保持上一版字号与行距不变。
 */
public final class UiFonts {

    /** 上一版已完成的 UI 默认字体放大（pt）。 */
    public static final float PREVIOUS_FONT_DELTA = 1f;
    /** 本版在现有实际字号基础上再统一放大的字号（pt）。 */
    public static final float ADDITIONAL_DELTA = 2f;
    /** 相对 UIManager 初始默认字体的累计放大字号（pt，= 1 + 2）。 */
    public static final float FONT_DELTA = PREVIOUS_FONT_DELTA + ADDITIONAL_DELTA;

    /** 需要统一放大的 UIManager 字体键。 */
    private static final String[] FONT_KEYS = {
            "Label.font",
            "Button.font",
            "ToggleButton.font",
            "RadioButton.font",
            "CheckBox.font",
            "ComboBox.font",
            "List.font",
            "TextField.font",
            "FormattedTextField.font",
            "PasswordField.font",
            "TextArea.font",
            "TextPane.font",
            "EditorPane.font",
            "Table.font",
            "TableHeader.font",
            "TabbedPane.font",
            "Menu.font",
            "MenuItem.font",
            "CheckBoxMenuItem.font",
            "RadioButtonMenuItem.font",
            "PopupMenu.font",
            "Spinner.font",
            "ToolTip.font",
            "Tree.font",
            "OptionPane.messageFont",
            "OptionPane.buttonFont",
            "TitledBorder.font",
            "ProgressBar.font",
            "ToolBar.font",
            "InternalFrame.titleFont"
    };

    private static boolean installed = false;

    private UiFonts() {
    }

    /** 将 UIManager 默认 UI 字体统一放大 1pt，并调整按钮/输入框高度相关内边距（幂等）。 */
    public static synchronized void install() {
        if (installed) {
            return;
        }
        Font fallback = UIManager.getFont("Label.font");
        if (fallback == null) {
            fallback = new Font(Font.DIALOG, Font.PLAIN, 12);
        }
        for (String key : FONT_KEYS) {
            Font base = UIManager.getFont(key);
            if (base == null) {
                base = fallback;
            }
            UIManager.put(key, enlarge(base));
        }
        // 字号再 +2 后适当增加按钮与输入框内边距，保证按钮高度与输入框高度不被裁切
        UIManager.put("Button.margin", new Insets(7, 16, 7, 16));
        UIManager.put("ToggleButton.margin", new Insets(7, 16, 7, 16));
        UIManager.put("TextField.margin", new Insets(6, 8, 6, 8));
        UIManager.put("PasswordField.margin", new Insets(6, 8, 6, 8));
        installed = true;
    }

    /** 返回是否已完成字体初始化（测试观测）。 */
    public static synchronized boolean isInstalled() {
        return installed;
    }

    /**
     * 将字体按 {@link #FONT_DELTA} 放大并返回新的 UI 资源字体。
     *
     * @param base 基础字体
     * @return 放大后的字体
     */
    public static Font enlarge(Font base) {
        Font enlarged = base.deriveFont(base.getSize2D() + FONT_DELTA);
        return enlarged instanceof FontUIResource ? enlarged : new FontUIResource(enlarged);
    }
}
