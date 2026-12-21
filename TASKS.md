# 校骑潮汐 · 多 Agent 协同任务清单（TASKS.md）

> **调度说明**：本清单严格遵循 [AGENTS.md](AGENTS.md) 第 10 节多 Agent 协同与防文件冲突纪律。
> - `T-01`、`T-02` 对应已合入 `main`（`39fb4d3`）的迭代 0 与迭代 1 基线，`T-03` 为全量契约基线，均已标记 `[x]`。
> - **防文件冲突纪律**：并行执行无依赖任务必须使用独立 Git Worktree / 分支；开发 Agent 严禁修改当前任务 `涉及路径` 以外的任何文件（含公共配置与 `TASKS.md`）；由主分支合入方在合入 `main` 时统一将对应任务更新为 `[x]` 并原子提交（串行任务可直接随任务更新 `[x]`）。
> - 严禁未经人工确认私自修改 `docs/openapi.yaml` 与 `docs/DATABASE.md`。
> - 若 `[Codex]` 在异构 Review 中发现复杂逻辑缺陷，由 `[Claude]` 切换 `deepseek-v4-pro`（开启深度思考）修复，极难并发/状态机问题由 `[Codex]` 切换 `GPT-6.3 Astra`（`Medium`）接管。

---

## 阶段一：脚手架与契约基线

- [x] T-01 | 负责人: [Antigravity] | 建议配置: Gemini 4 Neon + High | 依赖: 无
  - **目标描述**：初始化 Java 21 多模块工程（`planner` + `app`）、Maven Wrapper、Vue 3 + TypeScript 前端工程、MySQL 8 + Flyway 基础配置、健康检查接口与 GitHub Actions CI（迭代 0，已合入 `main` `8c1c8ac`）
  - **涉及路径**：`backend/pom.xml`, `backend/app/`, `backend/planner/`, `web/`, `.github/workflows/ci.yml`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/openapi.yaml`
  - **验收标准**：`./mvnw -B clean verify` 与 `npm run build` 通过；`GET /api/v1/health` 返回 `200` 且 `data.ready=true`；对应验收 `CI-01`、`CI-03`、`CI-04`。

- [x] T-02 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-01
  - **目标描述**：实现预设 `admin` 账号初始化、Spring Security 同源 Session + CSRF 鉴权链路、登录限流、认证审计与前端登录页/基础管理布局（迭代 1，已合入 `main` `39fb4d3`）
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/identity/`, `backend/app/src/main/resources/db/migration/V2__create_admin_account.sql`, `backend/app/src/main/resources/db/migration/V3__create_operation_log.sql`, `web/src/CampusBikeApp.vue`, `web/src/AdminLayout.vue`
  - **必读文档**：`docs/DATABASE.md`, `docs/openapi.yaml`
  - **验收标准**：`AuthEndpointIT` 与 `web/tests/auth.spec.ts` 全部通过；匿名访问受保护接口返回 `401/1002`，缺 CSRF 写请求返回 `403/1003`；对应验收 `AUTH-01`、`AUTH-02`。

- [x] T-03 | 负责人: [Antigravity] | 建议配置: Gemini 4 Neon + High | 依赖: T-02
  - **目标描述**：经人工确认文档审计结论后，将 `docs/openapi.yaml` 从 5 个认证/健康接口补全为覆盖全部 48+ 个业务接口的 v1.0 唯一契约真相源（含历史轮次列表接口、完整错误码枚举、`effects`/`reports` 明细 Schema 与全局 `roundId?` 参数）
  - **涉及路径**：`docs/openapi.yaml`（同步微调 `docs/API.md` 与 `docs/DATABASE.md` 已确认项）
  - **必读文档**：`docs/API.md`, `docs/DATABASE.md`
  - **验收标准**：OpenAPI 3.0.3 语法校验无错误；`swagger-request-validator` 可完整解析；覆盖 `PRD.md` F01–F08 全部路径、请求头（`If-Match`/`Idempotency-Key`/`X-CSRF-TOKEN`）、状态码与错误码 `0`、`1001`–`5003`。

