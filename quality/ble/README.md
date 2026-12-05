# 蓝牙双端验收

## 两部 Android 设备

两部设备分别安装同一正式 APK，打开蓝牙，保持在附近。下面命令从普通页面建房、加入、准备和落子。客端执白、认输，测试会在两端读取相同的结局，并保存界面截屏和控件树。将设备序列号换成 `adb devices` 的输出。

```sh
python3 quality/rooms-device.py --host HOST_SERIAL --guest GUEST_SERIAL --transport ble --artifacts results/android-pair
```

配套的原生测试程序可同时比较双方完整棋谱的 SHA-256。在两部空闲测试设备安装 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest` 生成的两个 APK，各自在系统「附近的设备」中授权，再执行下面命令。

```sh
python3 quality/ble-pair.py --host HOST_SERIAL --guest GUEST_SERIAL --artifacts results/instrument-pair
```

## 一个 Android 模拟器与一个独立蓝牙控制器

Android Emulator 的 netsim 提供第二个虚拟控制器。以下方法使用 Google Bumble 连接该控制器，通过 BLE 广告发现房间，通过 GATT 交换签名入场、黑白落子和认输。Android 和 Bumble 进程须能访问相同的 netsim gRPC 端口。安装 Python 3.10 或更高版本和 JDK 17 或更高版本。

```sh
python3 -m venv /tmp/yijian-ble
/tmp/yijian-ble/bin/pip install 'bumble[android]==0.0.236'
./gradlew :app:compileDebugKotlin :shared:desktopJar
bash quality/ble/build-authority.sh /tmp/yijian-room
```

构建辅助程序时可设置 `KOTLIN_STDLIB` 指向与本工程版本兼容的 Kotlin 标准库 JAR，或设置 `GRADLE_HOME` 指向已解压的 Gradle 9.5.0。将下例 `PORT` 替换为当前模拟器的 netsim 配置中 `grpc.port` 的值。

**Android 执白。** 第一条命令启动独立房主，它通过工程内真实的 Kotlin `RoomAuthority` 判定走法、生成棋谱。第二条命令在另一终端驱动已安装正式版的 Android 设备。测试会从对方的黑子出现开始截图，再点击黑子右侧的交叉点执白落子，并在安卓端认输。

```sh
/tmp/yijian-ble/bin/python quality/ble/host.py --code 0731 --instance abc123cafe0001 --classes /tmp/yijian-room --network 'android-netsim:127.0.0.1:PORT,name=yijian-host' --guest-resigns
python3 quality/ble/android-guest.py --serial emulator-5554 --invite 'kboard://room/0731/ble/abc123cafe0001' --artifacts results/android-guest
```

两边都完成时，房主会输出 `KB2|GOMOKU|2|0:p7,7|1:p7,8|1:r`。它记录黑白两手和白方认输。

**Android 执黑。** 在新建的 Android 12 或以上测试模拟器安装正式 APK，运行以下命令。第一条会清理这台模拟器上的弈间测试数据，依次拒绝、重新授予附近设备权限，开启房间并截取邀请二维码。第二条读取这张二维码，在独立虚拟控制器入座，由 Android 页面走黑棋，最后核对客端执白和认输。

```sh
python3 quality/android-board-audit.py --serial emulator-5554 --suite bluetooth --reset-emulator-app --output results/host-access
/tmp/yijian-ble/bin/python quality/ble/android-host.py ui results/android-host --serial emulator-5554 --network 'android-netsim:127.0.0.1:PORT,name=yijian-guest' --invite-screenshot results/host-access/bluetooth-invitation.png --qr-bounds results/host-access/bluetooth-qr-rect.txt
```

两部实体设备上的第一组命令覆盖真实手机的无线芯片和厂商系统。netsim 路径记录独立虚拟控制器间的广播、ATT 分包、落子和结算。

模拟器启动前也可在一个 netsim 场景下校验测试对端。下列命令创建两个独立虚拟控制器，分别验证白方认输和黑方认输。房主使用同一份 Kotlin 棋局实现。

```sh
/tmp/yijian-ble/bin/python quality/ble/virtual-pair.py --network android-netsim:127.0.0.1:PORT --classes /tmp/yijian-room --artifacts results/virtual-white --resigner guest
/tmp/yijian-ble/bin/python quality/ble/virtual-pair.py --network android-netsim:127.0.0.1:PORT --classes /tmp/yijian-room --artifacts results/virtual-black --resigner host
```
