package bnb.client.net;

import bnb.common.Message;

/**
 * 客户端网络事件回调接口（C-01，接口约定 §8.1）。
 *
 * <p>所有回调均在 Swing 事件调度线程（EDT）上调用，监听器实现方可以安全操作 Swing 组件。
 */
public interface ClientListener {

    /** 连接建立成功（在 EDT 上回调）。 */
    void onConnected();

    /**
     * 收到一条服务端合法消息（在 EDT 上回调）。
     *
     * @param msg 解码成功的消息
     */
    void onMessage(Message msg);

    /**
     * 连接断开（在 EDT 上回调，每次连接至多一次）。
     *
     * @param reason 断开原因：{@code SERVER_CLOSED} / {@code TIMEOUT} / {@code WINDOW_CLOSED} /
     *               服务端 {@code KICKED} 的 reason 等
     */
    void onDisconnected(String reason);
}
