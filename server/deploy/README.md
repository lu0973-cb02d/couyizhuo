# 凑一桌 · Fill the Table 联机服务端部署说明

服务端是**可选**的：只有“互联网联机”（不在身边的朋友经服务器开房、联网账本）需要它。人机对战、同桌对局、Wi-Fi/热点局域网联机和蓝牙联机都不经过服务器，不部署也能正常使用。

App 里没有内置任何服务器。谁想用互联网联机，就自己（或朋友）按本文部署一台，然后在 App「设置 › 联机服务器」里填地址和证书指纹。

适用：Ubuntu 22.04 / 24.04 / 26.04、Debian 12，x86_64 或 arm64，2 核 2GB 以内的小服务器。
容量目标：约 10 桌、60 个同时连接；JVM 内存上限 `-Xmx256m`。

## 1. 准备工作

1. 一台能用 root（或 sudo）登录的服务器，能访问 apt 软件源。
2. 一个域名（以下以 `kboard.example.com` 为例），或者直接用服务器的公网 IP。
3. 用域名时，在域名解析里添加一条 **A 记录**：`kboard` → 服务器公网 IP。用 `ping kboard.example.com` 确认已生效。
4. 在云厂商的**安全组**（或防火墙）里放行入方向 **TCP 8443**（或你选的端口）。云上的安全组与服务器自身的 ufw 是两层，都要放行；ufw 未启用时只需处理安全组，安装脚本不会替你启用 ufw。

## 2. 打包与上传（在开发机上）

```bash
./gradlew :server:fatJar
bash server/deploy/package.sh          # 生成 server/build/kboard-server.tar.gz
scp server/build/kboard-server.tar.gz root@服务器IP:~
```

## 3. 安装（在服务器上）

```bash
tar xzf kboard-server.tar.gz && cd kboard-server && bash install.sh kboard.example.com 8443      # 或 bash install.sh 203.0.113.10 8443
```

非 root 用户前面加 `sudo`；root 登录时脚本自己检查，不需要 sudo。脚本可重复执行，它会：

- 安装 Java（依次尝试 `openjdk-21-jre-headless`、`openjdk-25-jre-headless`、`openjdk-17-jre-headless`、`default-jre-headless`，取第一个能装上的，并校验版本 >= 17）以及 `sqlite3`、`openssl`；
- 创建系统用户 `kboard`，目录 `/opt/kboard/{conf,data,logs}`；
- 用 `keytool` 生成 10 年自签证书（CN/SAN 为你传入的域名），口令随机生成并写入 `conf/server.conf`（权限 600）；
- 安装并启动 systemd 服务 `kboard-server`，以及每日 04:17 左右的备份定时器 `kboard-backup.timer`；
- 若 ufw 已启用则放行端口；
- 最后打印**证书公钥指纹（SPKI SHA-256，base64）**，同样保存在 `/opt/kboard/conf/spki-pin.txt`。

只要不删除 `keystore.p12`、不换域名，重复运行安装脚本不会改变指纹；换域名会重新生成证书，指纹随之改变，玩家需要在 App 里改填新指纹。

### 在 App 里连上服务器

每位玩家在 App「设置 › 联机服务器」里填写：

- **服务器地址**：`kboard.example.com:8443`（端口不写时默认 8443）；
- **证书指纹**：安装脚本最后打印的那串 base64（自签证书必须填，App 只信任这把公钥）。

点「测试连接」成功后保存，再进入「加入服务器」，填邀请码和昵称即可（邀请码在安装脚本最后打印，也在 `server.conf` 的 `join.invite_code`）。也可以在构建时内置默认服务器，分发给朋友的安装包就不用每人手填：

```bash
./gradlew :app:assembleRelease -Pkboard.server=kboard.example.com:8443 -Pkboard.serverPin=<指纹>
```

### 改用正规 CA 证书（可选）

如果你有 Let's Encrypt 等 CA 签发的证书，可以转换成 PKCS12 替换自签证书，玩家的 App 里**指纹留空**即可（按系统证书校验）：

```bash
openssl pkcs12 -export -name kboard -in fullchain.pem -inkey privkey.pem \
  -out /opt/kboard/conf/keystore.p12 -passout pass:<server.conf 里的 tls.keystore_password>
chown kboard:kboard /opt/kboard/conf/keystore.p12 && chmod 600 /opt/kboard/conf/keystore.p12
systemctl restart kboard-server
```

证书续期后需要重新转换并重启服务。

安装后检查：

```bash
systemctl status kboard-server
curl -sk https://127.0.0.1:8443/api/v1/health     # 应返回 {"ok":true,...}
```

## 4. 配置

编辑 `/opt/kboard/conf/server.conf`，改完执行 `systemctl restart kboard-server`。全部配置项见 `server.conf.example` 里的注释。常用项：

| 配置 | 说明 |
| --- | --- |
| `port` | 监听端口（默认 8443） |
| `join.invite_code` | 必填：玩家加入服务器用的邀请码（至少 8 位，区分大小写），没有它服务器拒绝启动。`install.sh` 自动生成 12 位。想换码改这里再重启，已经加入的人不受影响 |
| `rate.join_burst` / `rate.join_per_hour` | 每个 IP 尝试加入（邀请码对错都算）或导入身份码的次数，默认一次最多 10 次、每小时补 10 次 |
| `ws.*` | WebSocket 帧大小/空闲超时/连接数上限 |
| `admin.port` / `admin.token_sha256` | 可选的只读维护接口（默认关闭）：额外的 TLS 端口和维护令牌的 SHA-256。只提供状态、日志尾部和关闭卡住的房间，不能执行命令、不能读写账号。令牌本身不在服务器上；`admin.token_sha256` 留空即关闭。打包时可用 `KBOARD_ADMIN_SHA256=<令牌的 sha256> KBOARD_ADMIN_PORT=<端口> bash server/deploy/package.sh` 带上。 |

