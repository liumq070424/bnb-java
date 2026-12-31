package bnb.client.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;

/**
 * 赛前“游戏规则”介绍卡片（C-05）：玩家首次进入房间时由 {@link RoomPanel} 自动显示，
 * 必须点击“我已知晓”后关闭，房间准备/开始等操作才恢复可用。
 *
 * <p>包含 3 个规则页签（移动 / 水泡炸弹 / 道具），每个页签配一幅 Java2D 自绘图形或循环动画，
 * 不使用外部图片、不使用 emoji、不展示 WASD/J 键位；底部给出胜负说明。
 * 动画定时任务仅在卡片可见（或显式启动）时运行，关闭规则页、离开房间、窗口关闭或组件移除时必须停止；
 * 使用共享守护线程调度，不阻塞 EDT，也不会因测试未退出而阻止 JVM 结束。
 * 本版所有自定义绘制字体在上一版基础上再 +2，页签内容支持滚动，标题/正文/按钮字体随 {@link UiFonts} 统一放大。
 */
public class GameRulesPanel extends JPanel {

    /** 规则页标题。 */
    public static final String TITLE_TEXT = "游戏规则";
    /** 规则页签标题。 */
    public static final String TAB_MOVE = "移动";
    public static final String TAB_BOMB = "水泡/炸弹";
    public static final String TAB_ITEM = "道具";
    /** 确认按钮文案。 */
    public static final String ACK_BUTTON_TEXT = "我已知晓";

    /** 移动规则说明（玩家可见文案，不出现 WASD）。 */
    public static final String MOVE_RULE_TEXT =
            "按方向键移动，按住连续移动，松开停止；撞墙或木箱会停下";
    /** 水泡/炸弹规则说明（玩家可见文案，不出现 J 键）。 */
    public static final String BOMB_RULE_TEXT =
            "按空格键在脚下放置水泡，3 秒后爆炸；水柱会向四个方向延伸；水泡会挡住移动，自己也会被炸到";
    /** 道具规则说明（包含 P/B/S、30%、上限 5 与初始 1）。 */
    public static final String ITEM_RULE_TEXT =
            "木箱被炸有 30% 概率掉落道具，走到道具格自动拾取；"
                    + "P：爆炸范围 +1；B：可同时放置的水泡数 +1；S：移动速度 +1；上限均为 5，初始均为 1";
    /** 底部胜负说明。 */
    public static final String WIN_RULE_TEXT =
            "一局限时 180 秒；最后存活者获胜；同归于尽或时间耗尽时多人存活判平局。";

    /** 动画帧间隔（毫秒）。 */
    public static final int ANIMATION_TICK_MS = 40;

    /** 页签类型。 */
    public enum RuleKind {
        MOVE, BOMB, ITEM
    }

    private final JTabbedPane tabs = new JTabbedPane();
    private final RuleAnimationPanel moveAnimation = new RuleAnimationPanel(RuleKind.MOVE);
    private final RuleAnimationPanel bombAnimation = new RuleAnimationPanel(RuleKind.BOMB);
    private final RuleAnimationPanel itemAnimation = new RuleAnimationPanel(RuleKind.ITEM);
    private final JButton acknowledgeButton = new JButton(ACK_BUTTON_TEXT);
    /** 共享守护线程定时器（每个规则页只调度自己的 TimerTask，停止时取消任务）。 */
    private static final Timer SHARED_ANIMATION_TIMER = new Timer("game-rules-animation", true);

    private TimerTask animationTask;
    private Runnable onAcknowledged;
    private volatile long animationPhaseMs = 0L;

