# 原五子棋功能与弈间 Android 1.1.5 对照

原文可离线查阅。打开 `WorkBuddy-2107170900058902528-archive.zip` 中的 `conversation/WorkBuddy-2107170900058902528-conversation.md`，可按下表轮次定位。对应 JSON 有 42 轮、84 条提问与答复。第 01 轮定义房间及观战规则，第 07、13 轮确认声音和掉线方案，第 12、25、28 轮要求重做视觉、上传头像并复核功能，第 40–42 轮列出联机及界面回归条件。

第 37 轮审计的是旧 Flutter 1.2.2+5，当时已发现加入方点棋盘无法把棋传给房主。第 38–42 轮的最终回执均为额度错误。下表保留 1.1.4 及更早版本的实测经过。当前版本为 1.1.5，新增的四档蓝牙信号、飞行棋提示及本版复验结果列在文末。四位独立试玩者在 1.1.3 均操作 Android 9 模拟器。1.1.4 的本地五子棋移到 Android 17，另外三张棋桌仍用 Android 9。中国象棋、飞行棋属于新棋种。

## 玩家操作与验证

| 原要求或原有玩法 | 弈间中的操作与结果 | 可核对的实现和证据 |
| --- | --- | --- |
| 同机、三档人机、自选棋色、落子无悔（37、42） | 15 路、黑先、无禁手，横竖斜五连或长连胜，满盘无五连和。同机和人机均可选黑白，支持认输、续盘，五子棋界面和房间协议均无悔棋入口。 | [棋规](rules_audit.md) · [开局与操作](../app/src/main/java/com/kc/board/ui/KBoardApp.kt) · [独立棋规检查](../quality/BoardAudit.kt)。80 局、6,698 个局面逐手核对。1.1.3 玩家用坐标 G8 完成白方斜五。1.1.4 玩家执白挑战标准电脑，第 7 手续盘后棋子、轮次和末手标记复原。第 13 手黑 J5 封住白 J6 至 J9，随后设备断连，终局未见。 |
| 附近联机、凭码或扫码先选身份、满席可观战（01、42） | 首页「附近联机」并列写有「局域网 · 蓝牙」。四位码保留前导零。相机、相册或附近列表均可选棋手／观众。两席满时申请棋手会收到转观众提示。观众可中途加入并取得现局。相机被拒时可转相册、进系统设置。 | [房间入口](../app/src/main/java/com/kc/board/ui/RoomsScreen.kt) · [扫码](../app/src/main/java/com/kc/board/ui/RoomQrWidgets.kt) · [邀请码检查](../quality/RoomInviteAudit.kt)。184 张二维码覆盖旋转、反相、旧码与两种传输。实体机对焦另验。 |
| 加入端点盘、认输、房主观战、三端一致及来源校验（40–42） | 加入端把落子或认输发给建房设备。房主坐观众席时仍由同一设备裁定。玩家请求只带着法、局号及版本。棋色和席位由连接对应的成员推导。越权或错回合的行动被拒。正常逐手发增量，迟到、重连或缺步时补全局快照。 | [接入与回放](../app/src/main/java/com/kc/board/net/RoomController.kt) · [主机裁定](../app/src/main/java/com/kc/board/net/RoomAuthority.kt) · [房间回归](../quality/RoomAudit.kt) 的 `movesAndRematch`。回环 TCP 比较主机、两名棋手和观众的完整棋谱。Android 9 上，1.1.1 的 9494 房黑方斜五、1.1.3 的 0779 房白方认输，均以加入端原屏和另一 Android 进程棋谱双端复核。1.1.4 的 3282 房由加入端原屏逐手复盘，黑 C5 在第 17 手连成斜五。房主保存了开房记录，逐手回执缺失。三端完整安卓界面仍待同测。 |
| 每局双方准备、只读观战、场间指定换席（01、13、40–42） | 两席都在线并各自准备才开局。再开会清空准备。大厅或棋盘中，失去连接的加入端无法启动下一局。观众可指定目标，目标可同意或拒绝。双方同意换席后须重新准备。房主从对局或观战退回大厅，棋局继续。 | [大厅](../app/src/main/java/com/kc/board/ui/RoomsLobby.kt) · [席位操作](../app/src/main/java/com/kc/board/ui/RoomsWidgets.kt) · [房间回归](../quality/RoomAudit.kt) 中的 `confirmedSeats`、`movesAndRematch`。测试覆盖批准、拒绝及申请超时。 |
| 掉线保座、退出立即顶替、房间留存（01、13） | 掉线后暂停、不自动判负。观众可在 30 秒后直接顶替。主动退出的席位立即可接。原掉线棋手重连时，席位仍在便归位，已被顶替便观战。无人观战时可继续等，也可主动结束中断局。仍有在线观众时允许留房，与旧 `RoomController.shouldClose()` 的语义一致。 | [主机规则](../app/src/main/java/com/kc/board/net/RoomAuthority.kt) · [重连](../app/src/main/java/com/kc/board/net/RoomController.kt) · [房间回归](../quality/RoomAudit.kt) 中的 `rejoinAndTakeover`、`voluntaryLeave`、`hostDeparture`。注入时钟覆盖 29,999 ms 和 30,000 ms 两侧。 |
| LAN 目标独立、BLE 发现与多连接（01、37、40–42） | LAN 支持同网／热点、系统发现及 IP 直连。裸地址先确认房间，房间实例不符时拒绝。换入口重建连接目标，满席改看复用该次入房信息。BLE 使用广播和 GATT，每个客户端有独立连接和分包状态。 | [LAN](../app/src/main/java/com/kc/board/net/LanTransport.kt) · [BLE](../app/src/main/java/com/kc/board/net/BleTransport.kt) · [直连检查](../app/src/androidTest/java/com/kc/board/qa/DeviceChecks.kt) · [蓝牙复验](../quality/ble/README.md)。Android 17 模拟器上的 1.1.3 签名包实任房主，独立虚拟控制器发现并入房，黑、白各走一手，白方认输，安卓界面显示黑胜。 |
| 昵称、自选头像、棋盘图、页面背景（01、12–13、28、42） | 设置提供 8 枚内置头像及相册选图。预览和导出共用裁切框，可拖动、缩放、旋转，并调节明度、对比度、饱和度、模糊、不透明度。可从保留的源图重编。房间名册显示昵称和头像。自定义头像最大边长 64 像素，压缩目标 4 KiB、上限 8 KiB，按内容摘要去重。 | [编辑界面](../app/src/main/java/com/kc/board/ui/PlayerProfileEditor.kt) · [图片存取](../app/src/main/java/com/kc/board/ui/ProfileImages.kt) · [头像校验](../app/src/main/java/com/kc/board/net/Avatars.kt)。Android 仪器用例 `DeviceChecks.media` 检查裁切像素、压缩、持久化、编辑和移除。系统相册选图至三台手机显示同一头像的整条路径仍待实证。 |
| 图标、四主题、动态效果及墨玉选色（01、12、25、35、40–42） | 宣纸、墨玉、雾蓝、松绿四套主题可切换。墨玉已选棋色使用深字配金底，按最终色值计算对比度 8.44∶1。棋子入场和胜线有动效，跟随应用动效开关及系统动画设置。Android 启动器使用新版自适应图标。 | [四主题](../app/src/main/java/com/kc/board/ui/KBoardTheme.kt) · [棋色控件](../app/src/main/java/com/kc/board/ui/StudioComponents.kt) · [棋盘动画](../app/src/main/java/com/kc/board/ui/BoardDrawing.kt) · [图标](../app/src/main/res/drawable/kb_launcher_mark.xml)。色值结果仅涉及不透明前景和底色。 |
| 落子音、房间提示、静音与音量（05–07、42） | 按第 07 轮接受的声音方向，以木石落子声为主，普通误触保持安静，未设背景音乐。区分自己／对方落子、常规／减弱五连、结算、进退房、掉线、换席、就绪和扫码。支持主音量、系统静音及切后台停声。 | [事件与混音](../shared/src/commonMain/kotlin/com/kc/board/shared/audio/CueMixer.kt) · [Android 播放](../app/src/main/java/com/kc/board/ui/StudioAudio.kt) · [房间声效回归](../quality/RoomSoundAudit.kt)。原 18 类提示加飞行棋骰声共 19 个样本，已核对签名包资源，Android 9 SoundPool 全部加载成功。实体扬声器听感及端到端延迟仍待实听。 |

