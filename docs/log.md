# 开发日志（log.md）

> **格式规范**：[PR 格式要求](06-PR格式要求.md)。每个 PR 对应本文件中的一条日志，PR 标题与本文件条目一一对应；纯文档 PR 同样要写日志并在 PR 标题标注"（纯文档）"。
>
> - 条目格式：`### [YYYY-MM-DD] #N 日志标题`；编号 `#N` 从 1 起全局自增、不复用；
> - **最新条目写在最上方**；一个 PR 只追加一条新日志，不改写历史条目；
> - 必填字段：修改人、修改类型（新增 / 修改 / 重构 / 修复 / 删除，单选）、涉及文件、修改内容（做了什么 / 为什么 / 关键实现细节）、注意事项；
> - 可在条目末尾补充"验证记录""待办"等可选段落。
>
> 每完成一个任务卡（见 [任务拆分](04-任务拆分/README.md)）必须追加一条日志，并同步更新 [项目进度](项目进度.md)。

---

### [2026-12-31] #15 最终交付收口：录屏入库、任务状态收口、v1.0 打包与标签

**修改人：** liumq
**修改类型：** 新增/修改
**涉及文件：**
- `video/泡泡堂-01-项目讲解.mp4`、`video/泡泡堂-02-游戏演示.mp4` — 新增：两段独立录屏（第一段 04:59 / 31.9MB，第二段 03:44 / 42.8MB，均为 1920×1080、30fps、H.264+AAC）
- `video/README.md` — 修改：状态改为“已完成”，登记两段录屏的文件名、时长、大小、录制日期与版本
- `docs/04-任务拆分/D-02-人工联调清单.md` — 修改：标题改为“已完成”；M-01 ~ M-22 与第 0 节检查项填写 2026-12-31 通过（负责人执行确认）；新增“3. 人工执行摘要”
- `docs/03-AI会话记录/个人主导工作清单.md` — 修改：确认状态与确认记录更新为本人 2026-12-31 确认（可用于录屏讲解）
- `docs/04-任务拆分/D-06-最终交付清单.md` — 修改：状态改为“已完成”，逐项勾选发布前检查清单，记录最终回归、交付包与 v1.0 标签执行结果
- `docs/项目进度.md` — 修改：D-02、D-04、D-05、D-06 标记 ✅ 已完成（2026-12-31）；总体统计更新为已完成 31 / 进行中 0 / 未开始 0 / 取消 1；M4、M5 里程碑完成；风险记录收口
- `README.md` — 修改：当前状态、仓库结构、文档导航与交付打包说明同步为 v1.0 最终交付状态
- `docs/log.md` — 本日志 #15

**修改内容：**
1. D-05 录屏归档：两段独立视频放入 `video/` 并在 `video/README.md` 索引登记；第一段在 IDEA 中全程鼠标操作完成架构、核心代码、个人主导工作与开发过程讲解，第二段为游戏完整功能演示。
2. 剩余任务收口：D-02 人工联调清单 M-01 ~ M-22 由负责人执行确认通过；D-04 个人主导工作清单经本人确认；D-05、D-06 完成；32 项任务中 31 项完成、C-10（P2 可选）按计划取消，M4/M5 里程碑完成。
3. D-06 最终打包：执行 `bash scripts/build.sh`、`bash scripts/test.sh` 与 `AllTests`（42 个入口、6025 项断言全部通过）；`bash scripts/package-release.sh v1.0` 生成 `dist/bnb-java-v1.0.zip`；创建并推送 `v1.0` 标签；交付压缩包复制到桌面用于提交。
4. 仓库公开：GitHub 仓库转为 public，便于课程检查；`main` 分支同步到最终交付提交。

**注意事项：**
- 按负责人要求，本次不新增 2026-12-31 的 AI 会话记录：`docs/03-AI会话记录/` 保持既有 16 份归档与索引，不上传当日会话。
- 录屏须为本人语音讲解，严禁 AI 语音、AI 数字人或拼接他人作品；`video/` 内为独立成片的两段视频，未合并为一个文件。

**验证记录：**
- `bash scripts/build.sh`：JDK 25.0.4.1（`--release 17`）编译成功；
- `bash scripts/test.sh`：42 个测试入口、6025 项断言，失败 0 项，`[PASSED] All tests passed.`；
- `bash scripts/package-release.sh v1.0`：交付物清单校验通过，生成 `dist/bnb-java-v1.0.zip`，解压抽查无 `out/`、`out-test/`、`.idea/`、`*.iml`、临时文件；
- `git tag v1.0` 已创建并推送；GitHub 仓库已设为 public。

---

### [2026-12-30] #14 修复结算页“表格阵亡但顶部仍显示获胜”的展示矛盾

**修改人：** liumq
**修改类型：** 修复
**涉及文件：**
- `src/bnb/client/ui/ResultPanel.java` — 修改：结算标题/赛果与 stats 存活状态自洽：仅当声明的胜者在 stats 中存活（或 stats 为空）时才显示“获胜/胜利”；胜者已阵亡或全部玩家阵亡时按平局处理（副标题按同归于尽显示）
- `test/bnb/client/ui/ResultPanelTest.java` — 修改：新增死亡胜者/全员阵亡回归用例（不同 reason、不同 self、阵亡胜者+存活者、正常存活胜者）
- `docs/05-接口约定.md` — 修改：C-09 结算展示补充展示自洽规则
- `docs/log.md` — 本日志 #14

**验证记录：**
- `scripts/build.sh`：编译成功；
- `ResultPanelTest`：119 项通过；`AllTests`：42 个入口全部通过，断言通过 6025 项、失败 0 项。

**注意事项：**
- 仅修正客户端结算展示；未修改服务端胜负判定、协议与 GAME_OVER 字段。

---

### [2026-12-30] #13 全局字体重放大 +2 与道具获得高亮、背景音乐与全页面背景音开关（C-06）

**修改人：** liumq
**修改类型：** 新增/修改
**涉及文件：**
- `src/bnb/client/ui/UiFonts.java` — 修改：在上一版 +1pt 基础上再统一 +2pt（累计 +3pt），新增 `TabbedPane.font`，放大按钮/输入框内边距
- `src/bnb/client/ui/BoardRenderer.java` — 修改：除左下角玩家信息块（保持 13pt/16px 例外）外全部绘制字体 +2 并调整 HUD 位置/间距/右侧让位；新增玩家信息分段与拾取属性高亮绘制
- `src/bnb/client/state/ClientGameState.java` — 修改：新增结构化 `PickupHighlight(playerId, itemType, arrivalTimeMs)`、2 秒窗口、重复获得覆盖重置、GAME_START 清理
- `src/bnb/client/ui/ResultPanel.java` — 修改：标题 31pt、统计表行高 32、列宽调整
- `src/bnb/client/ui/LobbyPanel.java`、`RoomPanel.java` — 修改：大厅表格行高 30、聊天区内边距放大
- `src/bnb/client/ui/GameRulesPanel.java` — 修改：自定义字体再 +2、页签内容支持滚动
- `src/bnb/client/ui/BackgroundMusic.java`、`BackgroundMusicPlayer.java`、`BackgroundMusicController.java`、`NoopBackgroundMusic.java` — 新增：纯 JDK 循环背景音乐、线性振幅音量（0.322/0.2975、200ms 淡入淡出）、全局开关/最后 5 秒降低音量
- `src/bnb/client/ui/MainFrame.java` — 修改：顶部栏右侧全局背景音按钮（全页面可见、固定尺寸、不可抢焦点）、启动立即播放、STATE 最后 5 秒降低音量、对局结束/离开 GAME 恢复、关窗停止；主窗口最小 920×700 默认 1100×820
- `music/summer_limited.wav`、`music/README.md` — 新增：桌面 MP3 离线转换为 16-bit PCM 单声道 22050Hz WAV（峰值归一化 1.0，约 11MB）；运行时不引用 MP3
- `test/bnb/client/ui/PickupHighlightTest.java`、`BackgroundMusicTest.java` — 新增：道具高亮（P/B/S、自己/他人、2 秒边界、重复重置、字体不变、headless 绘制）与背景音乐（音量常量、默认播放、跨页面、开关、最后 5 秒降低/恢复、关窗停止、按钮不抢焦点、无文件不崩溃）
- `test/bnb/client/ui/UiFontsTest.java`、`BoardRendererTest.java` — 修改：累计 +3pt、行高 30/32、最小窗口 920×700、左下角玩家信息块例外断言、HUD 字号 17/18
- `test/AllTests.java`、`scripts/test.bat`、`scripts/test.sh` — 修改：注册 2 个新测试类
- `scripts/package-release.sh`、`scripts/package-release.bat`、`docs/04-任务拆分/D-06-最终交付清单.md` — 修改：交付包包含 `music/summer_limited.wav` 与 `music/README.md`
- `docs/02-设计说明/用户手册.md`、`docs/02-设计说明/设计说明.md`、`docs/05-接口约定.md`、`docs/04-任务拆分/D-02-人工联调清单.md`、`README.md`、`src/README.md`、`docs/项目进度.md`、`docs/log.md` — 修改：字号、道具高亮、背景音乐音量、全页面按钮说明；D-02 新增 M-21/M-22（结果留空待负责人填写）；D-01 测试计数与进度变更记录