- [x] T-04 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-03
  - **目标描述**：构建后端公共 HTTP 基础设施，包括统一错误码枚举、全局异常处理映射、分页与排序白名单解析、`If-Match` 乐观锁版本解析及基于 `operation_log.dedup_key` 的高风险写请求幂等拦截器
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/http/`（新增 `ErrorCode.java`, `GlobalExceptionHandler.java`, `PageRequest.java`, `PageResult.java`, `IfMatchHeader.java`, `IdempotencyGuard.java`）及对应单测
  - **必读文档**：`docs/openapi.yaml`, `docs/DATABASE.md`
  - **验收标准**：单元测试覆盖未知字段 `400/1001`、缺/旧 `If-Match` 返回 `1001`/`2001`、同键同参重放返回原结果引用、同键异参返回 `409/2002`、所有响应均带 `X-Request-Id`；对应验收 `INV-05`、`EXE-06`。

---

## 阶段二：后端数据层

- [x] T-05 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-03
  - **目标描述**：落地标准校园场景 `nuist-pukou-v1` 的本地版本化静态资源（24 站坐标/容量/初始量、24 建筑、15 路口、3 车库、双向道路、6 组工作日作息事件与 6 时段 OD 序列）及启动加载校验器
  - **涉及路径**：`backend/app/src/main/resources/scenarios/nuist-pukou-v1.json`, `backend/app/src/main/java/cn/campusbike/campus/domain/ScenarioCatalog.java`, `backend/app/src/test/java/cn/campusbike/campus/ScenarioCatalogTest.java`
  - **必读文档**：`docs/SCENARIO.md`, `docs/DATABASE.md`
  - **验收标准**：单测验证 24 站初始总量恒为 `720`、总容量 `1440`、欧氏边长按米四舍五入且正反双向成对、缺失或负权重在启动校验阶段立即失败；对应验收 `INV-01`。

- [x] T-06 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-04
  - **目标描述**：编写 Flyway 迁移脚本 `V4` 与 `V5`，创建校园配置表（`station`、`station_policy`、`campus_event`、`event_target`）及仿真/库存/车队/流水表（`simulation_run`、`station_inventory`、`dispatch_truck`、`inventory_movement`）
  - **涉及路径**：`backend/app/src/main/resources/db/migration/V4__create_campus_tables.sql`, `backend/app/src/main/resources/db/migration/V5__create_simulation_and_inventory_tables.sql`
  - **必读文档**：`docs/DATABASE.md`, `docs/openapi.yaml`
  - **验收标准**：真实 MySQL 8 执行 `./mvnw -pl app test-compile failsafe:integration-test -Dit.test=DatabaseBootstrapIT` 通过；所有表使用 InnoDB、`utf8mb4_0900_ai_ci`、标识符列 `ascii_bin`，`CHECK`/`UQ`/`FK` 与 `DATABASE.md` 4.2–4.8、4.15 一致。

- [x] T-07 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-06
  - **目标描述**：编写 Flyway 迁移脚本 `V6` 与 `V7`，创建调度与撤销表（`dispatch_task`、`dispatch_plan`、`dispatch_trip`、`trip_allocation`、`execution_batch`、`batch_failure`、`reversal`），并通过 `ALTER TABLE` 补齐 `operation_log` 缺失业务列、外键及唯一索引（不修改既有 `V3`）
  - **涉及路径**：`backend/app/src/main/resources/db/migration/V6__create_dispatch_and_reversal_tables.sql`, `backend/app/src/main/resources/db/migration/V7__extend_operation_log.sql`
  - **必读文档**：`docs/DATABASE.md`, `docs/openapi.yaml`
  - **验收标准**：空库完整执行 V1–V7 迁移零错误；数据库含全部 17 张表，`operation_log` 具备 `UQ(dedup_key)` 及 `run_id`/`station_id`/`task_id`/`plan_id`/`batch_id` 外键，既有 `AuthEndpointIT` 保持全绿。

- [x] T-08 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-06
  - **目标描述**：实现 `campus`、`simulation`、`inventory` 模块的 Persistence Entity 与 MyBatis Mapper，包含按站点编号升序 `FOR UPDATE` 行锁与乐观锁版本条件更新
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/campus/persistence/`, `backend/app/src/main/java/cn/campusbike/simulation/persistence/`, `backend/app/src/main/java/cn/campusbike/inventory/persistence/` 及对应 `PersistenceIT`
  - **必读文档**：`docs/DATABASE.md`, `docs/openapi.yaml`
  - **验收标准**：MySQL 8 集成测试验证 `station`/`station_policy`/`campus_event`/`event_target`/`simulation_run`/`station_inventory`/`dispatch_truck`/`inventory_movement` 的增查改、乐观锁冲突返回 0 行与 `UQ(active_slot)` 约束。