口令类配置也可以用环境变量提供（`KBOARD_` 加大写键名，点换下划线，例如 `KBOARD_JOIN_INVITE_CODE`），环境变量优先于配置文件。

## 5. 日志

```bash
journalctl -u kboard-server -f            # 实时
journalctl -u kboard-server --since today
ls /opt/kboard/logs/                       # 按天滚动，保留 14 天、总计不超过 100MB
```

日志级别在 `log.level`（DEBUG / INFO / WARN / ERROR）。日志不记录密码、令牌与请求内容。

## 6. 备份与恢复

- 自动：`kboard-backup.timer` 每天一次，备份到 `/opt/kboard/data/backups/kboard-日期-时间.db`，保留最近 14 份。查看：`systemctl list-timers kboard-backup.timer`。
- 手动：`sudo -u kboard /opt/kboard/backup.sh`（在线备份，不用停服务）。
- 恢复：
  ```bash
  systemctl stop kboard-server
  cp /opt/kboard/data/backups/kboard-XXXX.db /opt/kboard/data/kboard.db
  rm -f /opt/kboard/data/kboard.db-wal /opt/kboard/data/kboard.db-shm
  chown kboard:kboard /opt/kboard/data/kboard.db
  systemctl start kboard-server
  ```

服务器只保存：自动生成的内部用户名、昵称、头像、身份令牌哈希；没有密码和邮箱，也不保存聊天与对局录像。

## 7. 升级与回滚

```bash
# 把新的 kboard-server.jar 传到服务器后
sudo bash /opt/kboard/upgrade.sh ./kboard-server.jar     # 先自动备份，旧 jar 另存为 kboard-server.jar.prev
sudo bash /opt/kboard/upgrade.sh --rollback              # 出问题时换回上一个 jar
```

升级会重启服务，在线连接会断开，客户端重连即可。数据库结构由服务启动时自动迁移（`schema_version`）；回滚到更旧的 jar 前，如果新版本改过表结构，请同时恢复升级前的自动备份。

## 8. 成员管理：查看、移出、换邀请码

```bash
sudo -u kboard /usr/bin/java -Dkboard.log.dir=/opt/kboard/logs -jar /opt/kboard/kboard-server.jar \
  --config /opt/kboard/conf/server.conf members
sudo -u kboard /usr/bin/java -Dkboard.log.dir=/opt/kboard/logs -jar /opt/kboard/kboard-server.jar \
  --config /opt/kboard/conf/server.conf remove-member 昵称
```

- `members` 列出编号、昵称、加入时间和最近活跃时间。
- `remove-member <昵称>`（不分大小写）把某人移出：他的身份立即失效，昵称也释放出来。正在连着的连接会在下次重连时被拒绝。同名的老成员（1.5.0 时期允许重名）可用 `#编号` 指定。
- 邀请码泄露了：改 `server.conf` 的 `join.invite_code` 再 `systemctl restart kboard-server`，再用 `members` 找出不认识的人 `remove-member` 掉。
- 身份令牌（App 里的「身份码」）永久有效，泄露了只能由你移出该成员，对方再用新邀请码以新身份加入。
- 从 1.5.0 服务端升级：先在 `server.conf` 加上 `join.invite_code=…`（旧的 `register.invite_code`、`smtp.*`、`rate.ip_*`、`rate.user_*`、`rate.forgot_*` 不再使用，留着也无害）。数据库不需要迁移，手机上仍保持登录的老账号照常使用，已退出的账号无法再用密码登录。

## 9. 卸载

```bash
systemctl disable --now kboard-server kboard-backup.timer
rm -f /etc/systemd/system/kboard-server.service /etc/systemd/system/kboard-backup.service /etc/systemd/system/kboard-backup.timer
systemctl daemon-reload
# 以下会删除所有账号数据与证书，先确认已备份：
rm -rf /opt/kboard
userdel kboard
# 如果之前用 ufw 放行过端口：ufw delete allow 8443/tcp
```

## 10. 本地开发

```bash
java -jar kboard-server.jar --plain          # 不加密，只监听 127.0.0.1:8080，数据库在 ./data/kboard.db
java -jar kboard-server.jar --plain --port 9000
```

## 11. 接口速查

HTTP 前缀 `/api/v1`，JSON；错误统一 `{"error":"代码","message":"中文说明"}`。
`POST /join`、`/logout`；`GET|POST /me`；`GET /health`（返回 `auth:"invite"`，App 用它识别邀请码模式的服务器）。
`POST /join` 有两种形式（都按 IP 限速，每小时 10 次，对错都算）：

- 邀请码加入：`{"inviteCode":"…","nickname":"昵称"}` → 201 `{"token","expiresAt","user"}`。邀请码错 403 `bad_invite`，昵称被占用 409 `nickname_taken`，昵称不合规 400 `invalid_nickname`，过于频繁 429 `rate_limited`。
- 身份码导入：`{"identityCode":"<身份码>"}` → 200，返回同一个令牌和该成员资料（不新建成员）。身份码无效或已被移出 403 `bad_identity`。身份码就是令牌本身，永不过期。

`/me` 只接受昵称、头像和照片（`nickname`、`avatar`、`photo`）。已删除 `/register`、`/login`、`/forgot`、`/reset`、`/password`。
WebSocket：`wss://域名:端口/ws`，握手请求头带 `Authorization: Bearer <身份令牌>`，只收发二进制帧，单帧上限 64KB；
客户端须至少每 30 秒发一条应用层心跳（服务器 60 秒没收到任何消息会断开；服务器每 20 秒发 WebSocket ping）。
