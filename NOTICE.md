# 第三方组件 / Third-party notices

凑一桌自身的代码与资源以 [MIT 许可证](LICENSE) 发布。以下第三方组件按各自的许可证使用。
The project's own code and assets are MIT-licensed (see LICENSE). The components below keep their own licenses.

## 随仓库分发 / Bundled in this repository

| 组件 | 位置 | 许可证 |
| --- | --- | --- |
| ZXing core 3.5.3 | `app/libs/zxing-core-3.5.3.jar` | Apache License 2.0，全文见 `app/third_party/ZXing-LICENSE.txt` |
| Gradle Wrapper | `gradle/wrapper/`、`gradlew`、`gradlew.bat` | Apache License 2.0 |
| 应用图标中的「凑」字形 | `app/src/main/res/drawable/kb_launcher_mark.xml`、`kb_launcher_mono.xml` | 字形轮廓取自 Noto Serif SC Bold（© Google / Adobe），SIL Open Font License 1.1。图标本身不是字体文件。 |

## 构建时从 Maven 获取 / Fetched by Gradle at build time

| 组件 | 用于 | 许可证 |
| --- | --- | --- |
| Kotlin、kotlinx.coroutines、kotlinx.serialization | app / shared / server | Apache License 2.0 |
| AndroidX（Activity、Lifecycle、Compose、Material3） | app | Apache License 2.0 |
| OkHttp 4 | app | Apache License 2.0 |
| Ktor 3 | server | Apache License 2.0 |
| SQLite JDBC (xerial) | server | Apache License 2.0 |
| Logback | server | EPL 1.0 / LGPL 2.1（双许可） |
| Eclipse Angus Mail | server | EPL 2.0 / GPL 2.0 with Classpath Exception / EDL 1.0 |
