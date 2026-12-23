package bnb.server.game;

import bnb.common.ItemType;

/**
 * 玩家拾取道具事件回调（S-10；供测试与日志使用）。
 *
 * <p>道具被成功拾取（无论属性是否已达上限）时触发一次；回调在对局线程同步执行。
 */
@FunctionalInterface
public interface PickupListener {

    /** 默认空实现。 */
    PickupListener NONE = (playerId, type) -> {
    };

    /**
     * 玩家拾取了一个道具。
     *
     * @param playerId 玩家编号
     * @param type     道具类型
     */
    void onPickup(int playerId, ItemType type);
}
