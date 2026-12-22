# src — 源代码目录

后续代码按 [接口约定](../docs/05-接口约定.md) 的包结构放入本目录，包名根为 `bnb`，编码 UTF-8，JDK 17，不引入第三方库。

```text
src/
├── bnb/
│   ├── common/          公共模块（任务 G-02 ~ G-04，已完成）：被服务端与客户端共享
│   │   ├── GameConfig.java                      （G-02 全局常量 + 简单静态工具）
│   │   ├── Direction.java / TileType.java / PlayerState.java / ItemType.java   （G-02 公共枚举）
│   │   ├── MessageType.java / Message.java      （G-03 位置字段协议 TYPE|field1|field2\n）
│   │   └── MapCodec.java                        （G-04 地图 0/1/2 字符串编解码，结果对象）
│   ├── server/          服务端（S-01 连接层、S-02 登录链路已实现；S-03 ~ S-12 待实现）
│   │   ├── ServerMain.java        （S-01：入口/接受循环/最小超时调度/优雅关闭；S-02：默认接线 AuthDispatcher + LobbyManager）
│   │   ├── net/          ClientConnection、ConnectionListener、ConnectionRegistry、RequestException（S-01/S-02 已实现；登录态以 Session 为唯一真源）
│   │   │                 MessageRouter（S-05 规划，尚未实现）
│   │   ├── lobby/        Session、LobbyManager（login/logout）、AuthDispatcher（S-02 已实现，最小认证分发）
│   │   │                 Room 等（S-04 规划，尚未实现）
│   │   └── game/         GameScheduler、GameRoom、GameMap、BombManager、
│   │                     ExplosionSystem、ItemManager、RoundJudge（S-03、S-06 ~ S-12 规划）
│   │                     （对局内玩家实体使用 PlayerEntity，避免与 bnb.common.PlayerState 枚举重名）
│   └── client/          客户端（任务 C-01 ~ C-10）
│       ├── ClientMain.java
│       ├── net/         GameClient、ClientListener
│       ├── state/       ClientGameState、Snapshot、Effect
│       └── ui/          MainFrame、LoginPanel、LobbyPanel、RoomPanel、
│                        GamePanel、ResultPanel、BoardRenderer、UiTheme、SoundManager
└── README.md            本文件
```

> 以上为规划结构：`common` 已按接口约定 v2 实现；`server`、`client` 为规划包，待 M2/M3 任务按 v2 协议细化后放入。
> 单元测试代码放在仓库根目录的 `test/` 下（与源码同包名，如 `test/bnb/common/GameConfigTest.java`），不放入 `src/`。
