#!/usr/bin/env bash
# 校骑潮汐 · 一键本地开发/答辩演示启动脚本
# 用法：
#   ./run-demo.sh             常规启动（确保 MySQL 就绪 + 并行启动前后端）
#   ./run-demo.sh --reset-db  先清空当前库全部旧表，再启动并自动重建 9 张表与 720 车初始数据
#   ./run-demo.sh --help      查看帮助
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$ROOT/.env"
LOG_DIR="$ROOT/.work/logs"
BACKEND_LOG="$LOG_DIR/backend-dev.log"
FRONTEND_LOG="$LOG_DIR/frontend-dev.log"

MYSQLD="${CAMPUS_MYSQLD:-/Users/shenzhuo/.local/tools/mysql-8/bin/mysqld}"
MYSQL_CLI="${CAMPUS_MYSQL:-/Users/shenzhuo/.local/tools/mysql-8/bin/mysql}"
MYSQL_DATA="$ROOT/.work/demo-mysql/data"
MYSQL_SOCK="$ROOT/.work/demo-mysql/mysql.sock"
MYSQL_PID="$ROOT/.work/demo-mysql/mysqld.pid"
MYSQL_ERR="$ROOT/.work/demo-mysql/mysqld.err"

RESET_DB=0
BACKEND_PID=""
FRONTEND_PID=""
CLEANED_UP=0

say()  { printf '\033[1;34m[campus-bike]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[campus-bike]\033[0m %s\n' "$*"; }
die()  { printf '\033[1;31m[campus-bike]\033[0m %s\n' "$*" >&2; exit 1; }

usage() {
  cat <<'EOF'
校骑潮汐 · 一键启动脚本

用法：
  ./run-demo.sh             启动 MySQL(3306) + 后端(8080) + 前端(5173)
  ./run-demo.sh --reset-db  启动前清空当前数据库旧表（适用于切换简化版后残留旧表/Flyway表），
                            再由后端自动执行 schema.sql 和 DataInitializer 重建初始数据
  ./run-demo.sh --help      显示本帮助信息

环境变量覆盖（可选）：
  SERVER_PORT       后端端口（默认 8080）
  CAMPUS_JAVA_HOME  指定 JDK 21 目录
  CAMPUS_MYSQLD     指定 mysqld 路径
  CAMPUS_MYSQL      指定 mysql 客户端路径（用于 --reset-db）
EOF
}

for arg in "$@"; do
  case "$arg" in
    --reset-db) RESET_DB=1 ;;
    -h|--help)  usage; exit 0 ;;
    *)          die "未知参数：$arg（查看帮助请运行 ./run-demo.sh --help）" ;;
  esac
done

port_open() { lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }

stop_tree() {
  local pid="$1"
  [ -n "$pid" ] || return 0
  if kill -0 "$pid" >/dev/null 2>&1; then
    pkill -TERM -P "$pid" >/dev/null 2>&1 || true
    kill -TERM "$pid" >/dev/null 2>&1 || true
  fi
}

cleanup() {
  [ "$CLEANED_UP" -eq 1 ] && return 0
  CLEANED_UP=1
  if [ -n "$BACKEND_PID" ] || [ -n "$FRONTEND_PID" ]; then
    echo ""
    say "正在优雅停止前端与后端进程…"
    stop_tree "$FRONTEND_PID"
    stop_tree "$BACKEND_PID"
    sleep 1
    for pid in "$FRONTEND_PID" "$BACKEND_PID"; do
      if [ -n "$pid" ] && kill -0 "$pid" >/dev/null 2>&1; then
        pkill -KILL -P "$pid" >/dev/null 2>&1 || true
        kill -KILL "$pid" >/dev/null 2>&1 || true
      fi
    done
    say "已停止前后端服务（MySQL 保持后台运行）。"
  fi
}
trap cleanup INT TERM EXIT

