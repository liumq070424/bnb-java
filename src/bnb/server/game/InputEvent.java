package bnb.server.game;

import bnb.common.Direction;

/**
 * 对局输入事件（S-06 输入队列元素，接口约定 §7.6）。
 *
 * <p>由任意线程通过 {@link GameRoom#enqueueInput(int, bnb.common.Message)} 或
 * {@link GameRoom#onPlayerLeft(int)} 投递，在 tick 开头由调度线程统一消费。
 */
public sealed interface InputEvent permits InputEvent.Move, InputEvent.Bomb, InputEvent.PlayerLeft {

    /**
     * 移动按键状态变化。
     *
     * @param playerId 操作者玩家编号
     * @param dir      方向
     * @param down     true 按下 / false 松开
     */
    record Move(int playerId, Direction dir, boolean down) implements InputEvent {
    }

    /**
     * 放置水泡请求。
     *
     * @param playerId 操作者玩家编号
     */
    record Bomb(int playerId) implements InputEvent {
    }

    /**
     * 玩家离开事件（S-12 接入）。
     *
     * @param playerId 离开的玩家编号
     */
    record PlayerLeft(int playerId) implements InputEvent {
    }
}
