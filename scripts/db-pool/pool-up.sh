#!/usr/bin/env bash
# 启动/复用本地预热 MySQL 8 测试池容器（仅监听 127.0.0.1:3307）。
set -euo pipefail
# shellcheck source=pool-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/pool-common.sh"

usage() {
  cat <<'EOF'
用法:
  pool-up.sh [--status] [--dry-run]

  --status   快速检查池容器是否就绪（0=ready，1=未就绪/未运行）
  --dry-run  仅打印将执行的 docker 命令，不产生副作用
EOF
}

mode="up"
dry_run=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --status)
      mode="status"
      shift
      ;;
    --dry-run)
      dry_run=1
      shift
      ;;
    --help | -h)
      usage
      exit 0
      ;;
    *)
      die "未知参数: $1"
      ;;
  esac
done

if [[ "$mode" == "status" ]]; then
  if ! command -v docker >/dev/null 2>&1; then
    echo "pool=unavailable container=${POOL_CONTAINER_NAME} port=${POOL_PORT} reason=docker-missing"
    exit 1
  fi
  if ! docker info >/dev/null 2>&1; then
    echo "pool=unavailable container=${POOL_CONTAINER_NAME} port=${POOL_PORT} reason=docker-daemon-unreachable"
    exit 1
  fi
  if ! container_running; then
    echo "pool=stopped container=${POOL_CONTAINER_NAME} port=${POOL_PORT}"
    exit 1
  fi
  if mysql_ping_quick; then
    echo "pool=ready container=${POOL_CONTAINER_NAME} port=${POOL_PORT} image=${POOL_IMAGE}"
    exit 0
  fi
  echo "pool=starting container=${POOL_CONTAINER_NAME} port=${POOL_PORT}"
  exit 1
fi

run_cmd=(
  docker run --detach --name "$POOL_CONTAINER_NAME"
  --publish "127.0.0.1:${POOL_PORT}:3306"
  --env "MYSQL_ROOT_PASSWORD=${POOL_ROOT_PASSWORD}"
  --env "TZ=UTC"
  --volume "${POOL_DATA_VOLUME}:/var/lib/mysql"
  --restart unless-stopped
  "$POOL_IMAGE"
)

if [[ "$dry_run" == "1" ]]; then
  printf '[dry-run] '
  printf '%q ' "${run_cmd[@]}"
  printf '\n[dry-run] 应用账号: %s@%% 授权库: campus_bike_wt_%%（仅 127.0.0.1:%s）\n' \
    "$POOL_APP_USER" "$POOL_PORT"
  exit 0
fi

require_docker

wait_until_ready() {
  local attempt
  for attempt in $(seq 1 90); do
    if mysql_ping_quick; then
      return 0
    fi
    sleep 1
  done
  return 1
}

ensure_app_user() {
  require_valid_pool_user "$POOL_APP_USER" || die "非法的 POOL_APP_USER，拒绝生成账号 SQL"
  local escaped_password
  escaped_password="$(sql_escape_string_literal "$POOL_APP_PASSWORD")"
  mysql_root --execute "
CREATE USER IF NOT EXISTS '${POOL_APP_USER}'@'%' IDENTIFIED BY '${escaped_password}';
ALTER USER '${POOL_APP_USER}'@'%' IDENTIFIED BY '${escaped_password}';
GRANT ALL PRIVILEGES ON \`campus\\_bike\\_wt\\_%\`.* TO '${POOL_APP_USER}'@'%';
FLUSH PRIVILEGES;
" >/dev/null
}

if container_exists; then
  if container_running; then
    log "复用已运行容器 ${POOL_CONTAINER_NAME}"
  else
    log "启动已停止容器 ${POOL_CONTAINER_NAME}"
    docker start "$POOL_CONTAINER_NAME" >/dev/null
  fi
else
  log "创建池容器 ${POOL_CONTAINER_NAME}（端口 127.0.0.1:${POOL_PORT}，镜像 ${POOL_IMAGE}）"
  "${run_cmd[@]}" >/dev/null
fi

if ! wait_until_ready; then
  die "等待 MySQL 池容器就绪超时（容器: ${POOL_CONTAINER_NAME}）"
fi
ensure_app_user
log "MySQL 8 池已就绪: 127.0.0.1:${POOL_PORT}（容器 ${POOL_CONTAINER_NAME}）"
