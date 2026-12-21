# 校骑潮汐

校骑潮汐是面向校园管理员的共享单车调度系统。当前版本提供管理员登录与退出、公开健康检查，以及调度首页、站点管理和调度记录的页面布局。校园场景与调度流程的迭代范围见 [PRD](docs/PRD.md#10-优先级与迭代计划)。

## 项目文档

| 文档 | 用途 |
|---|---|
| [PRD](docs/PRD.md) | 产品范围、使用场景和迭代计划 |
| [ARCHITECTURE](docs/ARCHITECTURE.md) | 模块、算法、事务和交付方式 |
| [DATABASE](docs/DATABASE.md) | 表结构、枚举、约束和索引 |
| [API](docs/API.md) | 接口、会话和错误码 |
| [OpenAPI](docs/openapi.yaml) | 健康与认证接口的可执行契约 |
| [ACCEPTANCE](docs/ACCEPTANCE.md) | 验收条件与验证方法 |
| [AGENTS](AGENTS.md) | 项目规范与合并要求 |
| [DESIGN](docs/DESIGN.md) | 离线地图、调度页面与交互状态 |
| [SCENARIO](docs/SCENARIO.md) | 校园道路、模拟骑行和作息目标 |

## 开发环境

- Java 21 和 Node.js 24。仓库提供 Maven Wrapper，前端依赖由 npm 锁定。
- 本机 MySQL 8，至少为 8.0.16。运行和测试使用 InnoDB、`utf8mb4_0900_ai_ci` 及 UTC 数据库会话。
- 浏览器测试使用 Playwright Chromium。在 Ubuntu 上安装 Chromium 时使用 `npm exec -- playwright install --with-deps chromium`。

在本机 MySQL 上为应用、集成测试和浏览器验收分别建立独立数据库。为每个数据库准备单独账号，依照实际需要授权该库的读写及迁移权限。Flyway 的首个迁移会设置当前库的默认字符集与排序规则，账号需要当前库的 `ALTER` 权限。

使用 [.env.example](.env.example) 配置项目根目录的 `.env`。在每个用于开发、构建或验收的终端，从根目录设置临时目录并加载配置。

```bash
mkdir -p .work/tmp
export TMPDIR="$PWD/.work/tmp"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Djava.io.tmpdir=\"$TMPDIR\""
set -a
source ./.env
set +a
```

| 变量 | 使用方 |
|---|---|
| `DB_URL`、`DB_USER`、`DB_PASSWORD` | 本机应用 |
| `DB_TEST_URL`、`DB_TEST_USER`、`DB_TEST_PASSWORD` | Maven 集成测试 |
| `DB_E2E_URL`、`DB_E2E_USER`、`DB_E2E_PASSWORD` | Playwright 启动的应用 |
| `CAMPUS_ADMIN_PASSWORD` | 应用首次启动时初始化预设账号 `admin` |
| `CAMPUS_TEST_ADMIN_PASSWORD`、`CAMPUS_E2E_ADMIN_PASSWORD` | 独立集成测试库和浏览器验收库对应的管理员密码 |
| `SERVER_PORT`、`APP_ORIGIN` | 可选。覆盖后端端口和 Vite 代理地址 |
| `E2E_PORT` | 可选。浏览器验收的应用端口，默认 8080 |

连接串格式为 `jdbc:mysql://127.0.0.1:3306/<数据库名>`。`.env` 由 Git 忽略，凭据保存在本机配置中。

## 前后端分离开发

在两个终端分别执行。后端终端继承应用数据库变量，前端将 `/api` 同源代理至后端。

```bash
cd backend
./mvnw -pl app spring-boot:run
```

```bash
cd web
npm ci
npm run dev
```

应用默认监听 `127.0.0.1:8080`。Vite 默认提供 `http://127.0.0.1:5173`。访问页面可查看服务状态并登录。

## 构建与测试

在项目根目录执行。前端检查与构建通过后，Maven 将生成的静态资源打入应用 JAR。

```bash
(cd web && npm ci && npm run lint && npm run typecheck && npm run test:unit && npm run build) &&
  (cd backend && ./mvnw -B clean verify)
```

`./mvnw -pl planner test` 可独立验证 Java 模块边界。`./mvnw compile` 和 `./mvnw test` 可分别编译并运行后端单元测试。完整的 `verify` 使用独立 MySQL 验证 Flyway 迁移、连接配置、健康接口和认证接口。

浏览器验收会在 `E2E_PORT` 启动可执行 JAR。该端口应空闲。

```bash
cd web
npm exec -- playwright install chromium
npm run test:e2e
```

JUnit 和 Spring Boot Test 的报告保存在各 Maven 模块的 `target` 目录，Playwright 报告保存在 `web/playwright-report`。

## 启动交付包

使用 Java 21、本机 MySQL 8 和应用数据库配置，在项目根目录执行。

```bash
java -jar backend/app/target/campus-bike.jar
```

启动时应用会连接数据库并执行 Flyway 迁移。首次启动必须提供非空的 `CAMPUS_ADMIN_PASSWORD`。后续启动使用库中已有的密码摘要。另开终端检查服务。

```bash
curl --fail --show-error --include http://127.0.0.1:8080/api/v1/health
```

HTTP 200 的正文包含 `code=0` 与 `data.ready=true`，`X-Request-Id` 和正文 `requestId` 一致。应用运行期间数据库连接不可用时，接口返回 HTTP 503、`code=5001` 和 `data.ready=false`。在终端按 Ctrl+C 停止应用。

从 `http://127.0.0.1:8080/` 打开登录页面，使用账号 `admin` 和首次启动设置的密码登录。应用从 JAR 提供页面和静态资源，运行时仅依赖本机数据库，离线使用无需启动 Vite。

## GitHub Actions

[工作流](.github/workflows/ci.yml)在 PR 创建、重新打开或更新，以及 `main` 更新时运行。CI 为集成测试、浏览器验收和管理员初始化各建独立的 MySQL 8 测试库，保存测试报告，在完整测试通过后上传 `campus-bike.jar`。管理员初始化检查使用空的 `DB_BOOTSTRAP_URL` 测试库和集成测试数据库账号。合并条件和合并后核验见 [CI-03、CI-04](docs/ACCEPTANCE.md#12-ci-与测试验收)。
