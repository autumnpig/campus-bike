#!/usr/bin/env bash
# 释放 Worktree 独立 schema（硬编码仅允许 campus_bike_wt_<id>）。
set -euo pipefail
# shellcheck source=pool-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/pool-common.sh"

usage() {
  cat <<'EOF'
用法:
  schema-release.sh <taskId> [--dry-run]

  将 taskId 规范化为 campus_bike_wt_<id> 后执行 DROP DATABASE IF EXISTS。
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
  printf '[dry-run] DROP DATABASE IF EXISTS `%s`;\n' "$schema"
  exit 0
fi

if ! container_running; then
  log "池容器 ${POOL_CONTAINER_NAME} 未运行，跳过释放 ${schema}"
  exit 0
fi

mysql_root --execute "DROP DATABASE IF EXISTS \`${schema}\`;" >/dev/null
log "已释放隔离库 ${schema}"
