package bnb.server.game;

/**
 * 软箱被水柱摧毁的回调（S-09 产出，供 S-10 道具掉落判定使用）。
 *
 * <p>每摧毁一个软箱触发一次；回调在对局线程（{@link ExplosionSystem#process} 内）同步执行。
 * 本任务只记录与回调，不生成道具。
 */
@FunctionalInterface
public interface BoxDestroyedListener {

    /** 默认空实现。 */
    BoxDestroyedListener NONE = (x, y) -> {
    };

    /**
     * 软箱在指定格被摧毁。
     *
     * @param x 格列坐标
     * @param y 格行坐标
     */
    void onBoxDestroyed(int x, int y);
}
