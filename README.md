# 泡泡堂（BnB）— Java Swing + TCP 多人对战游戏

> 课程结课大作业 · 模仿经典多人对战游戏《泡泡堂》（Crazy Arcade / BnB）

**当前阶段：M2 服务端 —— 公共模块（M1，协议 v3）与 S-01 连接层（已合并 PR #7）已完成；S-02 登录链路（`Session`、`LobbyManager`、`AuthDispatcher`）已实现并有 279 + 308 项自动化断言（PR 待合并）；下一步 S-03 地图模型与默认地图生成**

## 项目定位

| 课程分档要求 | 本项目对应设计 |
| --- | --- |
| GUI 采用 Swing | Java Swing 桌面客户端（`JFrame` / `CardLayout` / `Graphics2D` 自绘） |
| 基于 TCP 网络 | 自研文本行协议，TCP 长连接，服务端权威 |
| 独立网络服务器 | 独立 `ServerMain` 进程，集中处理大厅、房间与对局逻辑 |
| 支持 3 人及以上对战 | 每个房间 2–4 人混战，支持多房间并发 |
| 模仿流行多人对战游戏 | 泡泡堂玩法：放水泡、十字水柱、连锁引爆、炸箱掉道具（威力/水泡数/速度）、最后存活者获胜 |

## 仓库结构

```text
.
├── README.md                 # 本文件
├── .gitignore / .gitattributes
├── scripts/                  # 一键脚本：build / test / start-server / start-client（.bat 与 .sh）
├── src/                      # 源代码（按 docs/05-接口约定.md 的包结构放入）
│   └── README.md             # 包结构规划
├── docs/                     # 文档
│   ├── 01-作业要求/          # 课程作业要求（原始 docx + Markdown 版）
│   ├── 02-设计说明/          # 设计说明、用户手册
│   ├── 03-AI会话记录/        # AI 辅助开发会话记录与索引
│   ├── 04-任务拆分/          # 任务拆分（题干/输入/输出/规则/边界/验收）
│   ├── 05-接口约定.md        # 协议 v3：24 个消息类型、常量、错误码、模块接口、并发约定
│   ├── 06-PR格式要求.md      # 分支命名、PR 标题与正文格式、与 log.md 一一对应规则
│   ├── log.md                # 开发日志（每个 PR 对应一条日志）
│   └── 项目进度.md           # 小项任务名称、编号、完成时间、备注
└── video/                    # 作品录屏（本人语音讲解）
    └── README.md             # 录屏要求与索引
```

## 文档导航

| 文档 | 说明 |
| --- | --- |
| [作业要求](docs/01-作业要求/作业要求.md) | 课程原始要求（`作业要求.docx` 同目录保存） |
| [设计说明](docs/02-设计说明/设计说明.md) | 玩法规则、系统架构、线程模型、核心机制设计（v0.3） |
| [用户手册](docs/02-设计说明/用户手册.md) | 环境配置、编译与测试、运行与操作说明（当前版本：公共模块可用；服务端/客户端实现后补全游戏运行说明） |
| [AI 会话记录](docs/03-AI会话记录/README.md) | AI 辅助开发的提示词原文、输出摘要与人工修改记录 |
| [任务拆分](docs/04-任务拆分/README.md) | 公共基础 / 服务端 / 客户端 / 交付，共 32 项小任务（S/C 任务卡已按协议 v3 修订） |
| [接口约定](docs/05-接口约定.md) | 协议 v3：全局常量、公共枚举、文本协议与 24 个消息类型目录、错误码表、服务端/客户端内部接口、线程安全与测试约定 |
| [PR 格式要求](docs/06-PR格式要求.md) | 分支命名、PR 标题与正文格式、与 `log.md` 一一对应规则、合并前自查 |
| [开发日志](docs/log.md) | 按日期追加的开发、修复、决策记录（每个 PR 对应一条日志） |
| [项目进度](docs/项目进度.md) | 全部小项任务的状态与完成时间 |

## 技术栈与运行环境

- JDK 17 及以上（语言级别 17），**不引入任何第三方库**（纯 JDK：Swing / java.net / java.util.concurrent / javax.sound）
- Windows 11 开发，源码统一 UTF-8 编码；测试位于 `test/`（纯 Java `main` + 断言，不引入第三方测试框架）
- 服务端默认端口 `9527`，客户端默认连接 `127.0.0.1:9527`

## 快速开始

### 一键脚本（推荐，Windows cmd 或 Git Bash）

```bat
scripts\build.bat        rem 编译 src -> out、test -> out-test（检查 JDK >= 17）
scripts\test.bat         rem 一键编译并运行全部测试类与自测入口
scripts\start-server.bat [port]        rem 启动服务端（M2 实现后可用）
scripts\start-client.bat [host] [port] rem 启动客户端（M3 实现后可用）
```

Git Bash 下使用 `bash scripts/build.sh`、`bash scripts/test.sh`（启动脚本为 `.bat`）。

### 手工命令（Git Bash，仓库根目录）

```bash
# 1. 编译源码与测试
javac -encoding UTF-8 -d out $(find src -name "*.java")
javac -encoding UTF-8 -cp out -d out-test $(find test -name "*.java")

# 2. 运行公共模块自测与测试（当前可用）
java -Dfile.encoding=UTF-8 -cp out bnb.common.Message       # G-03 消息编解码自测（v3 消息）
java -Dfile.encoding=UTF-8 -cp out bnb.common.MapCodec      # G-04 地图编解码自测
java -Dfile.encoding=UTF-8 -cp "out;out-test" bnb.common.GameConfigTest
java -Dfile.encoding=UTF-8 -cp "out;out-test" bnb.common.MessageTest
java -Dfile.encoding=UTF-8 -cp "out;out-test" bnb.common.MapCodecTest

# 3. 启动服务端（S-01 连接层 + S-02 登录链路已可用；大厅/房间/对局待 S-03 ~ S-12 实现）
java -Dfile.encoding=UTF-8 -cp out bnb.server.ServerMain 9527

# 4. 启动多个客户端（待 M3：C-01 ~ C-09 实现后启用）
java -Dfile.encoding=UTF-8 -cp out bnb.client.ClientMain 127.0.0.1 9527
```

## 开发方式与 AI 使用声明

- 本项目允许使用 AI 辅助开发，所有 AI 会话按课程要求归档在 [docs/03-AI会话记录](docs/03-AI会话记录/README.md)。
- 任务按 [任务拆分](docs/04-任务拆分/README.md) 中的编号推进，每完成一项同步更新 [项目进度](docs/项目进度.md) 并在 [开发日志](docs/log.md) 追加记录。
- 改动走"任务分支 → PR → 合并到 main"流程：分支按 `<任务编号>-<任务名称或主题>` 命名，PR 标题与 `docs/log.md` 日志条目一一对应，格式见 [PR 格式要求](docs/06-PR格式要求.md)。
- 接口以 [接口约定](docs/05-接口约定.md) 为准；如需变更，先改文档并记录变更，再改代码。

## 许可

仅用于课程学习与实践。
