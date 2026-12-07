# 构建与设备验证

项目的 Android 应用 ID 为 `com.kc.board.oss`，版本为 `1.6.0`（10600）。1.5.0 使用的应用 ID 是 `com.kc.board.android`，1.6.0 起开源版改为 `com.kc.board.oss`（旧版需卸载后重装，见 README）。Android 6.0（API 23）为最低版本，编译与目标 API 为 36。`shared` 同时生成 Android 库和可在 Windows、Linux、macOS 的 Java 17+ 环境使用的 JVM 库。

## 开发机

安装 JDK 17 或更高版本（1.5.0 的发行包分别用 JDK 21 和 JDK 17 构建过，DEX 一致）、Android SDK Platform 36、Build Tools 35.0.0 和 Platform Tools。设置 `JAVA_HOME` 与 `ANDROID_HOME`（或在本机 `local.properties` 中设置 `sdk.dir`），从含 `gradlew` 的工程根目录执行。

```sh
./scripts/check-android.sh
```

该命令编译调试应用 APK 与设备测试 APK，并执行共享层 Android/JVM 与桌面 JVM 的单元测试。首次构建需要访问 Gradle、Google Maven 与 Maven Central。国内镜像或预填充的 `.m2/repository` 可以提供同一坐标的构件。各主机需安装与本机系统匹配的 JDK、Android SDK 和 Gradle 9.5.0（或预填对应的 Wrapper 分发包）。依赖缓存备齐后可加 `--offline`。Windows 可在工程根目录执行以下命令。

```bat
gradlew.bat :shared:desktopTest :shared:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

Windows 上 Android Gradle 插件拒绝含中文等非 ASCII 字符的工程路径。工程放在这类目录时，可先用 `subst` 映射一个临时盘符，在盘符路径下构建，结束后用 `subst K: /d` 取消映射。

```bat
subst K: "C:\路径\含中文的上级目录"
cd /d K:\couyizhuo
```

完全离线时，若已解压 Gradle 9.5.0，Linux 可将 `GRADLE_HOME` 设为解压目录，Windows 可把命令开头的 `gradlew.bat` 换成 `"%GRADLE_HOME%\bin\gradle.bat" --offline`，直接使用本地分发包。

| 内容 | 位置 |
| --- | --- |
| 经 R8 / 资源压缩的发行 APK | `app/build/outputs/apk/release/app-release.apk`（已配置签名时） |
| Android 调试 APK | `app/build/outputs/apk/debug/app-debug.apk` |
| Android 仪器测试 APK | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| 共享规则与桌面核心 | `shared/src/commonMain`、`shared/build/libs`（运行 `:shared:desktopJar` 生成 JAR） |
| JVM 测试逐条结果 | `shared/build/test-results`、`app/build/test-results` |

完整的发布前检查可运行以下命令。

```sh
./gradlew :shared:desktopTest :shared:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintRelease :app:assembleRelease
```

项目固定 Gradle 9.5.0、Kotlin 2.2.20、AGP 8.9.2 和 D8/R8 8.10.21。Gradle Wrapper 会检验官方发布的分发包 SHA-256。D8/R8 版本满足 Kotlin 2.2 类元数据格式的要求。

### 复走玩家的整局棋谱

整局试玩材料中的 `.kb2` 文件保存从标准开局到结算的有序行动。将文件路径传给下列命令，可以让各席分别通过 TCP 将行动交给房主。另一位观众在半局时加入。程序逐手比较参与者的棋谱，并核对每端的最终胜者。飞行棋使用原局的掷骰结果进行回放，客户端只发送掷骰请求。

```sh
bash quality/run-board-audit.sh --player-records /path/to/session.kb2
```

## 签名

交付 APK 使用 release 构建类型，关闭调试，并开启 R8 代码压缩与 Android 资源压缩。GitHub Releases 发布的 APK 自 1.5.0 起由维护者保管的发布密钥签名，证书 SHA-256 为 `994c7cadc631472c19d6170770801beb571f6444f4b499cc9d2662b202c8ed49`。同一应用 ID 的覆盖安装要求相同证书，所以自行构建并签名的 APK 不能覆盖安装官方发布包，反之亦然。

```sh
./scripts/check-android.sh --release
```

开发调试包默认用本机的 Android 调试密钥。授权测试构建机可通过 `KBOARD_DEBUG_KEYSTORE` 指定调试密钥，通过 `KBOARD_TEST_RELEASE_KEYSTORE` 指定签署优化包的标准 Android 调试密钥。二者的密钥文件均保存在工程外。

产品方可通过安全注入的 `KBOARD_RELEASE_KEYSTORE`、`KBOARD_RELEASE_STORE_PASSWORD`、`KBOARD_RELEASE_KEY_ALIAS`、`KBOARD_RELEASE_KEY_PASSWORD` 指定自己的生产签名。生产配置优先。未提供签名的普通机器执行 `:app:assembleRelease` 得到未签名的 APK；签名后可以安装。

### 独立 ARM 安装包

通用 APK 可直接装在兼容的手机上。若需要分别分发给 64 位或 32 位 ARM 设备，可以用同一签名证书和 Android SDK 的构建工具生成单架构 APK。

```sh
python3 scripts/package-arm-apks.py --help
```

脚本保留通用版的 DEX、资源、清单和指定 ABI 的原生库，重新执行 16 KiB 对齐与 APK 签名。脚本会输出三个独立可安装文件的 SHA-256、签名信息和逐条比对结果。

## 在设备上执行

安装应用与仪器测试包后执行 `am instrument`。使用多设备时先指定 `ANDROID_SERIAL`。测试结束后用 `dumpsys package`、`logcat` 和截图核实实机执行情况。

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.kc.board.oss.test/com.kc.board.qa.DeviceChecks
```

验证 APK 文件和签名时可执行以下命令。

```sh
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs app/build/outputs/apk/debug/app-debug.apk
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 app/build/outputs/apk/debug/app-debug.apk
```

Gradle 官方校验值见 https://gradle.org/release-checksums/ ，Android 与 Kotlin 编译工具兼容表见 https://developer.android.com/build/kotlin-support 。
