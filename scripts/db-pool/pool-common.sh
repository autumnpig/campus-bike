#!/usr/bin/env bash
# 本地预热 MySQL 8 测试池公共函数（兼容 macOS 自带 bash 3.2）。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"

POOL_CONTAINER_NAME="${POOL_CONTAINER_NAME:-campus-bike-test-mysql-pool}"
POOL_PORT="${POOL_PORT:-3307}"
POOL_IMAGE="${POOL_IMAGE:-mysql:8.0.45}"
POOL_DATA_VOLUME="${POOL_DATA_VOLUME:-campus-bike-test-mysql-pool-data}"
POOL_APP_USER="${POOL_APP_USER:-campus_pool}"
POOL_APP_PASSWORD="${POOL_APP_PASSWORD:-campus_bike_pool_local}"
POOL_ROOT_PASSWORD="${DB_POOL_ROOT_PASSWORD:-campus_bike_pool_root_local}"
POOL_DB_PREFIX="campus_bike_wt_"
POOL_MAX_TASK_ID_LENGTH=40

log() {
  printf '[db-pool] %s\n' "$*" >&2
}

err() {
  printf '[db-pool] ERROR: %s\n' "$*" >&2
}

die() {
  err "$*"
  exit 1
}

is_protected_schema() {
  case "${1:-}" in
    campus_bike | campus_bike_demo | campus_bike_local | campus_bike_prod | \
      campus_bike_production | campus_bike_integration | campus_bike_browser | \
      campus_bike_bootstrap | demo | prod | production | mysql | information_schema | \
      performance_schema | sys)
      return 0
      ;;
    *)
      return 1
      ;;
  esac
}

trim_task_id() {
  printf '%s' "${1:-}" | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//'
}

# 对原始 taskId（trim 后，区分大小写与分隔符）计算确定性 SHA-256 前 8 位十六进制，防止 T-06 与 t_06 撞库。
task_id_hash8() {
  local trimmed="${1:-}"
  local digest=""
  if command -v shasum >/dev/null 2>&1; then
    digest="$(printf '%s' "$trimmed" | shasum -a 256 | awk '{print substr($1,1,8)}')"
  elif command -v sha256sum >/dev/null 2>&1; then
    digest="$(printf '%s' "$trimmed" | sha256sum | awk '{print substr($1,1,8)}')"
  elif command -v openssl >/dev/null 2>&1; then
    digest="$(printf '%s' "$trimmed" | openssl dgst -sha256 -r | awk '{print substr($1,1,8)}')"
  else
    err "未找到可用的 SHA-256 工具（shasum/sha256sum/openssl）"
    return 1
  fi
  case "$digest" in
    [0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]) ;;
    *)
      err "计算 taskId 哈希失败: ${digest}"
      return 1
      ;;
  esac
  printf '%s\n' "$digest"
}

# 严格校验 MySQL 用户名白名单，避免任意字符进入 root SQL。
require_valid_pool_user() {
  local user="${1:-}"
  if [[ -z "$user" || "${#user}" -gt 32 ]]; then
    err "非法 MySQL 用户名（仅允许 [A-Za-z0-9_]{1,32}）: ${user}"
    return 1
  fi
  case "$user" in
    *[!A-Za-z0-9_]*)
      err "非法 MySQL 用户名（仅允许 [A-Za-z0-9_]{1,32}）: ${user}"
      return 1
      ;;
  esac
  return 0
}

validate_pool_password() {
  local password="${1:-}"
  case "$password" in
    *$'\n'* | *$'\r'*)
      err "POOL_APP_PASSWORD 不得包含换行或回车字符"
      return 1
      ;;
  esac
  return 0
}

# 将任意 taskId 规范化为 campus_bike_wt_<id>_<8hex>；拒绝演示库、系统库及含 demo/prod 的输入。
normalize_task_id() {
  local raw="${1:-}"
  if [[ -z "${raw//[[:space:]]/}" ]]; then
    err "taskId 不能为空"
    return 1
  fi
  local trimmed
  trimmed="$(trim_task_id "$raw")"
  local lowered
  lowered="$(printf '%s' "$trimmed" | tr '[:upper:]' '[:lower:]')"
  local normalized
  normalized="$(printf '%s' "$lowered" | sed -E 's/[^a-z0-9]+/_/g; s/^_+//; s/_+$//')"
  if [[ -z "$normalized" ]]; then
    err "taskId 规范化后为空: $raw"
    return 1
  fi
  if is_protected_schema "$normalized"; then
    err "拒绝使用演示库/受保护库名作为 taskId: $raw"
    return 1
  fi
  case "$normalized" in
    *demo* | *prod*)
      err "拒绝使用演示库/受保护库名作为 taskId: $raw"
      return 1
      ;;
  esac
  if [[ "${#normalized}" -gt "$POOL_MAX_TASK_ID_LENGTH" ]]; then
    err "taskId 过长（上限 ${POOL_MAX_TASK_ID_LENGTH} 字符）: $raw"
    return 1
  fi
  printf '%s\n' "$normalized"
}

