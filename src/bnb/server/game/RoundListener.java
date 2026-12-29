package bnb.server.game;

import bnb.common.Message;

/**
 * 对局广播与回合结束回调（S-06 最小广播接口；S-11 扩展 {@link #onRoundOver(RoundResult)}）。
 *
 * <p>由 {@link GameRoom} 在调度线程内调用，用于把 {@code STATE}/{@code DEAD} 等消息交给 {@code Room}
 * 入队广播；回调实现只允许做非阻塞的 {@code ClientConnection.send} 入队。
 *
 * <p>为兼容只实现 {@link #broadcast(Message)} 的测试监听器，{@link #onRoundOver(RoundResult)}
 * 提供默认空实现；生产环境 {@code Room} 的监听器必须覆盖（由 {@code Room} 广播
 * {@code GAME_OVER|reason|winner|stats}）。
 */
@FunctionalInterface
public interface RoundListener {

    /**
     * 广播一条对局消息（{@code STATE} 快照、{@code DEAD} 通知）。
     *
     * @param message 待广播消息
     */
    void broadcast(Message message);

    /**
     * 回合结束回调（每局至多一次）：由 {@code Room} 广播 {@code GAME_OVER}。
     *
     * <p>调用时本 tick 的最终 {@code STATE}（若存在）与 {@code DEAD} 均已通过
     * {@link #broadcast(Message)} 发出；默认空实现。
     *
     * @param result 回合结算结果
     */
    default void onRoundOver(RoundResult result) {
    }
}
