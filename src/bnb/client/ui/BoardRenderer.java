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
import java.awt.geom.AffineTransform;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 棋盘与 HUD 程序化绘制器（C-06）。
 *
 * <p>仅读取 {@link ClientGameState}、{@link RenderFrame} 与 {@link Effect}/日志数据，不修改状态、不访问网络。
 * 棋盘 15×40=600 宽、13×40=520 高居中；绘制顺序：背景地砖→道具→软箱→硬墙→水泡爆炸范围预警→水泡→玩家→水柱→特效→HUD。
 * 本版除左下角玩家信息块（保持 13pt/16px 例外）外全部绘制字体再 +2；左下角按 {@link ClientGameState.PickupHighlight}
 * 分段绘制，仅对应属性文字红色高亮 2 秒；顶部右侧网络状态为全局背景音按钮让位。
 */
public final class BoardRenderer {

    /** 棋盘像素宽度：15 × 40。 */
    public static final int BOARD_WIDTH = GameConfig.MAP_COLS * GameConfig.TILE_SIZE;
    /** 棋盘像素高度：13 × 40。 */
    public static final int BOARD_HEIGHT = GameConfig.MAP_ROWS * GameConfig.TILE_SIZE;
    /** 玩家绘制半径（像素）。 */
    public static final int PLAYER_RADIUS = 15;
    /** 低时间提醒阈值：仅 PLAYING 且显示秒数 <= 30 时触发。 */
    public static final int LOW_TIME_REMINDER_MS = 30000;
    /** 30~6 秒阶段数字闪烁切换间隔（毫秒）。 */
    public static final long LOW_TIME_BLINK_PERIOD_MS = 500L;
    /** 5~1 秒阶段每次进入新整秒的数字弹跳时长（毫秒）。 */
    public static final long FINAL_FIVE_BOUNCE_MS = 250L;
    /** 顶部剩余时间 HUD 正常字号（本版在上一版 +1 基础上再 +2）。 */
    public static final int HUD_TIME_FONT_SIZE = 17;
    /** 对局顶部右侧为全局背景音按钮让出的宽度（像素）。 */
    public static final int HUD_RIGHT_RESERVED_WIDTH = 170;
    /** 左下角玩家信息块字号（唯一例外：保持上一版 13pt，不随全局再放大）。 */
    public static final int PLAYER_INFO_FONT_SIZE = 13;
    /** 左下角玩家信息块行距（唯一例外：保持上一版 16px）。 */
    public static final int PLAYER_INFO_LINE_HEIGHT = 16;
    /** HUD 底部常驻操作说明（玩家可见文案，不出现隐藏兼容键位）。 */
    public static final String HUD_HINT_TEXT = "方向键移动、空格放水泡";
    /** 拾取道具后属性文字高亮颜色。 */
    public static final Color PICKUP_HIGHLIGHT_COLOR = new Color(255, 80, 80);

    private static final Color BG_COLOR = new Color(26, 34, 48);
    private static final Color TILE_LIGHT = new Color(222, 230, 238);
    private static final Color TILE_DARK = new Color(206, 216, 226);
    private static final Color WALL_COLOR = new Color(78, 88, 102);
    private static final Color WALL_LIGHT = new Color(110, 122, 138);
    private static final Color WALL_DARK = new Color(54, 62, 74);
    private static final Color BOX_COLOR = new Color(184, 132, 74);
    private static final Color BOX_DARK = new Color(132, 90, 46);
    private static final Color BLAST_COLOR = new Color(64, 196, 255);
    private static final Color LOW_TIME_COLOR = new Color(255, 72, 72);
    private static final Color NEUTRAL_BOMB_BASE = new Color(110, 128, 145);
    private static final float BUBBLE_WHITE_MIX = 0.48f;
    private static final float BUBBLE_FLASH_WHITE_MIX = 0.72f;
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

    // ==================== 颜色与低时间提醒（可单测） ====================

    /**
     * 玩家基础色（与玩家本体颜色一致）；{@code playerId <= 0} 返回中性灰蓝兜底。
     *
     * @param playerId 玩家编号
     * @return 基础色
     */
    public static Color playerBaseColor(int playerId) {
        if (playerId <= 0) {
            return NEUTRAL_BOMB_BASE;
        }
        return PLAYER_COLORS[Math.floorMod(playerId, PLAYER_COLORS.length)];
    }

