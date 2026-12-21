# 校骑潮汐 · AGENTS.md

## 1. 文档目的与适用范围

所有 AI 编码代理必须在修改本仓库的代码、测试、配置、迁移或文档前阅读本文件。只处理当前任务涉及的文件，保留用户未提交的更改。

## 2. 权威顺序

1. 优先遵守用户最新明确确认的决定。已确认的 [DATABASE A1–A5](docs/DATABASE.md) 同时约束业务和接口。
2. 业务范围和规则以 [PRD](docs/PRD.md) 为准，模块与事务以 [ARCHITECTURE](docs/ARCHITECTURE.md) 为准，存储、枚举与错误码以 [DATABASE](docs/DATABASE.md) 为准，HTTP 接口契约以 [openapi.yaml](docs/openapi.yaml) 为**唯一真相源**（[API](docs/API.md) 仅作鉴权、时序与全局错误码补充说明）。界面依据 [DESIGN](docs/DESIGN.md)，场景与路网依据 [SCENARIO](docs/SCENARIO.md)，验收依据 [ACCEPTANCE](docs/ACCEPTANCE.md)，安装运行依据 [README](README.md)。本文件约束代理行为与交付。
3. 同一事项有冲突时，以上述主管文档为准；若 `docs/openapi.yaml` 与 `docs/API.md` 存在冲突，以 `docs/openapi.yaml` 为准。跨领域冲突、缺少权威文件或无法确定用户意图时，先列出冲突位置和影响并提问，暂停受影响的修改。禁止将假设写成已确认规则。

## 3. 项目速览

校园管理员兼调度员在本机观察模拟库存，系统将作息预调度和实时补车需求归入统一任务池，自动规划多车多趟路线、执行搬运并记录结果。

## 4. 技术与版本约束

- 必须使用 Java 21、Maven Wrapper。Spring Boot 最低要求为 3.2，项目基线为 3.5.x，补丁版本跟随构建文件。
- 使用 MySQL 8、InnoDB、MyBatis、Flyway 和 Spring Security Session。前端使用 Vue 3、TypeScript、Vite、npm、SVG 和 ECharts。
- 测试使用 JUnit 5、Spring Boot Test、Vitest 和 Playwright。新增依赖、更换工具或调整版本基线前，必须说明用途、现有工具的不足和影响，取得确认。

## 5. 架构边界与模块规则

- 保持模块化单体。前后端分离开发，交付时将本地静态资源打入 Spring Boot JAR，MySQL 独立运行。演示必须支持断网。
- 按功能分包。Controller 只处理 HTTP、格式校验和 DTO 转换，调用 Service。Service 编排用例、权限、事务和跨模块调用；Domain 承担业务规则。Repository 负责持久化，Entity 留在持久化层。禁止 Controller 直连 Repository 或返回 Entity。
- 保持 planner 为独立纯 Java 模块，使用 POJO 输入输出，显式传入时间和只读快照。禁止依赖 Spring、数据库、网络、系统时钟或 app。

## 6. 领域不变量与红线

- 首次空库启动只创建 admin，从 CAMPUS_ADMIN_PASSWORD 读取密码，缺失则终止初始化。后续启动保留密码摘要。使用同源 Session，登录前获取 CSRF，登录后刷新，写操作携带 X-CSRF-TOKEN，退出撤销会话。
- 标准场景 nuist-pukou-v1、种子 20261219。重建须管理员查看在途摘要并确认；旧 roundId 只读。业务按仿真秒，HTTP、页面和技术重试按真实秒；暂停只冻结业务，恢复立即处理已到期重试。

- 仅允许预设 ADMIN 账号。禁止增加学生端、扫码借还、盘点改库存或共享单车逐车编号。
- 仅模拟生成器和调度执行可通过库存服务写实物数量。每次提交后必须满足 **站内合计 + 调度车载货合计 = 720**。预留不得重复计数，禁止负库存、超容量和超额预留。
- 作息事件直接指定目标或调整基础目标。按站点判断事件覆盖。积压上报只能作为已有缺口的候选来源，禁止创建独立清运需求。
- 允许管理员手动发起，禁止逐单确认执行。切换手动模式停止自动生成和自动发车，已出发趟次继续；暂停仿真冻结业务进度。