- [x] T-09 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-07
  - **目标描述**：实现 `dispatch` 模块的 Persistence Entity 与 MyBatis Mapper（任务池、方案、趟次、分配、执行批次、失败尝试、撤销补偿），覆盖原子认领条件更新与到期批次领取 SQL
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/dispatch/persistence/` 及对应 `DispatchPersistenceIT`
  - **必读文档**：`docs/DATABASE.md`, `docs/openapi.yaml`
  - **验收标准**：MySQL 8 集成测试验证 `UQ(active_truck_id)`、`UQ(active_task_id)`、`UQ(run_id, cycle_no)`、`UQ(trip_id, stage, stop_no)` 与任务池按 `(priority, deadline)` 排序检索。

- [x] T-10 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-07
  - **目标描述**：实现 `reporting` 只读查询 Mapper 与扩展后的 `operation_log` 审计/幂等 Mapper，支持单站 `RIDE` 曲线聚合、方案效果双端归因查询及多条件审计分页
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/reporting/persistence/`, `backend/app/src/main/java/cn/campusbike/http/OperationLogMapper.java` 及对应集成测试
  - **必读文档**：`docs/DATABASE.md`, `docs/openapi.yaml`
  - **验收标准**：集成测试验证 `rides` 聚合仅统计 `kind='RIDE'`、审计分页按左闭右开时间窗与 `id` 稳定排序、`operation_log.dedup_key` 唯一冲突可精确捕获。

- [x] T-11 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + Medium | 依赖: T-05, T-08, T-09, T-10
  - **目标描述**：执行阶段二异构 Code Review，逐项审查 Flyway V4–V7 迁移约束与索引、标准场景数据、`operation_log` 扩展兼容性及各 Mapper 的锁定顺序和条件更新语义
  - **涉及路径**：审查 `backend/app/src/main/resources/db/migration/V4*`–`V7*`, `scenarios/`, `*/persistence/`（只读审查并输出缺陷清单）
  - **必读文档**：`docs/DATABASE.md`, `docs/ACCEPTANCE.md`
  - **验收标准**：输出结构化审查报告；若存在字段类型、枚举 `CHECK`、索引最左前缀或死锁顺序缺陷，经修复并重跑全量数据层集成测试全绿后放行阶段三。

---

## 阶段三：核心业务引擎

- [x] T-12 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-05
  - **目标描述**：在独立纯 Java 模块 `backend/planner` 中实现有向校园路网、全源 Dijkstra 距离矩阵、同长字典序路径还原与不可达显式标记
  - **涉及路径**：`backend/planner/src/main/java/cn/campusbike/planner/graph/`, `backend/planner/src/test/java/cn/campusbike/planner/graph/ShortestPathTest.java`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/SCENARIO.md`
  - **验收标准**：`./mvnw -pl planner test` 全绿；覆盖 `PATH-01`（900m vs 300+400m 与单向不可达）、同长字典序稳定性与零 Spring/DB/时钟依赖校验；对应验收 `PATH-01`、`CI-01`。

- [x] T-13 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-12
  - **目标描述**：在 `backend/planner` 中实现目标求值、四级优先级排序、15 km/h 与 15 秒/辆装卸时间窗试算、多车多趟贪心选车（完成时间/总距离/本区优先/车号/来源站号）及同源同路合趟引擎
  - **涉及路径**：`backend/planner/src/main/java/cn/campusbike/planner/schedule/`, `backend/planner/src/test/java/cn/campusbike/planner/schedule/`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/ACCEPTANCE.md`
  - **验收标准**：纯 Java 单测覆盖 `PRE-02`、`PRE-03`、`PRE-08`、`SUR-02`、`SUR-03`、`QUE-02`、`QUE-04`、`QUE-06`、`PATH-02`、`PATH-03`（8 辆 600s 准时 / 9 辆 630s 拒排）、`PATH-04`、`SAFE-01` 及双次同快照输出完全一致。

- [x] T-14 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-08
  - **目标描述**：实现 `inventory` 核心库存守恒服务（`InventoryService`），作为 `INIT`/`RIDE`/`LOAD`/`UNLOAD` 唯一实物写入口，强制执行取送预留边界、禁止负库存/超容及每次提交后 `站内 + 车载 = 720` 守恒断言
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/inventory/domain/`, `backend/app/src/main/java/cn/campusbike/inventory/application/InventoryService.java` 及 `InventoryServiceIT.java`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/DATABASE.md`
  - **验收标准**：真实 MySQL 8 集成测试通过 `INV-01`、`INV-02`（720+0 → 712+8 → 720+0）、`INV-03`（拒绝挪用预留与负库存）、`INV-04`（唯一来源键去重），守恒异常时将时钟置 `FAULTED` 并返回 `5002`。