    /**
     * 水泡填充色：主人基础色与白色混合（正常约 48%，最后 1 秒闪烁更浅约 72%）。
     *
     * @param ownerId 水泡主人编号（0/缺失使用中性灰蓝兜底）
     * @param flash   是否处于最后 1 秒闪烁亮帧
     * @return 混合后的填充色
     */
    public static Color bubbleFillColor(int ownerId, boolean flash) {
        Color base = playerBaseColor(ownerId);
        return mixWithWhite(base, flash ? BUBBLE_FLASH_WHITE_MIX : BUBBLE_WHITE_MIX);
    }

    /**
     * 水泡描边色：主人基础色的深色。
     *
     * @param ownerId 水泡主人编号
     * @return 描边色
     */
    public static Color bubbleOutlineColor(int ownerId) {
        return playerBaseColor(ownerId).darker();
    }

    /**
     * 将颜色与白色按比例混合。
     *
     * @param base       基础色
     * @param whiteRatio 白色占比（0~1）
     * @return 混合色
     */
    public static Color mixWithWhite(Color base, float whiteRatio) {
        float ratio = Math.max(0f, Math.min(1f, whiteRatio));
        int r = Math.round(base.getRed() * (1f - ratio) + 255f * ratio);
        int g = Math.round(base.getGreen() * (1f - ratio) + 255f * ratio);
        int b = Math.round(base.getBlue() * (1f - ratio) + 255f * ratio);
        return new Color(Math.max(0, Math.min(255, r)), Math.max(0, Math.min(255, g)),
                Math.max(0, Math.min(255, b)));
    }

    /** 顶部剩余时间显示阶段（仅非同步且 PLAYING 生效）。 */
    public enum HudTimeStage {
        /** >30 秒或非 PLAYING / 同步中 / 0 秒：白色正常字号。 */
        NORMAL,
        /** 显示秒数 30~6：红色低时间字号，仅数字部分闪烁。 */
        BLINK,
        /** 显示秒数 5~1：红色低时间字号，每进入新整秒数字一次性弹跳。 */
        FINAL_FIVE
    }

    /**
     * 地图格爆炸范围预警单元。
     *
     * @param idx     格索引（{@code cy * MAP_COLS + cx}）
     * @param cx      格列坐标
     * @param cy      格行坐标
     * @param ownerId 参与该格范围的水泡主人编号（重叠时取引信最短、再取 id 最小者；0 为兜底）
     */
    public record BlastPreviewCell(int idx, int cx, int cy, int ownerId) {
    }

    /**
     * 顶部剩余时间显示秒数：向上取整 {@code ceil(remainMs / 1000)}（remainMs<0 按 0）。
     *
     * @param frame 渲染帧（可为 null）
     * @return 显示秒数
     */
    public static int displayedRemainSeconds(RenderFrame frame) {
        if (frame == null) {
            return 0;
        }
        return ceilSeconds(frame.getRemainMs());
    }

