package bnb.server.game;

import bnb.common.Message;

/**
 * 对局广播回调（S-06 最小广播接口）。
 *
 * <p>由 {@link GameRoom} 在调度线程内调用，用于把 {@code STATE} 等消息交给 {@code Room} 入队广播；
 * 回调实现只允许做非阻塞的 {@code ClientConnection.send} 入队。
 *
 * <p>S-11 / S-12 实现回合结束时将在此基础上扩展 {@code onRoundOver(RoundResult)} 回调。
 */
@FunctionalInterface
public interface RoundListener {

    /**
     * 广播一条对局消息（当前为 {@code STATE} 快照）。
     *
     * @param message 待广播消息
     */
    void broadcast(Message message);
}
