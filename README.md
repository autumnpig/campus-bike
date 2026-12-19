# 校骑潮汐

校园管理员在本机地图上观察模拟库存，系统根据作息事件提前调度、按库存阈值实时补车，并记录每一趟搬运和补偿结果。

**当前仓库处于文档阶段。** 尚未提供应用源码、Maven Wrapper、前端依赖清单、数据库迁移、可执行 JAR 或 GitHub Actions 工作流。当前检出内容无法启动服务。下文的 10 分钟是交付验收目标，构建命令和配置模板须在工程初始化后按实际文件核对。

## 1. 文档导航

| 文档 | 用途 |
|---|---|
| [PRD](docs/PRD.md) | 产品范围、使用场景和迭代目标 |
| [ARCHITECTURE](docs/ARCHITECTURE.md) | 模块、算法、事务和部署决策 |
| [DATABASE](docs/DATABASE.md) | 表结构、状态枚举、约束和索引 |
| [API](docs/API.md) | 路径、会话、请求示例和错误码 |
| [ACCEPTANCE](docs/ACCEPTANCE.md) | 逐项验收条件与验证方法 |
| [AGENTS](AGENTS.md) | 编码代理工作规范和合并要求 |
| [DESIGN](docs/DESIGN.md) | 离线地图、调度页面与交互状态 |
| [SCENARIO](docs/SCENARIO.md) | 南京信息工程大学校园道路、模拟骑行、事件目标和复现方法 |

## 2. 环境要求

| 场景 | 需要准备 |
|---|---|
| 本机离线演示 | Java 21、独立 MySQL 8（8.0.16 及以上）、Chrome、可执行 JAR、配置和预设管理员凭据 |
| 从源码构建 | JDK 21、Spring Boot 3.2+（项目基线 3.5.x）、Maven Wrapper、Node.js 和 npm。具体 Node.js 版本以交付的前端依赖清单为准 |
| 自动化测试 | 独立 MySQL 8 测试库、JUnit 5、Spring Boot Test、Vitest、Playwright 及所需浏览器。可选 Docker 运行独立数据库 |

在终端确认版本。MySQL 客户端版本与服务器版本需分别检查。

```bash
java -version
mysql --version
```

## 3. 目录结构

当前已有根目录说明、AGENTS.md 和 docs/。以下是工程初始化时的**规划路径**，以实际提交的目录和 Maven 配置为准。

