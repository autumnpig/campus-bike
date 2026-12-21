#!/usr/bin/env bash
set -euo pipefail

mysql_container=campus-bike-test-mysql
export MYSQL_ROOT_PASSWORD
MYSQL_ROOT_PASSWORD=$(openssl rand -hex 24)
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
integration_password=$(openssl rand -hex 24)
browser_password=$(openssl rand -hex 24)
test_admin_password=$(openssl rand -hex 24)
e2e_admin_password=$(openssl rand -hex 24)
printf '::add-mask::%s\n' "$MYSQL_ROOT_PASSWORD" "$integration_password" "$browser_password" \
  "$test_admin_password" "$e2e_admin_password"

docker run --detach --rm --name "$mysql_container" --publish 127.0.0.1::3306 \
  --env MYSQL_ROOT_PASSWORD mysql:8.0.45

mysql_root() {
  docker exec --interactive --env MYSQL_PWD "$mysql_container" \
    mysql --protocol=TCP --host=127.0.0.1 --user=root "$@"
}

for attempt in {1..60}; do
  if mysql_root --execute='SELECT VERSION()' 2>/dev/null; then
    break
  fi
  sleep 1
done
mysql_root --execute='SELECT 1' >/dev/null

mysql_root --execute="
CREATE DATABASE campus_bike_integration CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE campus_bike_browser CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE campus_bike_bootstrap CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'campus_integration'@'%' IDENTIFIED BY '$integration_password';
CREATE USER 'campus_browser'@'%' IDENTIFIED BY '$browser_password';
GRANT ALL ON \`campus\_bike\_integration\`.* TO 'campus_integration'@'%';
GRANT ALL ON \`campus\_bike\_browser\`.* TO 'campus_browser'@'%';
GRANT ALL ON \`campus\_bike\_bootstrap\`.* TO 'campus_integration'@'%';
SELECT SCHEMA_NAME, DEFAULT_COLLATION_NAME
FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = 'campus_bike_integration';
"

mysql_endpoint=$(docker port "$mysql_container" 3306/tcp)
{
  printf 'DB_TEST_URL=jdbc:mysql://%s/campus_bike_integration\n' "$mysql_endpoint"
  printf 'DB_TEST_USER=campus_integration\n'
  printf 'DB_TEST_PASSWORD=%s\n' "$integration_password"
  printf 'DB_BOOTSTRAP_URL=jdbc:mysql://%s/campus_bike_bootstrap\n' "$mysql_endpoint"
  printf 'DB_E2E_URL=jdbc:mysql://%s/campus_bike_browser\n' "$mysql_endpoint"
  printf 'DB_E2E_USER=campus_browser\n'
  printf 'DB_E2E_PASSWORD=%s\n' "$browser_password"
  printf 'CAMPUS_TEST_ADMIN_PASSWORD=%s\n' "$test_admin_password"
  printf 'CAMPUS_E2E_ADMIN_PASSWORD=%s\n' "$e2e_admin_password"
} >> "${GITHUB_ENV:?}"
