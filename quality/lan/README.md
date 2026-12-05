# 单设备上的两个 Android 进程联机

本目录的测试包 `com.kc.board.qa.peer` 使用工程内的局域网发现、TCP 传输、签名入座和 Kotlin 房主逻辑。它独立于已安装的弈间正式 APK，无需打开另一个页面。

在 Android 项目目录执行以下命令，构建可安装的测试对端。准备 JDK 17 或以上、Android SDK 36、Build Tools 35，以及 Gradle 9.5.0。使用其他 SDK 路径时可设置 `ANDROID_HOME`、`ANDROID_BUILD_TOOLS`、`JAVA_HOME` 和 `GRADLE_HOME`。

```sh
./gradlew :app:assembleDebug :shared:desktopJar
bash quality/lan/build-peer.sh /tmp/yijian-lan
bash quality/build-tree-probe.sh /tmp/yijian-tree.jar
bash quality/check-production-lan.sh DEVICE_SERIAL /path/to/release.apk /tmp/yijian-lan/peer.apk /tmp/yijian-tree.jar results/lan-guest
```

正式版执白。它通过系统 NSD 发现棋桌、连接 TCP、验证入场身份并准备。主机将黑子放在中央，脚本点击相邻交叉点落白，再从正式页面认输。主机日志分别记录 `QA_BLACK`、`QA_WHITE`、`QA_WINNER` 和完整棋谱，客端保存黑胜画面。两手后白方认输应生成 `KB2|GOMOKU|2|0:p7,7|1:p7,8|1:r`。

每轮使用新的四位房间码和实例标识。默认操作系统键盘输入房间码。在命令前设置 `INVITATION_ENTRY=link`，可从 Android 的链接分发器打开绑定实例的邀请，确认后仍经系统 NSD 和 TCP 加入。两种方式均记录设备所装 APK 的 SHA-256。

设置 `INVITATION_ENTRY=direct` 可验证未发布 NSD 服务时的 IP/端口邀请。设置 `INVITATION_ENTRY=address` 可验证只有地址的邀请。正式页面会先显示对方的房间码和实例标识，用户确认后才发送入房请求。这两种方式的参考房主均在独立 Android 进程监听动态 TCP 端口。

还可以把调试构建中的房间控制器装进独立测试包，保留手机上的正式应用及其数据。此检查从房主真实的网络接口取得监听地址，验证错误实例会被拒绝、手填地址在确认前不会占席，以及双方收到同一份两手后认输棋谱。

```sh
bash quality/lan/build-peer.sh /tmp/yijian-room-checks checks
adb -s DEVICE_SERIAL install -r -t /tmp/yijian-room-checks/peer.apk
adb -s DEVICE_SERIAL shell am instrument -w -r com.kc.board.qa.roomchecks/com.kc.board.net.DirectChecks
```

手动测试时，安装 `peer.apk` 后可启动下方命令。它会给出普通加入链接和四位房间码。测试房主在客方离开或终局后八十秒释放棋桌。

```sh
adb -s DEVICE_SERIAL install -r -t /tmp/yijian-lan/peer.apk
adb -s DEVICE_SERIAL shell am instrument -w -r com.kc.board.qa.peer/com.kc.board.net.LanPeerCheck
```

### 独立玩家场次

人工试玩可单独安装 `com.kc.board.qa.playerhost`。这张棋桌正常发布局域网邀请，玩家执白自由落子，执黑房主调用正式五子棋电脑进行应手。启动脚本只操作后台房主，玩家在弈间正式版中打开邀请或输入房间码。

```sh
bash quality/lan/build-peer.sh /tmp/yijian-player-host player
bash quality/lan/player-host.sh start DEVICE_SERIAL /tmp/yijian-player-host/peer.apk results/player-network
cat results/player-network/invitation.txt
bash quality/lan/player-host.sh stop DEVICE_SERIAL
```

房主等待白方入座最多 25 分钟，入座后另留 25 分钟对局。终局后可回看 80 秒，主动离房会提前释放。完整棋谱保存在 `host.txt`。同一测试设备可使用本机直连邀请，两部设备可使用普通附近邀请或同一局域网的直连邀请。

人工玩家的默认黑方思考时间为 5 秒，方便观察对手回合时棋盘与控件的反馈。启动前设置 `PLAYER_THINK_MS` 可选择 0 到 30000 毫秒的间隔，实际值会随邀请写入记录。

使用 `python3 quality/lan/verify-player.py results/player-network/host.txt` 可独立回放双方记录，核对每步落点、轮次、首次五连和最终结果。