## 7. 调度实现规则

- 每仿真分钟一个周期，累计最多 120 辆。只为实际认领趟次建方案，未认领量留池。事件需求按仿真轮次和站点隔离 (eventInstanceId,demandRound)。配置仅校验版本；执行、认领、重试、补偿、重建与手动补跑必须幂等。
- 默认阈值按容量换算后校验 0＜触发量＜解除量≤基础目标≤容量。日常保护基础目标，活动事件可按明确方向与原因调整或覆盖。候选依次比较完成时间、总距离、本区优先、车辆编号、来源站编号。

- 统一任务池顺序固定为临近截止预调度、高紧急实时补车、普通预调度、低紧急实时补车。事件按最早截止、最大缺口排序。实时补车必须检查滞回与冷却。只允许趟次之间调整顺序。
- 使用 Dijkstra 距离矩阵与多趟贪心。允许跨区，完成时间和里程相同时优先本区域。合趟必须同源、同路、授权兼容、载重合法，且每站含空驶、行驶和装卸的完成时间均满足适用期限。
- 事务外规划，短事务内复核版本、模式、限额和资源。原子认领任务与车辆并预留库存和车位。每项任务最多一笔活动分配，每辆车最多一个活动趟次。
- 方案只能从 PENDING 进入 EXECUTING，再按实际卸车量进入 SUCCESS、PARTIAL_SUCCESS 或 FAILED。装车和每站卸车分别提交，库存、载货、预留、流水与进度同事务更新。
- 触发、执行和批次必须幂等。结果未知先查流水。仅重试未提交的暂时性失败批次，首次之外自动与人工合计最多 3 次。耗尽后保留异常和待处置载货，冻结故障车。
- 撤销时释放未发车预留，已发车趟次完成后停止余量。已送达部分只能通过关联原分配的反向补偿处理，禁止覆写历史。

## 8. 编码规范

- 根包使用 cn.campusbike，按功能和职责组织。类名使用 PascalCase，方法与属性使用 camelCase，数据库字段使用 snake_case。名称必须明确区分仿真时间、真实时间及计量单位。
- 接口沿用 /api/v1，统一返回 code、message、requestId、data。集中映射异常和 HTTP 状态，禁止吞掉异常或将失败包装为成功。
- 阈值、车速、容量、时间窗和重试上限集中配置或定义具名常量，禁止散落魔法值。业务期限按仿真时间，技术重试按真实时间。启动时校验配置。
- 日志关联请求、任务、方案与批次。审计记录操作者、双时间、动作、结果和数量变化。禁止记录密码、Cookie、令牌或提交密钥。

## 9. 测试与 CI 规范

- 仅本次规范汇总 PR 可经负责人审阅后免 CI 合并。迭代 0 必须真实构建、启动、测试，交付 Java 21、Maven Wrapper、Spring Boot app、独立 planner、Vue 3 + TypeScript、MySQL 8 + Flyway、健康检查、测试框架、GitHub Actions 和实际命令。其合入后执行 CI-03、CI-04。

- 按 TDD 先写失败用例，缺陷修复必须有复现测试。算法测边界和确定性；真实独立 MySQL 8 测事务、竞争、幂等与恢复；接口测鉴权和错误码；前端测状态，浏览器连接实际后端验证主流程。
- GitHub Actions 仅在 PR 和 main 更新时测试与构建，不自动部署。PR 最新变更必须通过格式检查、测试和构建，项目负责人审阅同意后才能合并。新提交必须重新检查和审阅。
- 合并后核对 main 集成构建和可运行产物，通过后再开始下一轮。

## 10. 多 Agent 协同与工作流

### 10.1 Agent 模型与思考强度调度表

本项目在 T3 Code 中由 4 个异构 Agent 协同开发，各子任务须按 `TASKS.md` 指定的唯一负责人及执行档位运行：