**修改内容：**
1. 所有玩家可见文字在上一版实际字号基础上再统一 +2pt（累计 +3pt），同步调整按钮/输入框内边距、表格行高、聊天区边距与窗口最小尺寸；对局左下角玩家信息块保持上一版 13pt 字号与 16px 行距不变。
2. 玩家获得道具且属性增加时，除左上角日志外在左下角仅对应“威力/水泡/速度”属性文字变红持续 2 秒；重复获得同属性从最新重新计时，满属性不增加不高亮；分段绘制而非整行变色。
3. 新增纯 JDK 循环背景音乐 `music/summer_limited.wav` 与 `BackgroundMusicPlayer`，默认开启、跨页面持续播放、最后 5 秒降低音量不停止、离开最后 5 秒/对局结束恢复、关窗停止释放；滴声峰值 0.35 不变，背景音乐正常峰值 0.322（0.35×0.92）、最后 5 秒 0.2975（0.35×0.85），切换约 200ms 淡入淡出且不削波。
4. 窗口顶部栏右侧全局背景音按钮（关闭背景音/开启背景音）覆盖登录/大厅/房间/规则页/对局/结算，固定位置尺寸、不抢键盘焦点；对局顶部网络状态为按钮让位。

**注意事项：**
- 对应任务：C-06（顺带 C-05/C-07/C-09 显示与文档同步）；不改变服务端协议与服务器逻辑，未实现 C-10，未修改 AI 会话记录；D-05 录屏与最终 v1.0 标签/压缩包未处理。
- 背景音乐由桌面 MP3 通过本机已有的 pygame/SDL_mixer 离线转换为 WAV（未引入项目依赖，仓库不包含 MP3）；运行时仅读取 `music/summer_limited.wav`。

**验证记录：**
- `scripts/build.bat` / `scripts/build.sh`（`--release 17`）：JDK 25.0.4.1 编译成功；
- `scripts/test.bat` / `scripts/test.sh`：全部通过；
- `java -Dfile.encoding=UTF-8 -cp "out;out-test" AllTests`：执行 42 个入口，通过 42 个、失败 0 个；断言通过 6007 项、失败 0 项；
- 新增测试：PickupHighlightTest 35 项、BackgroundMusicTest 62 项；UiFontsTest 44 项、BoardRendererTest 111 项等全部通过；
- 背景音乐资源 WAV 峰值已归一化到 1.0（±32767）；`package-release --dry-run` 校验包含 `music/summer_limited.wav`。

---

### [2026-12-30] #12 实现赛前规则介绍并收口 D-03 文档、D-02 清单与 D-06 构建打包准备