## 返回、场间与安装

- **房间和页面返回。** 1.1.4 的 3282 房实玩中，白方第 5 手后依次退至大厅、附近页、首页。重进「附近联机」后从「返回当前房间」「回到棋盘」恢复白席，F8 末手与白方回合都在，随后白下 G8、黑应 G9。进出前后，五手棋盘的同一区域逐像素相同。主页面用 75 ms 淡出、135 ms 淡入及 5 dp 位移。出场中按系统返回会恢复原显示页，离开本地棋桌时会暂停电脑决策。可关闭动效，应用也监听系统动画开关。[房间导航](../app/src/main/java/com/kc/board/ui/RoomsScreen.kt) · [转场与返回](../app/src/main/java/com/kc/board/ui/KBoardApp.kt) · [出场中快速返回检查](../quality/navigation-gesture.py)
- **场间与房间容量。** 胜负已定后，房主先点「回到等候室」，观众才可指定换席。当前每房合计最多 12 名成员，包含房主和保留的成员记录。可把管理权交给在线成员。开房设备仍承担裁判和传输，其进程必须保持在线。[大厅](../app/src/main/java/com/kc/board/ui/RoomsLobby.kt) · [权威状态机](../app/src/main/java/com/kc/board/net/RoomAuthority.kt)
- **个人资料与图片返回。** 默认昵称为「棋友」，1.1.4 的设置、建房、加入及资料同步统一保留最多 24 个 UTF-16 码元。上限处保留完整的表情字符。图片调节页的「返回裁切」和 Android 系统返回都先回裁切，保留本次选区。窄屏中的预设头像按实际宽度换行。[图片编辑](../app/src/main/java/com/kc/board/ui/PlayerProfileEditor.kt) · [昵称回归](../shared/src/commonTest/kotlin/com/kc/board/shared/profile/PlayerNicknameTest.kt)
- **安装与互通。** 原两件 APK 的清单为 `com.jianyuan.gomoku`、最低 API 21。弈间为 `com.kc.board.android`、最低 API 23。两应用独立安装，Android 5.0/5.1 仍须使用原包。新端可读部分旧邀请码，旧 Flutter 的 WebSocket 对局协议与现版 TCP 协议互不通用。第 42 轮列出的 Flutter 测试和预览适用于原工程。弈间的 Kotlin 测试、签名包实玩和 Android 设备记录可分别查阅。[版本变更](../CHANGELOG.md) · [构建及验收入口](build.md)

