# src — 源代码目录

源码按 [接口约定](../docs/05-接口约定.md) 的包结构组织，包名根为 `bnb`，编码 UTF-8，语言级别 Java 17（构建脚本使用 `--release 17`），不引入第三方库。测试代码位于仓库根目录 `test/`，不放入 `src/`。

```text
src/
├── bnb/
│   ├── common/          公共模块（G-02 ~ G-04，已完成）：服务端与客户端共享
│   │   ├── GameConfig.java                      全局常量与静态工具
│   │   ├── Direction.java / TileType.java / PlayerState.java / ItemType.java
│   │   ├── MessageType.java / Message.java      位置字段协议 TYPE|field1|field2\n 与 24 个消息类型
│   │   └── MapCodec.java                        地图 0/1/2 字符串编解码与校验
│   ├── server/          服务端（S-01 ~ S-12，已完成）
│   │   ├── ServerMain.java                      入口/接受循环/默认接线/优雅关闭
│   │   ├── net/         ClientConnection、ConnectionListener、ConnectionRegistry、
│   │   │                 MessageRouter、RequestException
│   │   ├── lobby/       Session、LobbyManager、Room、RoomInfo、RoomState、LeaveReason
│   │   └── game/        GameScheduler、GameRoom、GameMap、PlayerEntity、Member、InputEvent、
│   │                     Bomb、BombManager、BombOccupancy、ExplosionSystem、ExplosionResult、
│   │                     BlastCell、BoxDestroyedListener、ItemManager、PickupListener、
│   │                     LandingListener、RoundJudge、RoundResult、RoundListener
│   └── client/          客户端（C-01 ~ C-09，已完成；C-10 P2 可选跳过）
│       ├── ClientMain.java                      客户端入口、参数解析、连接与主窗口启动
│       ├── net/         GameClient、ClientListener（连接、读写、心跳、事件投递 EDT）
│       ├── state/       ClientGameState、RenderFrame、Effect、InputState
│       └── ui/          MainFrame、ClientPanel、LoginPanel、LobbyPanel、RoomPanel、
│                         GameRulesPanel、GamePanel、ResultPanel、BoardRenderer、
│                         UiFonts、GameBeepController、BeepSink、SynthBeepSink、
│                         BackgroundMusic、BackgroundMusicPlayer、BackgroundMusicController、
│                         NoopBackgroundMusic
└── README.md            本文件
```

> 说明：`PlaceholderPanel` 为早期界面占位实现，正式界面已全部替换为实际面板。C-10 未实现，因此不存在 `UiTheme`/`SoundManager`；界面字体由 `UiFonts` 在当前基础上再统一放大 2pt（累计 +3pt），最后 5 秒提示音由 `SynthBeepSink` 纯 JDK 合成，背景音乐由 `BackgroundMusicPlayer` 读取仓库根目录 `music/summer_limited.wav` 循环播放。
