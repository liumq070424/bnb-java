package bnb.server.lobby;

/**
 * 房间状态机（S-04，接口约定 §5.3 / §7.5）。
 *
 * <p>状态流转：{@link #WAITING} →（房主开局）→ {@link #PLAYING} →（回合结束）→ {@link #RESULT}
 * →（全员返回 / 结算超时）→ {@link #WAITING}。其中 PLAYING → RESULT 与 RESULT → WAITING 的完整流程由 S-12 实现。
 */
public enum RoomState {

    /** 等待中：可加入、可准备、房主可开局。 */
    WAITING,

    /** 对局进行中：不可加入。 */
    PLAYING,

    /** 结算中：不可加入，成员可返回房间。 */
    RESULT
}
