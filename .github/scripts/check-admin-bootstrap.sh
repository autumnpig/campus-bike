set -euo pipefail
umask 077

export DB_URL="${DB_BOOTSTRAP_URL:?}"
export DB_USER="${DB_TEST_USER:?}"
export DB_PASSWORD="${DB_TEST_PASSWORD:?}"
export SERVER_PORT="${BOOTSTRAP_PORT:-18082}"
bootstrap_password="${CAMPUS_TEST_ADMIN_PASSWORD:?}"
app_url="http://127.0.0.1:$SERVER_PORT"
report_dir=.work/admin-bootstrap
mkdir -p "$report_dir"
cookie_jar="$report_dir/session.cookies"

stop_app() {
  if [[ -n "${app_pid:-}" ]]; then
    if kill -0 "$app_pid" 2>/dev/null; then
      kill "$app_pid"
      wait "$app_pid" || test "$?" -eq 143
    fi
    unset app_pid
  fi
}
trap stop_app EXIT

start_app() {
  java -jar backend/app/target/campus-bike.jar > "$report_dir/$1.log" 2>&1 &
  app_pid=$!
}

wait_until_ready() {
  for attempt in {1..150}; do
    kill -0 "$app_pid" 2>/dev/null || return 1
    if curl --silent --fail --max-time 2 "$app_url/api/v1/health" > /dev/null; then
      return
    fi
    sleep 0.2
  done
  return 1
}

assert_password_works() {
  local token
  token=$(curl --silent --show-error --fail --max-time 5 --cookie-jar "$cookie_jar" \
    "$app_url/api/v1/auth/csrf" |
    node -pe 'JSON.parse(require("node:fs").readFileSync(0, "utf8")).data.token')
  printf '%s' "$bootstrap_password" |
    node -pe 'JSON.stringify({username: "admin", password: require("node:fs").readFileSync(0, "utf8")})' |
    curl --silent --show-error --fail --max-time 5 --cookie "$cookie_jar" \
      --header "X-CSRF-TOKEN: $token" --header 'Content-Type: application/json' \
      --data-binary @- "$app_url/api/v1/auth/login" |
    node -e 'const {code, data} = JSON.parse(require("node:fs").readFileSync(0, "utf8")); process.exitCode = code === 0 && data.role === "ADMIN" ? 0 : 1'
}

unset CAMPUS_ADMIN_PASSWORD
start_app missing-password
for attempt in {1..150}; do
  if ! kill -0 "$app_pid" 2>/dev/null; then
    break
  fi
  sleep 0.2
done
if kill -0 "$app_pid" 2>/dev/null || wait "$app_pid"; then
  echo '空库缺少管理员密码时，应用必须终止启动。' >&2
  exit 1
fi
unset app_pid
grep -Fq '首次启动需要设置 CAMPUS_ADMIN_PASSWORD' "$report_dir/missing-password.log"

export CAMPUS_ADMIN_PASSWORD="$bootstrap_password"
start_app initialized
wait_until_ready
assert_password_works
stop_app

export CAMPUS_ADMIN_PASSWORD="$(openssl rand -hex 24)"
start_app changed-password
wait_until_ready
assert_password_works
stop_app

unset CAMPUS_ADMIN_PASSWORD
start_app restarted
wait_until_ready
assert_password_works
stop_app

echo '管理员初始化及启动后密码保留检查通过。'
