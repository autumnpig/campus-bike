#!/usr/bin/env bash
# 毫秒级创建/复用 Worktree 独立 schema，并输出纯 KEY=VALUE 形式的 DB_TEST_* 环境变量（不使用 eval）。
set -euo pipefail
# shellcheck source=pool-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/pool-common.sh"

usage() {
  cat <<'EOF'
用法:
  schema-acquire.sh <taskId> [--dry-run]

  将 taskId 规范化为 campus_bike_wt_<sanitized>_<8hex> 后执行 CREATE DATABASE IF NOT EXISTS，
  并在标准输出逐行打印纯 KEY=VALUE（不含 shell 语法，请勿使用 eval）:
    DB_TEST_URL=jdbc:mysql://127.0.0.1:3307/campus_bike_wt_<sanitized>_<8hex>?...
    DB_TEST_USER=...
    DB_TEST_PASSWORD=...
  日志一律写 stderr。脚本使用者应以 while IFS='=' read -r k v 的键值白名单解析。
EOF
}

dry_run=0
task_id=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run)
      dry_run=1
      shift
      ;;
    --help | -h)
      usage
      exit 0
      ;;
    -*)
      die "未知参数: $1"
      ;;
    *)
      if [[ -n "$task_id" ]]; then
        die "仅接受一个 taskId 参数"
      fi
      task_id="$1"
      shift
      ;;
  esac
done

if [[ -z "$task_id" ]]; then
  usage >&2
  exit 2
fi

schema="$(schema_for_task_id "$task_id")" || exit 1

if [[ "$dry_run" == "1" ]]; then
  printf '[dry-run] CREATE DATABASE IF NOT EXISTS `%s` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;\n' "$schema"
  printf 'DB_TEST_URL=jdbc:mysql://127.0.0.1:%s/%s?useSSL=false&allowPublicKeyRetrieval=true\n' "$POOL_PORT" "$schema"
  printf 'DB_TEST_USER=%s\n' "$POOL_APP_USER"
  printf 'DB_TEST_PASSWORD=%s\n' "$POOL_APP_PASSWORD"
  exit 0
fi

if ! "$SCRIPT_DIR/pool-up.sh"; then
  die "MySQL 池未就绪，无法创建 schema: $schema"
fi

mysql_root --execute "
CREATE DATABASE IF NOT EXISTS \`${schema}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
" >/dev/null

log "已就绪隔离库 ${schema}"
printf 'DB_TEST_URL=jdbc:mysql://127.0.0.1:%s/%s?useSSL=false&allowPublicKeyRetrieval=true\n' "$POOL_PORT" "$schema"
printf 'DB_TEST_USER=%s\n' "$POOL_APP_USER"
printf 'DB_TEST_PASSWORD=%s\n' "$POOL_APP_PASSWORD"