## 离线复核入口

开发期间的真机与签名包验收记录（`release/evidence/`）含设备信息，未随开源仓库发布。`Yijian-1.1.4-player-tests.zip` 封存从 1.1.1 到 1.1.4 的 13 份独立试玩记录、304 条命令、301 张原屏。包内 `players/SHA256SUMS.txt` 可校验每张原图，`players/evidence/1.1.4-lan-screen-replay.txt` 可按文件名复看 3282 房全部 17 手。第 42 轮列出的极窄屏头像、分段控件触控热区及渲染异常，由[安卓屏幕验收](../quality/android-narrow-layout.py)检查截图、实际控件边界和应用渲染错误。具体设备、尺寸、执行结果见各版本报告。实体双机的无线质量、三台实体手机同时观战与换席、不同厂商后台恢复须以对应设备记录为准。

蓝牙发现卡在收到有效 RSSI 时显示一至四格，并向读屏用户报出房号和信号强弱。由弱到强的分界值为 −85、−70、−55 dBm。房间列表按房号排列，同一档内的波动只更新时间。多个实例共用一个房号时，卡片显示冲突。只剩一张棋桌时，恢复该桌的信号。[发现卡](../app/src/main/java/com/kc/board/ui/RoomsWidgets.kt) · [扫描与房间回归](../quality/RoomAudit.kt)

## 1.1.5 三种棋与电脑的整局复验

独立行动策略与三档正式电脑对弈，三种棋各下三局。共享核心完成九局自然终局。每局第七个行动序列化并恢复，后续继续走到结算。五子棋的两局填满 225 点且均无五连。象棋三局分别 52、64、41 手结束。飞行棋分别采用二、三、四席。九份记录逐手经 TCP 发给本机房主，中途加入的观众和所有棋手在结算时取得完全相同的棋谱。三位独立测试玩家直接操作签名安卓应用的屏幕记录和这九局的全部棋谱，见随 APK 交付的玩家测试包。
