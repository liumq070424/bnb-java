package bnb.server.game;

/**
 * 水泡占用查询（S-07 移动碰撞判定的可注入依赖）。
 *
 * <p>移动判定在起步/每一步落位后查询目标格是否存在活跃水泡。S-06/S-07 阶段默认实现为
 * {@link #NONE}（场上无泡）；S-08 实现 {@code BombManager} 后注入真实查询（由 {@code BombManager}
 * 实现本接口或提供方法引用 {@code bombs::hasBombAt}）。
 */
@FunctionalInterface
public interface BombOccupancy {

    /** 默认空实现：任何格都没有活跃水泡。 */
    BombOccupancy NONE = (x, y) -> false;

    /**
     * 判断指定格是否存在活跃水泡。
     *
     * @param x 格列坐标
     * @param y 格行坐标
     * @return 存在活跃水泡返回 {@code true}
     */
    boolean hasBombAt(int x, int y);
}