- [x] T-15 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-05, T-14
  - **目标描述**：实现 `simulation` 空库标准场景初始化、单实例仿真时钟协调器（按 `CLOCK→TRANSPORT→RETRY→RIDE→EVENT→DISPATCH→AUDIT` 顺序推进并定义阶段回调 SPI `SimulationPhaseHook`）、可复现骑行生成器（`InventorySource`）、倍速/暂停/单步 60 秒与进程重启断点恢复
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/simulation/domain/`, `backend/app/src/main/java/cn/campusbike/simulation/application/SimulationClockCoordinator.java`, `backend/app/src/main/java/cn/campusbike/simulation/application/SimulationPhaseHook.java`, `backend/app/src/main/java/cn/campusbike/simulation/application/ScenarioBootstrapService.java`, `backend/app/src/main/java/cn/campusbike/simulation/application/RideGeneratorService.java` 及 `SimulationClockIT.java`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/SCENARIO.md`
  - **验收标准**：真实 MySQL 8 集成测试通过 `SIM-01`–`SIM-07`（1x 与 60x 轨迹一致、单步后保持 `PAUSED`、无骑行分钟游标推进、中断重启不重放且不折算停机真实时长）。

- [x] T-16 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-09, T-14
  - **目标描述**：实现 `dispatch` 统一需求归并服务，覆盖作息事件提前 30 分钟激活、跨午夜实例与 `(eventInstanceId, demandRound)` 隔离、实时补车 20%/40%/10% 滞回与 10 分钟冷却、事件接管未发车实时需求及积压上报仅标记候选来源
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/dispatch/domain/`, `backend/app/src/main/java/cn/campusbike/dispatch/application/DemandIntakeService.java` 及 `DemandIntakeIT.java`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/DATABASE.md`
  - **验收标准**：单测与集成测试通过 `PRE-01`、`PRE-04`、`PRE-06`、`PRE-07`、`PRE-09`、`RT-01`–`RT-05`、`RT-07`、`SUR-01`、`NF-01`。

- [x] T-17 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-13, T-14, T-16
  - **目标描述**：在 `backend/app/pom.xml` 引入 `planner` 模块依赖（本仓库唯一改动 `app/pom.xml` 的任务），并实现 `dispatch` 事务外排程与短事务原子认领服务：读快照后调用 `planner`，在短事务内复核时钟、`mode_epoch`、每仿真分钟 120 辆周期限额与资源，原子锁定唯一活动车/活动任务并写入预留与方案
  - **涉及路径**：`backend/app/pom.xml`, `backend/app/src/main/java/cn/campusbike/dispatch/application/DispatchSchedulingService.java` 及 `DispatchClaimConcurrencyIT.java`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/DATABASE.md`
  - **验收标准**：多线程真实 MySQL 8 并发测试通过 `QUE-03`、`QUE-05`（双车争抢同任务仅一笔活动分配）、`EXE-01`（规划期无活动写事务）、`SAFE-01`、`SAFE-09`、`NF-02`。

- [x] T-18 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-15, T-17
  - **目标描述**：实现 `dispatch` 分阶段批次执行与恢复服务（`LOAD` 与每站 `UNLOAD` 分别短事务提交、方案状态机结算、真实时间退避重试与耗尽冻结故障车），并通过 `SimulationPhaseHook` 将事件/巡检/排程/运输/重试阶段装配接入时钟协调器
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/dispatch/application/BatchExecutionService.java`, `backend/app/src/main/java/cn/campusbike/dispatch/application/BatchRetryService.java`, `backend/app/src/main/java/cn/campusbike/dispatch/application/DispatchClockHook.java` 及 `BatchExecutionIT.java`
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/DATABASE.md`
  - **验收标准**：真实 MySQL 8 锁超时注入集成测试通过 `EXE-02`、`EXE-03`（仅重试第二站不重复扣来源）、`EXE-04`（0/1/2/3 耗尽后 `BLOCKED` 保留载货与预留）、`EXE-05`、`EXE-07`。

- [x] T-19 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + High | 依赖: T-15, T-18
  - **目标描述**：实现任务/方案撤销与关联原分配反向补偿服务（含合趟单任务撤销与并发防超额补偿），以及场景重建事务（校验 `transportVersion`、归档旧轮次只读、事务外生成新快照、短事务切换 `active_slot`）
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/dispatch/application/ReversalService.java`, `backend/app/src/main/java/cn/campusbike/simulation/application/RoundRebuildService.java` 及对应集成测试
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/DATABASE.md`
  - **验收标准**：集成测试通过 `SAFE-04`、`SAFE-05`（并发全额补偿防超额 `4002`）、`SAFE-07`、`SAFE-08`、`SIM-08`（未确认/旧版本拒绝、同键重放返回同 `roundId`、旧轮次只读且新轮次守恒 720）。

---

## 阶段四：常规业务接口

- [x] T-20 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-04, T-08, T-14
  - **目标描述**：实现站点、阈值策略与库存相关 REST 接口（`GET/PATCH /stations`、`GET/PATCH /stations/{id}/policy`、`GET /inventory`、`GET /stations/{id}/rides`）及严格容量/阈值联动校验
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/campus/api/StationController.java`, `backend/app/src/main/java/cn/campusbike/campus/application/StationConfigService.java`, `backend/app/src/main/java/cn/campusbike/inventory/api/InventoryController.java` 及接口集成测试
  - **必读文档**：`docs/openapi.yaml`, `docs/DATABASE.md`
  - **验收标准**：接口测试通过 OpenAPI 校验与 `CFG-01`（基础目标 23 拒返回 `400/1001`、24 成功、旧 `If-Match` 返回 `409/2001`）、`INV-05`（拒绝 `onHand` 字段）、`SIM-05`。

