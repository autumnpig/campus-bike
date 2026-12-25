# db-pool：本地预热 MySQL 8 与 Worktree 独立 Schema

用于多 Agent / 多 Worktree 并行开发时，在本机复用同一个预热 MySQL 8 容器（`campus-bike-test-mysql-pool`，仅监听 `127.0.0.1:3307`），并为每个任务创建毫秒级独立的 `campus_bike_wt_<sanitized>_<8hex>` 测试库，避免与 3306 演示库及彼此冲突。

## 前提条件

- Docker Desktop 已启动（首次需要拉取 `mysql:8.0.45` 镜像）。
- 已安装 Eclipse Temurin 21（脚本会自动探测 `/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home`、`/usr/libexec/java_home -v 21` 与 `JAVA_HOME`）。
- 复用本机 `~/.m2` 依赖仓库；不新增任何 Maven 依赖。

## 脚本一览

| 脚本 | 用途 |
|---|---|
| `pool-common.sh` | 公共函数：Temurin 21 探测、taskId 规范化与短哈希、硬编码库名护栏、用户名/密码校验与转义、Docker/MySQL 封装 |
| `pool-up.sh` | 启动/复用池容器并创建应用账号；`--status` 快速探测；`--dry-run` 仅打印命令 |
| `schema-acquire.sh <taskId>` | 创建/复用隔离库并在 stdout 输出纯 `KEY=VALUE` 的 `DB_TEST_URL`、`DB_TEST_USER`、`DB_TEST_PASSWORD`（不含 shell 语法，禁止 `eval`） |
| `schema-release.sh <taskId>` | 删除隔离库（池未运行时静默跳过） |
| `run-it.sh <taskId> [itFilter]` | 获取 schema → 以 Temurin 21 运行指定 `*IT` → 默认释放 schema |
| `selftest.sh` | 无 Docker 依赖的护栏/撞库/用户名/密码转义/无 eval 解析自测 |

## 快速上手

```bash
# 1. 启动或复用预热池（--status 为快速检查）
scripts/db-pool/pool-up.sh
scripts/db-pool/pool-up.sh --status

# 2. 获取独立 schema，并使用白名单键值解析（严禁 eval）
DB_TEST_URL=""
DB_TEST_USER=""
DB_TEST_PASSWORD=""
while IFS='=' read -r key value; do
  case "$key" in
    DB_TEST_URL) DB_TEST_URL="$value" ;;
    DB_TEST_USER) DB_TEST_USER="$value" ;;
    DB_TEST_PASSWORD) DB_TEST_PASSWORD="$value" ;;
  esac
done <<< "$(scripts/db-pool/schema-acquire.sh charlie)"
export DB_TEST_URL DB_TEST_USER DB_TEST_PASSWORD
echo "$DB_TEST_URL"

# 3. 仅运行某个集成测试（结束后自动释放 schema）
scripts/db-pool/run-it.sh charlie 'AuthEndpointIT'

# 4. 手动释放
scripts/db-pool/schema-release.sh charlie
```

`run-it.sh` 默认使用 `CAMPUS_TEST_ADMIN_PASSWORD=CampusBikeTestAdmin!2026`（可用同名环境变量覆盖）；设置 `KEEP_SCHEMA=1` 可在排查时保留隔离库。

## taskId 规范化与库名护栏

- taskId 去除首尾空白后，先转为小写并把非字母数字字符替换为 `_`、去除首尾 `_`（sanitized 上限 40 字符），再对**原始 taskId（trim 后、区分大小写与分隔符）**计算 SHA-256 前 8 位十六进制并追加，最终库名固定为 `campus_bike_wt_<sanitized>_<8hex>`，总长不超过 MySQL 64 字符上限。
  - 示例：`Charlie` → `campus_bike_wt_charlie_6e81b125`；`T-06` → `campus_bike_wt_t_06_71d716a0`；`t_06` → `campus_bike_wt_t_06_62bd1221`（`T-06` 与 `t_06` 映射到不同 schema，避免撞库）。
- 硬编码拒绝 `campus_bike`、`campus_bike_demo`、`campus_bike_local`、`campus_bike_prod`、`campus_bike_integration`、`campus_bike_browser`、`campus_bike_bootstrap`、`mysql`、`information_schema`、`performance_schema`、`sys` 等演示/系统库名，以及任何包含 `demo` 或 `prod` 的 taskId。
- `schema-acquire.sh` / `schema-release.sh` 只接受由 taskId 派生且匹配 `^campus_bike_wt_[a-z0-9][a-z0-9_]{0,48}$` 的库名，脚本不会对任意库名执行 `CREATE`/`DROP`。
- `pool-up.sh` 仅发布 `127.0.0.1:3307`，不会连接或修改本机 3306 演示库。

## 账号 SQL 与输出安全

- `POOL_APP_USER` 仅允许 `^[A-Za-z0-9_]{1,32}$`，非法用户名在脚本入口即被拒绝，不会进入 root SQL。
- `POOL_APP_PASSWORD` 在写入账号 SQL 前同时转义反斜杠 `\` 与单引号 `'`（MySQL 字符串字面量规则），支持空格、引号、`$` 等特殊字符；不允许包含换行或回车。
- `schema-acquire.sh` 只输出 `KEY=VALUE` 数据行，日志写 stderr；`run-it.sh` 使用 `while IFS='=' read -r` 白名单解析，不含任何 `eval`，密码中的引号、空格、`$`、反斜杠不会被当作 shell 代码执行。

## 可用环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `POOL_CONTAINER_NAME` | `campus-bike-test-mysql-pool` | 池容器名 |
| `POOL_PORT` | `3307` | 宿主机监听端口 |
| `POOL_IMAGE` | `mysql:8.0.45` | MySQL 8 镜像 |
| `POOL_DATA_VOLUME` | `campus-bike-test-mysql-pool-data` | 持久化数据卷 |
| `POOL_APP_USER` / `POOL_APP_PASSWORD` | `campus_pool` / `campus_bike_pool_local` | 仅用于 `campus_bike_wt_%` 的本地测试账号 |
| `DB_POOL_ROOT_PASSWORD` | `campus_bike_pool_root_local` | 池容器 root 密码（仅限本地测试容器） |
| `KEEP_SCHEMA` | 未设置 | 设为 `1` 时 `run-it.sh` 结束后保留隔离库 |
| `CAMPUS_TEST_ADMIN_PASSWORD` | `CampusBikeTestAdmin!2026` | 集成测试登录密码 |
| `IT_FILTER` | `*IT` | 未以位置参数给出 itFilter 时使用 |

## 无副作用验证

未启动 Docker 时，可先做语法与护栏验证：

```bash
for f in scripts/db-pool/*.sh; do bash -n "$f"; done
scripts/db-pool/selftest.sh
scripts/db-pool/pool-up.sh --dry-run
scripts/db-pool/schema-acquire.sh T-06 --dry-run
scripts/db-pool/schema-acquire.sh campus_bike   # 预期被护栏拒绝（退出码非 0）
scripts/db-pool/schema-release.sh campus_bike   # 预期被护栏拒绝（退出码非 0）
scripts/db-pool/run-it.sh charlie AuthEndpointIT --dry-run
```
