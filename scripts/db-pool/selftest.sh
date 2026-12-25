#!/usr/bin/env bash
# 无 Docker 依赖的 db-pool 自测：护栏、T-06/t_06 撞库、用户名白名单、密码转义与无 eval 键值解析。
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=pool-common.sh
source "${SCRIPT_DIR}/pool-common.sh"

failures=0

pass() {
  printf 'PASS: %s\n' "$*"
}

fail() {
  printf 'FAIL: %s\n' "$*" >&2
  failures=$((failures + 1))
}

assert_eq() {
  local expected="$1"
  local actual="$2"
  local message="$3"
  if [[ "$expected" == "$actual" ]]; then
    pass "$message"
  else
    fail "${message} (expected=[${expected}] actual=[${actual}])"
  fi
}

assert_fails() {
  local message="$1"
  shift
  if "$@" >/dev/null 2>&1; then
    fail "$message"
  else
    pass "$message"
  fi
}

# 1. T-06 与 t_06 规范化不得撞库，且 schema 合法、长度不超过 64。
upper="$(schema_for_task_id 'T-06')"
lower="$(schema_for_task_id 't_06')"
assert_eq 'campus_bike_wt_t_06_71d716a0' "$upper" "T-06 schema hash suffix"
assert_eq 'campus_bike_wt_t_06_62bd1221' "$lower" "t_06 schema hash suffix"
if [[ "$upper" != "$lower" ]]; then
  pass "T-06 与 t_06 映射到不同 schema"
else
  fail "T-06 与 t_06 映射到相同 schema: $upper"
fi
if [[ "${#upper}" -le 64 && "${#lower}" -le 64 ]]; then
  pass "schema 长度不超过 MySQL 64 字符上限"
else
  fail "schema 长度超过 64: ${#upper}, ${#lower}"
fi

# 2. 演示库/系统库 taskId 护栏。
for bad_task in campus_bike campus_bike_demo mysql information_schema sys demo my-demo-task ''; do
  assert_fails "拒绝 taskId: [${bad_task}]" schema_for_task_id "$bad_task"
done

# 3. MySQL 用户名白名单。
if require_valid_pool_user campus_pool; then
  pass "允许合法用户名 campus_pool"
else
  fail "合法用户名 campus_pool 被拒绝"
fi
long_user=""
for _ in $(seq 1 33); do
  long_user="${long_user}a"
done
for bad_user in "bad;DROP" "bad'user" 'bad"user' "bad user" "bad-dash" "" "$long_user"; do
  assert_fails "拒绝非法用户名: [${bad_user}]" require_valid_pool_user "$bad_user"
done

# 4. 密码转义与换行校验。
special='pa'\''ss\w"rd $x $(printf PWNED) 空格'
escaped="$(sql_escape_string_literal "$special")"
expected_escaped="pa''ss\\\\w\"rd \$x \$(printf PWNED) 空格"
assert_eq "$expected_escaped" "$escaped" "密码同时转义反斜杠与单引号"
assert_fails "拒绝含换行的密码" validate_pool_password "$(printf 'line1\nline2')"

# 5. 无 eval 键值解析：含引号/空格/$/反斜杠的密码必须原样往返，且不执行任意命令。
parse_export_lines() {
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
      "") ;;
      *) return 1 ;;
    esac
  done <<< "$1"
  [[ "$have_url" == "1" && "$have_user" == "1" && "$have_password" == "1" ]]
}

output="$(POOL_APP_PASSWORD="$special" "${SCRIPT_DIR}/schema-acquire.sh" T-06 --dry-run | grep '^DB_TEST_')"
if parse_export_lines "$output"; then
  pass "安全解析 schema-acquire 输出（无 eval）"
else
  fail "无法解析 schema-acquire 输出"
fi
assert_eq "$special" "$DB_TEST_PASSWORD" "含引号/空格/\$ 的密码原样往返且未执行命令"
assert_eq "jdbc:mysql://127.0.0.1:${POOL_PORT}/campus_bike_wt_t_06_71d716a0?useSSL=false&allowPublicKeyRetrieval=true" \
  "$DB_TEST_URL" "DB_TEST_URL 指向隔离库"
assert_eq "campus_pool" "$DB_TEST_USER" "DB_TEST_USER 默认值"

# 6. 非法用户名/换行密码在脚本入口即被拒绝，不进入任何 SQL。
if POOL_APP_USER="bad';DROP USER root" "${SCRIPT_DIR}/schema-acquire.sh" charlie --dry-run >/dev/null 2>&1; then
  fail "非法 POOL_APP_USER 未被拒绝"
else
  pass "非法 POOL_APP_USER 在脚本入口被拒绝"
fi
if POOL_APP_PASSWORD="$(printf 'line1\nline2')" "${SCRIPT_DIR}/schema-acquire.sh" charlie --dry-run >/dev/null 2>&1; then
  fail "含换行 POOL_APP_PASSWORD 未被拒绝"
else
  pass "含换行 POOL_APP_PASSWORD 在脚本入口被拒绝"
fi

if POOL_APP_PASSWORD="$special" "${SCRIPT_DIR}/run-it.sh" T-06 AuthEndpointIT --dry-run >/dev/null 2>&1; then
  pass "run-it dry-run 支持特殊字符密码输入"
else
  fail "run-it dry-run 无法处理特殊字符密码"
fi

if [[ "$failures" -ne 0 ]]; then
  printf 'selftest 失败项: %s\n' "$failures" >&2
  exit 1
fi
printf 'selftest 全部通过\n'
