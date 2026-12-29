package bnb.client;

import bnb.client.net.ClientListener;
import bnb.client.net.GameClient;
import bnb.client.ui.MainFrame;
import bnb.common.GameConfig;
import bnb.common.Message;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

/**
 * 客户端启动入口（C-01，接口约定 §8 / §9）。
 *
 * <p>解析启动参数 {@code [host] [port]}（默认 {@value GameConfig#DEFAULT_HOST} / {@value GameConfig#DEFAULT_PORT}；
 * 非法端口打印提示并使用默认值，不崩溃），创建 {@link GameClient} 与 {@link MainFrame}，
 * 建立 TCP 连接；连接失败时在登录界面显示可读提示。
 */
public final class ClientMain {

    private static final Logger LOGGER = Logger.getLogger(ClientMain.class.getName());

    private ClientMain() {
    }

    /**
     * 解析后的启动选项。
     *
     * @param host 服务器地址
     * @param port 端口
     */
    public record Options(String host, int port) {
    }

    /**
     * 解析命令行参数：{@code args[0]} 主机（默认 {@link GameConfig#DEFAULT_HOST}），
     * {@code args[1]} 端口（默认 {@link GameConfig#DEFAULT_PORT}）；端口非数字/越界时向 {@code err}
     * 打印提示并回退默认端口，多余参数忽略并提示。
     *
     * @param args 命令行参数（可为 null）
     * @param err  提示输出（null 时忽略提示）
     * @return 解析结果（始终有效）
     */
    public static Options parseArgs(String[] args, PrintStream err) {
        String host = GameConfig.DEFAULT_HOST;
        int port = GameConfig.DEFAULT_PORT;
        if (args != null && args.length >= 1 && args[0] != null && !args[0].trim().isEmpty()) {
            host = args[0].trim();
        }
        if (args != null && args.length >= 2) {
            String raw = args[1] == null ? "" : args[1].trim();
            try {
                int parsed = Integer.parseInt(raw);
                if (parsed >= 1 && parsed <= 65535) {
                    port = parsed;
                } else if (err != null) {
                    err.println("[提示] 端口超出范围（1–65535）：" + raw + "，使用默认端口 " + GameConfig.DEFAULT_PORT);
                }
            } catch (NumberFormatException e) {
                if (err != null) {
                    err.println("[提示] 端口参数非法（需为 1–65535 的整数）：" + raw
                            + "，使用默认端口 " + GameConfig.DEFAULT_PORT);
                }
            }
        }
        if (args != null && args.length > 2 && err != null) {
            err.println("[提示] 参数过多，多余参数已忽略");
        }
        return new Options(host, port);
    }

    /** 客户端入口：解析参数、创建网络层与主窗口并在后台线程连接服务器。 */
    public static void main(String[] args) {
        Objects.requireNonNull(args, "args");
        Options options = parseArgs(args, System.err);
        AtomicReference<MainFrame> frameRef = new AtomicReference<>();

        // GameClient 与 MainFrame 互相引用：用转发监听器在 EDT 上把回调交给创建后的 MainFrame
        ClientListener forwarder = new ClientListener() {
            @Override
            public void onConnected() {
                MainFrame frame = frameRef.get();
                if (frame != null) {
                    frame.onConnected();
                }
            }

            @Override
            public void onMessage(Message msg) {
                MainFrame frame = frameRef.get();
                if (frame != null) {
                    frame.onMessage(msg);
                }
            }

            @Override
            public void onDisconnected(String reason) {
                MainFrame frame = frameRef.get();
                if (frame != null) {
                    frame.onDisconnected(reason);
                }
            }
        };
        GameClient client = new GameClient(forwarder);

        SwingUtilities.invokeLater(() -> {
            MainFrame frame = new MainFrame(client, options.host(), options.port());
            frameRef.set(frame);
            frame.showWindow();

            Thread connector = new Thread(() -> {
                try {
                    client.connect(options.host(), options.port());
                } catch (IOException e) {
                    LOGGER.warning(() -> "连接服务器失败：" + e.getMessage());
                    String message = e.getMessage() == null ? "无法连接服务器" : e.getMessage();
                    SwingUtilities.invokeLater(() -> frame.showLoginMessage(message));
                } catch (RuntimeException e) {
                    LOGGER.warning(() -> "连接服务器异常：" + e);
                    SwingUtilities.invokeLater(() -> frame.showLoginMessage("无法连接服务器：" + e.getMessage()));
                }
            }, "client-connect");
            connector.setDaemon(true);
            connector.start();
        });
    }
}