- [x] T-21 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-04, T-08
  - **目标描述**：实现校园作息事件与调度车队 REST 接口（`GET/POST/PATCH /events`、`GET/POST/PATCH /trucks`），包含 `weekdays` 位掩码↔数组转换、同站同日同截止启用冲突校验及仅空闲空载可改容/停用校验
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/campus/api/EventController.java`, `backend/app/src/main/java/cn/campusbike/campus/api/TruckController.java`, `backend/app/src/main/java/cn/campusbike/campus/application/EventConfigService.java`, `backend/app/src/main/java/cn/campusbike/campus/application/TruckConfigService.java` 及对应接口集成测试
  - **必读文档**：`docs/openapi.yaml`, `docs/DATABASE.md`
  - **验收标准**：接口测试通过 OpenAPI 校验与 `PRE-05`（冲突返回 `409/2004`、超容目标 `400/1001`）、`SAFE-01`（容量 31 拒绝）、禁止停用最后一辆可用车或非空闲车。

- [x] T-22 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-04, T-15, T-16, T-19
  - **目标描述**：实现实时上报、主动巡检、自动/手动总开关与仿真控制 REST 接口（`POST /reports`、`POST /inspections`、`GET/PATCH /dispatch-mode`、`GET/PATCH /simulation*`、`POST /simulation/start|pause|stop|step`、`GET/POST /simulation/rounds`）
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/dispatch/api/IntakeController.java`, `backend/app/src/main/java/cn/campusbike/dispatch/api/DispatchModeController.java`, `backend/app/src/main/java/cn/campusbike/simulation/api/SimulationController.java` 及接口集成测试
  - **必读文档**：`docs/openapi.yaml`, `docs/DATABASE.md`
  - **验收标准**：接口测试通过 OpenAPI 校验与 `RT-04`、`RT-06`、`SAFE-02`、`SAFE-03`、`SIM-01`、`SIM-03`、`SIM-04`、`SIM-08`、`AUTH-03`。