| 路径 | 用途 |
|---|---|
| backend/planner/ | 纯 Java 算法模块，包含路径、时间窗和排程单元测试 |
| backend/app/ | Spring Boot 应用、库存、调度执行及 HTTP 接口 |
| backend/app/src/main/resources/ | 应用配置、Flyway 迁移、路网与场景资源 |
| backend/*/src/test/ | 后端单元、数据库集成和接口测试，按所属模块组织 |
| web/ | Vue 3、TypeScript、Vite、前端单元测试与浏览器验收 |
| .github/workflows/ | PR 和 main 集成构建工作流 |

## 4. 配置说明

以下为 **application.yml 占位示例**。Spring 数据源使用环境变量。自定义的 campus 配置名称需与实际配置绑定类核对，示例值仅用于初始场景，已有轮次保留数据库中的状态。

```yaml
spring:
  datasource:
    url: ${DB_URL}
    username: ${DB_USER}
    password: ${DB_PASSWORD}
campus:
  simulation:
    tick-seconds: 60
    speed: 1
  dispatch:
    mode: AUTO
    truck-count: 3
    truck-capacity: 20
    max-truck-capacity: 30
    max-cycle-quantity: 120
    urgent-pct: 10
    trigger-pct: 20
    clear-pct: 40
    cooldown-minutes: 10
```

- 连接串格式为 `jdbc:mysql://<本机主机>:<实际端口>/<独立演示库名>`。空库首次启动从环境变量 CAMPUS_ADMIN_PASSWORD 读取非空密码并创建 admin。缺少密码终止初始化，后续启动保留已有凭据。禁止提交密码。
- 每 60 个仿真秒处理一次骑行和巡检。初始倍速假设为 1；改为 60 时，每个真实秒约推进一个仿真分钟。改变倍速不能跳过巡检。
- 默认 3 辆调度车，每趟 20 辆单车，单趟上限 30 辆。同一仿真分钟内全部触发共享 120 辆上限，未认领需求留在任务池。
- 站点库存低于容量 20% 触发实时补车，低于 10% 为高紧急，达到 40% 解除。任务结束后冷却 10 个仿真分钟。
- AUTO 自动生成并执行。MANUAL 暂停自动生成和自动发车，已出发趟次继续；管理员可以主动发起。暂停仿真会冻结业务时间和运输进度。

## 5. 本地启动｜交付包就绪后 10 分钟内登录

**计时假设**：已安装 Java 21 和 MySQL 8，已取得交付 JAR、独立数据库账号和管理员初始化说明。软件安装、首次依赖下载及源码构建单独计时。使用交付包可跳过第 3 步。

### 第 1 步 · 启动 MySQL 并准备数据库（0–3 分钟）

通过本机安装方式对应的服务管理器启动 MySQL 8。已有实例时直接连接。服务名、端口和账号由本机环境决定。下列命令适用于 Bash，必填变量未设置时会停止。

```bash
mysql --host="${DB_HOST:?设置本机数据库主机}" --port="${DB_PORT:?设置实际端口}" \
  --user="${DB_USER:?设置数据库用户}" --password \
  --execute="SELECT VERSION(), CURRENT_USER();"
```

首次使用时由有建库权限的账号创建 **独立空库**，选择 utf8mb4，将迁移和运行所需权限限制在该库。可在 MySQL 客户端执行以下初始化示例，先替换占位库名。已初始化的库直接复用。

```sql
CREATE DATABASE `<独立演示库名>` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```

### 第 2 步 · 确认连接和凭据（3–5 分钟）

从交付配置读取 DB_URL、DB_USER、DB_PASSWORD 的实际变量名并在当前进程环境中设置。连接串须指向第 1 步的库。确认演示库与测试库分离，按交付说明初始化预设管理员。检查 JAR 配套的数据库迁移和场景文件是否齐全。

### 第 3 步 · 仅源码构建时执行

以下均为**规划命令**。仅当仓库已提供 web/package-lock.json、对应 npm 脚本、backend/mvnw 和 Maven 项目文件时执行。在仓库根目录运行，先生成前端资源，再打包后端。执行 verify 前配置独立测试库。若工程布局调整，请以实际 Maven 模块和 Wrapper 路径为准。

```bash
(cd web && npm ci && npm run build) &&
(cd backend && ./mvnw -B clean verify)
```

从构建输出确认可执行应用 JAR 的完整路径。planner 是算法库，不能作为应用入口。

### 第 4 步 · 运行应用（5–8 分钟）

进入交付目录，确认当前终端已配置数据库和管理员所需环境变量。

```bash
java -jar campus-bike.jar
```

保持进程运行。首次启动应完成 Flyway 迁移和空库场景初始化，已有轮次应恢复原进度。确认日志中没有迁移、路网加载或库存守恒错误。

### 第 5 步 · 验证健康、登录与生成器（8–10 分钟）

在另一个终端检查本机服务。

```bash
APP_ORIGIN=http://127.0.0.1:8080
curl --fail --show-error "$APP_ORIGIN/api/v1/health"
```

响应应包含 `data.ready=true`。浏览器打开该地址并使用预设账号登录。检查 24 个站点和全校 720 辆单车。若仿真为 STOPPED 或 PAUSED，使用启动或恢复操作。观察至少两个分钟边界，确认仿真时间推进，并选择有骑行的时段核对站点借还曲线。无骑行的分钟允许库存保持不变。

对应验收项为 AUTH-01、INV-01、SIM-01、SIM-05、NF-04。

## 6. 快速验证

通过管理页面操作，用浏览器网络面板核对下表。路径省略 `/api/v1`。先 GET /auth/csrf，保留会话 Cookie，用 X-CSRF-TOKEN 提交 POST /auth/login，登录后重新获取令牌。全部写请求校验令牌，退出后会话失效。普通配置使用 If-Match，高风险操作使用 Idempotency-Key，具体组合见 [API 通用契约](docs/API.md)。

标准场景 nuist-pukou-v1 使用种子 20261219。重建前通过 GET /dashboard 检查在途摘要，携带 configVersion 对应的 If-Match、幂等键、当前 roundId、transportVersion、scenarioVersion 和 confirmed=true 提交 POST /simulation/rounds。可指定作息起点 startAt。新轮次暂停，旧轮次只读。对应 SIM-08。

| 步骤 | 如何操作 | 观察结果 | 验收编号 |
|---|---|---|---|
| 1. 查看仿真 | GET /simulation，暂停后使用 POST /simulation/step，最后恢复运行 | 单步只推进 60 个仿真秒，结束仍为 PAUSED；恢复后为 RUNNING | SIM-01、SIM-03 |
| 2. 触发巡检 | 确认 AUTO，选择无活动事件的站点，调用 POST /inspections | 同步返回 200 和检查结果，按分钟归并，无缺口时允许没有新任务 | RT-06 |
| 3. 查看任务池 | 使用 GET /tasks，选择有净缺口的事件或等待模拟库存跌破阈值 | 可核对来源、数量、优先级和认领车辆；重复上报不重复派车 | PRE-01、RT-01、QUE-01 |
| 4. 跟踪方案 | 从 GET /plans 选择实际方案，查询 GET /plans/{id}/progress | PENDING → EXECUTING，最终按实际送达量记录 SUCCESS、PARTIAL_SUCCESS 或 FAILED；已受理不等于已送达 | EXE-02 |
| 5. 切换开关 | GET /dispatch-mode 获取 configVersion，再用 PATCH /dispatch-mode 切换到 MANUAL。主动巡检后重新读取版本并恢复 AUTO | 手动模式只登记此次巡检，已出发趟次继续；恢复时按最新缺口判断 | SAFE-02、SAFE-03 |
| 6. 核对流水 | GET /inventory 和 GET /audit-logs，按方案编号检查 | 站内加在途恒为 720，任务和批次可追溯 | INV-02、SAFE-06 |

若无可执行方案，先核对场景时间、启用事件、净缺口、冷却、可用来源和时间窗。可以选择已有缺口的场景进行验收，禁止通过直接修改库存制造结果。

## 7. 测试与 CI

规范文档 PR 由项目负责人审阅后合并，免除本次 CI 检查。迭代 0 必须实际验证构建、启动、健康检查和测试，合并后执行 CI-03、CI-04。

下表为工程初始化后的命令约定。先核对脚本定义和工具版本。集成测试与浏览器测试使用独立 MySQL 8 验收库，浏览器连接真实验收服务。

| 工作目录 | 验证内容 | 规划命令 |
|---|---|---|
| backend | 编译、算法与应用单元测试 | `./mvnw compile`、`./mvnw test` |
| web | 依赖、静态检查、单元测试与打包 | `npm ci`、`npm run lint`、`npm run typecheck`、`npm run test:unit`、`npm run build` |
| backend | 前端构建后运行数据库集成、接口测试与打包 | `./mvnw -B clean verify` |
| web | 浏览器主流程 | `npm run test:e2e` |

每轮从最新 main 创建功能分支，先写测试，完成本地回归后提交和推送，创建 PR。GitHub Actions 仅在 PR 创建、重新打开或更新，以及 main 更新时执行测试和构建，不自动部署。PR 最新检查通过并经项目负责人审阅同意后才能合并。合并后核验 main 的集成构建及可运行产物。对应 CI-01 至 CI-04。

## 8. 常用接口入口

统一前缀 `/api/v1`。身份与健康使用 `/auth`、`/health`；仿真和开关使用 `/simulation`、`/dispatch-mode`；校园与车辆使用 `/stations`、`/inventory`、`/events`、`/trucks`；调度使用 `/reports`、`/inspections`、`/tasks`、`/plans`；追踪使用 `/operations`、`/batches`、`/reversals`、`/audit-logs`。实际方法、参数和权限见 [API.md](docs/API.md)。

## 9. 常见问题

| 现象 | 排查与处理 |
|---|---|
| 应用端口被占用 | 根据日志确定冲突端口，选择空闲本机端口，通过 Spring Boot 的 server.port 配置重启，更新 APP_ORIGIN。 |
| 数据库无法连接 | 重跑第 1 步连接检查，核对服务状态、主机、端口、库名和账号授权。确认运行进程读取的 DB_URL 指向正确库。 |
| Java 版本不符 | 核对 java -version、JAVA_HOME 和 PATH。使用 JDK 21，构建时另查 ./mvnw -v 实际使用的 Java 版本。 |
| 仿真时间不动 | 查看 clock。STOPPED 或 PAUSED 可启动；FAULTED 时先查库存、路网及批次异常，核对后重启。 |
| 巡检已受理但没有自动派车 | 检查是否 MANUAL，恢复 AUTO 后查看告警周期、事件覆盖、冷却和车辆可用性。 |
| 失败批次无法重试 | 初次失败后人工与自动重试合计最多 3 次；耗尽后保留异常与待处置载货，禁止重复装车。对应 EXE-04。 |

## 10. 已知边界

只有管理端，使用一个预设 ADMIN 账号。共享单车按站内与在途数量记账，无逐车编号。库存仅由模拟生成器和调度执行改变，管理端不能直接改库存。允许主动发起，禁止逐单确认执行。积压上报只标记候选来源，仅匹配已有缺口，不创建独立清运任务。道路距离为校园仿真估算。
