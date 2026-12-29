package bnb.client.ui;

import bnb.client.state.ClientGameState;
import bnb.client.state.Effect;
import bnb.client.state.RenderFrame;
import bnb.common.Direction;
import bnb.common.GameConfig;
import bnb.common.ItemType;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.util.List;

/**
 * 棋盘与 HUD 程序化绘制器（C-06）。
 *
 * <p>仅读取 {@link ClientGameState}、{@link RenderFrame} 与 {@link Effect}/日志数据，不修改状态、不访问网络。
 * 棋盘 15×40=600 宽、13×40=520 高居中；绘制顺序：背景地砖→道具→软箱→硬墙→水泡→玩家→水柱→特效→HUD。
 */
public final class BoardRenderer {

    /** 棋盘像素宽度：15 × 40。 */
    public static final int BOARD_WIDTH = GameConfig.MAP_COLS * GameConfig.TILE_SIZE;
    /** 棋盘像素高度：13 × 40。 */
    public static final int BOARD_HEIGHT = GameConfig.MAP_ROWS * GameConfig.TILE_SIZE;
    /** 玩家绘制半径（像素）。 */
    public static final int PLAYER_RADIUS = 15;

    private static final Color BG_COLOR = new Color(26, 34, 48);
    private static final Color TILE_LIGHT = new Color(222, 230, 238);
    private static final Color TILE_DARK = new Color(206, 216, 226);
    private static final Color WALL_COLOR = new Color(78, 88, 102);
    private static final Color WALL_LIGHT = new Color(110, 122, 138);
    private static final Color WALL_DARK = new Color(54, 62, 74);
    private static final Color BOX_COLOR = new Color(184, 132, 74);
    private static final Color BOX_DARK = new Color(132, 90, 46);
    private static final Color BLAST_COLOR = new Color(64, 196, 255);
    private static final Color[] PLAYER_COLORS = {
            new Color(64, 128, 230), new Color(226, 80, 80),
            new Color(64, 180, 96), new Color(230, 190, 60)
    };
    private static final String UI_FONT_FAMILY = resolveFontFamily();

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

    private static Font uiFont(int style, int size) {
        return new Font(UI_FONT_FAMILY, style, size);
    }