- [x] T-23 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-04, T-16, T-18, T-19
  - **目标描述**：实现统一任务池、方案执行进度、预调度补跑、失败批次重试与撤销追踪 REST 接口（`GET/POST /tasks`、`POST /tasks/{id}/cancel`、`GET /plans*`、`POST /plans/pre-dispatch`、`POST /plans/{id}/revoke`、`GET/POST /batches*`、`GET /reversals/{requestKey}`）
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/dispatch/api/TaskController.java`, `backend/app/src/main/java/cn/campusbike/dispatch/api/PlanController.java`, `backend/app/src/main/java/cn/campusbike/dispatch/api/BatchController.java`, `backend/app/src/main/java/cn/campusbike/dispatch/api/ReversalController.java` 及接口集成测试
  - **必读文档**：`docs/openapi.yaml`, `docs/DATABASE.md`
  - **验收标准**：接口测试通过 OpenAPI 校验与 `QUE-01`、`AUTH-04`、`EXE-02`、`EXE-04`、`SAFE-05`，明确区分 `200`/`201`/`202` 状态码与 `Idempotency-Key` 幂等行为。

- [x] T-24 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-04, T-10, T-12, T-18
  - **目标描述**：实现首页一致快照聚合、离线地图、趟次路线回放、方案四项效果归因与脱敏审计/操作追踪只读接口（`GET /dashboard`、`GET /map`、`GET /trips/{id}/route`、`GET /plans/{id}/effects`、`GET /audit-logs`、`GET /operations/{requestId}`）
  - **涉及路径**：`backend/app/src/main/java/cn/campusbike/reporting/api/DashboardController.java`, `backend/app/src/main/java/cn/campusbike/reporting/api/MapController.java`, `backend/app/src/main/java/cn/campusbike/reporting/api/ReportingController.java`, `backend/app/src/main/java/cn/campusbike/reporting/application/` 及接口集成测试
  - **必读文档**：`docs/openapi.yaml`, `docs/ARCHITECTURE.md`
  - **验收标准**：接口测试通过 OpenAPI 校验与 `MET-01`（基线/终态缺口、仅本方案归因变化、`RIDE` 净变化、完成率、去重里程）、`SAFE-06`（脱敏审计不泄露密码/Cookie/CSRF）、`UI-01`（地图边长之和等于路线总长）。

- [x] T-25 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + Medium | 依赖: T-20, T-21, T-22, T-23, T-24
  - **目标描述**：执行阶段四异构 Code Review，逐接口核对 Controller 分层边界（禁止直连 Repository 或返回 Entity）、`openapi.yaml` 一致性、CSRF/鉴权、版本与幂等防重及业务红线
  - **涉及路径**：审查 `backend/app/src/main/java/cn/campusbike/*/api/` 与接口测试（只读审查并输出缺陷清单）
  - **必读文档**：`docs/ACCEPTANCE.md`, `docs/openapi.yaml`
  - **验收标准**：输出审查报告；全部确认缺陷修复后，`./mvnw -B clean verify` 在真实 MySQL 8 上零失败通过。

---

## 阶段五：前端页面与交互

- [x] T-26 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-03
  - **目标描述**：扩展前端 `web/src/api/` 全量类型化客户端（支持 `If-Match`、`Idempotency-Key`、轮次/请求序号过期丢弃、写请求超 5 秒提示先查 `/operations/{requestId}`）与 `DESIGN.md` 视觉 Token，并在 `AdminLayout.vue`/`CampusBikeApp.vue` 一次性挂载顶栏插槽与三大业务页占位路由（下游 `T-27`–`T-32` 严禁再改根壳文件）
  - **涉及路径**：`web/src/api/`, `web/src/styles/tokens.css`, `web/src/AdminLayout.vue`, `web/src/CampusBikeApp.vue`, `web/src/components/SimulationBar.vue`（空占位）, `web/src/views/DispatchDashboardView.vue`（空占位）, `web/src/views/StationManagementView.vue`（空占位）, `web/src/views/DispatchRecordsView.vue`（空占位）及对应 Vitest 单测
  - **必读文档**：`docs/DESIGN.md`, `docs/openapi.yaml`
  - **验收标准**：`npm run lint`、`npm run typecheck`、`npm run test:unit` 通过；单测验证旧轮次/乱序响应被丢弃、401 自动退回登录页、严格遵循黑白主次按钮与等宽数字排版规范。

- [x] T-27 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-26
  - **目标描述**：实现顶部常驻运行状态栏（轮次、仿真时刻、状态、倍速、自动/手动模式）、仿真控制条（启动/暂停/恢复/停止/仅 PAUSED 可单步/倍速切换）与场景重建确认弹窗（展示在途与故障载货摘要）
  - **涉及路径**：`web/src/components/SimulationBar.vue`, `web/src/components/RebuildRoundDialog.vue` 及对应 Vitest 单测
  - **必读文档**：`docs/DESIGN.md`, `docs/openapi.yaml`
  - **验收标准**：Vitest 单测覆盖 `PAUSED` 以外禁用单步且聚焦可见禁用原因、手动模式显示在途继续提示、重建弹窗未勾选确认禁止提交、关闭弹窗焦点回归入口按钮。

- [x] T-28 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-26
  - **目标描述**：实现离线 SVG 校园地图与车辆插值动画组件（2440×760 米等比投影北向上、三苑分区、主干 4px/支路 2px、24 站状态色彩+形状非颜色提示、空驶虚线/载货 4px 实线箭头、合趟卸车序号与车辆位置插值）
  - **涉及路径**：`web/src/components/CampusMapSvg.vue`, `web/src/utils/mapProjection.ts`, `web/src/utils/truckInterpolation.ts` 及对应 Vitest 单测
  - **必读文档**：`docs/DESIGN.md`, `docs/SCENARIO.md`
  - **验收标准**：无任何远程地图/字体/图标外链；Vitest 单测验证坐标等比缩放与 y 轴翻转、暂停冻结插值、减少动态效果按节点跳变、站点直径≥22px 且点击热区≥40px。

- [x] T-29 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-27, T-28
  - **目标描述**：实现调度首页视图（站内/在途/合计/总缺口 KPI、统一任务池独立滚动列表、选中任务联动地图高亮趟次路线、站点侧栏详情、上报/主动巡检/主动发起与撤销操作入口）
  - **涉及路径**：`web/src/views/DispatchDashboardView.vue`, `web/src/components/TaskPoolPanel.vue`, `web/src/components/StationDrawer.vue` 及对应 Vitest 单测
  - **必读文档**：`docs/DESIGN.md`, `docs/openapi.yaml`
  - **验收标准**：1366×768 与 1920×1080 下地图区分别满足最小宽高且导航不被遮挡；任务池展示来源/截止/需求/在途/已送达/可认领/车辆；无直接修改库存或逐单确认按钮；单测与构建通过。

- [x] T-30 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-26
  - **目标描述**：安装本地打包的 `echarts` 依赖（本阶段唯一改动 `web/package.json` 的任务）并实现 `/stations` 站点管理主视图，支持按站名/苑区筛选、只读库存展示、编辑站名/容量/基础目标/阈值与冷却、查看当天模拟借还曲线（仅 `RIDE`），并预留 `EventsAndTrucksSection.vue` 挂载位
  - **涉及路径**：`web/package.json`, `web/package-lock.json`, `web/src/views/StationManagementView.vue`, `web/src/components/StationRidesChart.vue`, `web/src/components/EventsAndTrucksSection.vue`（空占位）及对应 Vitest 单测
  - **必读文档**：`docs/DESIGN.md`, `docs/openapi.yaml`
  - **验收标准**：`npm run build` 将 ECharts 本地打包离线可用；非法容量/阈值即时展示后端 `400/1001` 与字段提示；库存栏位严格只读；Vitest 单测通过。

- [x] T-31 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-30
  - **目标描述**：实现 `/stations` 页内的作息事件与调度车队配置区块，支持事件列表检索、新增/编辑/启停作息事件（含方向 `SUPPLY`/`DEMAND`、依据说明、绝对/相对目标有效值实时预览与冲突错误反馈）及调度车增改与启停
  - **涉及路径**：`web/src/components/EventsAndTrucksSection.vue`, `web/src/components/EventEditorModal.vue`, `web/src/components/TruckFleetPanel.vue` 及对应 Vitest 单测
  - **必读文档**：`docs/DESIGN.md`, `docs/openapi.yaml`
  - **验收标准**：Vitest 单测覆盖相对目标 `DELTA` 预览计算、`weekdays` 1–7 选择转换、冲突 `409/2004` 提示及非空闲车辆禁用停用/改容。

- [x] T-32 | 负责人: [Claude] | 建议配置: deepseek-v4-flash + 关闭/低思考 | 依赖: T-26, T-28
  - **目标描述**：实现调度记录、四项效果归因对比与历史轮次回放页，支持按日期/来源/状态筛选、方案→任务→趟次→批次逐级展开、失败重试/撤销补偿操作、基线与终态效果并列展示及历史轮次播放/步进回放
  - **涉及路径**：`web/src/views/DispatchRecordsView.vue`, `web/src/components/PlanEffectsPanel.vue`, `web/src/components/RoundReplayBar.vue` 及对应 Vitest 单测
  - **必读文档**：`docs/DESIGN.md`, `docs/openapi.yaml`
  - **验收标准**：明确区分受理状态与送达状态；失败批次展示 `retryCount`/3 额度与冻结载货；退出历史回放时强制刷新当前轮次且不混用不同轮次响应；Vitest 与 `npm run build` 通过。

- [x] T-33 | 负责人: [Codex] | 建议配置: GPT-6.2 Sol + Medium | 依赖: T-27, T-28, T-29, T-30, T-31, T-32
  - **目标描述**：执行阶段五异构 Code Review，对照 `DESIGN.md` 与 `ACCEPTANCE.md` 审查全部前端视图与组件的状态一致性、断网离线资源完整性、无障碍焦点/非颜色提示及权限红线
  - **涉及路径**：审查 `web/src/` 与 `web/package.json`（只读审查并输出缺陷清单）
  - **必读文档**：`docs/DESIGN.md`, `docs/ACCEPTANCE.md`
  - **验收标准**：输出审查报告；全部确认缺陷修复后，`npm run lint`、`npm run typecheck`、`npm run test:unit`、`npm run build` 零错误通过。

---

## 阶段六：联调测试、验收与交付

- [x] T-34 | 负责人: [dsh] | 建议配置: DeepSeek V4.1 Flash + 默认/低思考 | 依赖: T-15, T-25
  - **目标描述**：编写标准场景 6 个时段固定方向对照测试（早课/开馆/下课/午饭/晚饭/闭馆基准组与对照组断言）及后端全量 OpenAPI 契约与端到端异常回归集成测试
  - **涉及路径**：`backend/app/src/test/java/cn/campusbike/scenario/ScenarioDirectionIT.java`, `backend/app/src/test/java/cn/campusbike/acceptance/FullAcceptanceIT.java`
  - **必读文档**：`docs/SCENARIO.md`, `docs/ACCEPTANCE.md`
  - **验收标准**：真实独立 MySQL 8 下 `./mvnw -B clean verify` 全绿；早课基准组全校 90 次请求缺 15 次、对照组缺 0 次，其余 5 个时段流向与守恒断言全部匹配 `SCENARIO.md` 第 5 节。

- [x] T-35 | 负责人: [dsh] | 建议配置: DeepSeek V4.1 Flash + 默认/低思考 | 依赖: T-25, T-33
  - **目标描述**：编写并执行 Playwright 浏览器端到端验收套件（连接打包后真实服务与独立 MySQL 8），覆盖登录退出、07:30 预调度自动派车、实时上报补车、模式切换撤销、失败追踪、场景重建及 1366×768 与 1920×1080 双分辨率回归
  - **涉及路径**：`web/playwright.config.ts`, `web/tests/dashboard-dispatch.spec.ts`, `web/tests/stations-events.spec.ts`, `web/tests/records-replay.spec.ts`, `web/tests/viewport-offline.spec.ts`
  - **必读文档**：`docs/ACCEPTANCE.md`, `docs/DESIGN.md`
  - **验收标准**：`npm run test:e2e` 在真实后端与独立 MySQL 8 上全部通过无跳过用例；验证无外网请求失败、`UI-01` 地图与记录一致、`CI-02` 报告完整输出。

- [ ] T-36 | 负责人: [Antigravity] | 建议配置: Gemini 4 Neon + Medium（或 Orchestrator 模式） | 依赖: T-34, T-35
  - **目标描述**：执行最终前后端联调、单包 `campus-bike.jar` 离线启动验证、3 分钟断网演示全流程彩排、连续 10 次页面/模式切换响应实测，并逐项核验 `ACCEPTANCE.md` 全部 62+ 条用例签收
  - **涉及路径**：验收记录与证据归档至 `.work/acceptance-report.md`（不提交密钥与日志敏感信息），联调修复按需定位具体缺陷任务
  - **必读文档**：`docs/ACCEPTANCE.md`, `docs/PRD.md`
  - **验收标准**：断网启动 10 分钟内可登录、3 分钟内完成 PRD 演示主流程；连续 10 次首页/详情 <2 秒、模式切换 <3 秒；全校 720 辆全程守恒；对应验收 `NF-03`、`NF-04`、`NF-05`。

- [ ] T-37 | 负责人: [dsh] | 建议配置: DeepSeek V4 Pro + 开启深度思考 | 依赖: T-36
  - **目标描述**：收尾整理最终系统架构说明、全量 API 接口清单、核对并更新 `README.md` 实际交付构建/启动/验收命令，撰写完整的课程设计报告 Markdown 终稿
  - **涉及路径**：`README.md`, `docs/REPORT.md`（或指定课设报告路径）
  - **必读文档**：`docs/ARCHITECTURE.md`, `docs/openapi.yaml`
  - **验收标准**：所有文档内链接、命令、接口路径、枚举和验收证据均与最终代码实测一致；无未运行命令充当实测结果；经人工审核通过后完成交付。
