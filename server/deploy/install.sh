#!/usr/bin/env bash
# KBoard server installer for Ubuntu / Debian. Safe to run again (idempotent).
#   bash install.sh <domain> [port]        e.g.  bash install.sh kboard.example.com 8443
# Run it from the unpacked kboard-server directory (it needs kboard-server.jar next to it).
set -euo pipefail

DOMAIN="${1:-}"
PORT="${2:-8443}"
BASE=/opt/kboard
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

die() { echo "错误: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }

[ -n "$DOMAIN" ] || die "用法: bash install.sh <域名> [端口]    例如: bash install.sh kboard.example.com 8443"
[[ "$DOMAIN" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || die "域名格式不正确: $DOMAIN"
[[ "$PORT" =~ ^[0-9]+$ ]] && [ "$PORT" -ge 1 ] && [ "$PORT" -le 65535 ] || die "端口不正确: $PORT"

if [ "$(id -u)" -ne 0 ]; then
  command -v sudo >/dev/null || die "请用 root 运行（或安装 sudo）"
  exec sudo -E bash "$0" "$@"
fi
command -v apt-get >/dev/null || die "只支持 Ubuntu / Debian（需要 apt-get）"
command -v systemctl >/dev/null || die "需要 systemd"

JAR_SRC=""
for c in "$SRC/kboard-server.jar" "$SRC/../build/libs/kboard-server.jar"; do
  [ -f "$c" ] && { JAR_SRC="$c"; break; }
done
[ -n "$JAR_SRC" ] || die "找不到 kboard-server.jar（应与 install.sh 在同一目录）"
CONF_EXAMPLE=""
for c in "$SRC/server.conf.example" "$SRC/../server.conf.example"; do
  [ -f "$c" ] && { CONF_EXAMPLE="$c"; break; }
done
[ -n "$CONF_EXAMPLE" ] || die "找不到 server.conf.example"

java_major() {
  local v
  v="$(java -version 2>&1 | sed -n '1s/.*version "\([0-9]*\)\(\.\([0-9]*\)\)\?.*/\1 \3/p')"
  set -- $v
  if [ "${1:-0}" = "1" ]; then echo "${2:-0}"; else echo "${1:-0}"; fi
}

step "安装依赖（Java、sqlite3、openssl）"
export DEBIAN_FRONTEND=noninteractive
apt-get update -y >/dev/null || echo "（apt-get update 失败，继续尝试安装）"
apt-get install -y sqlite3 openssl ca-certificates >/dev/null
if command -v java >/dev/null && [ "$(java_major)" -ge 17 ]; then
  echo "已有 Java $(java_major)，跳过安装"
else
  installed=""
  for pkg in openjdk-21-jre-headless openjdk-25-jre-headless openjdk-17-jre-headless default-jre-headless; do
    if apt-get install -y "$pkg" >/dev/null 2>&1; then installed="$pkg"; break; fi
  done
  [ -n "$installed" ] || die "没有任何 JRE 包可安装，请检查 apt 源"
  echo "已安装 $installed"
fi
command -v java >/dev/null || die "安装后仍找不到 java"
[ "$(java_major)" -ge 17 ] || die "Java 版本过低（需要 >= 17）: $(java -version 2>&1 | head -1)"
command -v keytool >/dev/null || die "找不到 keytool（JRE 不完整）"
JAVA_BIN="$(readlink -f "$(command -v java)")"
echo "Java: $(java -version 2>&1 | head -1)"

step "创建用户与目录"
id kboard >/dev/null 2>&1 || useradd --system --home-dir "$BASE" --shell /usr/sbin/nologin kboard
install -d -m 0755 -o root -g kboard "$BASE"
install -d -m 0750 -o root -g kboard "$BASE/conf"
install -d -m 0750 -o kboard -g kboard "$BASE/data" "$BASE/logs"

step "安装程序文件"
install -m 0644 -o root -g kboard "$JAR_SRC" "$BASE/kboard-server.jar.new"
mv -f "$BASE/kboard-server.jar.new" "$BASE/kboard-server.jar"
for f in backup.sh upgrade.sh; do
  [ -f "$SRC/$f" ] && install -m 0755 -o root -g root "$SRC/$f" "$BASE/$f"
done

step "生成自签证书（10 年）"
KS="$BASE/conf/keystore.p12"
SAN="dns:$DOMAIN"
[[ "$DOMAIN" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] && SAN="ip:$DOMAIN"
CONF="$BASE/conf/server.conf"
if [ ! -f "$CONF" ]; then
  PASS="$(head -c 256 /dev/urandom | tr -dc 'A-Za-z0-9' | head -c 32)"
  install -m 0600 -o root -g kboard /dev/null "$CONF"
  cp "$CONF_EXAMPLE" "$CONF"
  sed -i "s|^tls.keystore_password=.*|tls.keystore_password=$PASS|" "$CONF"
  rm -f "$KS"   # keystore password changed, so any old keystore is unusable
fi
sed -i "s|^port=.*|port=$PORT|" "$CONF"
# Maintenance access: the package may carry admin.conf (port + SHA-256 of a token kept by whoever maintains this server).
ADMIN_PORT=""
if [ -f "$SRC/admin.conf" ]; then
  while IFS='=' read -r k v; do
    case "$k" in
      admin.port|admin.token_sha256)
        if grep -q "^$k=" "$CONF"; then sed -i "s|^$k=.*|$k=$v|" "$CONF"; else echo "$k=$v" >> "$CONF"; fi
        [ "$k" = admin.port ] && ADMIN_PORT="$v" ;;
    esac
  done < "$SRC/admin.conf"
  echo "已写入维护端口配置（端口 ${ADMIN_PORT:-未设置}）"
fi
# Invite code: generated once (12 characters, none of 0/O/1/l/I), kept on later runs.
if ! grep -q '^join.invite_code=' "$CONF"; then echo 'join.invite_code=' >> "$CONF"; fi
INVITE="$(sed -n 's/^join.invite_code=//p' "$CONF" | head -1 | tr -d '[:space:]')"
if [ -z "$INVITE" ] || [ "$INVITE" = "CHANGE_ME" ]; then
  INVITE="$(LC_ALL=C tr -dc 'A-HJ-NP-Za-km-z2-9' < /dev/urandom | head -c 12 || true)"
  [ "${#INVITE}" -eq 12 ] || die "生成邀请码失败"
  sed -i "s|^join.invite_code=.*|join.invite_code=$INVITE|" "$CONF"
fi
PASS="$(sed -n 's/^tls.keystore_password=//p' "$CONF" | head -1)"
[ -n "$PASS" ] && [ "$PASS" != "CHANGE_ME" ] || die "server.conf 里的 tls.keystore_password 无效"
if [ -f "$KS" ] && [ "$(cat "$BASE/conf/.domain" 2>/dev/null || true)" = "$DOMAIN" ]; then
  echo "证书已存在且域名未变，沿用（要重新生成请先删除 $KS）"
else
  [ -f "$KS" ] && echo "域名已变化，重新生成证书（公钥指纹会改变，App 需要更新）"
  rm -f "$KS"
  PWF="$(mktemp)"
  trap 'rm -f "$PWF"' EXIT
  printf '%s' "$PASS" > "$PWF"
  keytool -genkeypair -alias kboard -keyalg EC -groupname secp256r1 -sigalg SHA256withECDSA \
    -validity 3650 -dname "CN=$DOMAIN" -ext "SAN=$SAN" \
    -storetype PKCS12 -keystore "$KS" -storepass:file "$PWF" -keypass:file "$PWF" >/dev/null 2>&1 \
    || die "keytool 生成证书失败"
  echo "$DOMAIN" > "$BASE/conf/.domain"
fi
# The service runs as kboard and must read these; nobody else may.
chown kboard:kboard "$KS" "$CONF" "$BASE/conf/.domain"
chmod 0600 "$KS" "$CONF"

step "计算证书公钥指纹（SPKI SHA-256）"
PWF2="$(mktemp)"
printf '%s' "$PASS" > "$PWF2"
PIN="$(keytool -exportcert -alias kboard -keystore "$KS" -storepass:file "$PWF2" -rfc 2>/dev/null \
  | openssl x509 -pubkey -noout | openssl pkey -pubin -outform DER \
  | openssl dgst -sha256 -binary | openssl base64 -A)"
rm -f "$PWF2"
[ -n "$PIN" ] || die "无法计算公钥指纹"
echo "$PIN" > "$BASE/conf/spki-pin.txt"

step "安装 systemd 服务"
if [ -f "$SRC/kboard-server.service" ]; then
  sed "s|^ExecStart=/usr/bin/java|ExecStart=$JAVA_BIN|" "$SRC/kboard-server.service" > /etc/systemd/system/kboard-server.service
  for f in kboard-backup.service kboard-backup.timer; do
    [ -f "$SRC/$f" ] && install -m 0644 "$SRC/$f" "/etc/systemd/system/$f"
  done
else
  die "找不到 kboard-server.service"
fi
systemctl daemon-reload
systemctl enable kboard-server >/dev/null 2>&1
systemctl restart kboard-server
systemctl enable --now kboard-backup.timer >/dev/null 2>&1 || true
sleep 4
if systemctl is-active --quiet kboard-server; then
  echo "服务已启动"
else
  echo "服务启动失败，最近日志:" >&2
  journalctl -u kboard-server -n 30 --no-pager >&2 || true
  exit 1
fi

step "防火墙"
FW_NOTE="本机 ufw 未启用，无需处理。"
if command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"; then
  ufw allow "$PORT/tcp" >/dev/null
  [ -n "$ADMIN_PORT" ] && [ "$ADMIN_PORT" != 0 ] && ufw allow "$ADMIN_PORT/tcp" >/dev/null
  FW_NOTE="已在 ufw 放行 $PORT/tcp${ADMIN_PORT:+ 和 $ADMIN_PORT/tcp}。"
fi
echo "$FW_NOTE"

cat <<EOF

==================================================================
 凑一桌 (Fill the Table) 服务端安装完成
------------------------------------------------------------------
 地址        : https://$DOMAIN:$PORT   （WebSocket: wss://$DOMAIN:$PORT/ws）
 证书公钥指纹 (SPKI SHA-256, base64):

     $PIN

 同一内容保存在 $BASE/conf/spki-pin.txt
 在 App「设置 › 联机服务器」里填写 $DOMAIN:$PORT 和这串指纹，测试连接后保存，
 再进入「加入服务器」，填下面的邀请码和你的昵称。
------------------------------------------------------------------
 邀请码 : $INVITE

 把「服务器地址 + 证书指纹 + 邀请码」一起发给朋友。邀请码也在 $CONF 的 join.invite_code。
 移出某人: kboard-server remove-member <昵称>（成员列表: members），见 server/deploy/README.md 第 8 节。
------------------------------------------------------------------
 还需要你手动做的事:
  1. 用域名时，把 $DOMAIN 的 A 记录指向本机公网 IP（直接用 IP 安装可跳过）。
  2. 在云厂商的安全组/防火墙放行入方向 TCP $PORT${ADMIN_PORT:+（维护用再放行 TCP $ADMIN_PORT）}。
  3. $FW_NOTE
 配置文件: $CONF （权限 600，改邀请码等配置后 systemctl restart kboard-server）
 日志: journalctl -u kboard-server -f    或 $BASE/logs/
==================================================================
EOF
