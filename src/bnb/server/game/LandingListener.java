package bnb.server.game;

/**
 * 玩家落位事件回调（S-07 产出，供 S-10 拾取道具）。
 *
 * <p>玩家每完整落到一格（移动结束、落位到目标格）时触发一次；起步、被阻挡原地等待、
 * 死亡冻结均不触发。回调在对局线程（{@link GameRoom#tick()} 内）同步执行。
 */
@FunctionalInterface
public interface LandingListener {

    /** 默认空实现。 */
    LandingListener NONE = (playerId, cellX, cellY) -> {
    };

    /**
     * 玩家落到一格。
     *
     * @param playerId 玩家编号
     * @param cellX    落位格列坐标
     * @param cellY    落位格行坐标
     */
    void onLanded(int playerId, int cellX, int cellY);
}
