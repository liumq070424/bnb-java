# src — 源代码目录

后续代码按 [接口约定](../docs/05-接口约定.md) 的包结构放入本目录，包名根为 `bnb`，编码 UTF-8，JDK 17，不引入第三方库。

```text
src/
├── bnb/
│   ├── common/          公共模块（任务 G-02 ~ G-04）：被服务端与客户端共享
│   │   ├── GameConfig.java
│   │   ├── Direction.java / Tile.java / ItemType.java / Phase.java / ErrorCode.java
│   │   ├── Protocol.java / Msg.java / ProtocolCodec.java / ProtocolException.java
│   │   └── MapCodec.java
│   ├── server/          服务端（任务 S-01 ~ S-12）
│   │   ├── ServerMain.java
│   │   ├── net/         ClientConnection、MessageRouter
│   │   ├── lobby/       LobbyManager、Room、Session
│   │   └── game/        GameRoom、GameMap、PlayerState、BombManager、
│   │                    ExplosionSystem、ItemManager、RoundJudge、GameScheduler
│   └── client/          客户端（任务 C-01 ~ C-10）
│       ├── ClientMain.java
│       ├── net/         GameClient、ClientListener
│       ├── state/       ClientGameState、Snapshot、Effect
│       └── ui/          MainFrame、LoginPanel、LobbyPanel、RoomPanel、
│                        GamePanel、ResultPanel、BoardRenderer、UiTheme、SoundManager
└── README.md            本文件
```

> 以上为规划结构，编码阶段可按需增补类，但接口约定中已列出的公共类名、包名与方法签名不得随意更改。
> 单元测试代码放在仓库根目录的 `test/` 下（见任务 D-01），不放入 `src/`。