| Agent 标签 | 角色定位 | 适用任务场景 | 推荐模型 | 思考强度档位 |
|---|---|---|---|---|
| `[Antigravity]` | 总架构师与验收官（Gemini Pro） | 初始化规划、文档审计与契约补全 | `Gemini 4 Neon` | `High` |
| `[Antigravity]` | 总架构师与验收官（Gemini Pro） | 后期前后端联调、UI 与功能终验 | `Gemini 4 Neon` 或 `Orchestrator`（`Neon` 规划 + `Hydrogen/Helium` 执行） | `Medium` |
| `[Codex]` | 核心攻坚与首席审查 | 高复杂度核心模块（状态机、并发锁、核心算法、鉴权安全） | `GPT-6.2 Sol`（极难 Bug 切 `GPT-6.3 Astra`） | `High`（`Astra` 用 `Medium`） |
| `[Codex]` | 核心攻坚与首席审查 | 异构 Code Review（对照 `ACCEPTANCE.md` 与 `git diff` 审查 `[Claude]` 代码） | `GPT-6.2 Sol` | `Medium`（严禁开 `xhigh / Max`，避免过度重构） |
| `[Claude]` | 主力常规开发（Anthropic 端点接 DeepSeek） | 常规开发（约 70% 工作量：标准后端 CRUD、常规前端页面与组件、基础单测） | `deepseek-v4-flash`（或 `deepseek-v4.1-flash`） | 关闭或低思考模式（保证高频改文件速度） |
| `[Claude]` | 主力常规开发（Anthropic 端点接 DeepSeek） | 复杂 Bug 修复（处理 `[Codex]` 标出的复杂逻辑问题） | `deepseek-v4-pro` | 开启深度思考模式 |
| `[dsh]` | 自动化测试与文档官 | 自动化测试脚本、造种子数据、浏览器端到端回归点测 | `DeepSeek V4.1 Flash` | 默认 / 低思考 |
| `[dsh]` | 自动化测试与文档官 | 收尾阶段整理架构说明、接口清单与课设报告 | `DeepSeek V4 Pro` | 开启深度思考 |

### 10.2 文档按需读取路由表

**严禁任何开发 Agent 一次性全量加载 `docs/` 目录。** 接手子任务前，仅按所属任务类型读取下表规定的文档（并结合 `TASKS.md` 标明的必读文档）：

| 任务类型 | 唯一必读文档集合 |
|---|---|
| 修改 `backend/` 数据层（迁移、Entity、Mapper/Repository） | `docs/DATABASE.md` + `docs/openapi.yaml` |
| 修改 `backend/` 核心逻辑（`planner`、仿真时钟、库存守恒、调度状态机） | `docs/ARCHITECTURE.md` + `docs/SCENARIO.md` + `docs/openapi.yaml` |
| 修改 `web/` 前端页面、地图与组件 | `docs/DESIGN.md` + `docs/openapi.yaml` |
| Code Review、集成测试与端到端验收 | `docs/ACCEPTANCE.md` + `docs/SCENARIO.md` + `docs/openapi.yaml` |

### 10.3 多 Agent 协作与防文件冲突纪律

1. **契约唯一真相源**：`docs/openapi.yaml` 是前后端 HTTP 接口契约的唯一真相源；若与 `docs/API.md` 存在冲突，以 `docs/openapi.yaml` 为准，`docs/API.md` 仅作鉴权、时序与全局错误码补充说明。
2. **契约与表结构冻结红线**：未经人工明确确认，任何 Agent 不得私自修改 `docs/openapi.yaml` 和 `docs/DATABASE.md`。发现缺口或冲突时须停工上报，待人工拍板后由 `[Antigravity]` 统一修订。
3. **防文件冲突硬纪律（严禁越界与并发撞车）**：
   - **严禁越界修改**：开发 Agent 只能修改当前任务 `涉及路径` 中明确列出的文件；如发现必须改动公共文件（如路由表、`pom.xml`、`package.json`、根壳组件、全局配置、共享类型定义等），禁止顺手修改，须在回复中说明并等待人工协调。
   - **同文件任务强制串行**：维护与拆分 `TASKS.md` 时，凡是会修改同一文件的两个任务，必须通过 `依赖` 字段设为串行，严禁并行派发。
   - **Worktree 隔离开发**：并行执行无依赖的任务时，必须在 T3 Code 中为不同 Agent 开启独立的 Git Worktree / 分支，经检查与验收合并回 `main` 后再开启下游依赖任务。
   - **任务清单单点更新**：并行 Worktree 中的执行 Agent **严禁直接修改根目录 `TASKS.md`**（避免多分支在 `TASKS.md` 相邻行产生合并冲突），仅提交本任务代码与测试并汇报完成；由主分支合入方（人工或 `[Antigravity]`）在合并入 `main` 时统一将对应条目更新为 `[x]` 并执行原子提交。单线串行推进时，可直接随子任务原子提交更新 `[x]`。
