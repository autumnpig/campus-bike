#!/usr/bin/env bash
# 校骑潮汐 · 离线演示一键启动
# 用法：在项目根目录执行  ./run-demo.sh
# 作用：1) 确保本机 MySQL(3306) 在跑  2) 用 JDK 21 启动离线包  3) 打开 http://127.0.0.1:8080/
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$ROOT/.env"
JAR="$ROOT/backend/app/target/campus-bike.jar"
MYSQLD="${CAMPUS_MYSQLD:-/Users/shenzhuo/.local/tools/mysql-8/bin/mysqld}"
MYSQL_DATA="$ROOT/.work/demo-mysql/data"
MYSQL_SOCK="$ROOT/.work/demo-mysql/mysql.sock"
MYSQL_PID="$ROOT/.work/demo-mysql/mysqld.pid"
MYSQL_ERR="$ROOT/.work/demo-mysql/mysqld.err"
PORT="${SERVER_PORT:-8080}"

say() { printf '\033[1m[demo]\033[0m %s\n' "$*"; }
die() { printf '\033[1;31m[demo] %s\033[0m\n' "$*" >&2; exit 1; }

port_open() { lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }

# ---------- 1. 读取本机配置（.env，gitignored，绝不打印内容） ----------
[ -f "$ENV_FILE" ] || die "缺少 $ENV_FILE —— 请先准备数据库连接与管理员密码配置。"
# 已存在的环境变量优先（方便临时覆盖），其余从 .env 读取
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in ''|'#'*) continue ;; esac
  case "$line" in *=*) : ;; *) continue ;; esac
  key="${line%%=*}"; val="${line#*=}"
  val="${val%$'\r'}"
  case "$val" in
    \"*\") val="${val:1:${#val}-2}" ;;
    \'*\') val="${val:1:${#val}-2}" ;;
  esac
  [ -n "${!key:-}" ] && continue
  export "$key=$val"
done < "$ENV_FILE"
[ -n "${DB_URL:-}" ] && [ -n "${DB_USER:-}" ] && [ -n "${DB_PASSWORD:-}" ] || die ".env 缺少 DB_URL / DB_USER / DB_PASSWORD。"

# ---------- 2. MySQL ----------
if port_open 3306; then
  say "MySQL 已在 127.0.0.1:3306 运行。"
else
  [ -x "$MYSQLD" ] || die "未找到 mysqld：${MYSQLD}（可用 CAMPUS_MYSQLD 指定）"
  say "启动本机 MySQL（数据目录 .work/demo-mysql/data）…"
  mkdir -p "$MYSQL_DATA" "$ROOT/.work/demo-mysql/tmp"
  # --daemonize 在本机不可用（实测 "Failed to start mysqld daemon"），改用后台进程方式
  nohup "$MYSQLD" --datadir="$MYSQL_DATA" --socket="$MYSQL_SOCK" --port=3306 \
    --bind-address=127.0.0.1 --mysqlx=0 --pid-file="$MYSQL_PID" \
    --log-error="$MYSQL_ERR" --tmpdir="$ROOT/.work/demo-mysql/tmp" \
    >/dev/null 2>&1 &
  disown 2>/dev/null || true
  for _ in $(seq 1 30); do port_open 3306 && break; sleep 1; done
  port_open 3306 || die "MySQL 30 秒内未就绪，详见 $MYSQL_ERR"
  say "MySQL 就绪。"
fi

# ---------- 3. JDK 21 ----------
JAVA_BIN=""
for c in "${CAMPUS_JAVA_HOME:-}/bin/java" \
         "/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home/bin/java" \
         "$(/usr/libexec/java_home -v 21 2>/dev/null || true)/bin/java"; do
  [ -n "$c" ] && [ -x "$c" ] && JAVA_BIN="$c" && break
done
[ -n "$JAVA_BIN" ] || die "未找到 JDK 21，可用 CAMPUS_JAVA_HOME 指定。"
VER="$("$JAVA_BIN" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p' | head -1)"
[ "$VER" = "21" ] || die "JDK 版本为 ${VER:-未知}，本演示要求 21：${JAVA_BIN}"
say "使用 JDK ${VER}  ·  ${JAVA_BIN}"

# ---------- 4. 启动离线包 ----------
[ -f "$JAR" ] || die "找不到离线包 ${JAR}（如需重新构建：JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home ./mvnw -f backend -B clean package -DskipITs）"
if port_open "$PORT"; then
  die "端口 ${PORT} 已被占用（可能服务已在运行）：浏览器打开 http://127.0.0.1:${PORT}/ 即可"
fi

say "启动服务：http://127.0.0.1:${PORT}/   账号 admin（密码见 .env）"
say "前台运行，按 Ctrl+C 停止。"
exec "$JAVA_BIN" -jar "$JAR"
