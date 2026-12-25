#!/usr/bin/env bash
# 获取 Worktree 独立 schema 并运行指定集成测试，结束后默认释放 schema。
set -euo pipefail
# shellcheck source=pool-common.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/pool-common.sh"

usage() {
  cat <<'EOF'
用法:
  run-it.sh <taskId> [itFilter] [--dry-run]

示例:
  run-it.sh charlie
  run-it.sh charlie 'AuthEndpointIT'
  run-it.sh charlie 'AuthEndpointIT,HealthEndpointIT'

环境变量:
  KEEP_SCHEMA=1                保留隔离库便于排查
  CAMPUS_TEST_ADMIN_PASSWORD   集成测试管理员密码（默认 CampusBikeTestAdmin!2026）
  IT_FILTER                    未以位置参数给出 itFilter 时使用
EOF
}

dry_run=0
positional=()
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
      positional+=("$1")
      shift
      ;;
  esac
done

if [[ "${#positional[@]}" -lt 1 || "${#positional[@]}" -gt 2 ]]; then
  usage >&2
  exit 2
fi

task_id="${positional[0]}"
it_filter="${positional[1]:-${IT_FILTER:-*IT}}"
schema="$(schema_for_task_id "$task_id")" || exit 1
test_admin_password="${CAMPUS_TEST_ADMIN_PASSWORD:-CampusBikeTestAdmin!2026}"

java_home_display="$(resolve_temurin_java_home || true)"
if [[ -z "$java_home_display" ]]; then
  if [[ "$dry_run" == "1" ]]; then
    java_home_display="/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home"
  else
    die "未找到 Java 21（需要 Eclipse Temurin 21），请设置 JAVA_HOME"
  fi
fi

mvn_args=("-B")
repo_arg="$(maven_repo_args)"
if [[ -n "$repo_arg" ]]; then
  mvn_args+=("$repo_arg")
fi
mvn_args+=(
  -pl app -am test-compile failsafe:integration-test failsafe:verify
  "-Dit.test=${it_filter}"
  -DfailIfNoTests=false
  -Dfailsafe.failIfNoSpecifiedTests=false
)

if [[ "$dry_run" == "1" ]]; then
  release_mode="默认释放"
  if [[ "${KEEP_SCHEMA:-0}" == "1" ]]; then
    release_mode="保留"
  fi
  printf '[dry-run] schema: %s (release=%s)\n' "$schema" "$release_mode"
  printf '[dry-run] JAVA_HOME=%s\n' "$java_home_display"
  printf '[dry-run] export DB_TEST_URL=%q\n' "jdbc:mysql://127.0.0.1:${POOL_PORT}/${schema}?useSSL=false&allowPublicKeyRetrieval=true"
  printf '[dry-run] export DB_TEST_USER=%q\n' "$POOL_APP_USER"
  printf '[dry-run] export DB_TEST_PASSWORD=%q\n' "$POOL_APP_PASSWORD"
  printf '[dry-run] export CAMPUS_TEST_ADMIN_PASSWORD=%q\n' "$test_admin_password"
  printf '[dry-run] (cd %q && ./mvnw %s)\n' "${REPO_ROOT}/backend" "${mvn_args[*]}"
  exit 0
fi

export_temurin21

if ! "$SCRIPT_DIR/pool-up.sh"; then
  die "MySQL 池未就绪"
fi

acquire_output="$("$SCRIPT_DIR/schema-acquire.sh" "$task_id")" || die "获取隔离库失败: $schema"
DB_TEST_URL=""
DB_TEST_USER=""
DB_TEST_PASSWORD=""
have_url=0
have_user=0
have_password=0
while IFS='=' read -r key value; do
  case "$key" in
    DB_TEST_URL)
      DB_TEST_URL="$value"
      have_url=1
      ;;
    DB_TEST_USER)
      DB_TEST_USER="$value"
      have_user=1
      ;;
    DB_TEST_PASSWORD)
      DB_TEST_PASSWORD="$value"
      have_password=1
      ;;
    "")
      ;;
    *)
      die "schema-acquire 输出包含未知键: $key"
      ;;
  esac
done <<< "$acquire_output"
if [[ "$have_url" != "1" || "$have_user" != "1" || "$have_password" != "1" ]]; then
  die "schema-acquire 输出缺少 DB_TEST_URL / DB_TEST_USER / DB_TEST_PASSWORD"
fi
export DB_TEST_URL DB_TEST_USER DB_TEST_PASSWORD
export CAMPUS_TEST_ADMIN_PASSWORD="$test_admin_password"

cleanup() {
  local status=$?
  if [[ "${KEEP_SCHEMA:-0}" != "1" ]]; then
    "$SCRIPT_DIR/schema-release.sh" "$task_id" >/dev/null || log "释放隔离库失败: $schema"
  else
    log "KEEP_SCHEMA=1，保留隔离库: $schema"
  fi
  exit "$status"
}
trap cleanup EXIT

log "运行集成测试: taskId=${task_id}, schema=${schema}, filter=${it_filter}"
cd "${REPO_ROOT}/backend"
./mvnw "${mvn_args[@]}"