assert_safe_worktree_schema() {
  local schema="${1:-}"
  if is_protected_schema "$schema"; then
    err "硬编码护栏：拒绝操作演示库/系统库: $schema"
    return 1
  fi
  if [[ ! "$schema" =~ ^campus_bike_wt_[a-z0-9][a-z0-9_]{0,48}$ ]]; then
    err "护栏：仅允许操作 campus_bike_wt_<id> 隔离库，拒绝: $schema"
    return 1
  fi
  if [[ "${#schema}" -gt 64 ]]; then
    err "护栏：库名超过 MySQL 64 字符上限: $schema"
    return 1
  fi
  printf '%s\n' "$schema"
}

# 严格由 taskId 派生隔离库名，永不接受调用方直接传入的完整库名。
schema_for_task_id() {
  local raw="${1:-}"
  local task_id trimmed hash
  task_id="$(normalize_task_id "$raw")" || return 1
  trimmed="$(trim_task_id "$raw")"
  hash="$(task_id_hash8 "$trimmed")" || return 1
  assert_safe_worktree_schema "${POOL_DB_PREFIX}${task_id}_${hash}"
}

resolve_temurin_java_home() {
  local candidates=()
  local candidate
  if [[ -n "${JAVA_HOME:-}" ]]; then
    candidates+=("$JAVA_HOME")
  fi
  candidates+=("/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home")
  if [[ -x /usr/libexec/java_home ]]; then
    candidate="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    if [[ -n "$candidate" ]]; then
      candidates+=("$candidate")
    fi
  fi
  if command -v java >/dev/null 2>&1; then
    candidate="$(dirname "$(dirname "$(command -v java)")")"
    if [[ -n "$candidate" ]]; then
      candidates+=("$candidate")
    fi
  fi
  for candidate in "${candidates[@]}"; do
    if [[ -x "${candidate}/bin/java" ]] && "${candidate}/bin/java" -version 2>&1 | grep -q 'version "21\.'; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
}

export_temurin21() {
  local java_home
  java_home="$(resolve_temurin_java_home)" || die "未找到 Java 21（需要 Eclipse Temurin 21），请设置 JAVA_HOME"
  export JAVA_HOME="$java_home"
  export PATH="${JAVA_HOME}/bin:${PATH}"
  log "使用 JAVA_HOME=${JAVA_HOME}"
}

# 复用本机 ~/.m2 仓库，避免每次下载依赖。
maven_repo_args() {
  if [[ -d "${HOME}/.m2/repository" ]]; then
    printf '%s\n' "-Dmaven.repo.local=${HOME}/.m2/repository"
  fi
}

require_docker() {
  command -v docker >/dev/null 2>&1 || die "未找到 docker 命令，请先安装 Docker Desktop"
  docker info >/dev/null 2>&1 || die "Docker 守护进程不可用，请先启动 Docker Desktop"
}

container_exists() {
  docker container inspect "$POOL_CONTAINER_NAME" >/dev/null 2>&1
}

container_running() {
  if ! command -v docker >/dev/null 2>&1; then
    return 1
  fi
  local running
  running="$(docker inspect -f '{{.State.Running}}' "$POOL_CONTAINER_NAME" 2>/dev/null || true)"
  [[ "$running" == "true" ]]
}

pool_root_password() {
  if [[ -n "${DB_POOL_ROOT_PASSWORD:-}" ]]; then
    printf '%s\n' "$DB_POOL_ROOT_PASSWORD"
    return 0
  fi
  local from_container
  from_container="$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$POOL_CONTAINER_NAME" 2>/dev/null \
    | sed -n 's/^MYSQL_ROOT_PASSWORD=//p' | head -n 1 || true)"
  if [[ -z "$from_container" ]]; then
    err "无法从容器 ${POOL_CONTAINER_NAME} 读取 MYSQL_ROOT_PASSWORD"
    return 1
  fi
  printf '%s\n' "$from_container"
}

mysql_root() {
  local root_pw
  root_pw="$(pool_root_password)" || return 1
  docker exec -i -e MYSQL_PWD="$root_pw" "$POOL_CONTAINER_NAME" \
    mysql --protocol=TCP --host=127.0.0.1 --user=root --default-character-set=utf8mb4 \
    --batch --skip-column-names "$@"
}

mysql_ping_quick() {
  local root_pw
  root_pw="$(pool_root_password)" || return 1
  docker exec -e MYSQL_PWD="$root_pw" "$POOL_CONTAINER_NAME" \
    mysqladmin --protocol=TCP --host=127.0.0.1 --user=root ping --silent >/dev/null 2>&1
}

# 按 MySQL 字符串字面量规则转义：先转义反斜杠，再转义单引号（'' 形式）。
sql_escape_string_literal() {
  printf '%s' "${1:-}" | sed -e 's/\\/\\\\/g' -e "s/'/''/g"
}

require_valid_pool_user "$POOL_APP_USER" || exit 1
validate_pool_password "$POOL_APP_PASSWORD" || exit 1
