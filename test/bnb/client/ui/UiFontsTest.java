package bnb.client.ui;

import javax.swing.JButton;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Font;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 客户端 UI 字号统一初始化（{@link UiFonts}）测试：在上一版 +1pt 基础上本版再统一 +2pt（累计 +3pt）、
 * 按钮/输入框内边距设置、幂等性，以及各界面组件实际采用放大后的字体与调整后的行高/最小窗口尺寸。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.UiFontsTest}。
 */
public final class UiFontsTest {

    private static int passed = 0;
    private static int failed = 0;

    private static final String[] KEYS = {
            "Label.font", "Button.font", "TextField.font", "PasswordField.font",
            "TextArea.font", "TextPane.font", "EditorPane.font", "Table.font",
            "TableHeader.font", "List.font", "ComboBox.font", "CheckBox.font",
            "RadioButton.font", "ToggleButton.font", "OptionPane.messageFont",
            "OptionPane.buttonFont", "Menu.font", "MenuItem.font", "ToolTip.font", "TabbedPane.font"
    };

    private UiFontsTest() {
    }

    public static void main(String[] args) {
        try {
            testInstallEnlargesAllUiFontsByOneAndIsIdempotent();
            testPanelsUseEnlargedFontsAndLayout();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] UiFontsTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("UiFontsTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testInstallEnlargesAllUiFontsByOneAndIsIdempotent() throws Exception {
        List<Float> before = new ArrayList<>();
        float[] fallbackSize = new float[1];
        edtRun(() -> {
            Font fallback = UIManager.getFont("Label.font");
            fallbackSize[0] = fallback == null ? 12f : fallback.getSize2D();
            for (String key : KEYS) {
                Font f = UIManager.getFont(key);
                // 部分键（如 OptionPane.*）在首次读取前未注册，UiFonts 使用 Label 字体兜底
                before.add(f == null ? fallbackSize[0] : f.getSize2D());
            }
        });
        edtRun(UiFonts::install);
        check("install 后 isInstalled=true", UiFonts.isInstalled(), "");
        check("上一版字号放大 +1pt", UiFonts.PREVIOUS_FONT_DELTA == 1f, "");
        check("本版再放大 +2pt", UiFonts.ADDITIONAL_DELTA == 2f, "");
        check("累计字号放大 +3pt", UiFonts.FONT_DELTA == 3f, "");
        edtRun(() -> {
            for (int i = 0; i < KEYS.length; i++) {
                String key = KEYS[i];
                Font after = UIManager.getFont(key);
                float expected = before.get(i) + 3f;
                check(key + " 字号累计 +3（" + before.get(i) + "→" + expected + "）",
                        after != null && after.getSize2D() == expected,
                        "actual=" + (after == null ? "null" : after.getSize2D()));
            }
            Insets margin = UIManager.getInsets("Button.margin");
            check("按钮内边距已设置", margin != null && margin.top >= 4 && margin.bottom >= 4, "");
            Insets tfMargin = UIManager.getInsets("TextField.margin");
            check("输入框内边距已设置", tfMargin != null && tfMargin.top >= 3 && tfMargin.bottom >= 3, "");
        });
        // 幂等：再次 install 不重复 +1
        float[] labelSize = new float[1];
        edtRun(() -> labelSize[0] = UIManager.getFont("Label.font").getSize2D());
        edtRun(UiFonts::install);
        edtRun(() -> assertEquals("重复 install 幂等（不再放大）", labelSize[0],
                UIManager.getFont("Label.font").getSize2D()));
        Font base = new Font(Font.DIALOG, Font.PLAIN, 12);
        Font enlarged = UiFonts.enlarge(base);
        assertEquals("enlarge 累计字号 +3", 15f, enlarged.getSize2D());
        assertEquals("enlarge 保持字体族", base.getFamily(), enlarged.getFamily());
    }

    private static void testPanelsUseEnlargedFontsAndLayout() throws Exception {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        AtomicReference<MainFrame> ref = new AtomicReference<>();
        edtRun(() -> ref.set(new MainFrame(client, false)));
        MainFrame frame = ref.get();
        edtRun(() -> {
            float labelSize = UIManager.getFont("Label.font").getSize2D();
            float buttonSize = UIManager.getFont("Button.font").getSize2D();
            float textSize = UIManager.getFont("TextField.font").getSize2D();
            float tableSize = UIManager.getFont("Table.font").getSize2D();
            check("登录按钮采用放大后的 Button 字体（" + buttonSize + "pt）",
                    sizeOf(frame.getLoginPanel().getLoginButton()) >= buttonSize
                            && sizeOf(frame.getLoginPanel().getLoginButton()) == buttonSize, "");
            check("登录输入框采用放大后的 TextField 字体（" + textSize + "pt）",
                    sizeOf(frame.getLoginPanel().getNicknameField()) == textSize, "");
            check("大厅表格采用放大后的 Table 字体（" + tableSize + "pt）",
                    sizeOf(frame.getLobbyPanel().getRoomTable()) == tableSize, "");
            check("大厅表格行高已增大到 30", frame.getLobbyPanel().getRoomTable().getRowHeight() == 30,
                    "rowHeight=" + frame.getLobbyPanel().getRoomTable().getRowHeight());
            check("结算统计表行高已增大到 32", frame.getResultPanel().getStatsTable().getRowHeight() == 32,
                    "rowHeight=" + frame.getResultPanel().getStatsTable().getRowHeight());
            check("音乐按钮使用放大后的 Button 字体且不可抢焦点",
                    sizeOf(frame.getMusicButton()) == buttonSize && !frame.getMusicButton().isFocusable(), "");
            check("结算统计表 5 列且表头正确",
                    frame.getResultPanel().getStatsTable().getColumnCount() == 5
                            && "存活状态".equals(frame.getResultPanel().getStatsTable().getColumnName(3))
                            && "赛果".equals(frame.getResultPanel().getStatsTable().getColumnName(4)), "");

            // 各面板标签/按钮/输入框/表格/聊天区字体均不小于放大后的默认标签字号
            List<java.awt.Component> comps = new ArrayList<>();
            collect(frame.getLoginPanel(), comps);
            collect(frame.getLobbyPanel(), comps);
            collect(frame.getRoomPanel(), comps);
            collect(frame.getResultPanel(), comps);
            int checked = 0;
            boolean allOk = true;
            for (java.awt.Component c : comps) {
                if (c instanceof javax.swing.JLabel || c instanceof JButton
                        || c instanceof javax.swing.JTextField || c instanceof JTable
                        || c instanceof javax.swing.JTextArea) {
                    checked++;
                    if (c.getFont() == null || c.getFont().getSize2D() < Math.min(labelSize, buttonSize) - 0.01f) {
                        allOk = false;
                        System.out.println("[FAIL] 组件字体偏小：" + c.getClass().getSimpleName()
                                + " size=" + (c.getFont() == null ? "null" : c.getFont().getSize2D()));
                    }
                }
            }
            check("至少检查到 20 个界面组件", checked >= 20, "checked=" + checked);
            check("所有标签/按钮/输入框/表格/聊天区字体均已放大", allOk, "");

            // 最小窗口尺寸常量为 840×640（headless 不创建 JFrame，检查构造参数等价逻辑）
            check("字体放大后默认面板尺寸仍满足四玩家 HUD 与结算表（预选 800×600）",
                    frame.getGamePanel().getPreferredSize().width >= 800
                            && frame.getGamePanel().getPreferredSize().height >= 600, "");
        });
        // 对局左下角玩家信息块唯一例外：保持上一版字号 13 与行距 16
        assertEquals("左下角玩家信息字号保持 13", 13, BoardRenderer.PLAYER_INFO_FONT_SIZE);
        assertEquals("左下角玩家信息行距保持 16", 16, BoardRenderer.PLAYER_INFO_LINE_HEIGHT);
        assertEquals("顶部 HUD 剩余时间正常字号 17（上一版 15 再 +2）", 17, BoardRenderer.HUD_TIME_FONT_SIZE);
        edtRun(frame::shutdown);
        // headless 下不创建 JFrame，直接校验窗口最小尺寸常量（全局再 +2 与顶部音乐栏后增大）
        assertEquals("最小窗口宽度 920", 920, MainFrame.MIN_WINDOW_WIDTH);
        assertEquals("最小窗口高度 700", 700, MainFrame.MIN_WINDOW_HEIGHT);
    }

    private static float sizeOf(java.awt.Component c) {
        return c.getFont() == null ? -1f : c.getFont().getSize2D();
    }

    private static void collect(java.awt.Container root, List<java.awt.Component> out) {
        for (java.awt.Component c : root.getComponents()) {
            out.add(c);
            if (c instanceof java.awt.Container) {
                collect((java.awt.Container) c, out);
            }
        }
    }

    private static void edtRun(Runnable r) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
            return;
        }
        AtomicReference<Throwable> err = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                err.set(t);
            }
        });
        if (err.get() != null) {
            throw new RuntimeException(err.get());
        }
    }

    private static void check(String name, boolean condition, String detail) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + (detail.isEmpty() ? "" : "：" + detail));
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + "：期望 " + expected + "，实际 " + actual);
        }
    }
}