4. **保留目录边界**：保持现有 `backend/`（`planner` + `app`）、`web/`、`docs/` 三目录结构不变，不在未确认前擅自重组顶层目录。

### 10.4 单任务执行工作流

1. 确认仓库根目录、当前分支/Worktree 和 `git status`，按 10.2 路由表和 `TASKS.md` 只读当前任务必需的文档、现有实现与测试。
2. 按 `TASKS.md` 阶段与 PRD 第 10 节依次推进。每个切片从最新 `main` 建立独立 `feature/主题` 分支（并行任务须使用独立 Worktree），文档使用 `docs/主题`。逐片测试、提交、创建 PR 和审阅，不跨片合并。先明确验收编号、范围及关键歧义。
3. 先写或同步编写测试，再实现功能。严格限定改动在当前任务 `涉及路径` 内；发现文件被其他 Agent 或用户修改时重新读取。
4. 执行编译、静态检查、相关测试与回归，修复后重新运行。纯文档变更检查链接、表格、枚举、示例和 Mermaid 语法。
5. 审查暂存差异，确认未越界修改公共文件，使用中文说明小范围原子提交（并行 Worktree 提交不改 `TASKS.md`，合入 `main` 时统一勾选 `[x]`）。按授权推送分支并创建 PR，附验收编号、验证步骤和结果。
6. 汇报文件、提交、实际执行的检查、失败或未验证项及原因。禁止把未运行的测试或尚未结束的 CI 标为通过。

### 10.5 创建 PR 后的私密审查

1. 每次创建 PR 后由 `[Codex]`（`GPT-6.2 Sol`、`Medium`）运行一次私密异构审查，对照 `docs/ACCEPTANCE.md` 和 `git diff` 查找可修复缺陷并评估整体影响。每轮使用全新且不带先前聊天上下文的只读会话，记录目标分支、base SHA 和 head SHA。
2. 审查 Agent 只读。禁止修改代码、创建其他子智能体、发送消息或发布评论。审查结果只在当前开发会话中报告。
3. 负责实现的 Agent（复杂逻辑问题由 `[Claude]` 切 `deepseek-v4-pro` 深度思考或由 `[Codex]` 接管）逐项核实审查结果，修复已确认的问题，并运行相关测试、静态检查和构建。验证通过后，将修复提交推送至原 PR 分支，更新同一个 PR。

## 11. 禁止事项清单（Do Not）

- 禁止读取、复制、迁移或复用旧项目的实现代码、数据库脚本和前端组件。只依据当前仓库已确认的文档独立开发。

- 禁止直接 push main、强制推送、绕过 CI 或未经负责人同意合并。
- 禁止使用 Git 回滚用户文件、覆盖无关更改或擅自删除数据。
- 禁止使用 Mock、伪造结果、跳过测试或削弱断言来通过验收。禁止对演示库运行破坏性测试。
- 禁止直接修改已应用的迁移、手改库存、重放成功批次或直接重置任务状态。
- 禁止读写 /tmp。中间文件必须放入仓库内已忽略的 .work/。

## 12. 常用命令

具体环境变量、启动步骤和产物路径见 [README](README.md)。汇报时记录实际执行的命令和结果。

| 位置 | 用途 | 命令或约定 |
|---|---|---|
| 仓库根目录 | 提交前检查 | `git status -sb`、`git diff --cached --check`、`git diff --cached` |
| web | 安装、静态检查 | `npm ci`、`npm run lint`、`npm run typecheck` |
| web | 单元测试与打包 | `npm run test:unit`、`npm run build`，先于后端交付构建 |
| backend | 编译与单元测试 | `./mvnw compile`、`./mvnw test` |
| backend | 格式、集成测试与打包 | `./mvnw -B clean verify`，使用独立测试库 |
| web | 浏览器验收 | `npm run test:e2e`，连接真实验收服务 |
| 演示目录 | 本机运行 | 启动独立 MySQL 8，使用 Java 21 执行 `java -jar <实际产物路径>` |