# ---------- 1. 静默加载根目录 .env（不覆盖已有环境变量，绝不打印密码） ----------
if [ -f "$ENV_FILE" ]; then
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in ''|'#'*) continue ;; esac
    case "$line" in *=*) : ;; *) continue ;; esac
    key="${line%%=*}"
    val="${line#*=}"
    val="${val%$'\r'}"
    case "$val" in
      \"*\") val="${val:1:${#val}-2}" ;;
      \'*\') val="${val:1:${#val}-2}" ;;
    esac
    [ -n "${!key:-}" ] && continue
    export "$key=$val"
  done < "$ENV_FILE"
else
  warn "未检测到 .env，将使用默认数据库配置（可参考 .env.example 创建 .env）。"
fi

BACKEND_PORT="${SERVER_PORT:-8080}"
FRONTEND_PORT=5173

# ---------- 2. 确保本机 MySQL 3306 在运行 ----------
if port_open 3306; then
  say "MySQL 已在 127.0.0.1:3306 运行。"
else
  [ -x "$MYSQLD" ] || die "MySQL 未运行且未找到 mysqld：${MYSQLD}（请手动启动 MySQL 或通过 CAMPUS_MYSQLD 指定）"
  say "启动本机 MySQL（数据目录 .work/demo-mysql/data）…"
  mkdir -p "$MYSQL_DATA" "$ROOT/.work/demo-mysql/tmp"
  nohup "$MYSQLD" \
    --datadir="$MYSQL_DATA" \
    --socket="$MYSQL_SOCK" \
    --port=3306 \
    --bind-address=127.0.0.1 \
    --mysqlx=0 \
    --pid-file="$MYSQL_PID" \
    --log-error="$MYSQL_ERR" \
    --tmpdir="$ROOT/.work/demo-mysql/tmp" \
    >/dev/null 2>&1 &
  disown 2>/dev/null || true
  for _ in $(seq 1 30); do
    port_open 3306 && break
    sleep 1
  done
  port_open 3306 || die "MySQL 30 秒内未就绪，请检查日志：$MYSQL_ERR"
  say "MySQL 就绪。"
fi

# ---------- 2.5 可选：清空旧表重建 ----------
if [ "$RESET_DB" -eq 1 ]; then
  if [ ! -x "$MYSQL_CLI" ]; then
    MYSQL_CLI="$(command -v mysql 2>/dev/null || true)"
  fi
  [ -n "$MYSQL_CLI" ] && [ -x "$MYSQL_CLI" ] || die "未找到 mysql 客户端，无法执行 --reset-db（请手动清空数据库后重跑）。"

  DB_URL_EFFECTIVE="${DB_URL:-jdbc:mysql://127.0.0.1:3306/campus_bike_dev}"
  DB_USER_EFFECTIVE="${DB_USER:-campus_dev}"
  # 从 JDBC URL 解析库名（去掉前缀 jdbc:mysql://host:port/ 与 ? 参数）
  DB_NO_QUERY="${DB_URL_EFFECTIVE%%\?*}"
  DB_NAME="${DB_NO_QUERY##*/}"
  [ -n "$DB_NAME" ] || DB_NAME="campus_bike_dev"

  say "正在清空数据库 ${DB_NAME} 中的全部旧表（启动后将由 schema.sql 自动重建）…"
  TABLES="$(MYSQL_PWD="${DB_PASSWORD:-}" "$MYSQL_CLI" -h 127.0.0.1 -P 3306 -u "$DB_USER_EFFECTIVE" -N -B \
    -e "SELECT table_name FROM information_schema.tables WHERE table_schema = '${DB_NAME}';" "$DB_NAME")"
  if [ -n "$TABLES" ]; then
    SQL="SET FOREIGN_KEY_CHECKS = 0;"
    while IFS= read -r tbl; do
      [ -n "$tbl" ] && SQL="${SQL} DROP TABLE IF EXISTS \`${tbl}\`;"
    done <<< "$TABLES"
    SQL="${SQL} SET FOREIGN_KEY_CHECKS = 1;"
    MYSQL_PWD="${DB_PASSWORD:-}" "$MYSQL_CLI" -h 127.0.0.1 -P 3306 -u "$DB_USER_EFFECTIVE" -e "$SQL" "$DB_NAME"
    say "旧表已清空。"
  else
    say "数据库 ${DB_NAME} 当前为空，无需清表。"
  fi
fi

# ---------- 3. 检测 JDK 21 ----------
DETECTED_JAVA_HOME=""
for candidate in \
  "${CAMPUS_JAVA_HOME:-}" \
  "/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home" \
  "${JAVA_HOME:-}" \
  "$(/usr/libexec/java_home -v 21 2>/dev/null || true)"; do
  [ -n "$candidate" ] && [ -x "$candidate/bin/java" ] || continue
  ver="$("$candidate/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p' | head -1)"
  if [ "$ver" = "21" ]; then
    DETECTED_JAVA_HOME="$candidate"
    break
  fi
done
[ -n "$DETECTED_JAVA_HOME" ] || die "未检测到 JDK 21，请安装 Temurin 21 或通过 CAMPUS_JAVA_HOME 指定。"
export JAVA_HOME="$DETECTED_JAVA_HOME"
say "使用 JDK 21：${JAVA_HOME}"

# ---------- 4. 检查端口与前端依赖 ----------
port_open "$BACKEND_PORT" && die "后端端口 ${BACKEND_PORT} 已被占用，请先释放端口后再运行。"
port_open "$FRONTEND_PORT" && die "前端端口 ${FRONTEND_PORT} 已被占用，请先释放端口后再运行。"

if [ ! -d "$ROOT/web/node_modules" ]; then
  say "首次启动未检测到 web/node_modules，正在安装前端依赖…"
  npm --prefix "$ROOT/web" install
fi

mkdir -p "$LOG_DIR"
: > "$BACKEND_LOG"
: > "$FRONTEND_LOG"

# ---------- 5. 并行启动后端 (8080) 与前端 (5173) ----------
say "并行启动后端（:${BACKEND_PORT}）与前端（:${FRONTEND_PORT}）…"
"$ROOT/backend/mvnw" -f "$ROOT/backend/pom.xml" spring-boot:run >"$BACKEND_LOG" 2>&1 &
BACKEND_PID=$!

npm --prefix "$ROOT/web" run dev >"$FRONTEND_LOG" 2>&1 &
FRONTEND_PID=$!

# 等待后端 /api/health 与前端端口就绪
BACKEND_READY=0
FRONTEND_READY=0
for _ in $(seq 1 90); do
  if ! kill -0 "$BACKEND_PID" >/dev/null 2>&1; then
    warn "后端进程异常退出，最近日志如下："
    tail -n 30 "$BACKEND_LOG" >&2 || true
    die "后端启动失败（若数据库残留旧表，可尝试运行 ./run-demo.sh --reset-db 清表重建）。"
  fi
  if ! kill -0 "$FRONTEND_PID" >/dev/null 2>&1; then
    warn "前端进程异常退出，最近日志如下："
    tail -n 30 "$FRONTEND_LOG" >&2 || true
    die "前端启动失败，请检查 $FRONTEND_LOG。"
  fi

  if [ "$BACKEND_READY" -eq 0 ] && curl -fsS "http://127.0.0.1:${BACKEND_PORT}/api/health" >/dev/null 2>&1; then
    BACKEND_READY=1
    say "后端健康检查通过：http://127.0.0.1:${BACKEND_PORT}/api/health"
  fi
  if [ "$FRONTEND_READY" -eq 0 ] && port_open "$FRONTEND_PORT"; then
    FRONTEND_READY=1
    say "前端开发服务器就绪：http://127.0.0.1:${FRONTEND_PORT}"
  fi

  if [ "$BACKEND_READY" -eq 1 ] && [ "$FRONTEND_READY" -eq 1 ]; then
    break
  fi
  sleep 1
done

if [ "$BACKEND_READY" -ne 1 ] || [ "$FRONTEND_READY" -ne 1 ]; then
  warn "服务在 90 秒内未全部就绪，请检查日志："
  warn "  后端日志：$BACKEND_LOG"
  warn "  前端日志：$FRONTEND_LOG"
  die "启动超时（若为数据库旧表冲突，请运行 ./run-demo.sh --reset-db）。"
fi

echo ""
printf '\033[1;32m============================================================\033[0m\n'
printf '\033[1;32m  校骑潮汐 · 校园共享单车潮汐调度系统 已就绪！\033[0m\n'
printf '  前端访问：http://127.0.0.1:%s\n' "$FRONTEND_PORT"
printf '  后端接口：http://127.0.0.1:%s/api/health\n' "$BACKEND_PORT"
printf '  默认账号：admin / 123456\n'
printf '  运行日志：.work/logs/backend-dev.log | .work/logs/frontend-dev.log\n'
printf '  清表重建：如数据库残留旧表，可先停止后执行 ./run-demo.sh --reset-db\n'
printf '\033[1;32m============================================================\033[0m\n'
say "按 Ctrl+C 优雅停止前后端服务。"

# 持续守候，任一进程退出即触发清理
wait "$BACKEND_PID" "$FRONTEND_PID"
