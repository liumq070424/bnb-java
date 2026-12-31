package bnb.client.ui;

import bnb.common.Message;
import bnb.common.MessageType;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 赛前规则介绍（{@link GameRulesPanel} / {@link RoomPanel}）测试：
 * 首次进入房间自动显示、规则页期间准备/开始不可用、点击“我已知晓”恢复、同一房间结算返回不重复、
 * 离开再加入重新显示、三类道具/上限 5/30%/初始 1 文案、玩家可见文案不含 WASD/J，
 * 以及 headless 自绘与动画定时任务不泄漏。
 *
 * <p>运行方式：{@code java -cp "out;out-test" bnb.client.ui.GameRulesPanelTest}。
 */
public final class GameRulesPanelTest {

    private static int passed = 0;
    private static int failed = 0;

    private GameRulesPanelTest() {
    }

    public static void main(String[] args) {
        try {
            testFirstRoomEntryShowsRulesAndBlocksReadyStart();
            testSameRoomReturnNoRepeatAndLeaveRejoinShowsAgain();
            testRuleContentItemsLimitsAndNoHiddenKeys();
            testHeadlessDrawAndAnimationNoLeak();
        } catch (Throwable t) {
            failed++;
            System.out.println("[FAIL] GameRulesPanelTest 异常: " + t);
            t.printStackTrace(System.out);
        }

        System.out.println("========================================");
        System.out.println("GameRulesPanelTest 汇总：通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 房主首次进入房间自动弹出规则页：开始按钮不可用且 submit 被阻止；点击“我已知晓”后恢复。 */
    private static void testFirstRoomEntryShowsRulesAndBlocksReadyStart() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7",
                    "7:alice:0;8:bob:1"));
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            check("首次进入房间自动显示规则页", room.isRulesVisible(), "");
            check("规则页组件可见", room.getRulesPanel().isVisible(), "");
            check("规则页期间房主开始按钮不可用", room.isStartButtonVisible()
                    && !room.isStartButtonEnabled(), "");
            assertEquals("规则页期间提示先阅读规则", "请先阅读并确认游戏规则", room.getHintText());
            assertEquals("规则页期间提交开始不发 START_GAME（次数）", 0,
                    client.sentOfType(MessageType.START_GAME).size());
            room.submitStart();
            room.getStartButton().doClick();
            assertEquals("规则页期间点击开始不发 START_GAME", 0,
                    client.sentOfType(MessageType.START_GAME).size());
            // 点击“我已知晓”后恢复
            room.getRulesPanel().getAcknowledgeButton().doClick();
            check("点击我已知晓后规则页关闭", !room.isRulesVisible(), "");
            check("关闭后规则页组件隐藏", !room.getRulesPanel().isVisible(), "");
            check("关闭后满足条件开始按钮恢复可用", room.isStartButtonEnabled(), "");
            assertEquals("关闭后提示清空", "", room.getHintText());
            room.getStartButton().doClick();
            assertEquals("关闭后点击开始发送 START_GAME", 1,
                    client.sentOfType(MessageType.START_GAME).size());
        });
        edtRun(frame::shutdown);

        // 非房主：规则页期间准备按钮不可用，点击不发送 READY；确认后恢复可点并发送 READY|1
        TestGameClient client2 = new TestGameClient();
        client2.connected = true;
        MainFrame frame2 = edt(() -> new MainFrame(client2, false));
        edtRun(() -> {
            frame2.setNickname("bob");
            frame2.onMessage(new Message(MessageType.LOGIN_OK, "8"));
            frame2.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7",
                    "7:alice:0;8:bob:0"));
        });
        edtRun(() -> {
            RoomPanel room = frame2.getRoomPanel();
            check("非房主首次进入也显示规则页", room.isRulesVisible(), "");
            check("规则页期间准备按钮不可用", room.isReadyButtonVisible()
                    && !room.isReadyButtonEnabled(), "");
            room.submitReady();
            room.getReadyButton().doClick();
            assertEquals("规则页期间不发 READY", 0, client2.sentOfType(MessageType.READY).size());
            room.getRulesPanel().getAcknowledgeButton().doClick();
            check("确认后准备按钮恢复", room.isReadyButtonEnabled(), "");
            room.submitReady();
            assertEquals("确认后准备发送 READY|1", 1, client2.sentOfType(MessageType.READY).size());
            assertEquals("READY 字段为 1", "1", client2.lastSent().getField(0));
        });
        edtRun(frame2::shutdown);
    }

    /** 同一房间从结算返回不重复自动弹出；离开房间再加入（含同房间）重新显示。 */
    private static void testSameRoomReturnNoRepeatAndLeaveRejoinShowsAgain() {
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0;8:bob:0"));
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            check("首次进入显示规则页", room.isRulesVisible(), "");
            room.getRulesPanel().getAcknowledgeButton().doClick();
            check("确认后规则页关闭", !room.isRulesVisible(), "");
        });
        // 开局→结算→返回同一房间：不重复弹出
        edtRun(() -> {
            frame.onMessage(new Message(MessageType.GAME_START, "3000", "180000"));
            frame.onMessage(new Message(MessageType.GAME_OVER, "LAST_SURVIVOR", "7",
                    "7,1,120000,1;8,0,100000,0"));
        });
        edtRun(() -> {
            frame.sendBackToRoom();
            frame.onMessage(new Message(MessageType.ROOM_UPDATE, "1", "roomA", "7", "7:alice:0;8:bob:0"));
        });
        edtRun(() -> {
            RoomPanel room = frame.getRoomPanel();
            assertEquals("结算返回房间", MainFrame.Screen.ROOM, frame.getCurrentScreen());
            check("同一房间结算返回不重复自动弹出规则", !room.isRulesVisible(), "");
            room.getStartButton(); // 面板已恢复
        });
        // 离开房间 → 加入新房间：重新显示
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LEFT, "1")));
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_JOINED, "2", "roomB", "7",
                "7:alice:0;8:bob:0")));
        edtRun(() -> {
            check("离开后加入新房间重新显示规则页", frame.getRoomPanel().isRulesVisible(), "");
            frame.getRoomPanel().getRulesPanel().getAcknowledgeButton().doClick();
            check("新房间确认后关闭", !frame.getRoomPanel().isRulesVisible(), "");
        });
        // 离开后再加入同一房间号也重新显示
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_LEFT, "2")));
        edtRun(() -> frame.onMessage(new Message(MessageType.ROOM_JOINED, "2", "roomB", "7",
                "7:alice:0;8:bob:0")));
        edtRun(() -> {
            check("离开后再加入同一房间重新显示规则页", frame.getRoomPanel().isRulesVisible(), "");
            frame.getRoomPanel().getRulesPanel().getAcknowledgeButton().doClick();
        });
        edtRun(frame::shutdown);
    }

    /** 3 个页签/规则块、三类道具 P/B/S 与上限 5/初始 1/30%、胜负说明；可见文案不含 WASD 与 J。 */
    private static void testRuleContentItemsLimitsAndNoHiddenKeys() {
        GameRulesPanel rules = new GameRulesPanel();
        assertEquals("规则页签数量 3", 3, rules.getTabs().getTabCount());
        assertEquals("页签1移动", GameRulesPanel.TAB_MOVE, rules.getTabs().getTitleAt(0));
        assertEquals("页签2水泡/炸弹", GameRulesPanel.TAB_BOMB, rules.getTabs().getTitleAt(1));
        assertEquals("页签3道具", GameRulesPanel.TAB_ITEM, rules.getTabs().getTitleAt(2));
        assertEquals("确认按钮文案", "我已知晓", rules.getAcknowledgeButton().getText());

        String move = rules.getRuleText(0);
        check("移动规则含方向键移动", move.contains("方向键移动"), move);
        check("移动规则含按住连续移动/松开停止", move.contains("按住连续移动") && move.contains("松开停止"), move);
        check("移动规则含撞墙或木箱停下", move.contains("撞墙或木箱会停下"), move);
        String bomb = rules.getRuleText(1);
        check("水泡规则含空格键放置", bomb.contains("按空格键在脚下放置水泡"), bomb);
        check("水泡规则含 3 秒后爆炸", bomb.contains("3 秒后爆炸"), bomb);
        check("水泡规则含十字/四个方向延伸", bomb.contains("水柱会向四个方向延伸"), bomb);
        check("水泡规则含挡住移动/自己也会被炸到",
                bomb.contains("水泡会挡住移动") && bomb.contains("自己也会被炸到"), bomb);
        String item = rules.getRuleText(2);
        check("道具规则含木箱 30% 概率掉落", item.contains("30%") && item.contains("木箱被炸"), item);
        check("道具规则含走到道具格自动拾取", item.contains("走到道具格自动拾取"), item);
        check("道具规则含 P 爆炸范围 +1", item.contains("P") && item.contains("爆炸范围 +1"), item);
        check("道具规则含 B 水泡数 +1", item.contains("B") && item.contains("水泡数 +1"), item);
        check("道具规则含 S 移动速度 +1", item.contains("S") && item.contains("移动速度 +1"), item);
        check("道具规则含上限均为 5", item.contains("上限均为 5"), item);
        check("道具规则含初始均为 1", item.contains("初始均为 1"), item);
        check("底部胜负说明完整",
                GameRulesPanel.WIN_RULE_TEXT.contains("180 秒")
                        && GameRulesPanel.WIN_RULE_TEXT.contains("最后存活者获胜")
                        && GameRulesPanel.WIN_RULE_TEXT.contains("同归于尽")
                        && GameRulesPanel.WIN_RULE_TEXT.contains("平局"), GameRulesPanel.WIN_RULE_TEXT);
        // 玩家可见文案不含 WASD/J 键位主操作；游戏 HUD 操作说明统一为方向键/空格
        for (String text : GameRulesPanel.visibleRuleTexts()) {
            check("规则文案不含 WASD：" + text, !text.toUpperCase().contains("WASD"), text);
            check("规则文案不含 J 键位：" + text, !text.contains("J") && !text.contains("j"), text);
            check("规则文案不含 emoji：" + text, !hasEmoji(text), text);
        }
        check("HUD 底部操作说明为方向键移动、空格放水泡",
                "方向键移动、空格放水泡".equals(BoardRenderer.HUD_HINT_TEXT)
                        && !BoardRenderer.HUD_HINT_TEXT.contains("WASD")
                        && !BoardRenderer.HUD_HINT_TEXT.contains("J"), BoardRenderer.HUD_HINT_TEXT);
        // 三类道具图形面板均可获取
        check("三个规则图形面板存在", rules.getAnimationPanel(0) != null
                && rules.getAnimationPanel(1) != null && rules.getAnimationPanel(2) != null, "");
    }

    /** 三个规则动画/图形 headless 绘制不抛异常且有可见内容；Timer 在关闭/离开/显式停止后不残留。 */
    private static void testHeadlessDrawAndAnimationNoLeak() {
        GameRulesPanel rules = edt(GameRulesPanel::new);
        edtRun(() -> {
            rules.setSize(760, 520);
            rules.doLayout();
            rules.showRules();
            check("headless 下未真正显示不启动自动动画（无泄漏）", !rules.isAnimationRunning(), "");
            long[] phases = {0L, 1000L, 3000L, 3200L, 1400L};
            for (int tab = 0; tab < 3; tab++) {
                JComponent anim = rules.getAnimationPanel(tab);
                anim.setSize(700, 230);
                for (long phase : phases) {
                    rules.setAnimationPhaseForTest(phase);
                    BufferedImage img = new BufferedImage(700, 230, BufferedImage.TYPE_INT_ARGB);
                    Graphics2D g2 = img.createGraphics();
                    try {
                        anim.paint(g2);
                    } finally {
                        g2.dispose();
                    }
                    check("规则动画 tab=" + tab + " phase=" + phase + " headless 绘制成功",
                            img != null && hasVisibleGraphics(img), "");
                }
            }
            // 显式启动/停止定时任务：不泄漏
            rules.startAnimation();
            check("显式启动后动画任务运行", rules.isAnimationRunning(), "");
            rules.stopAnimation();
            check("停止后动画任务结束", !rules.isAnimationRunning(), "");
            rules.showRules();
            rules.hideRules();
            check("显示/关闭规则页后无动画任务泄漏", !rules.isAnimationRunning(), "");
            rules.startAnimation();
            rules.hideRules();
            check("关闭规则页必须停止动画任务", !rules.isAnimationRunning(), "");
        });

        // 房间内规则页：关闭/离开房间/窗口关闭后定时任务停止（headless 自动不启动，显式启动则可验证停止）
        TestGameClient client = new TestGameClient();
        client.connected = true;
        MainFrame frame = edt(() -> new MainFrame(client, false));
        edtRun(() -> {
            frame.setNickname("alice");
            frame.onMessage(new Message(MessageType.LOGIN_OK, "7"));
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0"));
            RoomPanel room = frame.getRoomPanel();
            check("房间首入规则页打开", room.isRulesVisible(), "");
            room.getRulesPanel().startAnimation();
            check("房间规则动画启动", room.getRulesPanel().isAnimationRunning(), "");
            room.getRulesPanel().getAcknowledgeButton().doClick();
            check("点击我已知晓后房间规则动画停止", !room.getRulesPanel().isAnimationRunning(), "");
            // 离开房间也停止
            frame.onMessage(new Message(MessageType.ROOM_JOINED, "1", "roomA", "7", "7:alice:0"));
            // 重复 ROOM_JOINED 被忽略；通过 ROOM_LEFT 离开房间
            frame.onMessage(new Message(MessageType.ROOM_LEFT, "1"));
            check("离开房间后房间规则动画停止", !frame.getRoomPanel().getRulesPanel().isAnimationRunning(), "");
        });
        edtRun(frame::shutdown);
    }

    // ---------------- 辅助 ----------------

    private static boolean hasEmoji(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (cp >= 0x1F000 && cp <= 0x1FAFF) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean hasVisibleGraphics(BufferedImage img) {
        int bg = img.getRGB(0, 0);
        int diff = 0;
        for (int y = 0; y < img.getHeight(); y += 4) {
            for (int x = 0; x < img.getWidth(); x += 4) {
                if (img.getRGB(x, y) != bg) {
                    diff++;
                }
            }
        }
        return diff > 50;
    }

    private static <T> T edt(java.util.concurrent.Callable<T> action) {
        AtomicReference<T> ref = new AtomicReference<>();
        AtomicReference<RuntimeException> err = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    ref.set(action.call());
                } catch (RuntimeException e) {
                    err.set(e);
                } catch (Exception e) {
                    err.set(new RuntimeException(e));
                }
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        if (err.get() != null) {
            throw err.get();
        }
        return ref.get();
    }

    private static void edtRun(Runnable action) {
        edt(() -> {
            action.run();
            return null;
        });
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name + (detail.isEmpty() ? "" : " -> " + detail));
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