    /**
     * 将剩余毫秒格式化为 mm:ss（秒数向上取整，保证 1~999ms 显示 00:01 而不是 00:00）。
     *
     * @param remainMs 剩余毫秒
     * @return mm:ss 文本
     */
    public static String formatHudTime(int remainMs) {
        int seconds = ceilSeconds(remainMs);
        return String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    private static int ceilSeconds(int remainMs) {
        int remain = Math.max(0, remainMs);
        return (remain + 999) / 1000;
    }

    /**
     * 顶部剩余时间阶段：仅非同步帧且 phase==PLAYING 时生效；网络延迟但 phase 仍 PLAYING 同样按 remainMs 判断。
     * 显示秒数 31+ 或 0 → NORMAL；30~6 → BLINK；5~1 → FINAL_FIVE。
     *
     * @param frame 渲染帧（可为 null）
     * @return 阶段
     */
    public static HudTimeStage hudTimeStage(RenderFrame frame) {
        if (frame == null || frame.isSyncing() || frame.getPhase() != RenderFrame.PHASE_PLAYING) {
            return HudTimeStage.NORMAL;
        }
        int seconds = displayedRemainSeconds(frame);
        if (seconds >= 1 && seconds <= 5) {
            return HudTimeStage.FINAL_FIVE;
        }
        if (seconds >= 6 && seconds <= 30) {
            return HudTimeStage.BLINK;
        }
        return HudTimeStage.NORMAL;
    }

    /**
     * 是否处于低时间提醒阶段（30~6 或 5~1）。
     *
     * @param frame 渲染帧
     * @return 是否提醒
     */
    public static boolean isLowTimeReminder(RenderFrame frame) {
        return hudTimeStage(frame) != HudTimeStage.NORMAL;
    }

    /**
     * 顶部剩余时间字号：正常 15；低时间阶段固定为 16（+1，不再随时间摆动）。
     *
     * @param frame 渲染帧
     * @return 字号
     */
    public static int hudTimeFontSize(RenderFrame frame) {
        return hudTimeStage(frame) == HudTimeStage.NORMAL ? HUD_TIME_FONT_SIZE : HUD_TIME_FONT_SIZE + 1;
    }

    /**
     * 顶部剩余时间基础颜色：低时间提醒阶段为红色，否则白色。
     *
     * @param frame 渲染帧
     * @return 颜色
     */
    public static Color hudTimeColor(RenderFrame frame) {
        return hudTimeStage(frame) == HudTimeStage.NORMAL ? Color.WHITE : LOW_TIME_COLOR;
    }

    /**
     * 30~6 秒阶段数字闪烁不透明度：以约 500ms 间隔在 1.0（完整红色）与 0.3（明显变浅）之间切换；
     * 其他阶段恒为 1.0（不闪烁）。
     *
     * @param frame 渲染帧
     * @param nowMs 当前时间（毫秒）
     * @return 数字不透明度 [0,1]
     */
    public static float digitBlinkAlpha(RenderFrame frame, long nowMs) {
        if (hudTimeStage(frame) != HudTimeStage.BLINK) {
            return 1f;
        }
        long phase = Math.floorMod(nowMs / LOW_TIME_BLINK_PERIOD_MS, 2L);
        return phase == 0L ? 1f : 0.3f;
    }

    /**
     * 5~1 秒阶段数字弹跳缩放：每进入新整秒后 250ms 内从 1.0 放大到约 1.2 再回到 1.0；其余时间恒为 1.0。
     * 通过 remainMs 推算进入当前显示秒数后的经过时间（显示秒数 = ceil(remainMs/1000)）。
     *
     * @param frame 渲染帧
     * @return 数字缩放比例
     */
    public static float digitBounceScale(RenderFrame frame) {
        if (hudTimeStage(frame) != HudTimeStage.FINAL_FIVE) {
            return 1f;
        }
        int seconds = displayedRemainSeconds(frame);
        long elapsedMs = seconds * 1000L - frame.getRemainMs();
        if (elapsedMs <= 0L) {
            return 1f;
        }
        if (elapsedMs >= FINAL_FIVE_BOUNCE_MS) {
            return 1f;
        }
        double progress = elapsedMs / (double) FINAL_FIVE_BOUNCE_MS;
        return 1f + 0.2f * (float) Math.sin(Math.PI * progress);
    }

    private static Color withAlpha(Color c, float alpha) {
        int a = (int) Math.round(255 * Math.max(0f, Math.min(1f, alpha)));
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), a);
    }

    // ==================== 左下角玩家信息分段与拾取高亮（可单测） ====================

    /**
     * 左下角玩家信息行中的绘制分段。
     *
     * @param text          分段文本
     * @param highlightType 高亮属性类型（威力/水泡/速度）；null 表示始终使用基础色
     */
    public record PlayerInfoSegment(String text, bnb.common.ItemType highlightType) {
    }

    /**
     * 将玩家信息行拆分为分段（保持原有完整文本不变），仅属性分段携带对应 {@link bnb.common.ItemType}，
     * 用于只把对应的“威力 x / 水泡 x / 速度 x”变红而不整行变色。
     *
     * @param name 玩家昵称（不含“(你)”）
     * @param self 是否自己
     * @param p    玩家快照
     * @return 分段列表
     */
    public static List<PlayerInfoSegment> playerInfoSegments(String name, boolean self, RenderFrame.Player p) {
        List<PlayerInfoSegment> segments = new ArrayList<>();
        segments.add(new PlayerInfoSegment(name + (self ? " (你)" : ""), null));
        segments.add(new PlayerInfoSegment(" · " + (p.alive() ? "存活" : "阵亡") + " · ", null));
        segments.add(new PlayerInfoSegment("威力 " + p.power(), bnb.common.ItemType.POWER));
        segments.add(new PlayerInfoSegment(" · ", null));
        segments.add(new PlayerInfoSegment("水泡 " + p.maxBombs(), bnb.common.ItemType.BOMB));
        segments.add(new PlayerInfoSegment(" · ", null));
        segments.add(new PlayerInfoSegment("速度 " + p.speed(), bnb.common.ItemType.SPEED));
        segments.add(new PlayerInfoSegment(" · 击杀 " + p.kills(), null));
        return segments;
    }

    /**
     * 指定玩家的指定属性当前是否处于 2 秒拾取高亮窗口内。
     *
     * @param highlights 结构化拾取高亮列表
     * @param playerId   玩家编号
     * @param type       属性类型
     * @param nowMs      当前时间（毫秒）
     * @return 是否高亮
     */
    public static boolean isPickupHighlighted(List<ClientGameState.PickupHighlight> highlights,
                                              int playerId, bnb.common.ItemType type, long nowMs) {
        if (highlights == null || type == null) {
            return false;
        }
        for (ClientGameState.PickupHighlight h : highlights) {
            if (h.playerId() == playerId && h.itemType() == type && h.isActive(nowMs)) {
                return true;
            }
        }
        return false;
    }

    // ==================== 爆炸范围预警（可单测） ====================

    /**
     * 计算单个水泡的爆炸范围预警格：包含中心格；四向最远延伸 power 格；遇硬墙停止（不画墙）；
     * 遇软箱包含该格后停止；越界停止。只读当前地图字符串，不修改任何状态。
     *
     * @param cx      水泡所在格列
     * @param cy      水泡所在格行
     * @param power   水泡威力（<=0 时仅中心格）
     * @param ownerId 水泡主人编号
     * @param map     当前地图编码（可为 null/空，缺省按空地处理）
     * @return 预警格列表（中心格在前）
     */
    public static List<BlastPreviewCell> bombPreviewCells(int cx, int cy, int power, int ownerId, String map) {
        List<BlastPreviewCell> cells = new ArrayList<>();
        if (cx < 0 || cx >= GameConfig.MAP_COLS || cy < 0 || cy >= GameConfig.MAP_ROWS) {
            return cells;
        }
        cells.add(new BlastPreviewCell(cy * GameConfig.MAP_COLS + cx, cx, cy, ownerId));
        int[][] dirs = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
        for (int[] dir : dirs) {
            for (int step = 1; step <= power; step++) {
                int nx = cx + dir[0] * step;
                int ny = cy + dir[1] * step;
                if (nx < 0 || nx >= GameConfig.MAP_COLS || ny < 0 || ny >= GameConfig.MAP_ROWS) {
                    break;
                }
                int idx = ny * GameConfig.MAP_COLS + nx;
                char tile = map != null && idx < map.length() ? map.charAt(idx) : '0';
                if (tile == '1') {
                    break;
                }
                cells.add(new BlastPreviewCell(idx, nx, ny, ownerId));
                if (tile == '2') {
                    break;
                }
            }
        }
        return cells;
    }

    /**
     * 计算所有活跃水泡的爆炸范围预警（按当前地图 read-only 计算并叠加）。
     * 同一格被多个水泡范围覆盖时只保留一条：按引信剩余时间最短、再按水泡 id 最小者的主人色。
     *
     * @param frame 渲染帧（可为 null）
     * @return 去重后按格索引升序排列的预警格
     */
    public static List<BlastPreviewCell> computeBlastPreview(RenderFrame frame) {
        if (frame == null || frame.getBombs().isEmpty()) {
            return List.of();
        }
        String map = frame.getMap();
        Map<Integer, BlastPreviewCell> chosenCell = new HashMap<>();
        Map<Integer, Integer> chosenRemain = new HashMap<>();
        Map<Integer, Integer> chosenBombId = new HashMap<>();
        for (RenderFrame.Bomb bomb : frame.getBombs()) {
            for (BlastPreviewCell cell : bombPreviewCells(bomb.cx(), bomb.cy(), bomb.power(),
                    bomb.ownerId(), map)) {
                Integer key = cell.idx();
                Integer prevRemain = chosenRemain.get(key);
                Integer prevId = chosenBombId.get(key);
                boolean better = prevRemain == null
                        || bomb.remainMs() < prevRemain
                        || (bomb.remainMs() == prevRemain && bomb.id() < prevId);
                if (better) {
                    chosenCell.put(key, cell);
                    chosenRemain.put(key, bomb.remainMs());
                    chosenBombId.put(key, bomb.id());
                }
            }
        }
        List<BlastPreviewCell> result = new ArrayList<>(chosenCell.values());
        result.sort(Comparator.comparingInt(BlastPreviewCell::idx));
        return result;
    }

    /** 爆炸范围预警线条主色：复用对应水泡主人的浅色（ownerId=0 中性灰蓝兜底）。 */
    public static Color blastPreviewColor(int ownerId) {
        return bubbleFillColor(ownerId, false);
    }

    /** 爆炸范围预警线条深色细描边：与主色同色系的深色，保证在浅色地砖上可辨认。 */
    public static Color blastPreviewOutlineColor(int ownerId) {
        return bubbleOutlineColor(ownerId);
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
                drawBlastPreview(g2, boardX, boardY, frame);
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
            g2.setFont(uiFont(Font.BOLD, 16));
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

    /** 绘制所有活跃水泡的爆炸范围预警（仅轮廓线，不填充；位于地形之后、水泡与玩家之前）。 */
    private void drawBlastPreview(Graphics2D g2, int boardX, int boardY, RenderFrame frame) {
        List<BlastPreviewCell> cells = computeBlastPreview(frame);
        if (cells.isEmpty()) {
            return;
        }
        int tile = GameConfig.TILE_SIZE;
        for (BlastPreviewCell cell : cells) {
            double x = boardX + cell.cx() * tile + 4;
            double y = boardY + cell.cy() * tile + 4;
            RoundRectangle2D shape = new RoundRectangle2D.Double(x, y, tile - 8.0, tile - 8.0, 8, 8);
            // 先画同色系深色细描边保证浅色地砖上的对比度，再画水泡主人浅色主线
            g2.setStroke(new BasicStroke(3.6f));
            g2.setColor(blastPreviewOutlineColor(cell.ownerId()));
            g2.draw(shape);
            g2.setStroke(new BasicStroke(1.8f));
            g2.setColor(blastPreviewColor(cell.ownerId()));
            g2.draw(shape);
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
            Color fill = bubbleFillColor(bomb.ownerId(), flash);
            g2.setColor(new Color(fill.getRed(), fill.getGreen(), fill.getBlue(), flash ? 235 : 215));
            g2.fillOval(cx - r, cy - r, r * 2, r * 2);
            g2.setColor(bubbleOutlineColor(bomb.ownerId()));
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
            // 注：玩家本体颜色保持既有映射不变（id % 4）；水泡颜色通过 playerBaseColor 使用同一映射。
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
        HudTimeStage timeStage = hudTimeStage(frame);

        // 顶部左侧：剩余时间 mm:ss（秒数向上取整；30~6 秒仅数字闪烁，5~1 秒新整秒数字弹跳一次）
        g2.setFont(uiFont(timeStage == HudTimeStage.NORMAL ? Font.PLAIN : Font.BOLD, hudTimeFontSize(frame)));
        Color timeColor = hudTimeColor(frame);
        String labelText = "剩余时间 ";
        String digitsText = syncing ? "--:--" : formatHudTime(frame.getRemainMs());
        int timeX = 12;
        int timeBaseline = 26;
        g2.setColor(timeColor);
        g2.drawString(labelText, timeX, timeBaseline);
        int digitsX = timeX + g2.getFontMetrics().stringWidth(labelText);
        if (timeStage == HudTimeStage.BLINK) {
            g2.setColor(withAlpha(timeColor, digitBlinkAlpha(frame, nowMs)));
            g2.drawString(digitsText, digitsX, timeBaseline);
        } else if (timeStage == HudTimeStage.FINAL_FIVE) {
            float scale = digitBounceScale(frame);
            if (Math.abs(scale - 1f) > 0.001f) {
                int digitsWidth = g2.getFontMetrics().stringWidth(digitsText);
                int ascent = g2.getFontMetrics().getAscent();
                AffineTransform old = g2.getTransform();
                g2.translate(digitsX + digitsWidth / 2.0, timeBaseline - ascent / 2.0);
                g2.scale(scale, scale);
                g2.drawString(digitsText, -digitsWidth / 2, ascent / 2);
                g2.setTransform(old);
            } else {
                g2.drawString(digitsText, digitsX, timeBaseline);
            }
        } else {
            g2.drawString(digitsText, digitsX, timeBaseline);
        }

        // 顶部右侧：同步/网络状态（为全局背景音按钮让位）
        g2.setFont(uiFont(Font.PLAIN, 17));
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
        int netRight = width - HUD_RIGHT_RESERVED_WIDTH;
        g2.drawString(netText, Math.max(12, netRight - netWidth), 26);

        // 底部玩家信息（昵称 · 状态 · 属性）：字号与行距保持上一版不变；仅拾取对应属性分段变红 2 秒
        g2.setFont(uiFont(Font.PLAIN, PLAYER_INFO_FONT_SIZE));
        if (!syncing) {
            List<RenderFrame.Player> players = frame.getPlayers();
            int lineHeight = PLAYER_INFO_LINE_HEIGHT;
            int baseY = height - 32 - Math.max(0, players.size() - 1) * lineHeight;
            List<ClientGameState.PickupHighlight> highlights = state.getPickupHighlights();
            for (int i = 0; i < players.size(); i++) {
                RenderFrame.Player p = players.get(i);
                Color baseColor = p.alive() ? Color.WHITE : new Color(180, 184, 190);
                int x = 12;
                int y = baseY + i * lineHeight;
                for (PlayerInfoSegment segment : playerInfoSegments(state.getName(p.id()), p.id() == state.getSelfId(), p)) {
                    boolean highlighted = segment.highlightType() != null
                            && isPickupHighlighted(highlights, p.id(), segment.highlightType(), nowMs);
                    g2.setColor(highlighted ? PICKUP_HIGHLIGHT_COLOR : baseColor);
                    g2.drawString(segment.text(), x, y);
                    x += g2.getFontMetrics().stringWidth(segment.text());
                }
            }
        }

        // 最底部常驻操作说明
        g2.setFont(uiFont(Font.PLAIN, 16));
        String hint = HUD_HINT_TEXT;
        int hintWidth = g2.getFontMetrics().stringWidth(hint);
        g2.setColor(new Color(220, 228, 238));
        g2.drawString(hint, Math.max(8, (width - hintWidth) / 2), height - 10);

        // 事件日志（HUD 角落，数秒后淡出）
        if (logs != null && !logs.isEmpty()) {
            g2.setFont(uiFont(Font.PLAIN, 16));
            int y = 56;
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
                y += 20;
            }
        }

        // 中央提示：倒计时 3/2/1、“开始！”约 500ms、同步中/phase=2
        if (syncing || frame.getPhase() == RenderFrame.PHASE_OVER) {
            drawCenterText(g2, "正在同步…", boardX, boardY, width, height, 33, new Color(230, 236, 244, 210));
        } else if (frame.getPhase() == RenderFrame.PHASE_COUNTDOWN) {
            if (frame.getPlayStartedAtMs() >= 0 && nowMs - frame.getPlayStartedAtMs() <= 500) {
                drawCenterText(g2, "开始！", boardX, boardY, width, height, 47, new Color(255, 240, 160));
            } else {
                int sec = (int) Math.ceil(Math.max(0, frame.getRemainMs()) / 1000.0);
                if (sec < 1) {
                    sec = 1;
                }
                drawCenterText(g2, String.valueOf(sec), boardX, boardY, width, height, 75, Color.WHITE);
            }
        } else if (frame.getPhase() == RenderFrame.PHASE_PLAYING) {
            if (frame.getPlayStartedAtMs() >= 0 && nowMs - frame.getPlayStartedAtMs() >= 0
                    && nowMs - frame.getPlayStartedAtMs() <= 500) {
                drawCenterText(g2, "开始！", boardX, boardY, width, height, 47, new Color(255, 240, 160));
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
