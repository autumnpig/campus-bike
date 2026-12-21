# 校骑潮汐

校骑潮汐是面向校园管理员的共享单车调度系统，当前为课程设计最终交付版本。系统只允许一个预设 `ADMIN` 账号在本机登录，围绕标准场景 `nuist-pukou-v1`（种子 `20261219`）模拟学生骑行与调度搬运：24 个站点、1,440 个车位、720 辆单车、140 条有向边、6 个作息事件和 3 辆调度车。管理员可以观察仿真时钟与可复现骑行，查看预调度、实时补车和积压候选汇入的统一任务池；纯 Java `planner` 使用 Dijkstra 距离矩阵、多趟贪心与同源同路合趟生成方案，逐站原子装卸执行器完成运输，并支持失败重试、撤销与反向补偿。前端为离线单包交付的三页管理界面：调度首页（SVG 校园地图与任务池）、站点管理（站点、策略、作息事件、车队与 ECharts 借还曲线）和调度记录（方案、趟次、批次、四项效果归因与历史轮次回放）。

系统边界为单管理员、按站点和调度车聚合数量记账；不含学生端、扫码借还、盘点改库存或逐车编号。完整范围与规则见 [PRD](docs/PRD.md)，课程设计终稿报告见 [REPORT](docs/REPORT.md)。

## 项目文档

| 文档 | 用途 |
|---|---|
| [PRD](docs/PRD.md) | 产品范围、功能需求与迭代计划 |
| [ARCHITECTURE](docs/ARCHITECTURE.md) | 模块、算法、事务和交付方式 |
| [DATABASE](docs/DATABASE.md) | 表结构、枚举、约束和索引 |
| [API](docs/API.md) | 鉴权、时序与全局错误码补充说明 |
| [OpenAPI](docs/openapi.yaml) | 全部 49 个 HTTP 接口的唯一契约真相源 |
| [ACCEPTANCE](docs/ACCEPTANCE.md) | 验收条件与验证方法 |
| [REPORT](docs/REPORT.md) | 课程设计终稿报告（架构、接口清单与验收证据） |
| [AGENTS](AGENTS.md) | 项目规范与合并要求 |
| [DESIGN](docs/DESIGN.md) | 离线地图、调度页面与交互状态 |
| [SCENARIO](docs/SCENARIO.md) | 校园道路、模拟骑行和作息目标 |

## 运行环境

- **Java 21**。`backend/pom.xml` 以 Java 21 编译，Maven Enforcer 限定版本范围 `[21,22)`；T-36 最终验收使用 Eclipse Temurin `21.0.13.1`。
- **Node.js 24**。`web/package.json` 的 `engines` 限定 `24.x`；T-36 最终验收使用 `v24.22.1`。
- **MySQL 8.0.16 及以上**，使用 InnoDB、`utf8mb4_0900_ai_ci` 和 UTC 数据库会话；T-36 最终验收使用 `8.0.45`。Flyway 的首个迁移会设置当前库的默认字符集与排序规则，数据库账号需要当前库的 `ALTER` 权限。
- **Maven Wrapper**。`backend/mvnw` 使用 Maven 3.9.9，无需预装 Maven。
- **Playwright Chromium**。浏览器验收使用 Playwright 管理的 Chromium。本机安装命令为 `npm exec -- playwright install chromium`；Ubuntu CI 使用 `npm exec -- playwright install --only-shell --with-deps chromium`。

在本机 MySQL 上为应用、集成测试和浏览器验收分别建立独立数据库，并为每个数据库准备单独账号，按实际需要授予该库的读写及迁移权限。`.env` 由 Git 忽略，凭据只保存在本机配置中。

## 配置与数据库

使用 [.env.example](.env.example) 配置项目根目录的 `.env`。在每个用于开发、构建或验收的终端，从项目根目录设置临时目录并加载配置：

```bash
mkdir -p .work/tmp
export TMPDIR="$PWD/.work/tmp"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Djava.io.tmpdir=\"$TMPDIR\""
set -a
source ./.env
set +a
```

| 变量 | 必需 | 使用方与含义 |
|---|---|---|
| `DB_URL`、`DB_USER`、`DB_PASSWORD` | 是 | 本机应用连接串、账号与密码 |
| `DB_TEST_URL`、`DB_TEST_USER`、`DB_TEST_PASSWORD` | 构建 `verify` 时 | Maven 集成测试使用的独立数据库 |
| `DB_E2E_URL`、`DB_E2E_USER`、`DB_E2E_PASSWORD` | 浏览器验收时 | Playwright 启动交付包时使用的独立数据库 |
| `CAMPUS_ADMIN_PASSWORD` | 首次启动 | 空库初始化预设账号 `admin` 的非空密码；后续启动保留已有摘要 |
| `CAMPUS_TEST_ADMIN_PASSWORD` | 构建 `verify` 时 | 集成测试库对应的管理员密码 |
| `CAMPUS_E2E_ADMIN_PASSWORD` | 浏览器验收时 | 浏览器验收库对应的管理员密码 |
| `SERVER_PORT` | 可选 | 覆盖后端端口，默认 `8080`；Playwright 会设置为 `E2E_PORT` |
| `APP_ORIGIN` | 可选 | Vite 开发服务器的 `/api` 代理目标，默认 `http://127.0.0.1:8080` |
| `E2E_PORT` | 可选 | 浏览器验收的应用端口，默认 `8080`，运行前应空闲 |

连接串格式为 `jdbc:mysql://127.0.0.1:3306/<数据库名>`。GitHub Actions 额外使用 `DB_BOOTSTRAP_URL` 指向空库执行管理员初始化检查，本地开发无需设置。