    /** 创建规则介绍卡片（默认隐藏，不运行动画）。 */
    public GameRulesPanel() {
        super(new BorderLayout(10, 10));
        setOpaque(true);
        setBackground(new Color(244, 248, 252));
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(90, 130, 180), 2),
                BorderFactory.createEmptyBorder(12, 14, 12, 14)));

        JLabel title = new JLabel(TITLE_TEXT, JLabel.CENTER);
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 10f));
        add(title, BorderLayout.NORTH);

        moveAnimation.setPreferredSize(new Dimension(700, 230));
        bombAnimation.setPreferredSize(new Dimension(700, 230));
        itemAnimation.setPreferredSize(new Dimension(700, 230));
        tabs.addTab(TAB_MOVE, createTab(moveAnimation, MOVE_RULE_TEXT));
        tabs.addTab(TAB_BOMB, createTab(bombAnimation, BOMB_RULE_TEXT));
        tabs.addTab(TAB_ITEM, createTab(itemAnimation, ITEM_RULE_TEXT));
        add(tabs, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(6, 6));
        bottom.setOpaque(false);
        JLabel winLabel = new JLabel(WIN_RULE_TEXT, JLabel.CENTER);
        bottom.add(winLabel, BorderLayout.CENTER);
        JPanel buttonRow = new JPanel();
        buttonRow.setOpaque(false);
        buttonRow.add(acknowledgeButton);
        bottom.add(buttonRow, BorderLayout.SOUTH);
        add(bottom, BorderLayout.SOUTH);

        acknowledgeButton.addActionListener(e -> {
            Runnable cb = onAcknowledged;
            if (cb != null) {
                cb.run();
            }
        });
        setVisible(false);
    }

    private static JScrollPane createTab(RuleAnimationPanel anim, String text) {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setOpaque(false);
        panel.add(anim, BorderLayout.CENTER);
        JLabel label = new JLabel("<html><body style='width:640px'>" + text + "</body></html>");
        panel.add(label, BorderLayout.SOUTH);
        // 允许滚动，确保字号加大后长文字/页签/按钮在较小窗口下不截断
        JScrollPane scroll = new JScrollPane(panel);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    /** 设置点击“我已知晓”后的回调（由 {@link RoomPanel} 注册）。 */
    public void setOnAcknowledged(Runnable onAcknowledged) {
        this.onAcknowledged = onAcknowledged;
    }

    /** 显示规则页（仅在真正可见时才运行动画定时任务）。 */
    public void showRules() {
        setVisible(true);
    }

    /** 关闭规则页并停止动画定时任务。 */
    public void hideRules() {
        setVisible(false);
        stopAnimation();
    }

    /** 启动循环动画（幂等）；仅应在规则页可见时调用。 */
    public synchronized void startAnimation() {
        if (animationTask != null) {
            return;
        }
        animationTask = new TimerTask() {
            @Override
            public void run() {
                animationPhaseMs += ANIMATION_TICK_MS;
                SwingUtilities.invokeLater(GameRulesPanel.this::repaintAnimations);
            }
        };
        SHARED_ANIMATION_TIMER.scheduleAtFixedRate(animationTask, ANIMATION_TICK_MS, ANIMATION_TICK_MS);
    }

    /** 停止循环动画（幂等）。 */
    public synchronized void stopAnimation() {
        if (animationTask != null) {
            animationTask.cancel();
            animationTask = null;
        }
    }

    /** 动画定时任务当前是否运行（测试观测）。 */
    public synchronized boolean isAnimationRunning() {
        return animationTask != null;
    }

    private void repaintAnimations() {
        if (moveAnimation != null) {
            moveAnimation.repaint();
        }
        if (bombAnimation != null) {
            bombAnimation.repaint();
        }
        if (itemAnimation != null) {
            itemAnimation.repaint();
        }
    }

    /** 当前动画时钟（毫秒，测试观测）。 */
    public long getAnimationPhaseMs() {
        return animationPhaseMs;
    }

    /** 测试/观测：设置动画时钟并重绘。
     *
     * @param phaseMs 动画时间（毫秒）
     */
    public void setAnimationPhaseForTest(long phaseMs) {
        this.animationPhaseMs = Math.max(0L, phaseMs);
        moveAnimation.repaint();
        bombAnimation.repaint();
        itemAnimation.repaint();
    }

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        if (visible) {
            if (isShowing()) {
                startAnimation();
            }
        } else {
            stopAnimation();
        }
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (isVisible() && isShowing()) {
            startAnimation();
        }
    }

    @Override
    public void removeNotify() {
        stopAnimation();
        super.removeNotify();
    }

    /** 返回指定页签的规则说明文本（0=移动，1=水泡/炸弹，2=道具）。 */
    public String getRuleText(int tabIndex) {
        return switch (tabIndex) {
            case 0 -> MOVE_RULE_TEXT;
            case 1 -> BOMB_RULE_TEXT;
            case 2 -> ITEM_RULE_TEXT;
            default -> "";
        };
    }

    public JButton getAcknowledgeButton() {
        return acknowledgeButton;
    }

    public JTabbedPane getTabs() {
        return tabs;
    }

    /** 返回指定页签的动画/图形面板（0=移动，1=水泡/炸弹，2=道具）。 */
    public JComponent getAnimationPanel(int tabIndex) {
        return switch (tabIndex) {
            case 0 -> moveAnimation;
            case 1 -> bombAnimation;
            case 2 -> itemAnimation;
            default -> null;
        };
    }

    /** 玩家可见的全部规则文案（用于测试校验不含隐藏键位/emoji）。 */
    public static List<String> visibleRuleTexts() {
        List<String> texts = new ArrayList<>();
        texts.add(TITLE_TEXT);
        texts.add(TAB_MOVE);
        texts.add(TAB_BOMB);
        texts.add(TAB_ITEM);
        texts.add(MOVE_RULE_TEXT);
        texts.add(BOMB_RULE_TEXT);
        texts.add(ITEM_RULE_TEXT);
        texts.add(WIN_RULE_TEXT);
        texts.add(ACK_BUTTON_TEXT);
        return texts;
    }

    // ==================== Java2D 规则示意图/循环动画 ====================

    /** 单个规则页签的 Java2D 自绘面板：全部图形与动画均为真实绘制，不使用外部图片与 emoji。 */
    public final class RuleAnimationPanel extends JComponent {

        private static final String FONT_FAMILY = resolveFontFamily();
        private static final Color BG = new Color(28, 36, 50);
        private static final Color FLOOR_A = new Color(214, 224, 234);
        private static final Color FLOOR_B = new Color(198, 210, 222);
        private static final Color WALL = new Color(78, 88, 102);
        private static final Color BOX = new Color(184, 132, 74);
        private static final Color BOX_DARK = new Color(132, 90, 46);
        private static final Color PLAYER_BLUE = new Color(64, 128, 230);
        private static final Color BLAST = new Color(64, 196, 255);

        private final RuleKind kind;

        RuleAnimationPanel(RuleKind kind) {
            this.kind = kind;
            setOpaque(true);
            setPreferredSize(new Dimension(700, 230));
        }

        public RuleKind getKind() {
            return kind;
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (!(g instanceof Graphics2D)) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(BG);
                g2.fillRect(0, 0, w, h);
                long phase = animationPhaseMs;
                switch (kind) {
                    case MOVE -> paintMove(g2, w, h, phase);
                    case BOMB -> paintBomb(g2, w, h, phase);
                    case ITEM -> paintItems(g2, w, h, phase);
                }
            } finally {
                g2.dispose();
            }
        }

        private void paintMove(Graphics2D g2, int w, int h, long phase) {
            int tile = 36;
            int cols = 5;
            int rows = 5;
            int gridW = cols * tile;
            int gridH = rows * tile;
            int gridX = Math.max(16, w / 2 - gridW - 70);
            int gridY = Math.max(12, (h - gridH) / 2);
            // 地板与障碍物（墙/木箱）
            for (int y = 0; y < rows; y++) {
                for (int x = 0; x < cols; x++) {
                    g2.setColor(((x + y) % 2 == 0) ? FLOOR_A : FLOOR_B);
                    g2.fillRect(gridX + x * tile, gridY + y * tile, tile, tile);
                }
            }
            drawWallTile(g2, gridX + 4 * tile, gridY + 1 * tile, tile);
            drawBoxTile(g2, gridX + 4 * tile, gridY + 3 * tile, tile);
            drawBoxTile(g2, gridX + 0 * tile, gridY + 0 * tile, tile);

            // 循环路径（避开墙/木箱）：(1,1)->(2,1)->(3,1)->(3,2)->(3,3)->(2,3)->(2,2)->(1,2)->回(1,1)
            int[][] path = {
                    {1, 1}, {2, 1}, {3, 1}, {3, 2}, {3, 3}, {2, 3}, {2, 2}, {1, 2}
            };
            long segmentMs = 500L;
            int segCount = path.length;
            int seg = (int) ((phase / segmentMs) % segCount);
            double frac = (phase % segmentMs) / (double) segmentMs;
            int[] from = path[seg];
            int[] to = path[(seg + 1) % segCount];
            double fx = gridX + (from[0] + (to[0] - from[0]) * frac + 0.5) * tile;
            double fy = gridY + (from[1] + (to[1] - from[1]) * frac + 0.5) * tile;
            int dirDx = Integer.compare(to[0], from[0]);
            int dirDy = Integer.compare(to[1], from[1]);

            // 小角色
            int r = 12;
            g2.setColor(PLAYER_BLUE);
            g2.fillOval((int) Math.round(fx - r), (int) Math.round(fy - r), r * 2, r * 2);
            g2.setColor(PLAYER_BLUE.darker());
            g2.setStroke(new BasicStroke(2f));
            g2.drawOval((int) Math.round(fx - r), (int) Math.round(fy - r), r * 2, r * 2);
            g2.setColor(Color.WHITE);
            g2.fillOval((int) Math.round(fx - 4 + dirDx * 5), (int) Math.round(fy - 4 + dirDy * 5), 7, 7);

            // 方向键键帽（↑ ↓ ← → 四个键，按当前移动方向高亮）
            int key = 38;
            int gap = 6;
            int padX = Math.min(w - key * 3 - gap * 2 - 16, gridX + gridW + 36);
            int padY = Math.max(20, (h - (key * 2 + gap)) / 2);
            boolean up = dirDy < 0;
            boolean down = dirDy > 0;
            boolean left = dirDx < 0;
            boolean right = dirDx > 0;
            drawArrowKey(g2, padX + key + gap, padY, key, 'U', up);
            drawArrowKey(g2, padX, padY + key + gap, key, 'L', left);
            drawArrowKey(g2, padX + key + gap, padY + key + gap, key, 'D', down);
            drawArrowKey(g2, padX + (key + gap) * 2, padY + key + gap, key, 'R', right);
            g2.setFont(new Font(FONT_FAMILY, Font.PLAIN, 16));
            drawCentered(g2, "方向键", padX + key + gap / 2, padY + key * 2 + gap + 24, Color.WHITE);
        }

        private void paintBomb(Graphics2D g2, int w, int h, long phase) {
            int tile = 38;
            int cols = 7;
            int rows = 5;
            int gridW = cols * tile;
            int gridH = rows * tile;
            int gridX = Math.max(12, w / 2 - gridW - 80);
            int gridY = Math.max(10, (h - gridH) / 2);
            for (int y = 0; y < rows; y++) {
                for (int x = 0; x < cols; x++) {
                    g2.setColor(((x + y) % 2 == 0) ? FLOOR_A : FLOOR_B);
                    g2.fillRect(gridX + x * tile, gridY + y * tile, tile, tile);
                }
            }
            int bx = gridX + 3 * tile + tile / 2;
            int by = gridY + 2 * tile + tile / 2;
            long cycle = phase % 4000L;
            boolean exploding = cycle >= 3000L;
            int px = gridX + 4 * tile + tile / 2;
            int py = by;

            if (exploding) {
                // 十字水柱：四向延伸 2 格
                int blastLen = Math.min(2 * tile, tile + (int) ((cycle - 3000L) * 0.35));
                g2.setColor(new Color(BLAST.getRed(), BLAST.getGreen(), BLAST.getBlue(), 200));
                g2.fillRoundRect(bx - blastLen, by - 13, blastLen * 2, 26, 12, 12);
                g2.fillRoundRect(bx - 13, by - blastLen, 26, blastLen * 2, 12, 12);
                // 被波及的玩家（阵亡灰化 + ×）
                g2.setColor(new Color(120, 124, 130, 210));
                g2.fillOval(px - 14, py - 14, 28, 28);
                g2.setColor(new Color(60, 62, 68));
                g2.setStroke(new BasicStroke(3f));
                g2.drawLine(px - 9, py - 9, px + 9, py + 9);
                g2.drawLine(px + 9, py - 9, px - 9, py + 9);
            } else {
                // 3 秒引信倒计时环与脉冲水泡
                int remainSec = (int) Math.ceil((3000L - cycle) / 1000.0);
                double pulse = 1.0 + 0.12 * Math.sin(cycle / 1000.0 * Math.PI * 2.0);
                int r = (int) Math.round(17 * pulse);
                g2.setColor(new Color(120, 180, 255, 220));
                g2.fillOval(bx - r, by - r, r * 2, r * 2);
                g2.setColor(new Color(40, 90, 170));
                g2.setStroke(new BasicStroke(2.5f));
                g2.drawOval(bx - r, by - r, r * 2, r * 2);
                g2.setColor(new Color(255, 220, 120));
                g2.fillOval(bx - 5, by - r - 6, 10, 8);
                // 引信倒计时圆环
                double ratio = Math.max(0.0, Math.min(1.0, (3000L - cycle) / 3000.0));
                g2.setColor(new Color(255, 255, 255, 170));
                g2.setStroke(new BasicStroke(3f));
                g2.drawArc(bx - 25, by - 25, 50, 50, 90, -(int) Math.round(360 * ratio));
                // 存活玩家
                g2.setColor(PLAYER_BLUE);
                g2.fillOval(px - 14, py - 14, 28, 28);
                g2.setColor(PLAYER_BLUE.darker());
                g2.drawOval(px - 14, py - 14, 28, 28);
                g2.setColor(Color.WHITE);
                g2.setFont(new Font(FONT_FAMILY, Font.BOLD, 17));
                drawCentered(g2, String.valueOf(remainSec), bx, by + 6, Color.WHITE);
            }

            // 空格键键帽（只显示空格，不出现 J 键）
            int keyX = Math.min(w - 180, gridX + gridW + 26);
            int keyY = Math.max(18, (h - 110) / 2);
            drawSpaceKey(g2, keyX, keyY, 140, 40);
            g2.setFont(new Font(FONT_FAMILY, Font.PLAIN, 17));
            drawCentered(g2, "3 秒引信 · 十字水柱 · 自己也会受伤", w / 2, h - 12, new Color(230, 238, 248));
        }

        private void paintItems(Graphics2D g2, int w, int h, long phase) {
            int active = (int) ((phase / 700L) % 3);
            int badgeR = 32;
            int gap = Math.min(210, Math.max(150, w / 3));
            int startX = w / 2 - gap;
            int cy = Math.max(64, h / 2 - 16);
            Color[] colors = {new Color(224, 72, 72), new Color(64, 128, 224), new Color(64, 176, 96)};
            String[] codes = {"P", "B", "S"};
            String[] titles = {"威力（爆炸范围）+1", "水泡（可同时放置）+1", "速度（移动速度）+1"};
            for (int i = 0; i < 3; i++) {
                int cx = startX + i * gap;
                if (i == active) {
                    g2.setColor(new Color(255, 236, 150, 220));
                    g2.setStroke(new BasicStroke(4f));
                    g2.drawOval(cx - badgeR - 6, cy - badgeR - 6, (badgeR + 6) * 2, (badgeR + 6) * 2);
                }
                g2.setColor(colors[i]);
                g2.fillOval(cx - badgeR, cy - badgeR, badgeR * 2, badgeR * 2);
                g2.setColor(Color.WHITE);
                g2.setStroke(new BasicStroke(2.5f));
                g2.drawOval(cx - badgeR, cy - badgeR, badgeR * 2, badgeR * 2);
                g2.setFont(new Font(FONT_FAMILY, Font.BOLD, 26));
                drawCentered(g2, codes[i], cx, cy + 8, Color.WHITE);
                g2.setFont(new Font(FONT_FAMILY, Font.PLAIN, 15));
                drawCentered(g2, titles[i], cx, cy + badgeR + 24, Color.WHITE);
                drawCentered(g2, "上限 5 · 初始 1", cx, cy + badgeR + 46, new Color(200, 220, 240));
            }
            // 木箱 30% 掉落示意
            g2.setFont(new Font(FONT_FAMILY, Font.PLAIN, 15));
            drawCentered(g2, "木箱被炸 30% 概率掉落 · 走到道具格自动拾取", w / 2, h - 12,
                    new Color(230, 238, 248));
        }

        private void drawWallTile(Graphics2D g2, int x, int y, int tile) {
            g2.setColor(WALL);
            g2.fillRect(x + 1, y + 1, tile - 2, tile - 2);
            g2.setColor(new Color(110, 122, 138));
            g2.fillRect(x + 1, y + 1, tile - 2, 4);
            g2.fillRect(x + 1, y + 1, 4, tile - 2);
        }

        private void drawBoxTile(Graphics2D g2, int x, int y, int tile) {
            g2.setColor(BOX);
            g2.fillRoundRect(x + 2, y + 2, tile - 4, tile - 4, 6, 6);
            g2.setColor(BOX_DARK);
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect(x + 2, y + 2, tile - 4, tile - 4, 6, 6);
            g2.drawLine(x + 5, y + 5, x + tile - 6, y + tile - 6);
            g2.drawLine(x + tile - 6, y + 5, x + 5, y + tile - 6);
        }

        private void drawArrowKey(Graphics2D g2, int x, int y, int size, char dir, boolean active) {
            g2.setColor(active ? new Color(255, 214, 102) : new Color(232, 238, 246));
            g2.fillRoundRect(x, y, size, size, 8, 8);
            g2.setColor(active ? new Color(160, 100, 20) : new Color(90, 100, 115));
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect(x, y, size, size, 8, 8);
            g2.setColor(active ? new Color(90, 50, 10) : new Color(40, 50, 65));
            g2.setStroke(new BasicStroke(3f));
            int cx = x + size / 2;
            int cy = y + size / 2;
            int len = size / 4;
            int head = size / 5;
            switch (dir) {
                case 'U' -> {
                    g2.drawLine(cx, cy + len, cx, cy - len);
                    g2.drawLine(cx, cy - len, cx - head, cy - len + head);
                    g2.drawLine(cx, cy - len, cx + head, cy - len + head);
                }
                case 'D' -> {
                    g2.drawLine(cx, cy - len, cx, cy + len);
                    g2.drawLine(cx, cy + len, cx - head, cy + len - head);
                    g2.drawLine(cx, cy + len, cx + head, cy + len - head);
                }
                case 'L' -> {
                    g2.drawLine(cx + len, cy, cx - len, cy);
                    g2.drawLine(cx - len, cy, cx - len + head, cy - head);
                    g2.drawLine(cx - len, cy, cx - len + head, cy + head);
                }
                case 'R' -> {
                    g2.drawLine(cx - len, cy, cx + len, cy);
                    g2.drawLine(cx + len, cy, cx + len - head, cy - head);
                    g2.drawLine(cx + len, cy, cx + len - head, cy + head);
                }
                default -> {
                }
            }
        }

        private void drawSpaceKey(Graphics2D g2, int x, int y, int w, int h) {
            g2.setColor(new Color(232, 238, 246));
            g2.fillRoundRect(x, y, w, h, 8, 8);
            g2.setColor(new Color(90, 100, 115));
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect(x, y, w, h, 8, 8);
            g2.setColor(new Color(40, 50, 65));
            g2.setFont(new Font(FONT_FAMILY, Font.BOLD, 18));
            drawCentered(g2, "空格", x + w / 2, y + h / 2 + 7, new Color(40, 50, 65));
        }

        private void drawCentered(Graphics2D g2, String text, int cx, int baselineY, Color color) {
            int tw = g2.getFontMetrics().stringWidth(text);
            g2.setColor(color);
            g2.drawString(text, cx - tw / 2, baselineY);
        }

        private static String resolveFontFamily() {
            try {
                String preferred = "Microsoft YaHei";
                String[] families = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
                for (String f : families) {
                    if (preferred.equalsIgnoreCase(f)) {
                        return preferred;
                    }
                }
            } catch (Throwable ignored) {
                // 回退逻辑字体
            }
            return Font.SANS_SERIF;
        }
    }
}
