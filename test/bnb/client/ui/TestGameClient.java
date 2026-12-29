package bnb.client.ui;

import bnb.client.net.ClientListener;
import bnb.client.net.GameClient;
import bnb.common.Message;
import bnb.common.MessageType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 测试用 {@link GameClient} 桩：不建立真实网络连接，记录发送/关闭/连接调用，可配置连接失败。
 */
final class TestGameClient extends GameClient {

    final List<Message> sent = Collections.synchronizedList(new ArrayList<>());
    final List<String> closeReasons = Collections.synchronizedList(new ArrayList<>());
    final List<String> connectCalls = Collections.synchronizedList(new ArrayList<>());

    volatile boolean connected = false;
    volatile String connectedHost = null;
    volatile int connectedPort = 0;
    volatile IOException connectFailure = null;
    volatile long connectDelayMs = 0L;

    TestGameClient() {
        super(new ClientListener() {
            @Override
            public void onConnected() {
            }

            @Override
            public void onMessage(Message msg) {
            }

            @Override
            public void onDisconnected(String reason) {
            }
        });
    }

    @Override
    public void send(Message msg) {
        sent.add(msg);
    }

    @Override
    public void close(String reason) {
        closeReasons.add(reason);
        connected = false;
        connectedHost = null;
        connectedPort = 0;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public boolean isConnectedTo(String host, int port) {
        return connected && host != null && connectedHost != null
                && connectedHost.equalsIgnoreCase(host.trim()) && connectedPort == port;
    }

    /** 测试辅助：直接标记已连接到指定地址（模拟启动自动连接成功）。 */
    void setConnectedTo(String host, int port) {
        this.connected = true;
        this.connectedHost = host;
        this.connectedPort = port;
    }

    @Override
    public void connect(String host, int port) throws IOException {
        connectCalls.add(host + ":" + port);
        if (connectDelayMs > 0) {
            try {
                Thread.sleep(connectDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        IOException failure = connectFailure;
        if (failure != null) {
            throw failure;
        }
        connected = true;
        connectedHost = host;
        connectedPort = port;
    }

    List<Message> sentOfType(MessageType type) {
        List<Message> result = new ArrayList<>();
        synchronized (sent) {
            for (Message m : sent) {
                if (m.getType() == type) {
                    result.add(m);
                }
            }
        }
        return result;
    }

    Message lastSent() {
        synchronized (sent) {
            return sent.isEmpty() ? null : sent.get(sent.size() - 1);
        }
    }

    int sentCount() {
        return sent.size();
    }
}