    /**
     * 绘制整帧（棋盘 + HUD）。
     *
     * @param g      图形上下文
     * @param state  客户端对局状态（只读：昵称/自己 ID）
     * @param frame  渲染帧
     * @param effects 当前活跃特效
     * @param logs   当前活跃事件日志
     * @param width  面板宽
     * @param height 面板高
     * @param nowMs  当前时间（毫秒）
     */
    public void paint(Graphics2D g, ClientGameState state, RenderFrame frame,
                      List<Effect> effects, List<ClientGameState.EventLog> logs,
                      int width, int height, long nowMs) {
        if (g == null) {
            return;
        }
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2.setColor(BG_COLOR);
            g2.fillRect(0, 0, width, height);

            int boardX = Math.max(0, (width - BOARD_WIDTH) / 2);
            int boardY = Math.max(0, (height - BOARD_HEIGHT) / 2);
            boolean syncing = frame == null || frame.isSyncing();
            String map = syncing ? "" : frame.getMap();

            drawFloor(g2, boardX, boardY);
            if (!syncing) {
                drawItems(g2, boardX, boardY, frame);
            }
            drawTerrain(g2, boardX, boardY, map);
            if (!syncing) {
                drawBombs(g2, boardX, boardY, frame);
                drawPlayers(g2, boardX, boardY, frame, state);
                drawBlasts(g2, boardX, boardY, frame);
            }
            if (effects != null) {
                drawEffects(g2, boardX, boardY, effects, nowMs);
            }
            drawHud(g2, boardX, boardY, frame, state, logs, width, height, nowMs);
        } finally {
            g2.dispose();
        }
    }

    // ==================== 棋盘元素 ====================

    private void drawFloor(Graphics2D g2, int boardX, int boardY) {
        int tile = GameConfig.TILE_SIZE;
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                g2.setColor(((x + y) % 2 == 0) ? TILE_LIGHT : TILE_DARK);
                g2.fillRect(boardX + x * tile, boardY + y * tile, tile, tile);
            }
        }
    }

    private void drawItems(Graphics2D g2, int boardX, int boardY, RenderFrame frame) {
        int tile = GameConfig.TILE_SIZE;
        for (RenderFrame.Item item : frame.getItems()) {
            int cx = boardX + item.cx() * tile + tile / 2;
            int cy = boardY + item.cy() * tile + tile / 2;
            int r = 12;
            Color color = switch (item.type()) {
                case POWER -> new Color(224, 72, 72);
                case BOMB -> new Color(64, 128, 224);
                case SPEED -> new Color(64, 176, 96);
            };
            g2.setColor(color);
            g2.fillOval(cx - r, cy - r, r * 2, r * 2);
            g2.setColor(Color.WHITE);
            g2.setStroke(new BasicStroke(2f));
            g2.drawOval(cx - r, cy - r, r * 2, r * 2);
            g2.setFont(uiFont(Font.BOLD, 13));
            String code = String.valueOf(item.type().getCode());
            int tw = g2.getFontMetrics().stringWidth(code);
            int th = g2.getFontMetrics().getAscent();
            g2.drawString(code, cx - tw / 2, cy + th / 2 - 1);
        }
    }

    private void drawTerrain(Graphics2D g2, int boardX, int boardY, String map) {
        int tile = GameConfig.TILE_SIZE;
        for (int y = 0; y < GameConfig.MAP_ROWS; y++) {
            for (int x = 0; x < GameConfig.MAP_COLS; x++) {
                int idx = y * GameConfig.MAP_COLS + x;
                char c = idx < map.length() ? map.charAt(idx) : '0';
                int px = boardX + x * tile;
                int py = boardY + y * tile;
                if (c == '1') {
                    g2.setColor(WALL_COLOR);
                    g2.fillRect(px + 1, py + 1, tile - 2, tile - 2);
                    g2.setColor(WALL_LIGHT);
                    g2.fillRect(px + 1, py + 1, tile - 2, 4);
                    g2.fillRect(px + 1, py + 1, 4, tile - 2);
                    g2.setColor(WALL_DARK);
                    g2.fillRect(px + 1, py + tile - 5, tile - 2, 4);
                    g2.fillRect(px + tile - 5, py + 1, 4, tile - 2);
                } else if (c == '2') {
                    g2.setColor(BOX_COLOR);
                    g2.fillRoundRect(px + 2, py + 2, tile - 4, tile - 4, 6, 6);
                    g2.setColor(BOX_DARK);
                    g2.setStroke(new BasicStroke(2f));
                    g2.drawRoundRect(px + 2, py + 2, tile - 4, tile - 4, 6, 6);
                    g2.drawLine(px + 5, py + 5, px + tile - 6, py + tile - 6);
                    g2.drawLine(px + tile - 6, py + 5, px + 5, py + tile - 6);
                }
            }
        }
    }

    private void drawBombs(Graphics2D g2, int boardX, int boardY, RenderFrame frame) {
        int tile = GameConfig.TILE_SIZE;
        for (RenderFrame.Bomb bomb : frame.getBombs()) {
            int cx = boardX + bomb.cx() * tile + tile / 2;
            int cy = boardY + bomb.cy() * tile + tile / 2;
            boolean blinking = bomb.remainMs() < 1000;
            boolean flash = blinking && ((bomb.remainMs() / 120) % 2 == 0);
            int r = flash ? 17 : 15;
            g2.setColor(flash ? new Color(170, 220, 255, 220) : new Color(64, 140, 230, 200));
            g2.fillOval(cx - r, cy - r, r * 2, r * 2);
            g2.setColor(new Color(30, 80, 160));
            g2.setStroke(new BasicStroke(2f));
            g2.drawOval(cx - r, cy - r, r * 2, r * 2);
            g2.setColor(new Color(255, 255, 255, 180));
            g2.fillOval(cx - r / 2, cy - r / 2, r / 2, r / 2);
        }
    }

    private void drawPlayers(Graphics2D g2, int boardX, int boardY, RenderFrame frame, ClientGameState state) {
        for (RenderFrame.Player p : frame.getPlayers()) {
            double px = boardX + (p.fx() / 1000.0 + 0.5) * GameConfig.TILE_SIZE;
            double py = boardY + (p.fy() / 1000.0 + 0.5) * GameConfig.TILE_SIZE;
            int r = PLAYER_RADIUS;
            Color base = PLAYER_COLORS[Math.floorMod(p.id(), PLAYER_COLORS.length)];
            if (p.alive()) {
                g2.setColor(base);
                g2.fillOval((int) Math.round(px - r), (int) Math.round(py - r), r * 2, r * 2);
                g2.setColor(base.darker());
                g2.setStroke(new BasicStroke(2f));
                g2.drawOval((int) Math.round(px - r), (int) Math.round(py - r), r * 2, r * 2);
                drawFacingMark(g2, p, px, py);
            } else {
                g2.setColor(new Color(120, 124, 130, 190));
                g2.fillOval((int) Math.round(px - r), (int) Math.round(py - r), r * 2, r * 2);
                g2.setColor(new Color(60, 62, 68));
                g2.setStroke(new BasicStroke(3f));
                int ix = (int) Math.round(px);
                int iy = (int) Math.round(py);
                g2.drawLine(ix - r + 5, iy - r + 5, ix + r - 5, iy + r - 5);
                g2.drawLine(ix + r - 5, iy - r + 5, ix - r + 5, iy + r - 5);
            }
        }
    }

    private void drawFacingMark(Graphics2D g2, RenderFrame.Player p, double px, double py) {
        Direction dir = p.dir();
        if (dir == null) {
            return;
        }
        double markX = px + dir.getDx() * (PLAYER_RADIUS - 5);
        double markY = py + dir.getDy() * (PLAYER_RADIUS - 5);
        g2.setColor(Color.WHITE);
        g2.fillOval((int) Math.round(markX - 3), (int) Math.round(markY - 3), 6, 6);
    }

    private void drawBlasts(Graphics2D g2, int boardX, int boardY, RenderFrame frame) {
        int tile = GameConfig.TILE_SIZE;
        for (RenderFrame.Blast blast : frame.getBlasts()) {
            int x = blast.idx() % GameConfig.MAP_COLS;
            int y = blast.idx() / GameConfig.MAP_COLS;
            double ratio = Math.max(0.0, Math.min(1.0, blast.remainMs() / (double) GameConfig.EXPLOSION_DURATION_MS));
            int alpha = (int) Math.round(210 * ratio) + 20;
            alpha = Math.max(0, Math.min(255, alpha));
            g2.setColor(new Color(BLAST_COLOR.getRed(), BLAST_COLOR.getGreen(), BLAST_COLOR.getBlue(), alpha));
            int inset = (int) Math.round(3 * (1.0 - ratio));
            g2.fill(new RoundRectangle2D.Double(
                    boardX + x * tile + inset, boardY + y * tile + inset,
                    tile - inset * 2.0, tile - inset * 2.0, 10, 10));
        }
    }

    // ==================== 特效 ====================

    private void drawEffects(Graphics2D g2, int boardX, int boardY, List<Effect> effects, long nowMs) {
        for (Effect effect : effects) {
            double progress = effect.getProgress(nowMs);
            if (progress >= 1.0) {
                continue;
            }
            switch (effect.getType()) {
                case BLAST -> drawBlastEffect(g2, boardX, boardY, effect, progress);
                case BOX_BREAK -> drawBoxBreakEffect(g2, boardX, boardY, effect, progress);
                case DEATH -> drawDeathEffect(g2, boardX, boardY, effect, progress);
            }
        }
    }

    private void drawBlastEffect(Graphics2D g2, int boardX, int boardY, Effect e, double progress) {
        int tile = GameConfig.TILE_SIZE;
        double cx = boardX + (e.getX() + 0.5) * tile;
        double cy = boardY + (e.getY() + 0.5) * tile;
        int alpha = (int) Math.round(200 * (1.0 - progress));
        g2.setColor(new Color(180, 240, 255, Math.max(0, alpha)));
        g2.setStroke(new BasicStroke(3f));
        int r = (int) Math.round(6 + 22 * progress);
        g2.drawOval((int) Math.round(cx - r), (int) Math.round(cy - r), r * 2, r * 2);
    }

    private void drawBoxBreakEffect(Graphics2D g2, int boardX, int boardY, Effect e, double progress) {
        int tile = GameConfig.TILE_SIZE;
        double cx = boardX + (e.getX() + 0.5) * tile;
        double cy = boardY + (e.getY() + 0.5) * tile;
        int alpha = (int) Math.round(220 * (1.0 - progress));
        g2.setColor(new Color(BOX_COLOR.getRed(), BOX_COLOR.getGreen(), BOX_COLOR.getBlue(), Math.max(0, alpha)));
        double spread = 6 + 18 * progress;
        for (int i = 0; i < 6; i++) {
            double angle = Math.PI * 2 * i / 6.0;
            int px = (int) Math.round(cx + Math.cos(angle) * spread - 3);
            int py = (int) Math.round(cy + Math.sin(angle) * spread - 3);
            g2.fillRect(px, py, 6, 6);
        }
    }

    private void drawDeathEffect(Graphics2D g2, int boardX, int boardY, Effect e, double progress) {
        double px = boardX + (e.getFixedX() / 1000.0 + 0.5) * GameConfig.TILE_SIZE;
        double py = boardY + (e.getFixedY() / 1000.0 + 0.5) * GameConfig.TILE_SIZE;
        int alpha = (int) Math.round(220 * (1.0 - progress));
        g2.setColor(new Color(255, 80, 80, Math.max(0, alpha)));
        g2.setStroke(new BasicStroke(3f));
        int r = (int) Math.round(10 + 26 * progress);
        g2.drawOval((int) Math.round(px - r), (int) Math.round(py - r), r * 2, r * 2);
        int ix = (int) Math.round(px);
        int iy = (int) Math.round(py);
        g2.drawLine(ix - 10, iy - 10, ix + 10, iy + 10);
        g2.drawLine(ix + 10, iy - 10, ix - 10, iy + 10);
    }

    // ==================== HUD ====================

    private void drawHud(Graphics2D g2, int boardX, int boardY, RenderFrame frame, ClientGameState state,
                         List<ClientGameState.EventLog> logs, int width, int height, long nowMs) {
        boolean syncing = frame == null || frame.isSyncing();
        g2.setFont(uiFont(Font.PLAIN, 14));

        // 顶部左侧：剩余时间 mm:ss
        g2.setColor(Color.WHITE);
        String timeText;
        if (syncing) {
            timeText = "剩余时间 --:--";
        } else {
            int remain = Math.max(0, frame.getRemainMs());
            int totalSeconds = remain / 1000;
            timeText = String.format("剩余时间 %02d:%02d", totalSeconds / 60, totalSeconds % 60);
        }
        g2.drawString(timeText, 12, 20);

        // 顶部右侧：同步/网络状态
        String netText;
        if (syncing) {
            netText = "正在同步…";
        } else if (frame.isNetworkDelay()) {
            netText = "网络延迟";
        } else {
            netText = "网络正常";
        }
        int netWidth = g2.getFontMetrics().stringWidth(netText);
        g2.setColor(frame != null && frame.isNetworkDelay() ? new Color(255, 190, 80) : new Color(200, 230, 200));
        g2.drawString(netText, Math.max(12, width - netWidth - 12), 20);

        // 底部玩家信息（昵称 · 状态 · 属性）
        g2.setFont(uiFont(Font.PLAIN, 12));
        if (!syncing) {
            List<RenderFrame.Player> players = frame.getPlayers();
            int lineHeight = 14;
            int baseY = height - 24 - Math.max(0, players.size() - 1) * lineHeight;
            for (int i = 0; i < players.size(); i++) {
                RenderFrame.Player p = players.get(i);
                String name = state.getName(p.id()) + (p.id() == state.getSelfId() ? " (你)" : "");
                String line = name + " · " + (p.alive() ? "存活" : "阵亡")
                        + " · 威力 " + p.power() + " · 水泡 " + p.maxBombs()
                        + " · 速度 " + p.speed() + " · 击杀 " + p.kills();
                g2.setColor(p.alive() ? Color.WHITE : new Color(180, 184, 190));
                g2.drawString(line, 12, baseY + i * lineHeight);
            }
        }

        // 最底部常驻操作说明
        g2.setFont(uiFont(Font.PLAIN, 13));
        String hint = "方向键/WASD 移动，空格/J 放水泡";
        int hintWidth = g2.getFontMetrics().stringWidth(hint);
        g2.setColor(new Color(220, 228, 238));
        g2.drawString(hint, Math.max(8, (width - hintWidth) / 2), height - 8);

        // 事件日志（HUD 角落，数秒后淡出）
        if (logs != null && !logs.isEmpty()) {
            g2.setFont(uiFont(Font.PLAIN, 13));
            int y = 44;
            for (int i = logs.size() - 1; i >= Math.max(0, logs.size() - 5); i--) {
                ClientGameState.EventLog log = logs.get(i);
                float alpha = log.getAlpha(nowMs);
                if (alpha <= 0f) {
                    continue;
                }
                Composite old = g2.getComposite();
                g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, Math.min(1f, alpha)));
                g2.setColor(new Color(255, 244, 200));
                g2.drawString(log.getText(), 12, y);
                g2.setComposite(old);
                y += 16;
            }
        }

        // 中央提示：倒计时 3/2/1、“开始！”约 500ms、同步中/phase=2
        if (syncing || frame.getPhase() == RenderFrame.PHASE_OVER) {
            drawCenterText(g2, "正在同步…", boardX, boardY, width, height, 30, new Color(230, 236, 244, 210));
        } else if (frame.getPhase() == RenderFrame.PHASE_COUNTDOWN) {
            if (frame.getPlayStartedAtMs() >= 0 && nowMs - frame.getPlayStartedAtMs() <= 500) {
                drawCenterText(g2, "开始！", boardX, boardY, width, height, 44, new Color(255, 240, 160));
            } else {
                int sec = (int) Math.ceil(Math.max(0, frame.getRemainMs()) / 1000.0);
                if (sec < 1) {
                    sec = 1;
                }
                drawCenterText(g2, String.valueOf(sec), boardX, boardY, width, height, 72, Color.WHITE);
            }
        } else if (frame.getPhase() == RenderFrame.PHASE_PLAYING) {
            if (frame.getPlayStartedAtMs() >= 0 && nowMs - frame.getPlayStartedAtMs() >= 0
                    && nowMs - frame.getPlayStartedAtMs() <= 500) {
                drawCenterText(g2, "开始！", boardX, boardY, width, height, 44, new Color(255, 240, 160));
            }
        }
    }

    private void drawCenterText(Graphics2D g2, String text, int boardX, int boardY,
                                int width, int height, int fontSize, Color color) {
        g2.setFont(uiFont(Font.BOLD, fontSize));
        int tw = g2.getFontMetrics().stringWidth(text);
        int th = g2.getFontMetrics().getAscent();
        int cx = boardX + BOARD_WIDTH / 2;
        int cy = boardY + BOARD_HEIGHT / 2;
        g2.setColor(new Color(0, 0, 0, 140));
        g2.drawString(text, cx - tw / 2 + 2, cy + th / 2 + 2);
        g2.setColor(color);
        g2.drawString(text, cx - tw / 2, cy + th / 2);
    }
}
