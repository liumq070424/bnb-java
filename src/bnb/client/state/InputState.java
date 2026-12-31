package bnb.client.state;

import bnb.common.Direction;
import bnb.common.Message;
import bnb.common.MessageType;

import java.awt.event.KeyEvent;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 客户端键盘输入状态机（C-07，接口约定 §5.1）。
 *
 * <p>维护方向键（↑/↓/←/→）的引用计数与放炸弹键（空格）的按下沿（W/S/A/D 与 J 仅保留为不展示的兼容别名）：
 * <ul>
 *   <li>同方向两个等价键同时按下只发送一次 {@code MOVE|dir|1}，全部松开才发送一次 {@code MOVE|dir|0}；</li>
 *   <li>放炸弹按下沿只发送一次 {@code BOMB}，按住（含系统自动重复）不重复触发；</li>
 *   <li>发送门控：仅 {@code active}（当前界面为 GAME）、最新快照 {@code phase=PLAYING} 且自己 {@code alive=1} 时发送；</li>
 *   <li>倒计时阶段仍记录本地按键状态但不发送，进入 PLAYING 时仍按住的旧键不补发；</li>
 *   <li>失焦/切出 GAME/结算：{@link #releaseAll()} 清空按键状态，并对之前已发送按下且仍按着的方向补发
 *       {@code MOVE|dir|0}（连接仍在时）；死亡（{@code onSnapshot()} 检测到 alive=0）只清空本地状态、不补发；</li>
 *   <li>所有消息不带 {@code playerId}。</li>
 * </ul>
 */
public final class InputState {

    private final ClientGameState state;
    private final Consumer<Message> sender;
    private final BooleanSupplier connectedCheck;

    /** 当前已按下的物理键（去重系统 keyPressed 自动重复）。 */
    private final Set<Integer> pressedKeys = new HashSet<>();

    /** 各方向当前按下的等价键数量。 */
    private final Map<Direction, Integer> directionCounts = new EnumMap<>(Direction.class);

    /** 已向服务端发送按下（尚未发送松开）的方向。 */
    private final Map<Direction, Boolean> sentDown = new EnumMap<>(Direction.class);

    /** 当前按下的放炸弹物理键数量（空格/J）。 */
    private int bombKeysDown = 0;

    /** 是否处于 GAME 界面（默认 true 便于独立单测；MainFrame 在非 GAME 时置 false）。 */
    private boolean active = true;

    /**
     * 创建输入状态机（视为连接始终可用，便于单测）。
     *
     * @param state  对局状态模型（读取最新快照 phase/自己 alive）
     * @param sender 消息发送回调（通常为 {@code GameClient::send}）
     */
    public InputState(ClientGameState state, Consumer<Message> sender) {
        this(state, sender, () -> true);
    }

    /**
     * 创建输入状态机。
     *
     * @param state           对局状态模型
     * @param sender          消息发送回调
     * @param connectedCheck  连接是否仍在（补发松开按键前检查）
     */
    public InputState(ClientGameState state, Consumer<Message> sender, BooleanSupplier connectedCheck) {
        this.state = Objects.requireNonNull(state, "state");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.connectedCheck = Objects.requireNonNull(connectedCheck, "connectedCheck");
    }

    // ==================== 键位映射 ====================

    /** 物理键码到方向：↑/W→U、↓/S→D、←/A→L、→/D→R；非方向键返回 null。 */
    public static Direction directionForKey(int keyCode) {
        return switch (keyCode) {
            case KeyEvent.VK_UP, KeyEvent.VK_W -> Direction.UP;
            case KeyEvent.VK_DOWN, KeyEvent.VK_S -> Direction.DOWN;
            case KeyEvent.VK_LEFT, KeyEvent.VK_A -> Direction.LEFT;
            case KeyEvent.VK_RIGHT, KeyEvent.VK_D -> Direction.RIGHT;
            default -> null;
        };
    }

    /** 是否为放炸弹键（空格/J）。 */
    public static boolean isBombKey(int keyCode) {
        return keyCode == KeyEvent.VK_SPACE || keyCode == KeyEvent.VK_J;
    }

    // ==================== 界面/快照生命周期 ====================

    /**
     * 设置是否处于 GAME 界面。切出 GAME（active=false）时调用 {@link #releaseAll()}
     * 清空按键状态并对已发送按下的方向补发松开。
     */
    public void setActive(boolean active) {
        if (!active) {
            releaseAll();
        }
        this.active = active;
    }

    public boolean isActive() {
        return active;
    }

    /** 进入新对局/重置本地状态（不补发松开）。 */
    public void reset() {
        clearLocal();
    }

    /**
     * 快照更新后调用：若最新快照中自己已阵亡（alive=0），只清空本地按键状态并停止发送，不补发 MOVE|0。
     */
    public void onSnapshot() {
        if (isSelfDead()) {
            clearLocal();
        }
    }

    /**
     * 失焦/切出 GAME/结算：清空按键状态，并对之前已发送按下且仍按着的方向补发 {@code MOVE|dir|0}
     * （仅当连接仍在时）。放炸弹状态清零。
     */
    public void releaseAll() {
        boolean connected = connectedCheck.getAsBoolean();
        for (Direction dir : Direction.values()) {
            if (Boolean.TRUE.equals(sentDown.get(dir)) && connected) {
                sender.accept(moveMessage(dir, false));
            }
        }
        clearLocal();
    }

    private void clearLocal() {
        pressedKeys.clear();
        directionCounts.clear();
        sentDown.clear();
        bombKeysDown = 0;
    }

    // ==================== 按键事件 ====================

    /**
     * 按键按下（Java KeyListener 的 keyPressed；自动重复事件会被去重）。
     *
     * @param keyCode {@link KeyEvent} 键码
     */
    public void keyPressed(int keyCode) {
        if (isSelfDead()) {
            clearLocal();
            return;
        }
        if (!pressedKeys.add(keyCode)) {
            return; // 已按下/系统自动重复
        }
        Direction dir = directionForKey(keyCode);
        if (dir != null) {
            int count = directionCounts.getOrDefault(dir, 0) + 1;
            directionCounts.put(dir, count);
            if (count == 1 && canSendInput()) {
                sender.accept(moveMessage(dir, true));
                sentDown.put(dir, true);
            }
            return;
        }
        if (isBombKey(keyCode)) {
            boolean wasNone = bombKeysDown == 0;
            bombKeysDown++;
            if (wasNone && canSendInput()) {
                sender.accept(new Message(MessageType.BOMB));
            }
        }
    }

    /**
     * 按键松开（Java KeyListener 的 keyReleased）。
     *
     * @param keyCode {@link KeyEvent} 键码
     */
    public void keyReleased(int keyCode) {
        if (isSelfDead()) {
            clearLocal();
            return;
        }
        if (!pressedKeys.remove(keyCode)) {
            return; // 未按下/重复松开
        }
        Direction dir = directionForKey(keyCode);
        if (dir != null) {
            int count = directionCounts.getOrDefault(dir, 1) - 1;
            if (count > 0) {
                directionCounts.put(dir, count);
                return;
            }
            directionCounts.remove(dir);
            if (Boolean.TRUE.equals(sentDown.get(dir))) {
                sentDown.put(dir, false);
                if (canSendInput()) {
                    sender.accept(moveMessage(dir, false));
                }
            }
            return;
        }
        if (isBombKey(keyCode) && bombKeysDown > 0) {
            bombKeysDown--;
        }
    }

    // ==================== 门控与状态判断 ====================

    private boolean canSendInput() {
        if (!active || !connectedCheck.getAsBoolean()) {
            return false;
        }
        RenderFrame latest = state.getLatestSnapshot();
        if (latest == null || latest.getPhase() != RenderFrame.PHASE_PLAYING) {
            return false;
        }
        RenderFrame.Player self = latest.findPlayer(state.getSelfId());
        return self != null && self.alive();
    }

    private boolean isSelfDead() {
        RenderFrame latest = state.getLatestSnapshot();
        if (latest == null) {
            return false;
        }
        RenderFrame.Player self = latest.findPlayer(state.getSelfId());
        return self != null && !self.alive();
    }

    private static Message moveMessage(Direction dir, boolean down) {
        return new Message(MessageType.MOVE, String.valueOf(dir.getCode()), down ? "1" : "0");
    }
}