**修改人：** liumq
**修改类型：** 新增/修改
**涉及文件：**
- `src/bnb/client/ui/GameRulesPanel.java` — 新增：赛前“游戏规则”卡片（3 个页签 + Java2D 自绘图形/循环动画 + “我已知晓” + 胜负说明，动画仅在真正可见时运行）
- `src/bnb/client/ui/RoomPanel.java` — 修改：首次进入房间自动显示规则卡片，未确认前禁用准备/开始/聊天，确认后恢复；同一房间结算返回不重复，离开房间/加入新房间重新显示
- `src/bnb/client/ui/MainFrame.java` — 修改：离开 ROOM/清理房间时关闭规则卡片并停止动画；窗口关闭停止规则动画
- `src/bnb/client/ui/BoardRenderer.java` — 修改：HUD 底部操作说明统一为“方向键移动，空格放水泡”（常量 `HUD_HINT_TEXT`）
- `src/bnb/client/state/InputState.java` — 修改：注释说明旧版字母键仅保留为不展示的兼容别名（映射不变）
- `test/bnb/client/ui/GameRulesPanelTest.java` — 新增：规则页首次显示/阻止准备开始/确认恢复/结算返回不重复/离开再加入重显/道具上限 30% 初始值/文案不含旧字母键/headless 绘制与动画不泄漏
- `test/bnb/client/ui/RoomPanelTest.java` — 修改：原有房间操作测试先点击规则页“我已知晓”
- `test/AllTests.java`、`scripts/test.bat`、`scripts/test.sh` — 修改：注册 `GameRulesPanelTest`
- `scripts/build.bat`、`scripts/build.sh` — 修改：javac 增加 `--release 17`（源码与测试）
- `scripts/start-server.bat`、`scripts/start-client.bat` — 修改：删除“模块尚未实现”的过期提示
- `scripts/package-release.sh`、`scripts/package-release.bat`、`docs/04-任务拆分/D-06-最终交付清单.md`、`.gitignore` — 新增/修改：最终打包清单与脚本（支持 `--dry-run`，排除 out/out-test/.idea/*.iml/临时文件；不创建 tag/zip）
- `docs/02-设计说明/用户手册.md` — 重写升至 v1.0：按当前实现说明 JDK 17/25、`--release 17` 构建、测试与 AllTests、启动服务端与 2~4 客户端、完整流程、赛前规则页、方向键/空格操作、道具与上限、预警/剩余时间/提示音、结算赛果、15 秒返回、局域网联机、常见问题
- `docs/02-设计说明/设计说明.md` — 修改：升至 v1.0，补充规则页/操作键位/显示优化/当前类职责，移除过时“待实现/待补充”与未实现 C-10 类名
- `docs/04-任务拆分/03-客户端.md`、`02-服务端.md`、`04-联调测试与交付.md` — 修改：任务状态与 C-07 操作文案同步；D-03 标记完成、D-06 进行中
- `docs/05-接口约定.md` — 修改：补充 C-05 赛前规则页与操作文案落地说明（无协议变更），D-01 测试类计数更新为 38 个测试类 + 2 个自测入口
- `docs/04-任务拆分/D-02-人工联调清单.md` — 修改：新增人工用例 M-17~M-20（规则页、方向键/空格操作、剩余时间与提示音、爆炸预警），执行结果仍为空待负责人填写
- `docs/项目进度.md` — 修改：修正 S-02~S-12、C-01~C-09、D-03 为已完成，C-10 标记取消（P2 可选），D-02/D-04/D-06 保持进行中、D-05 未开始；统计（已完成 27 / 进行中 3 / 未开始 1 / 取消 1）、里程碑与变更记录更新
- `README.md`、`src/README.md` — 修改：更新当前状态、目录/文档索引、构建/测试/启动/操作说明与实际类清单（移除 UiTheme/SoundManager 等过期描述）
- `docs/log.md` — 本日志 #12

**修改内容：**
1. 赛前规则介绍：玩家首次进入房间自动弹出规则卡片，3 个页签（移动 / 水泡炸弹 / 道具）均配 Java2D 自绘图形或循环动画；未点击“我已知晓”前准备/开始/聊天不可用；同一房间从结算返回不重复弹出，离开房间或加入新房间重新显示；规则页期间动画仅在真正可见时运行并在关闭/离开/窗口关闭时停止；不修改服务端协议、规则与 3 秒倒计时。
2. 玩家可见操作文案统一为“方向键移动，空格放水泡”（规则页、HUD、用户手册等）；`InputState` 保留旧字母键兼容映射但不展示。
3. D-03 文档、D-02 人工清单与项目状态收口；根 README、`src/README.md` 同步实际功能与类名。
4. D-06 构建/打包预收口：构建脚本加入 `--release 17`，准备最终交付清单与 `package-release.*` 脚本并干跑校验；未创建 v1.0 标签、未生成最终 zip、未制作视频。

**注意事项：**
- 对应任务：C-05、C-06、C-07、D-02、D-03、D-06；本批不改变服务端游戏规则、消息类型、`STATE`/`GAME_OVER` 字段和服务器倒计时。
- D-02 人工测试执行、D-04 个人主导清单确认、D-05 录屏、D-06 最终标签/压缩包仍由负责人完成；未伪造执行记录、未修改 AI 会话记录；未修改 `.idea`/`.iml`，未实现 C-10。

**验证记录：**
- `scripts/build.bat` / `scripts/build.sh`（`--release 17`）：JDK 25.0.4.1 编译成功；
- `scripts/test.bat` / `scripts/test.sh`：全部通过；
- `java -Dfile.encoding=UTF-8 -cp "out;out-test" AllTests`：执行 40 个入口，通过 40 个、失败 0 个；断言通过 5903 项、失败 0 项；
- `bash scripts/package-release.sh --dry-run`：交付清单校验通过（排除 out/out-test/.idea/*.iml/临时文件），未生成 zip、未创建 tag。

---

### [2026-12-30] #11 实现客户端显示优化：字号/结算赛果/水泡主人色与预警、阶段化时间提醒、提示音（C-06、C-07、C-08、C-09、D-01、D-04）

**修改人：** liumq
**修改类型：** 新增/修改
**涉及文件：**
- `src/bnb/client/ui/UiFonts.java` — 新增：统一放大全部 Swing 界面默认字体 +1pt 并调整按钮/输入框内边距
- `src/bnb/client/ui/BoardRenderer.java` — 修改：自定义绘制字体 +1、爆炸范围预警计算与轮廓绘制、阶段化剩余时间提醒（ceil 显示/数字闪烁/新整秒弹跳）、水泡主人色着色
- `src/bnb/client/ui/MainFrame.java`、`LobbyPanel.java`、`RoomPanel.java`、`ResultPanel.java` — 修改：行高/内边距/最小窗口 840×640；ResultPanel 标题与 5 列统计表（TIMEOUT 按玩家区分失败/平局）；MainFrame 接入可注入提示音控制器
- `src/bnb/client/ui/BeepSink.java`、`SynthBeepSink.java`、`GameBeepController.java` — 新增：最后 5 秒提示音接口、纯 JDK 合成播放与显示秒数去重控制器
- `src/bnb/server/game/Bomb.java`、`src/bnb/client/state/RenderFrame.java`、`ClientGameState.java` — 修改（协议 v3.8）：bm 项扩展 `ownerId`（6 字段），客户端 5 字段旧项跳过并记录日志
- `test/bnb/client/ui/UiFontsTest.java`、`BoardRendererTest.java`、`GameBeepControllerTest.java` — 新增：字体、预警/时间阶段/水泡颜色、提示音测试
- `test/bnb/client/ui/GamePanelTest.java`、`ResultPanelTest.java`、`test/bnb/client/state/ClientGameStateTest.java`、`test/bnb/common/MessageTest.java`、`test/bnb/server/game/BombManagerTest.java` — 修改：快照 6 字段夹具与新行为断言
- `test/AllTests.java`、`scripts/test.bat`、`scripts/test.sh` — 修改：注册新增测试类
- `docs/05-接口约定.md`、`docs/04-任务拆分/02-服务端.md`、`docs/04-任务拆分/03-客户端.md`、`docs/02-设计说明/设计说明.md`、`docs/02-设计说明/用户手册.md` — 修改：协议 v3.8（bm ownerId）、C-06/C-09 显示说明、字号/预警/剩余时间/提示音/结算赛果/水泡颜色同步
- `docs/03-AI会话记录/2026-12-30-003-客户端显示优化与预警提示音.md`、`docs/03-AI会话记录/README.md`、`docs/项目进度.md` — 新增/更新会话记录 003、索引/追溯表与 D-04 备注
- `docs/log.md` — 本日志 #11

**修改内容：**
1. 客户端界面字体统一 +1pt；调整按钮/输入框内边距、表格行高、HUD 与日志行距、聊天区内边距和主窗口最小尺寸。
2. TIMEOUT 结算客户端按自己 alive 显示“失败/平局”，统计表改为 5 列并新增赛果列；未修改服务端胜负逻辑与 GAME_OVER 字段。
3. STATE 的 bm 项扩展 `ownerId` 为第 6 字段；客户端解析 6 字段并跳过 5 字段旧项；BoardRenderer 按主人色系绘制水泡（浅色填充 + 深色描边，ownerId=0 中性灰蓝兜底）。
4. 新增水泡爆炸范围预警（只读地图、硬墙停止、软箱包含后停止、多泡按引信/id 优先级去重、不填充轮廓绘制在玩家/水泡之前）。
5. 剩余时间改为 ceil 显示，删除连续字号摆动；30~6 秒仅数字按约 500ms 闪烁，5~1 秒每进入新整秒数字弹跳一次，初始倒计时/同步/phase=2/结算不触发。
6. 新增最后 5 秒纯 JDK 合成“滴”音，独立于绘制并通过可注入 BeepSink 与显示秒数去重；重复 STATE/重绘/延迟停滞不重复，GAME_OVER/离开 GAME/断线/关窗停止。
7. 补档新增会话记录 2026-12-30-003（含两批任务用户提示词原文与实现说明），更新 README 索引与任务×AI 追溯表；D-04 保持进行中（个人主导工作清单待负责人确认）。

**验证记录：**
- `scripts/build.sh` / `scripts/build.bat`：编译成功（JDK 25.0.4.1）；
- `scripts/test.bat`：全部测试通过；
- `java -Dfile.encoding=UTF-8 -cp "out;out-test" AllTests`：执行 39 个入口，通过 39 个，失败 0 个；断言通过 5806 项，失败 0 项；
- 新增测试：UiFontsTest 37 项、BoardRendererTest 111 项、GameBeepControllerTest 70 项；GamePanelTest 47 项、ResultPanelTest 101 项均通过；
- 未修改 `.idea`/`.iml`，未引入第三方库，未实现 C-10。

**注意事项：**
- 对应任务：C-06、C-07、C-08、C-09、D-01、D-04（D-04 保持进行中）；协议版本 v3.8，仅扩展 `STATE.bm` 子字段 `ownerId`，未改消息类型、`GAME_OVER` 字段与服务端胜负逻辑。
- 真实 GUI 下的视觉观感（预警对比度、数字弹跳、提示音音量）仍需负责人实际运行确认。

---

### [2026-12-30] #10 补档归档 S-03 ~ D-02 期间的 AI 会话记录并更新索引（D-04）

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `docs/03-AI会话记录/2026-12-22-001-地图大厅与消息路由S-03至S-05实现.md` — 新增：S-03 ~ S-05 会话补档记录（依据任务卡、接口约定与提交还原）
- `docs/03-AI会话记录/2026-12-22-002-对局主循环与状态快照S-06实现.md` — 新增：S-06 会话补档记录
- `docs/03-AI会话记录/2026-12-23-001-移动水泡爆炸与道具S-07至S-10实现.md` — 新增：S-07 ~ S-10 会话补档记录
- `docs/03-AI会话记录/2026-12-29-001-胜负结算与客户端基础框架S-11至C-02实现.md` — 新增：S-11/S-12/C-01/C-02 会话补档记录
- `docs/03-AI会话记录/2026-12-29-002-客户端登录大厅房间界面C-03至C-05实现.md` — 新增：C-03 ~ C-05 会话补档记录
- `docs/03-AI会话记录/2026-12-29-003-游戏场景渲染输入与同步C-06至C-08实现.md` — 新增：C-06 ~ C-08 会话补档记录
- `docs/03-AI会话记录/2026-12-29-004-结算界面测试收口与联调C-09至D-02实现.md` — 新增：C-09/D-01/D-02（日志 #9）会话补档记录
- `docs/03-AI会话记录/2026-12-30-001-提交C-09至D-02改动并同步进度状态.md` — 新增：提交与进度状态同步会话记录
- `docs/03-AI会话记录/2026-12-30-002-AI会话记录补档归档与上传.md` — 新增：本次补档归档会话记录
- `docs/03-AI会话记录/README.md` — 修改：索引补充 9 条记录，任务×AI 追溯表补齐 S-03 ~ S-12、C-01 ~ C-09、D-01、D-02、D-04、D-06 对应记录，移除过时占位
- `docs/04-任务拆分/04-联调测试与交付.md` — 修改：D-04 状态置为 🟨 进行中
- `docs/项目进度.md` — 修改：D-04 备注补充补档记录；最近更新与变更记录更新
- `docs/log.md` — 本日志 #10

**修改内容：**
1. 核对 `origin/main`，确认 2026-12-20-001 ~ 006、README、个人主导工作清单已上传，S-03 之后的开发会话与 2026-12-30 会话尚未归档。
2. 补档 9 份会话记录：历史会话原始逐字提示词未单独留存，按任务卡、接口约定 §13、提交记录与测试代码还原并在各记录开头注明“2026-12-30 补档”，未虚构逐字引文；2026-12-30 两次会话使用用户提示词原文。
3. 更新索引与任务×AI 参与追溯表；D-04 仍保持 🟨 进行中（`个人主导工作清单.md` 待负责人确认后收口）；按用户要求不写入与本项目无关的私人任务。

**注意事项：**
- 对应任务：D-04（🟨 进行中）；未修改任何源码、测试或协议字段。
- 历史会话的逐字提示词与人工修改细节如负责人另有原始记录可继续补充；个人主导工作清单确认项仍未完成。

---

### [2026-12-29] #9 实现结算界面与返回流程、单元测试收口与多实例联调（C-09、D-01、D-02）

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `src/bnb/client/ui/ResultPanel.java` — 新增 C-09 结算界面（标题/副标题、stats 解析与本人高亮、15 秒自动返回倒计时、返回/离开按钮、ERROR 停表；可注入短倒计时测试）
- `src/bnb/client/ui/MainFrame.java` — 修改：RESULT 占位替换为 `ResultPanel`，`GAME_OVER` 传入 reason/winner/stats/playerId/idToName；`switchTo`/`shutdown`/离开 RESULT 停表；RESULT 中 `ERROR 417 BACK_TO_ROOM` 视为服务端超时重置切回 ROOM 并清本地 ready/标志，不弹错误；RESULT 其他 ERROR 停表
- `src/bnb/server/lobby/Room.java` — 修改（S-12 并发收口）：`leave` 在 RESULT 未触发重置时不再广播未重置的成员变化 `ROOM_UPDATE`
- `test/bnb/client/ui/ResultPanelTest.java`、`test/bnb/client/ui/MainFrameResultTest.java` — 新增：C-09 面板与 MainFrame 接入/并发竞态测试
- `test/bnb/server/lobby/RoomTest.java` — 修改：更新 RESULT 阶段离开不广播断言并新增已发送 BACK_TO_ROOM 成员不被提前切回 ROOM 的用例
- `test/bnb/server/EndToEndFlowTest.java` — 新增：真实 ServerMain + 真实 TCP 客户端端到端联调（2 人完整对局/移动/放泡/炸箱掉落与拾取/胜负/GAME_OVER/BACK_TO_ROOM/重置/再开局；3 人断线与离开 OPPONENTS_LEFT/服务端关闭；满员 412 与游戏中 413；15s 自动返回与服务端超时竞态）
- `test/AllTests.java` — 新增 D-01 统一测试入口（子 JVM 顺序执行 34 个测试类 + 2 个自测入口并汇总断言统计，失败退出码 1）
- `scripts/test.bat`、`scripts/test.sh` — 修改：同步 `ResultPanelTest`、`MainFrameResultTest`、`EndToEndFlowTest`
- `docs/05-接口约定.md` — 修改：§8.4 增加 C-09 落地与并发收口说明，§12 增加 D-01 落地说明，§13 登记 v3.7
- `docs/04-任务拆分/D-02-人工联调清单.md` — 新增：多窗口 GUI/多进程人工检查清单（M-01~M-16，含步骤/预期/对应任务，执行记录待负责人填写）
- `docs/项目进度.md` — 修改：C-09、D-01 标记已完成（2026-12-29）；D-02 置为 🟨 进行中（自动化端到端已通过，人工联调清单待负责人执行填写）；统计与变更记录更新
- `docs/04-任务拆分/03-客户端.md`、`docs/04-任务拆分/04-联调测试与交付.md` — 修改：C-09、D-01 状态置为 ✅ 已完成，D-02 状态置为 🟨 进行中
- `docs/log.md` — 本日志 #9

**修改内容：**
1. C-09：实现 `ResultPanel` 并接入 `MainFrame` 状态机；进入 RESULT 启动 15 秒自动返回倒计时，支持短时间注入测试；返回/离开按钮、重复点击抑制、自动返回只发送一次；收到 417 BACK_TO_ROOM 视为服务端已超时重置切回 ROOM；修复 S-12 RESULT 成员离开广播导致的客户端提前切回 ROOM 问题。
2. D-01：新增 `test/AllTests.java` 统一入口并保留 scripts 回归脚本；核对既有 G-02~G-04、S-03、S-07~S-11 覆盖；执行变异抽查并恢复。
3. D-02：补齐真实 TCP 端到端自动化联调并整理人工联调清单；自动化未发现新增缺陷，人工场景待负责人实际执行填写。

**变异抽查与恢复记录：**
- 临时将 `src/bnb/common/GameConfig.java` 中 `MOVE_STEP_MS` 由 `20` 改为 `10` 后编译并运行 `PlayerMovementTest`：退出码 1，出现 5 项失败（如“速度 5 单格耗时 120”期望 120 实际 160）；
- 立即恢复 `MOVE_STEP_MS = 20`（`git diff -- src/bnb/common/GameConfig.java` 为空），重新编译并运行 `PlayerMovementTest` 退出码 0，无变异改动残留。

**验证记录：**
- `scripts/build.bat`：编译成功（JDK 25.0.4.1，退出码 0）；
- `java -Dfile.encoding=UTF-8 -cp "out;out-test" AllTests`：36 个入口全部通过，断言通过 5538 项、失败 0 项，退出码 0；
- `scripts/test.bat` / `scripts/test.sh`：全部测试类（34 个）与 2 个自测入口通过，退出码 0；
- 自动化端到端（`EndToEndFlowTest` 83 项）：真实 Server + 2/3 客户端完整对局与再开局、游戏中离开/断线 OPPONENTS_LEFT、服务端关闭 KICKED、满员 412/游戏中 413、C-09 15s 自动返回与服务端超时两种先后顺序竞态均通过；
- 人工联调（多窗口 GUI/真实多进程/Alt+Tab/窗口关闭/3 房间并发/连续多局/录屏前试玩）未执行，已列入 `docs/04-任务拆分/D-02-人工联调清单.md` 等待负责人实际执行并填写。

**注意事项：**
- 对应任务：C-09（已完成）、D-01（已完成）、D-02（🟨 进行中：自动化端到端已通过，人工联调清单尚未执行）、S-12 并发收口；未修改协议消息类型与字段；未实现 C-10；未改 AI 会话记录。
- 人工执行记录不得由 AI 代填；执行后请在 `docs/log.md` 追加实际记录与截图/日志证据，再更新 D-02 状态。

### [2026-12-20] #8 实现登录会话与昵称管理（S-02）

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `src/bnb/server/lobby/Session.java` — 新增：会话（`playerId`、`name`、`ClientConnection`；`Room` 引用留给 S-04，未创建 Room 占位类）
- `src/bnb/server/lobby/LobbyManager.java` — 新增：`login`（已登录 404 → trim/NAME_REGEX 402 → 在线重名 403 → 分配 playerId 1 自增、失败不占号 → 创建 Session → 绑定连接 → 发送 `LOGIN_OK|<id>`）、`logout`（幂等，释放昵称并解绑会话，不影响同名新会话）、辅助查询
- `src/bnb/server/lobby/AuthDispatcher.java` — 新增：最小认证分发（替换 ServerMain 的 S-01 占位监听器）：PING→PONG、LOGIN→LobbyManager（失败 `ERROR|<code>|LOGIN|<说明>`）、未登录其他已解码消息 401、已登录其他消息暂只记日志、断线时调用 `logout`
- `src/bnb/server/net/RequestException.java` — 新增：业务异常（code + 中文说明）与错误码常量 400/401/402/403/404/500
- `src/bnb/server/net/ClientConnection.java` — 修改：登录态以 `session` 为唯一真源（`getSession()` / `setSession(Session)`，`isLoggedIn()` 即 `session != null`）；移除独立 `loggedIn` 布尔与 `markLoggedIn()`
- `src/bnb/server/net/ConnectionRegistry.java` — 修改：注释同步为 `isLoggedIn()`（绑定 Session）语义
- `src/bnb/server/ServerMain.java` — 修改：默认监听器替换为 `AuthDispatcher` + 自有 `LobbyManager`（`getLobbyManager()`）；新增 `ServerMain(int, LobbyManager, LongSupplier)`；删除旧占位监听器
- `test/bnb/server/lobby/LobbyManagerTest.java` — 新增：129 项断言（直接 API：全部非法昵称含 `|` `;` `=` `:` `,` → 402、失败不占号、合法边界昵称、404 原会话不变、logout 幂等与旧会话不误删新映射、断线清理、并发直接调用同名仅一个成功）
- `test/bnb/server/lobby/LoginFlowTest.java` — 新增：178 项断言（真实 TCP：成功登录与 id 自增/trim、402/403/404、失败不耗号、400 缺字段、未登录其他消息 401、断线重登新 id、并发同名 10 轮、登录后不受 10 秒登录超时关闭、每 5 秒 PING 模拟存活 35 秒与心跳超时释放昵称）
- `test/bnb/server/net/ConnectionRegistryTest.java`、`test/bnb/server/ServerMainTest.java` — 修改：S-01 测试改用 `conn.setSession(new Session(...))` 绑定登录态（移除 `markLoggedIn` 调用）
- `scripts/test.bat`、`scripts/test.sh` — 修改：测试清单加入 `LobbyManagerTest`、`LoginFlowTest`
- `docs/05-接口约定.md` — 修改：§7.2 登录态唯一真源与 S-02 落地说明、§7.3 最小认证分发中间态、§7.4 `login`/`logout` 语义与已实现辅助方法、§12 测试清单、§13 登记 **v3.2**（无消息类型/字段变更）
- `docs/04-任务拆分/02-服务端.md` — 修改：S-02 状态置为 🟨 进行中（PR 待合并）
- `docs/项目进度.md` — 修改：S-01 标记完成（PR #7 合并 `bc38697`）；S-02 置为进行中（PR 待合并）；D-01 备注补充 S-02 测试；统计更新为已完成 5 / 进行中 4 / 未开始 23；风险记录与变更记录更新
- `docs/03-AI会话记录/2026-12-20-006-登录会话与昵称管理S-02实现.md`、`README.md` — 新增会话记录 006，更新索引与任务×AI 追溯表
- `src/README.md`、`README.md` — 更新服务端已实现文件与当前阶段
- `docs/log.md` — 本日志 #8

**修改内容：**
1. 做了什么改动：实现 S-02 登录链路——`Session`、`LobbyManager.login/logout`、`RequestException`、最小认证分发 `AuthDispatcher`，并将 `ServerMain` 默认监听器替换为 `AuthDispatcher`；登录态改为以 `ClientConnection.session` 为唯一真源，移除 `markLoggedIn()` 并同步 S-01 测试；新增两组自动化测试与文档同步。
2. 为什么做这个改动：使真实服务端能够完成「连接 → LOGIN → LOGIN_OK / ERROR → 断线释放昵称」的登录链路，为 S-04 房间与 S-05 路由提供会话身份（`playerId`、昵称、连接）。
3. 关键实现细节：`LobbyManager` 方法均 `synchronized(this)`；校验顺序 404 → 402 → 403，全部通过后才 `nextPlayerId++`（失败不占号、不复用）；`AuthDispatcher`：`PING|<t>`→`PONG|<t>`（缺字段 400）、`LOGIN` 缺字段 400、其他已解码消息未登录回 `ERROR|401|<req>|请先登录`、已登录暂不回包、解码失败与畸形计数留给 S-05；`onDisconnected` 中调用 `logout` 释放昵称并 `setSession(null)`。

**注意事项：**
- 对应任务：S-02（进行中，PR 待合并）；AI 会话记录：2026-12-20-006。
- 未修改任何协议消息类型与字段；未修改 `bnb.common`；未实现 S-03/S-04、S-05 完整路由、S-06 或客户端；未创建 Room 占位类。
- `Session` 绑定为登录态唯一真源：`isLoggedIn() == (getSession() != null)`；S-01 的 `markLoggedIn()` 已移除。
- 解码失败在 S-02 最小分发中仅忽略（`Message.decode` 记录 WARNING 日志），`ERROR|400||…` 应答与畸形计数待 S-05 实现。
- 仅在 S-02 完成而 S-04/S-05 尚未实现时：登录成功后除 `PING`/`LOGIN` 外的消息暂只记录日志、不回包（中间状态）。
- 关于"用IDEA写代码"：本会话在命令行完成编写与验证；源码为标准 `src/bnb/...` 包目录、JDK 17 纯 Java、无 IDE 专属文件，可在 IntelliJ IDEA 中直接打开仓库根目录并设置 `src`/`test` 源根后运行。

**评审修订（2026-12-20）：**
- 删除 `LoginFlowTest` 一条恒真断言（179 → 178）；修正 `接口约定` §7.2 表格与 §7.3 伪代码为连接层实际语义；S-05 任务卡移除重复刷新 `lastActivityAt` 并改用 `getSession()`；S-03 任务卡 `BOX_RATIO` 更正为 `GameConfig.SOFT_BOX_RATIO`；`ServerMain` 过时字段注释同步。

**验证记录：**
- `cmd /c scripts\test.bat` 与 `bash scripts/test.sh` 均通过、退出码 0；共 8 个测试类 + 2 个自测入口：GameConfigTest 76、MessageTest 203、MapCodecTest 46、ClientConnectionTest 97、ConnectionRegistryTest 127、ServerMainTest 55、**LobbyManagerTest 129**、**LoginFlowTest 178**、Message 自测 22、MapCodec 自测 7，失败均为 0；
- 新增 2 个测试类连续运行 5 轮全部通过（含并发同名登录用例）；
- `javac -encoding UTF-8 -Xlint:all` 编译源码与测试无警告；
- 覆盖：登录成功 1/2/3 递增 id 与 trim、非法昵称 402（网络 + 直接 API 含 `|` `;` `=` `:` `,` 等）、重名 403（区分大小写、trim 后比较）、已登录再登录 404 原会话不变、失败不耗号且连接可用、断线后同名重登新 id、并发同名 TCP 10 轮 + 直接调用 10 轮仅一个成功、PING 正常、未登录其他消息 401、缺字段 400、登录后不被 10 秒登录超时关闭（未登录连接同一时刻仍按 10 秒关闭）、每 5 秒 PING 模拟存活 35 秒与心跳超时 `KICKED|HEARTBEAT_TIMEOUT` 释放昵称；
- `out/`、`out-test/` 未入库。

---

### [2026-12-20] #7 实现服务端启动、连接管理与心跳（S-01）

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `src/bnb/server/ServerMain.java` — 新增：端口参数解析与错误退出、接受循环、最小超时调度 `server-timeout-checker`（1000ms 调用 `ConnectionRegistry.checkTimeouts`）、关闭钩子/`stop()` 优雅关闭（广播 `KICKED|SERVER_SHUTDOWN`）、S-01 临时默认监听器（仅应答 `PING`→`PONG`）
- `src/bnb/server/net/ConnectionListener.java` — 新增：`onLine` / `onDisconnected` 回调接口
- `src/bnb/server/net/ClientConnection.java` — 新增：读线程 `conn-<id>-read` + 写线程 `conn-<id>-write`、容量 256 有界队列、`send` 线程安全非阻塞、UTF-8 按行读取与 8192 字节上限、半包/粘包/CRLF/空行处理、`lastActivityAt`、最小登录态、幂等 `close` 与唯一一次 `onDisconnected`
- `src/bnb/server/net/ConnectionRegistry.java` — 新增：连接登记、`checkTimeouts(long now)` / `checkTimeouts()`、`closeAll` / `awaitAllClosed` / `forceCloseAll`
- `test/bnb/server/ServerTestSupport.java` — 新增：测试辅助（`MutableClock`、`RecordingListener`、`TestServer`、`ClientSocket`）
- `test/bnb/server/net/ClientConnectionTest.java`、`test/bnb/server/net/ConnectionRegistryTest.java`、`test/bnb/server/ServerMainTest.java` — 新增：S-01 自动化测试（97 + 124 + 55 项断言）
- `scripts/test.bat`、`scripts/test.sh` — 修改：测试清单加入 3 个服务端测试类
- `docs/05-接口约定.md` — 修改：§7.2 / §7.6 增加 S-01 落地与衔接说明，§12 更新测试清单，§13 登记 v3.1（无消息类型/字段变更）
- `docs/04-任务拆分/02-服务端.md` — 修改：S-01 状态置为 🟨 进行中（PR 待合并）
- `docs/项目进度.md` — 修改：S-01、D-01、D-04、D-06 状态与备注；修正 M1 测试口径（76/203/46，自测 22/7）；删除 S-01“待按 v2 修订”过时备注；风险记录与变更记录更新
- `docs/03-AI会话记录/2026-12-20-005-服务端连接层S-01实现.md`、`README.md` — 新增会话记录 005，更新索引与任务×AI 追溯表
- `src/README.md`、`README.md` — 更新服务端已实现文件与当前阶段
- `docs/log.md` — 本日志 #7

**修改内容：**
1. 做了什么改动：实现 S-01 连接层——`ServerMain`（入口、参数与端口错误处理、接受循环、最小超时调度、优雅关闭）、`ClientConnection`（每连接读/写线程、有界发送队列、按行读取与长度限制、统一关闭）、`ConnectionRegistry`（连接登记与登录/心跳超时检查）、`ConnectionListener`，并补齐可自动运行的服务端测试与一键脚本清单。
2. 为什么做这个改动：为后续 S-02（登录）与 S-05（消息路由）提供稳定可靠的 TCP 收发通道与超时基础设施；S-06 尚未实现，故超时检查以可注入时钟 + `checkTimeouts(now)` 形式提供，由 `ServerMain` 最小调度器周期调用，供 S-06 复用。
3. 关键实现细节：发送统一走 `Message.encode()`（已恰好包含一个 `
`，不重复追加）；单行内容 UTF-8 字节数 > `MAX_MESSAGE_BYTES=8192`（不含 `
` / `
`）→ `KICKED|PROTOCOL_ERROR` 后关闭，并正确处理"8192 字节 + CRLF"边界；空行忽略且不刷新 `lastActivityAt`；`close()` 幂等，`onDisconnected` 仅在读线程 `finally` 中回调一次；关闭路径统一为 `closeInternal(kickReason, logReason)`（`PROTOCOL_ERROR` / `HEARTBEAT_TIMEOUT` / `SERVER_SHUTDOWN` 尽力发 KICKED，`LOGIN_TIMEOUT` / `SEND_QUEUE_FULL` / 读写失败 / 对端断开直接关闭）；最小登录态 `isLoggedIn()/markLoggedIn()`，`Session` 绑定留给 S-02。

**注意事项：**
- 对应任务：S-01（进行中，PR 待合并）；AI 会话记录：2026-12-20-005。
- **`Session` 绑定留给 S-02**（接口约定 §7.2）；本任务未实现昵称校验、`playerId` 分配、`LOGIN` 分发，未引入 `Session`/`Room` 占位类；未修改 `bnb.common`，消息类型/字段无变化。
- 超时检查归属：`ConnectionRegistry.checkTimeouts(long now)` 为纯方法，S-01 由 `ServerMain` 最小调度器 `server-timeout-checker`（1000ms 周期）调用，**不是**对局调度器；S-06 `GameScheduler` 按 tick 复用该方法。已在接口约定 §13 登记 v3.1。
- S-01 默认监听器仅应答 `PING`→`PONG` 并记录其他消息类型（S-05 路由实现后由 `MessageRouter` 替换），不会标记登录；因此仅 S-01 运行时真实连接会在 10 秒后因未登录被关闭（中间状态，符合设计）。
- `ServerMain` 未设置 `SO_REUSEADDR`，保证 Windows 下端口被占用能可靠抛出 `BindException` 并返回退出码 1。

**验证记录：**
- `cmd /c scripts\test.bat` 与 `bash scripts/test.sh` 均通过、退出码 0；共 6 个测试类 + 2 个自测入口：GameConfigTest 76、MessageTest 203、MapCodecTest 46、ClientConnectionTest 97、ConnectionRegistryTest 124、ServerMainTest 55、Message 自测 22、MapCodec 自测 7，失败均为 0；
- 新增 3 个测试类连续运行 5 轮全部通过（无偶发失败）；
- `javac -encoding UTF-8 -Xlint:all` 编译源码与测试无警告；
- 覆盖：8192 字节允许（LF/CRLF/中文 8192 字节）与 8193 字节拒绝、半包/粘包/CRLF、空行不刷新 `lastActivityAt`、登录超时（不发 KICKED，未登录消息不延长时限）、心跳超时（`KICKED|HEARTBEAT_TIMEOUT`）、每 5 秒 PING 模拟存活 35 秒、`onDisconnected` 只回调一次、慢消费队列满非阻塞关闭、端口参数非法/端口被占用返回 1 与可读错误、子进程非 0 退出码、`stop()` 广播 `KICKED|SERVER_SHUTDOWN`、单客户端异常断开不影响其他连接、最小调度器按注入时钟触发超时；
- `out/`、`out-test/` 未入库。

---

### [2026-12-20] #6 评审问题整改：协议 v3 与文档、常量、脚本同步修订

**修改人：** liumq
**修改类型：** 修改
**涉及文件：**
- `src/bnb/common/GameConfig.java` — 修改：`MAX_MESSAGE_LENGTH` 更名为 `MAX_MESSAGE_BYTES`（UTF-8 字节语义）；补齐 `LOGIN_TIMEOUT_MS`、`HEARTBEAT_INTERVAL_MS`、`HEARTBEAT_TIMEOUT_MS`、`CONNECT_TIMEOUT_MS`、`SEND_QUEUE_CAPACITY`、`MAX_BAD_LINES`、`RETURN_TIMEOUT_MS`、`TICK_MS`、`SNAPSHOT_INTERVAL_TICKS`、`INTERP_DELAY_MS`、`RENDER_TIMER_MS`、`ROOM_LIST_REFRESH_MS`、`MAX_SNAPSHOTS`、`MAX_CHAT_LENGTH`、`NAME_REGEX` 与 `snapshotIntervalMs()`
- `src/bnb/common/MessageType.java` — 修改：消息类型由 8 个扩充为 24 个，覆盖完整大厅/房间/对局/心跳流程
- `src/bnb/common/Message.java` — 修改：`decode` 长度校验改为 UTF-8 字节数；自测样例更新为 v3 报文
- `test/bnb/common/GameConfigTest.java` — 修改：新增常量、正则与 `snapshotIntervalMs` 断言（57 → 76 项）
- `test/bnb/common/MessageTest.java` — 修改：24 个类型、新编码样例、按字节计长度用例（82 → 203 项）
- `scripts/build.bat`、`scripts/build.sh`、`scripts/test.bat`、`scripts/test.sh`、`scripts/start-server.bat`、`scripts/start-client.bat` — 新增：一键编译、一键测试与启动脚本
- `docs/05-接口约定.md` — 改写为 v3（13 节）：24 个消息类型、`STATE`/`GAME_OVER`/`ERROR` 完整字段、错误码表、`MOVE` 按键状态语义、字节长度、恢复第 7~12 节
- `docs/02-设计说明/设计说明.md`、`docs/02-设计说明/用户手册.md` — 设计说明升级 v0.3；用户手册改为当前可用版（编译、测试、脚本、常见问题）
- `docs/04-任务拆分/02-服务端.md`、`03-客户端.md`、`04-联调测试与交付.md`、`README.md` — 任务卡与总览按 v3 修订（重写 S-05、C-07 等）
- `docs/06-PR格式要求.md` — 示例中的旧消息名更新
- `README.md`、`src/README.md` — 当前阶段、文档版本、脚本与快速开始更新
- `docs/03-AI会话记录/2026-12-20-004-评审问题整改与协议v3.md`、`个人主导工作清单.md`、`README.md` — 新增会话记录 004 与个人主导工作清单，更新索引与追溯表
- `docs/log.md`、`docs/项目进度.md` — 日志 #6、阻塞与风险记录、进度更新

**修改内容：**
1. 做了什么改动：按项目负责人 2026-12-20 评审意见整改 P0/P1 问题——接口约定升级 v3、公共层代码与测试更新、S/C 任务卡与设计说明同步修订、补齐 `GameConfig` 常量、新增一键脚本、更新 README/用户手册/进度表、合并堆叠 PR 并同步 `main`。
2. 为什么做这个改动：协议与任务卡是 S-01 开工前的阻塞项；长度口径、常量位置与脚本缺失会导致实现阶段硬编码与规范不一致；公共层停留在特性分支会使 `main` 基线缺失。
3. 关键实现细节：`MessageType` 共 24 个（C→S：LOGIN、LIST_ROOMS、CREATE_ROOM、JOIN、LEAVE_ROOM、READY、START_GAME、MOVE、BOMB、CHAT、BACK_TO_ROOM、PING；S→C：LOGIN_OK、ROOM_LIST、ROOM_JOINED、ROOM_UPDATE、ROOM_LEFT、CHAT、GAME_START、STATE、DEAD、GAME_OVER、ERROR、KICKED、PONG）；`STATE` 含 `remain` 及 `pl`（含威力/炸弹上限/速度/击杀）、`bm`、`bl`、`it`；`GAME_OVER|reason|winner|stats`；`ERROR|code|req|message`；`MOVE|<U/D/L/R>|<0/1>` 与无字段 `BOMB` 不含 `playerId`；`Message.decode` 按 `text.getBytes(UTF_8).length > 8192` 判定；`.bat` 脚本用纯 ASCII + 相对路径清单（规避中文路径下 javac `@argfile` 编码问题）。

**注意事项：**
- 对应任务：G-02、G-03（修订）；D-01、D-06（部分完成）；AI 会话记录：2026-12-20-004。
- 评审中的 P0"服务端/客户端核心代码与联调未开始"不在本次文档/公共层整改范围，下一步按 S-01 开始实施；任务卡已无未定义协议或接口阻塞。
- 堆叠 PR 合并结果：PR #2（G-02）→ PR #5（G-03）→ PR #4（G-04）；原 PR #3 因基线分支删除被自动关闭且无法重开，以内容相同的 PR #5 替代。
- 录屏（D-05）与最终交付压缩包（D-06 余项）待 M4 联调完成后执行。

**验证记录：**
- `cmd /c scripts\test.bat` 与 `bash scripts/test.sh` 均通过、退出码 0：GameConfigTest 76 项、MessageTest 203 项、MapCodecTest 46 项、Message 自测 22 项、MapCodec 自测 7 项；
- `javac -encoding UTF-8 -Xlint:all` 编译 src/test 无警告；
- Markdown 表格列数与相对链接脚本校验 0 问题；旧协议消息名（`C_*`/`S_*`）在任务卡与设计说明中残留 0 处（历史 AI 记录中的原文引用除外）；
- `out/`、`out-test/` 未入库。

---

### [2026-12-20] #5 实现地图字符串编解码与校验

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `src/bnb/common/MapCodec.java` — 新增：`TileType[][]` 与 `0/1/2` 扁平字符串互转，校验行列数与字符；`EncodeResult` / `DecodeResult` 记录类；`main` 自测
- `test/bnb/common/MapCodecTest.java` — 新增：46 项断言（往返、行优先下标、全 0/1/2、显式行列重载、decode/encode 非法输入、不抛异常）
- `docs/04-任务拆分/01-公共基础.md` — 重写 G-04 任务卡并与实现对齐
- `README.md`、`src/README.md` — 更新当前阶段、编译/自测命令与已实现的公共包结构
- `.gitignore` — 显式忽略测试编译输出目录 `out-test/`
- `docs/log.md`、`docs/项目进度.md` — 日志 #5 与进度更新（M1 完成）

**修改内容：**
1. 做了什么改动：实现 G-04：新增 `MapCodec`，完成地图二维数组与字符串的双向转换、行列与字符校验、结果对象返回及自测。
2. 为什么做这个改动：为地图数据的传输（协议 `STATE` 字段）与本地逻辑/渲染提供统一、可校验的编码格式，并使非法输入可被明确识别而不抛异常。
3. 关键实现细节：字符集固定 `0/1/2`（不扩展）；行优先扁平编码 `row * cols + col`，默认行列直接引用 `GameConfig.MAP_ROWS × GameConfig.MAP_COLS`（13×15=195）；`encode` 校验数组/行/格子非 null 与行列匹配，`decode` 校验非 null、长度与逐字符合法性；所有失败返回带中文说明的 `EncodeResult`/`DecodeResult`，不抛异常；`decode` 每次返回新数组。

**注意事项：**
- 对应任务：G-04（已完成）；AI 会话记录：2026-12-20-003。
- `MapCodec` 只做语法与行列校验，不校验玩法布局（外圈墙、出生点等由后续地图生成任务负责）。
- 本轮 G-02 ~ G-04 完成后公共模块（M1）全部就绪；S/C 任务卡中的 v1 消息名与内部接口仍待对应任务按接口约定 v2 修订。

**验证记录：**
- `javac -encoding UTF-8 -Xlint:all` 编译 src 与 test 通过，无警告；
- `java -cp out bnb.common.MapCodec` 自测通过 7 项、失败 0 项，退出码 0；
- `java -cp "out;out-test" bnb.common.MapCodecTest` 通过 46 项；回归 `GameConfigTest` 57 项、`MessageTest` 82 项均通过；
- `out/`、`out-test/` 未入库，`git status` 干净。

---

### [2026-12-20] #4 实现通信协议消息模型与编解码

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `src/bnb/common/MessageType.java` — 新增：消息类型枚举（LOGIN、JOIN、MOVE、BOMB、STATE、DEAD、GAME_OVER、ERROR）与 `fromName`
- `src/bnb/common/Message.java` — 新增：位置字段消息模型 `TYPE|field1|field2\n`，`encode` / `decode`、`DecodeError` 枚举、`DecodeResult` 记录类、`main` 自测
- `test/bnb/common/MessageTest.java` — 新增：82 项断言（编码格式、8 种消息往返、空字段/CRLF 兼容、错误码类别、构造校验）
- `docs/04-任务拆分/01-公共基础.md` — 重写 G-03 任务卡并与实现对齐
- `docs/log.md`、`docs/项目进度.md` — 日志 #4 与进度更新

**修改内容：**
1. 做了什么改动：实现 G-03：新增 `MessageType` 与 `Message`，完成协议编码、解码、错误识别与日志记录，并提供 `main` 自测与测试类。
2. 为什么做这个改动：为服务端与客户端之间的文本通信提供统一的消息模型，使非法报文可被识别、记录而不导致进程崩溃。
3. 关键实现细节：编码 `TYPE|field1|field2\n`（无字段 `TYPE\n`，空字段保留）；`decode` 依次处理 null/空/仅换行、去除末尾 `\n`/`\r\n`、长度上限 `GameConfig.MAX_MESSAGE_LENGTH=8192`、多余换行、缺少类型、未知类型（大小写敏感），失败时用 `java.util.logging` 打 WARNING（原始输入截断至 100 字符）并返回 `DecodeResult.fail(error, errorMessage)`，不抛异常；构造 `Message` 时字段含 `|`、`\r`、`\n` 或为 null、类型为 null 抛 `IllegalArgumentException`（编程错误）。

**注意事项：**
- 对应任务：G-03（已完成）；AI 会话记录：2026-12-20-003。
- `Message` 层不校验字段个数与含义，业务校验归后续服务端/客户端任务；`MessageType` 当前仅含 8 个核心类型，新增类型按接口约定第 8 节登记。
- 各消息字段顺序为接口约定 4.4 节的 v2 初始约定（`STATE` 等复杂消息待 S/C 任务细化）。
- 术语与格式：字段分隔符 `|`，消息结束符 `\n`；不使用对象序列化与 JSON 库。

**验证记录：**
- `javac -encoding UTF-8 -Xlint:all` 编译 src 与 test 通过，无警告；
- `java -cp out bnb.common.Message`：8 种消息往返 + 7 类非法输入全部通过（15/15），退出码 0，非法输入均输出 WARNING 日志；
- `java -cp "out;out-test" bnb.common.MessageTest`：通过 82 项，失败 0 项；回归 `GameConfigTest` 通过 57 项；
- `out/`、`out-test/` 未入库，`git status` 干净。

---

### [2026-12-20] #3 实现全局配置常量与公共枚举

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `src/bnb/common/GameConfig.java` — 新增：集中管理网络、地图、炸弹与爆炸、移动、道具、对局、输入限制等常量，提供简单静态工具 `moveIntervalMs`
- `src/bnb/common/Direction.java` — 新增：四方向枚举（协议码 U/D/L/R、位移 dx/dy、中文名、`fromCode`）
- `src/bnb/common/TileType.java` — 新增：地图格子枚举（'0' 空地 / '1' 墙 / '2' 箱子、`fromCode`）
- `src/bnb/common/PlayerState.java` — 新增：玩家状态枚举（W 等待中 / A 存活 / D 阵亡、`fromCode`）
- `src/bnb/common/ItemType.java` — 新增：道具类型枚举（P 威力 / B 炸弹数 / S 速度、`fromCode`）
- `test/bnb/common/GameConfigTest.java` — 新增：57 项断言，覆盖关键常量值与枚举转换
- `docs/05-接口约定.md` — 改写为 v2：定稿常量表与公共枚举，并同步位置字段协议、消息类型与 `MapCodec` 约定（为同批次 G-03/G-04 做准备）
- `docs/04-任务拆分/01-公共基础.md` — 重写 G-02 任务卡并与实现对齐
- `docs/02-设计说明/设计说明.md` — 升级 v0.2：公共层命名与协议对齐接口约定 v2，更新 5.5 时序与第 6 节
- `docs/04-任务拆分/README.md` — 增加批次修订说明与变更记录
- `docs/03-AI会话记录/2026-12-20-003-公共基础模块G-02至G-04实现.md`、`README.md` — 新增会话记录 003 并更新索引
- `docs/log.md`、`docs/项目进度.md` — 日志 #3 与进度更新

**修改内容：**
1. 做了什么改动：按 2026-12-20 批次任务清单实现 G-02，新增 `GameConfig` 与 `Direction`、`TileType`、`PlayerState`、`ItemType` 四个公共枚举，并补充 `GameConfigTest`。
2. 为什么做这个改动：把端口、地图行列、炸弹倒计时、爆炸范围等数值集中到一处管理，为后续地图编解码、协议与玩法逻辑提供共享的常量和类型。
3. 关键实现细节：`GameConfig` 全部为 `public static final` 常量并带中文注释；`DEFAULT_PORT=9527`、`MAP_ROWS=13`、`MAP_COLS=15`、`BOMB_DELAY_MS=3000`、`DEFAULT_EXPLOSION_RANGE=1`、`MAX_EXPLOSION_RANGE=5`、`EXPLOSION_DURATION_MS=400`、`INITIAL_SPEED=1`、`MAX_SPEED=5`；`moveIntervalMs(speed)=200-20*(speed-1)`，越界抛 `IllegalArgumentException`；各枚举 `fromCode` 未知返回 `null`；不读取配置文件，未提前实现 G-03 消息类型。

**注意事项：**
- 对应任务：G-02（已完成）；AI 会话记录：2026-12-20-003。
- 本任务按批次要求未包含 `MessageType` / `Message`（属 G-03）；v1 草案中的 `Phase`、`ErrorCode` 等不再作为公共层必需项，后续任务按需补充。
- 术语统一：代码与协议中称"炸弹"，对应文档早期所称"水泡"。
- 按新 PR 流程，本提交位于任务分支 `G-02-全局配置常量与公共枚举`，PR 由该分支提交。

**验证记录：**
- `javac -encoding UTF-8 -Xlint:all` 编译 src 与 test 通过，无警告；
- `java -cp "out;out-test" bnb.common.GameConfigTest`：通过 57 项，失败 0 项，退出码 0；
- `out/`、`out-test/` 未入库，`git status` 干净。

---

### [2026-12-20] #2 新增 PR 格式要求并统一 log.md 日志格式

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `docs/06-PR格式要求.md` — 新增：分支与合并流程、PR 标题格式、PR 正文格式（与 log.md 条目一一对应）、注意事项与完整示例
- `docs/GitHub_PR格式要求_20261215.docx` — 原始要求文档归档入库
- `docs/log.md` — 按新规范改写：条目改为 `### [YYYY-MM-DD] #N 日志标题` 结构，补齐修改人 / 修改类型 / 涉及文件 / 修改内容 / 注意事项；历史内容改写为条目 #1
- `docs/04-任务拆分/README.md` — 完成定义（DoD）增加"经任务分支提交 PR 并合并到 main、日志与 PR 一一对应"
- `docs/03-AI会话记录/README.md`、`docs/03-AI会话记录/2026-12-20-002-PR格式要求文档更新.md` — 新增 AI 会话记录 002 并更新索引
- `README.md` — 目录结构与文档导航新增 PR 格式要求；开发方式补充 PR 流程说明
- `docs/项目进度.md` — G-01 备注与变更记录更新

**修改内容：**
1. 做了什么改动：把项目负责人提供的《GitHub PR 格式要求》整理为 `docs/06-PR格式要求.md`，并将 `docs/log.md` 改造成与该要求配套的日志格式；同步修订任务拆分完成定义、README、AI 会话记录与项目进度。
2. 为什么做这个改动：确立"一个 PR 对应一条日志、PR 标题与日志条目一一对应"的协作规范，使每次改动可追溯到任务编号、涉及文件、验证结果与 AI 参与情况。
3. 关键实现细节：PR 标题格式 `YY/MM/DD [#编号] 变更类型：一句话概括（+ log.md #编号）`；分支按 `<任务编号>-<任务名称或主题>` 命名，复用同一分支可多次提 PR；合并采用 GitHub 默认 Merge commit，保留 `Merge pull request #NN from liumq070424/<分支名>`；纯文档 PR 标注"（纯文档）"并写日志；`out/` 等产物不入库；密钥与 token 不得写入 PR 或日志。

**注意事项：**
- 自本条起，新改动按"任务分支 → PR → 合并到 main"流程提交；本次改动本身通过 `G-01-PR格式要求` 分支的 PR #1 合入，作为流程示范。
- 标题中的 `#编号` 是 log.md 条目号，不是 GitHub 自动分配的 PR 号。
- 对应任务：G-01（文档体系补充，无新增任务编号）；AI 会话记录：2026-12-20-002。

**验证记录：**
- 文档表格列数、相对链接有效性已脚本校验通过；
- `git status` 干净，无 `out/`、临时文件入库。

---

### [2026-12-20] #1 初始化泡泡堂项目仓库与文档体系

**修改人：** liumq
**修改类型：** 新增
**涉及文件：**
- `README.md` — 项目简介、课程分档对照、目录结构、文档导航、技术栈与运行说明
- `.gitignore`、`.gitattributes` — 排除编译产物、IDE 文件、原始参考视频与 Office 临时文件；统一 LF 换行并标记二进制文件
- `src/README.md` — 代码目录与规划包结构（`bnb.common` / `bnb.server` / `bnb.client`）
- `video/README.md` — 录屏课程要求、录制大纲、文件规范与索引模板
- `docs/01-作业要求/作业要求.docx`、`docs/01-作业要求/作业要求.md` — 课程作业要求原件与 Markdown 文字版
- `docs/02-设计说明/设计说明.md`、`docs/02-设计说明/用户手册.md` — 设计说明 v0.1、用户手册占位
- `docs/03-AI会话记录/README.md`、`docs/03-AI会话记录/2026-12-20-001-项目初始化与文档体系.md` — AI 会话归档规范、索引与记录 001
- `docs/04-任务拆分/README.md`、`01-公共基础.md`、`02-服务端.md`、`03-客户端.md`、`04-联调测试与交付.md` — 任务拆分为 G/S/C/D 共 32 项（题干/输入/输出/规则/边界/验收）、依赖图与里程碑
- `docs/05-接口约定.md` — 协议 v1：包结构、全局常量、文本行协议、消息目录、错误码、模块接口、线程安全与测试接口约定
- `docs/log.md`、`docs/项目进度.md` — 开发日志与项目进度表

**修改内容：**
1. 做了什么改动：搭建 `src/`、`docs/`、`video/` 目录与七类文档，初始化 Git 并创建 GitHub 私有仓库 `liumq070424/bnb-java`，推送首次提交 `c260004`。
2. 为什么做这个改动：落实《作业要求》与项目负责人提出的目录、任务拆分与记录要求，为后续编码建立统一的协议、任务编号与进度口径。
3. 关键实现细节：选题为模仿《泡泡堂》的 Java Swing + TCP 多人对战游戏（15×13 网格、每房间 2–4 人、水泡 3s / 水柱 400ms / 连锁引爆 / 30% 掉落三类道具、回合 180s、最后存活者胜）；服务端权威 + 20ms tick + 40ms 全量快照，客户端 100ms 插值；协议为 UTF-8 文本行 `TYPE|k=v|...`，11 条 C→S、12 条 S→C 消息，错误码 400~500；任务共 32 项（P0 28、P1 3、P2 1），G-01 标记完成。

**注意事项：**
- 原始 `作业要求/` 目录（含约 240MB 参考视频）与 `~$*` 临时文件不入库；作业要求正文已复制到 `docs/01-作业要求/`。
- 设计说明与接口约定中的技术选型、玩法数值为 AI 起草草案，待项目负责人评审确认（见 AI 会话记录 001 第 5 节）。
- 对应任务：G-01（已完成）；AI 会话记录：2026-12-20-001。