## 前后端分离开发

在两个终端分别执行。后端终端继承应用数据库变量；前端把 `/api` 同源代理至后端。

```bash
cd backend
./mvnw -pl planner -am install
./mvnw -pl app spring-boot:run
```

```bash
cd web
npm ci
npm run dev
```

应用默认监听 `127.0.0.1:8080`，Vite 默认提供 `http://127.0.0.1:5173`。打开页面即可查看服务就绪状态并使用账号 `admin` 登录。

## 构建与测试

在项目根目录依次执行。前端静态检查、单元测试和构建通过后，Maven 将 `web/dist` 打入应用 JAR：

```bash
(cd web && npm ci && npm run lint && npm run typecheck && npm run test:unit && npm run build) &&
  (cd backend && ./mvnw -B clean verify)
```

`./mvnw -B clean verify` 依次执行格式检查、`planner` 单元测试、`app` 单元测试和真实 MySQL 8 集成测试，并产出 `backend/app/target/campus-bike.jar`。集成测试读取 `DB_TEST_*` 与 `CAMPUS_TEST_ADMIN_PASSWORD`。也可在 `backend` 目录单独运行：

```bash
./mvnw -pl planner test
./mvnw compile
./mvnw test
```

T-36 最终验收的自动化结果为零失败、零跳过：Vitest 19 个文件 115 项、`planner` 4 类 33 项、`app` 单元测试 6 类 71 项、真实 MySQL 8 集成测试 21 类 125 项、Playwright 6 个文件 7 个端到端场景，共 351 项；集成测试覆盖全部 49 / 49 个 OpenAPI 操作契约。测试明细与验收证据见 [REPORT](docs/REPORT.md#7-测试验证性能基准与全量验收结果)。

浏览器验收会在 `E2E_PORT` 启动已构建的交付包，连接 `DB_E2E_*` 独立库。运行前先构建 JAR 并确保端口空闲：

```bash
cd web
npm exec -- playwright install chromium
npm run test:e2e
```

JUnit 与 Spring Boot Test 报告保存在 `backend/*/target/surefire-reports` 和 `backend/app/target/failsafe-reports`，Playwright 报告保存在 `web/playwright-report`。

## 启动交付包与离线演示

使用 Java 21、本机 MySQL 8 和应用数据库配置，在项目根目录启动最终产物（T-36 实测大小 `32,275,188` 字节，约 31 MB）：

```bash
java -jar backend/app/target/campus-bike.jar
```

首次启动必须提供非空的 `CAMPUS_ADMIN_PASSWORD`，应用会创建管理员并执行 Flyway 迁移；后续启动使用库中已有的密码摘要。另开终端检查服务：

```bash
curl --fail --show-error --include http://127.0.0.1:8080/api/v1/health
```

HTTP 200 的正文包含 `code=0` 与 `data.ready=true`，`X-Request-Id` 与正文 `requestId` 一致。数据库连接不可用时返回 HTTP 503、`code=5001` 和 `data.ready=false`。在终端按 Ctrl+C 停止应用。

交付包已内嵌前端静态资源，离线演示只需本机 MySQL 8，无需启动 Vite、无需外网，也不加载 CDN。3 分钟演示步骤：

1. 浏览器打开 `http://127.0.0.1:8080/`，使用 `admin` 和本机密码登录，确认首页站内 720、在途 0、合计 720。
2. 首次启动的标准场景从 2026-12-21 `07:29:00` 开始（PAUSED、AUTO、1x）。如需重置，打开“仿真控制 → 场景重建…”，核对在途摘要后选择“早课起点 07:29”并确认。
3. 将倍速切到 `60x` 并启动；推进到 `07:30` 可观察 E1 早课预调度自动派车，继续到 `07:42` 后暂停，观察真实模拟借还产生的库存变化。
4. 在调度首页对 `S02 文园东` 提交缺口上报；切到“调度记录”，展开方案与趟次“查看路线”，再按方案号或操作编号查询审计流水。
5. 切到“站点管理”，选择 `S02 文园东`，确认本地打包的 ECharts SVG 借还曲线离线渲染成功。
6. 全程核对站内加在途始终为 720。T-36 实测该流程总耗时 `15,225 ms`，冷启动至健康检查就绪 `1,932 ms`。

## GitHub Actions

[工作流](.github/workflows/ci.yml)在 PR 创建、重新打开或更新，以及 `main` 更新时运行；普通分支推送不触发。CI 使用 Temurin Java 21、Node.js 24 和 MySQL 8.0.45 Docker 实例，为集成测试、浏览器验收和管理员初始化分别创建数据库，执行：

1. `npm ci`、`npm run lint`、`npm run typecheck`、`npm run test:unit`、`npm run build`；
2. 启动独立 MySQL 8 并执行 `./mvnw -B clean verify`，打包 `campus-bike.jar`；
3. 校验空库缺少 `CAMPUS_ADMIN_PASSWORD` 时终止启动，以及初始化后重启保留密码摘要；
4. 安装 Chromium 后对真实 JAR 运行 `npm run test:e2e`；
5. 上传 `test-reports` 与 `campus-bike` 产物，不自动部署。

`main` 提交 `e50b75b` 对应的 Run [50813978878](https://github.com/autumnpig/campus-bike/actions/runs/50813978878) 实测通过（CI-04），并归档 `campus-bike` 与 `test-reports`。合并条件、CI-03 / CI-04 与验收数据的完整说明见 [ACCEPTANCE](docs/ACCEPTANCE.md#12-ci-与测试验收) 和 [REPORT](docs/REPORT.md#75-github-actions-主分支交付)。