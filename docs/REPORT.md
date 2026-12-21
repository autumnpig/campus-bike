# 校骑潮汐｜课程设计报告（终稿）

| 项目 | 内容 |
|---|---|
| 系统名称 | 校骑潮汐 · 校园共享单车调度系统 |
| 报告版本 | 1.0（课程设计终稿） |
| 完成日期 | 2026-12-21 |
| 验收基线 | `main` 提交 `e50b75b047470645e53eae630bf940a8c1fbff62` |
| 交付物 | 单包可执行 JAR `backend/app/target/campus-bike.jar`、Vue 3 离线前端、Flyway 迁移与本文档 |
| 契约真相源 | [openapi.yaml](openapi.yaml)，共 49 个 HTTP 操作 |
| 配套文档 | [PRD](PRD.md)、[ARCHITECTURE](ARCHITECTURE.md)、[DATABASE](DATABASE.md)、[SCENARIO](SCENARIO.md)、[DESIGN](DESIGN.md)、[ACCEPTANCE](ACCEPTANCE.md)、[API](API.md) |

本报告面向课程设计答辩、代码归档与后续维护。所有命令、接口路径、枚举值、表名、测试数量和性能数字均取自当前仓库代码、数据库迁移、场景资源与 T-36 最终验收记录（主工作区 `.work/acceptance-report.md`）；未执行的命令不标注为已通过。

## 1. 项目概述与问题定义

### 1.1 业务背景

校园共享单车在上下课、就餐、图书馆开闭馆前后呈现明显的潮汐流向：早课时宿舍区集中借出、教学区集中归还；午间流向食堂；闭馆后集中回流宿舍。仅靠人工观察难以及时回答三个问题：

1. 哪些站点在什么截止时刻前必须补到多少辆；
2. 现有 3 辆调度车能否在时间窗内完成搬运，哪些需求可以顺路合趟；
3. 运力不足时还剩多少缺口，失败后如何在不重复搬运的前提下恢复。

校骑潮汐把作息预调度、实时阈值补车、管理员上报和积压候选统一到一个任务池，由确定性算法规划多车多趟路线，再由分阶段事务执行装卸，并保留可追溯的审计与补偿记录。场景参考南京信息工程大学浦口校区主要道路的衔接关系做简化建模，坐标、支路和距离均为课程演示假设，不具测绘精度。

### 1.2 系统边界

| 边界 | 本系统采用的定义 | 落地方式 |
|---|---|---|
| 用户 | 仅一个预设管理员兼调度员账号 `admin` | `admin_account` 唯一约束与 `ADMIN` 角色；无注册入口 |
| 客户端 | 仅本机管理端三页 + 登录页 | Spring Boot 同源提供 Vue 静态资源 |
| 学生端 | 不提供 | 学生出行由模拟生成器产生 |
| 借还方式 | 不提供扫码借还 | 骑行以站点间数量转移记账 |
| 库存维护 | 不提供盘点、手工改库存 | 只有生成器与调度执行可经库存服务写实物 |
| 车辆标识 | 不建立逐车编号档案 | 按站点和调度车聚合数量 |
| 审批 | 无逐单确认、多级审批 | 自动模式直接派车；手动模式仅管理员主动发起 |
| 区域 | 允许跨区，同完成时间与里程优先本区 | `sameArea` 候选排序与跨区可行性试算 |
| 积压 | 只作为已有缺口的候选来源 | `SURPLUS_REPORT` 不创建独立清运任务 |
| 真实定位与地图 | 不使用第三方地图、GPS 或 CDN | 本地 2440×760 m 路网与 SVG 等比投影 |

以上边界对应已确认规则 [DATABASE A1–A5](DATABASE.md#1-文档信息与已确认约束)：管理员可手动发起但不可逐单确认或直接改库存；积压不单独清运；不追踪单车编号；允许跨区但同等条件优先本区；自动与人工共享首次失败后的 3 次重试额度。

### 1.3 核心守恒不变量与计量口径

系统在每一次库存事务提交后都必须满足：

```text
站内合计 atStation + 调度车载货合计 inTransit = 720
```

其中：

- `atStation = Σ station_inventory.on_hand`；
- `inTransit = Σ dispatch_truck.cargo`；
- 预留 `reserved_out`、`reserved_in` 是承诺量，不是实物，不计入 720；
- `RIDE` 同时扣减起点、增加终点，总量不变；
- `LOAD` 从站点扣减并增加车辆载货，总量不变；
- `UNLOAD` 从车辆载货扣减并增加站点，总量不变；
- `INIT` 只用于新一轮初始化，按场景快照建立 720 辆。

由此派生三个约束：

1. **不得负库存**：`reserved_out ≤ on_hand`，装车量不得超过站内实物与已预留取车量；
2. **不得超容量**：卸车量受车辆当前载货量 `cargo`、目的站已预留送车量 `reserved_in` 与实际剩余车位 `capacity − on_hand` 共同限制；而 `capacity − on_hand − reserved_in` 用于计算可新增的送车预留上限；
3. **不得超额预留**：同一任务、同一车辆、同一批次只允许一次活动承诺，预留不得重复计数。

净缺口与可供量按以下口径计算，均取非负：

```text
净缺口 = max(0, 有效目标 − (on_hand − reserved_out + reserved_in))
可供量 = max(0, on_hand − reserved_out − 有效目标)
可新增送车预留空位 = max(0, capacity − on_hand − reserved_in)
```

`InventoryService` 是唯一实物库存写入入口，输入动作为 `INIT`、`RIDE`、`LOAD`、`UNLOAD` 四类；每笔流水以 `inventory_movement.movement_key` 在轮次内唯一。库存服务在同一事务内更新站点实物、车辆载货、预留、流水、任务进度和批次状态，并在提交前执行守恒校验；若校验失败，则阻止并回滚本次库存事务，在独立事务中将仿真置为 `FAULTED` 并返回 `5002`。

### 1.4 标准场景 `nuist-pukou-v1`

| 项目 | 取值 |
|---|---|
| 场景版本 | `nuist-pukou-v1` |
| 随机种子 | `20261219` |
| 时区 | `Asia/Shanghai` |
| 场景范围 | 2440 × 760 m，x 向东、y 向北 |
| 区域 | 西苑 `WEST`、中苑 `CENTRAL`、东苑 `EAST` 三苑 |
| 站点 | 24 站，每站容量 60，合计 1,440 个车位 |
| 初始单车 | 720 辆（每苑 240 辆；`k1=44`、`k2=16`、其余 30） |
| 路网 | 15 个路口、24 个站点节点、24 个建筑节点、3 个车库节点；140 条有向边 |
| 骑行时段 | 6 个固定方向时段，工作日每苑每分钟 1 次请求 |
| 作息事件 | 6 个（E1 上课、E2 开馆、E3 下课、E4 午饭结束、E5 晚饭、E6 闭馆） |
| 调度车 | 3 辆：T01 / WEST、T02 / CENTRAL、T03 / EAST，容量 20，初始空载 |
| 默认起点 | 2026-12-21（周一）07:29:00 |
| 初始状态 | `PAUSED`、`AUTO`、1 倍速 |

重建轮次时从当日 00:00 的固定向量回放起点之前的骑行，生成新一轮 `INIT` 快照；旧轮次只读，不继承调度、预留、告警或用户配置，也不参与新轮次的随机计算。相同版本、种子与起点产生相同的初始快照。

## 2. 系统总体架构与模块划分

### 2.1 模块化单体与交付形态

系统采用**模块化单体**：`backend/planner` 是独立的纯 Java JPMS 模块，只依赖 JDK；`backend/app` 是唯一运行进程，使用 Spring Boot 3.5.16、MyBatis、Flyway 与 Spring Security Session；`web` 使用 Vue 3、TypeScript、Vite，ECharts 与 SVG 资源随包本地交付。开发时前后端分离，交付时先由 Vite 生成 `web/dist`，再由 Maven 作为静态资源打入可执行 JAR，运行时只依赖本机 MySQL 8。

| 层次 | 选型与版本 | 职责 |
|---|---|---|
| 后端运行时 | Java 21；Spring Boot 3.5.16 | 单进程、同源会话、REST 与定时协调 |
| 持久化 | MySQL 8 InnoDB、MyBatis 3.0.5、Flyway | 显式条件更新、行锁、版本化迁移 |
| 安全 | Spring Security Session、HttpOnly Cookie、CSRF | 单管理员登录、退出即撤销会话 |
| 算法 | 纯 Java `planner`（JPMS） | Dijkstra 距离矩阵、优先级、多趟贪心、时间窗与合趟 |
| 前端 | Vue 3.5.48、TypeScript 5.9.3、Vite 8.4.4 | 三页管理界面、离线 SVG 地图 |
| 图表 | ECharts 6.1.0（`SVGRenderer`） | 本地打包的借还曲线，无 CDN |
| 测试 | JUnit 5、Spring Boot Test、Vitest 5.1.2、Playwright 1.66.1 | 算法、真实 MySQL、前端状态与浏览器主流程 |

### 2.2 系统架构图

```mermaid
flowchart TD
    Admin["管理员（唯一 ADMIN 账号）"] --> Browser["本机浏览器"]
    Browser -->|"同源 HTTP /api/v1"| Controller["REST Controller 与 DTO"]
    Controller --> Service["应用服务层（权限、用例与事务编排）"]
    Service --> Domain["领域规则（目标求值、缺口与滞回、预留校验）"]
    Service --> Planner["planner 纯 Java 模块（JPMS，无 Spring、数据库与系统时钟）"]
    Service --> Inventory["InventoryService（唯一实物库存写入入口）"]
    Service --> Mapper["MyBatis Mapper 与 Repository"]
    Mapper --> DB["MySQL 8 InnoDB（17 张表）"]
    Inventory --> Mapper
    Clock["仿真时钟协调器（每仿真分钟有序阶段）"] --> Service
    Clock --> Generator["骑行生成器（种子 20261219）"]
    Generator --> Inventory
    Service --> Reporting["Reporting 只读查询服务"]
    Reporting --> Mapper
    Scenario["本地场景 nuist-pukou-v1.json（2440×760 m）"] --> Clock
    Planner --> Matrix["进程内只读距离矩阵（Dijkstra）"]
    Static["内嵌静态资源 web/dist（Vue 3 与本地 ECharts）"] --> Browser
```

架构要点：

- Controller 只做 HTTP、格式校验与 DTO 转换，不直接访问数据库；
- 应用服务在同一进程内编排身份、校园配置、仿真、库存、调度与查询模块；
- 定时器与 HTTP 请求调用相同的应用服务，不另设特权通道；
- `planner` 通过 POJO 接收显式仿真时刻、只读快照与车队状态，返回不可变计划；
- 浏览器只读取和发起受控动作，不能直接提交库存变化。

### 2.3 事务外排程与分批装卸执行时序

```mermaid
sequenceDiagram
    autonumber
    participant C as 仿真时钟协调器
    participant S as 调度应用服务
    participant P as planner 纯 Java 模块
    participant I as InventoryService
    participant DB as MySQL 8
    C->>S: DISPATCH 阶段调用 scheduleCycle
    S->>DB: 只读可重复读事务读取一致快照
    DB-->>S: 站点库存、目标、车辆、可用任务
    S->>P: 事务外计算路线、优先级与多趟合趟
    P-->>S: 可认领趟次清单与失败原因
    S->>DB: 短事务认领（锁运行记录，校验版本、modeEpoch 与 120 辆额度）
    alt 认领成功
        DB-->>S: 同一事务写入方案、趟次、分配、PENDING 批次与预留
        S-->>C: 返回 planId 与认领量
    else 版本、模式或资源冲突
        DB-->>S: 条件更新未命中或唯一约束冲突
        Note over S: 回滚本次事务，重新读取快照后重算，最多尝试 3 次
    end
    C->>S: TRANSPORT 阶段执行到期批次
    S->>DB: 极短事务领取到期 LOAD 或 UNLOAD 批次
    S->>I: 提交装车或单站卸车
    I->>DB: 同事务更新站内、车载、预留、流水、分配、任务与方案
    I->>DB: 提交前校验站内加在途等于 720
    alt 守恒校验通过
        DB-->>I: 提交本次库存事务
        I-->>S: 返回批次 SUCCESS
    else 守恒校验失败
        DB-->>I: 回滚本次库存事务
        I->>DB: 独立事务将轮次置为 FAULTED
        I-->>S: 抛出 5002 守恒异常
    end
    alt 暂时性失败（如锁等待超时）
        S->>DB: 批次转 RETRY_WAIT，记录 batch_failure 与真实时间退避
    else 重试耗尽
        S->>DB: 车辆与趟次转 BLOCKED，保留载货和预留
    end
```

事务边界刻意拆成三段：

1. **读取快照**：只读可重复读事务读取时钟、模式、站点、库存、预留、任务与车辆，结束读事务后再计算；
2. **认领与建方案**：一个短事务锁运行记录，按固定顺序锁车辆、任务和站点，复核版本、授权、模式、周期额度与资源；仅实际认领的趟次构成方案，未认领量留在任务池；
3. **装车与逐站卸车**：装车一个事务，每个卸车站一个事务；运输等待期间不持有数据库事务，失败只回滚当前未提交批次。

### 2.4 分层职责边界

| 层 | 允许做什么 | 依赖限制 |
|---|---|---|
| Controller / DTO | 解析请求、校验格式、转换单位、输出统一响应 | 只调用 Service，禁止访问 Repository，禁止返回 Entity |
| Service | 获取身份与快照、调用业务规则、划定事务、编排跨模块流程 | 依赖 Domain、Repository 契约与 `planner`，不允许长事务等待 |
| Domain | 目标求值、缺口与滞回、优先级、库存与状态迁移规则 | 不访问 HTTP、系统时钟和数据库 |
| Repository / Entity | 批量查询、条件更新、行锁、持久化映射 | Entity 留在持久化层，不直接返回页面 |
| `planner` | 最短路、候选趟次、时间窗、合趟与排序 | 只依赖 JDK；禁止 Spring、数据库、网络、系统时钟与 `app` |

`planner` 的模块边界由 `module-info.java` 与 Maven Enforcer 共同约束：`exports cn.campusbike.planner.graph` 与 `exports cn.campusbike.planner.schedule`，并禁止任何 compile/runtime/provided/system 依赖，测试仅允许 JUnit 5。

### 2.5 模块化单体功能模块

| 模块 | 核心职责 | 关键实现 |
|---|---|---|
| `identity` | 预设账号、登录、退出、权限与登录限流 | `IdentityService`、`PresetAdminService`、`IdentitySecurity`、`LoginRateLimit` |
| `campus` | 站点、策略、作息事件、路网场景与车队配置 | `StationConfigService`、`EventConfigService`、`TruckConfigService`、`ScenarioCatalog` |
| `simulation` | 仿真时钟、倍速、单步、轮次重建、可复现骑行 | `SimulationClockCoordinator`、`RideGeneratorService`、`RoundRebuildService`、`ScenarioBootstrapService` |
| `inventory` | 唯一库存写入口、预留、流水与守恒校验 | `InventoryService`、`InventoryInvariantValidator` |
| `dispatch` | 需求归并、任务池、排程、认领、执行、重试、撤销与补偿 | `DemandIntakeService`、`DispatchSchedulingService`、`BatchExecutionService`、`BatchRetryService`、`ReversalService` |
| `reporting` | 首页聚合、地图、路线、效果归因与审计只读查询 | `DashboardQueryService`、`MapQueryService`、`TripRouteService`、`PlanEffectsService` |
| `planner` | 纯算法库 | `ShortestPathSolver`、`TaskPrioritizer`、`TargetEvaluator`、`TravelTimeCalculator`、`DispatchPlanner` |

根包统一为 `cn.campusbike`，按功能分包；Controller、application、domain、persistence 的职责与上表一致。

### 2.6 双时间体系

| 类别 | 时间基准 | 主要范围 | 存储与展示 | 暂停时行为 |
|---|---|---|---|---|
| 业务时间 | 仿真秒 | 仿真时刻 `sim_at`、骑行、装车/卸车、到达、截止 `deadline`、冷却、告警周期、轮次进度 | UTC 存储；`Asia/Shanghai` 展示 | 冻结，不推进 |
| 技术时间 | 真实秒 | HTTP 超时、登录限流、会话、日志、批次重试退避、审计 `created_at` | UTC 真实时间 | 退避继续计时，恢复后立即处理到期项 |

仿真时钟按固定阶段推进：`CLOCK → TRANSPORT → RETRY → RIDE → EVENT → DISPATCH → AUDIT → READY`。骑行、事件巡检、上报归并与新认领只在分钟边界发生；单步只允许在 `PAUSED` 下推进 60 个仿真秒，结束后仍为 `PAUSED`。真实时间只用于服务超时、日志、会话与技术重试，不用于业务截止判断。

## 3. 数据模型与并发不变量设计

### 3.1 Flyway V1–V7 迁移

| 版本 | 内容 |
|---|---|
| `V1` | `ALTER DATABASE` 设置 `utf8mb4` 与 `utf8mb4_0900_ai_ci` |
| `V2` | 创建 `admin_account` |
| `V3` | 创建 `operation_log` 基础审计表 |
| `V4` | 创建 `station`、`station_policy`、`campus_event`、`event_target` |
| `V5` | 创建 `simulation_run`、`station_inventory`、`dispatch_truck`、`inventory_movement` |
| `V6` | 创建 `dispatch_task`、`dispatch_plan`、`dispatch_trip`、`trip_allocation`、`execution_batch`、`batch_failure`、`reversal`，并补充批次外键 |
| `V7` | 扩展 `operation_log`：轮次、去重键、摘要、来源、原因与资源关联 |

### 3.2 17 张核心业务表

| 序号 | 表名 | 所属模块 | 核心约束与唯一索引 |
|---:|---|---|---|
| 1 | `admin_account` | identity | `UQ(username)`；`username` 固定 `admin`，`role` 固定 `ADMIN`，`enabled` 仅 0/1 |
| 2 | `operation_log` | http / 审计 | `UQ(dedup_key)`；`request_id` 关联请求，`payload_hash` 为 64 个十六进制字符的 SHA-256 摘要；索引 `(request_id,id)`、`(plan_id,created_at)`、`(run_id,station_id,reason,sim_at)`、`(admin_id,created_at)`、`(created_at,id)` |
| 3 | `station` | campus | `UQ(code)`、`UQ(node_code)`、`IX(area,name)`；`capacity > 0` |
| 4 | `station_policy` | campus | `UQ(station_id)`；`0 < urgent_pct < trigger_pct < clear_pct ≤ 100`，`cooldown_minutes > 0`；基础目标不超过容量由应用校验 |
| 5 | `campus_event` | campus | `IX(enabled,local_time)`；`kind` 限 5 种枚举，`weekdays` 1–127，`enabled` 仅 0/1 |
| 6 | `event_target` | campus | `UQ(event_id,station_id)`、`IX(station_id,event_id)`；`target_mode` 为 `ABSOLUTE/DELTA`，`direction` 为 `SUPPLY/DEMAND`，`rationale` 非空 |
| 7 | `simulation_run` | simulation | `UQ(active_slot)` 保证唯一活动轮次；`clock`、`mode`、`phase` 枚举；`speed > 0`，`tick_seconds = 60`；`IX(created_at)` |
| 8 | `station_inventory` | inventory | `UQ(run_id,station_id)`、`IX(station_id)`；`reserved_out ≤ on_hand`，`alert_open` 仅 0/1 |
| 9 | `dispatch_truck` | inventory | `UQ(run_id,code)`、`IX(run_id,enabled,state,available_at)`；`capacity` 1–30，`cargo ≤ capacity`，状态 6 种枚举 |
| 10 | `dispatch_task` | dispatch | `UQ(run_id,demand_key)`、`UQ(run_id,station_id,event_instance_id,demand_round)`；`priority` 1–4，`delivered + claimed_pending ≤ quantity`；预调度必须有事件实例与截止，补偿必须有取车站 |
| 11 | `dispatch_plan` | dispatch | `UQ(run_id,execution_key)`、`UQ(run_id,cycle_no)`、`IX(run_id,state,created_at)`；`claimed` 1–120，`delivered ≤ claimed` |
| 12 | `dispatch_trip` | dispatch | `UQ(plan_id,trip_no)`、`UQ(active_truck_id)`、`IX(truck_id,depart_at)`；`quantity` 1–30，`traveled_m ≤ distance_m`；活动车号仅在 `RESERVED/DEPARTED/BLOCKED` 非空 |
| 13 | `trip_allocation` | dispatch | `UQ(trip_id,task_id)`、`UQ(active_task_id)`、`IX(task_id,trip_id)`、`IX(trip_id,stop_no)`；`delivered ≤ quantity`，活动任务号必须等于原任务 |
| 14 | `execution_batch` | dispatch | `UQ(trip_id,stage,stop_no)`、`IX(state,due_at)`、`IX(state,retry_at)`；装车 `stop_no=0`，卸车 `stop_no≥1`；`retry_count` 0–3 |
| 15 | `batch_failure` | dispatch | `UQ(batch_id,attempt_no)`、`IX(created_at)`；`attempt_no` 0–3，`error_code` 非零，`retryable` 仅 0/1 |
| 16 | `inventory_movement` | inventory | `UQ(run_id,movement_key)`、`UQ(batch_id)`、`IX(run_id,from_station_id,sim_at)`、`IX(run_id,to_station_id,sim_at)`、`IX(run_id,cursor_no)`；四类动作的参与方由 CHECK 约束固定 |
| 17 | `reversal` | dispatch | `UQ(run_id,request_key,line_no)`、`UQ(compensation_task_id)`、`IX(allocation_id,state)`、`IX(plan_id,created_at)`、`IX(task_id,created_at)`；`compensated ≤ quantity`，方案与任务二选一 |

`operation_log` 的 `detail` 为 JSON，保存脱敏参数、变更、响应引用与身份类别；审计不记录密码、Cookie、CSRF 值或完整请求体。

### 3.3 库存守恒、预留与只追加流水

1. **初始化**：`ScenarioBootstrapService` 按场景生成 24 站快照，调用 `initializeRoundInventory`，校验每站非负、合计 720，并写入 `INIT` 流水。
2. **骑行**：生成器按轮次、输入序号与站点生成唯一 `movement_key`，`RIDE` 同事务扣减起点、增加终点；无车或无空位时记未满足，不重抽。
3. **调度装车**：`LOAD` 扣减来源站 `on_hand`、增加车辆 `cargo`，消耗取车预留；写唯一流水。
4. **调度卸车**：`UNLOAD` 扣减车辆 `cargo`、增加目的站 `on_hand`，消耗送车预留；按分配记录实际送达量。
5. **守恒校验**：每次库存事务提交前在事务内校验站内合计与车载合计是否为 720；若异常则回滚本次库存事务，再由 `InventoryService` 以独立事务将轮次置为 `FAULTED` 并返回 `5002`。
6. **恢复校验**：启动或恢复时额外核对车辆载货与 `LOAD/UNLOAD` 流水、站点预留与未提交批次，任何不一致都阻止推进并冻结。

预留遵循“承诺不重复计数”：

- 取车预留 `reserved_out` 不得超过站内实物；
- 送车预留 `reserved_in` 不得超过剩余车位；
- 装车时来源预留转为实际扣减，目的预留保留到卸车；
- 合趟或补偿只创建新的分配份额，不重复扣减同一预留。

### 3.4 行锁固定升序与短事务

并发写入按固定顺序获取锁，避免交叉等待：

1. 先锁当前活动轮次记录 `simulation_run`；
2. 再按固定顺序锁定相关任务、车辆、方案、趟次与批次；
3. 站点相关写入统一按 `station_id ASC` 加锁（`StationInventoryMapper` 的 `ORDER BY station_id ASC ... FOR UPDATE`）。

认领事务使用 `READ_COMMITTED`，读取快照使用 `REPEATABLE_READ`。事务内只做条件更新与版本复核，不在持锁期间计算 Dijkstra 或等待运输。认领冲突（`StaleClaim`、唯一键冲突、悲观锁失败）会整体回滚，再从当前轮次读取新快照重算，最多尝试 3 次；仍冲突则返回 `409` 业务原因。

`dispatch_plan(run_id,cycle_no)` 唯一索引保证每个仿真分钟最多一个方案；`uq_dispatch_trip_active_truck` 与 `uq_trip_allocation_active_task` 保证每辆车最多一个活动趟次、每个任务最多一笔活动分配，作为应用条件更新之外的最后防线。

### 3.5 乐观锁、版本锁与幂等键

| 机制 | 适用入口 | 键或头 | 冲突结果 |
|---|---|---|---|
| 资源版本 | 站点、策略、事件、车辆等普通配置 | `If-Match: "<version>"` | 缺失 `400/1001`；过期 `409/2001` |
| 配置版本 | 模式切换、仿真倍速、启动/暂停/停止/单步、轮次重建 | `If-Match: "<configVersion>"` | 过期 `409/2001` |
| 发车授权 | 自动/手动模式切换后的旧授权 | `mode_epoch` | 旧授权失效，在途趟次继续 |
| 高风险幂等 | 新建事件、新建车辆、主动任务、取消、批次重试、预调度补跑、撤销、仿真控制与重建 | `Idempotency-Key` | 同键同参返回原引用；同键异参 `409/2002` |
| 操作核实 | 异步执行、写请求超时 | `requestId` 查询 `GET /api/v1/operations/{requestId}` | 读取最终 `ACCEPTED/SUCCEEDED/REJECTED/FAILED` |
| 需求归并 | 上报、巡检 | 站点与告警周期/事件实例 | 不重复建单；上报本身不产生实物流水 |

`operation_log.dedup_key` 仅用于高风险写入去重，唯一索引为 `UQ(dedup_key)`；`payload_hash` 摘要方法、路径、版本与规范化输入。上报和巡检不使用独立幂等头，而按站点、告警周期或事件实例归并，并在每次操作追加审计。

### 3.6 状态机、重试退避与崩溃恢复

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> EXECUTING : 执行器接管或处理撤销
    EXECUTING --> EXECUTING : 装车或逐站卸车提交
    EXECUTING --> SUCCESS : 认领量全部送达
    EXECUTING --> PARTIAL_SUCCESS : 结算时部分送达
    EXECUTING --> FAILED : 结算时零送达
    SUCCESS --> [*]
    PARTIAL_SUCCESS --> [*]
    FAILED --> [*]
```

- **方案**：`PENDING → EXECUTING → SUCCESS / PARTIAL_SUCCESS / FAILED`；零认领不建方案；结算以实际卸车量为准，不等待任务跨方案的后续分配。
- **批次**：`PENDING → PROCESSING → SUCCESS`；暂时性失败进入 `RETRY_WAIT`，未发车撤销进入 `CANCELLED`，耗尽或不可重试进入 `FAILED`。
- **趟次**：`RESERVED → DEPARTED → COMPLETED / CANCELLED / BLOCKED`；`BLOCKED` 保留车辆、载货、目的预留与异常。
- **任务**：`WAITING → CLAIMED → EXECUTING → COMPLETED / CANCELLED / EXPIRED / FAILED`。
- **撤销**：`REQUESTED → CANCELLED / COMPENSATING → COMPENSATED / PARTIAL / FAILED`。

重试规则：

| 项目 | 规则 |
|---|---|
| 首次 + 重试总尝试 | 最多 4 次，`batch_failure.attempt_no` 为 0、1、2、3 |
| 自动与人工额度 | 共享首次失败后的 3 次机会 |
| 退避基准 | 真实时间 5 s、15 s、30 s |
| 领取条件 | `state = RETRY_WAIT`、`retry_at <= 真实当前时间`、`retry_count < 3`，条件更新只成功一次 |
| 暂停行为 | 业务冻结，真实退避继续计时；恢复后立即处理已到期项 |
| 耗尽行为 | 批次 `FAILED`，车辆与趟次 `BLOCKED`，保留载货和预留；再次人工重试返回 `409/4001` |

崩溃恢复以“先查流水、后补状态”为原则：启动时扫描 `PROCESSING` 批次，按 `inventory_movement` 的 `UQ(batch_id)` 判断是否已提交；已提交则补齐 `SUCCESS` 和进度，未提交则退回可重试状态，禁止重放已成功批次。`RETRY_WAIT` 到期项由真实时间驱动，自动与人工领取使用同一条件更新，竞争时只有一方成功。

## 4. 核心调度算法与标准场景机制

### 4.1 路网、骑行时段与作息事件

路网由 15 个路口、24 个站点节点、24 个建筑节点和 3 个车库节点组成。相邻节点序列生成双向边，正反方向各一条，边长按两点欧氏距离四舍五入为米；站点与建筑入口相距 10 m，车库以独立支路接入指定路口。最终得到 140 条有向边（70 组双向），同长路线按完整节点序列字典序确定，避免随机或平台差异。

6 个骑行时段在工作日生效，每苑每分钟 1 次请求，三苑合计 3 次/分钟，按西、中、东顺序处理：

| 序号 | 时段 | 每苑请求数 | 起点序列 | 目的序列 | 主方向 |
|---:|---|---:|---|---|---|
| 0 | 07:40–08:10 | 30 | `2222222111` | `3333333344` | 宿舍至教学楼 |
| 1 | 08:40–08:50 | 10 | `1111122222` | `5555555555` | 宿舍至图书馆或自习区 |
| 2 | 11:40–12:10 | 30 | `3333333344` | `6666666666` | 教学区至食堂 |
| 3 | 12:40–13:10 | 30 | `6666666666` | `1111222255` | 食堂至宿舍或自习区 |
| 4 | 17:40–18:00 | 20 | `3333444477` | `6666666666` | 教学区与场馆至食堂 |
| 5 | 21:40–22:10 | 30 | `5555555566` | `1111122222` | 闭馆和晚餐后回寝 |

对区域 `z`（西 0、中 1、东 2）、时段 `i`、分钟偏移 `j`、种子 `s`：

```text
起点下标 = (s + 3j + z + 7i) mod 10
目的下标 = (s + 7j + 3i + floor(j / 10)) mod 10
若 (s + 7j + i) mod 10 ≥ 8，则目的苑区 = (z + 1) mod 3，否则留在本苑
```

三个条件共同决定 OD 配对，形成约 80% 本苑、20% 跨苑的流向；无可借实物或无可用车位时记未满足，不重抽，成功时同批转移 1 辆。

6 个作息事件在工作日生效，截止前 30 分钟进入窗口：

| 事件 | 截止 | 供给站与目标 | 需求站与目标 | 设计意图 |
|---|---|---|---|---|
| E1 上课 | 08:00 | 三苑 k1=24、k3=22、k4=22 | 三苑 k2=+2，即 26 | 宿舍支援紧缺宿舍，教学楼保留还车空位 |
| E2 图书馆开馆 | 09:00 | 中苑 k5=20 | 中苑 k2=+2，即 26 | 开馆流向图书馆，优先补出发端 |
| E3 下课 | 12:00 | 三苑 k6=18 | 三苑 k3=+8、k4=+4，即 32、28 | 教学区出发，食堂提前留空位 |
| E4 午饭结束 | 13:00 | 三苑 k1=20、k5=20 | 三苑 k6=+10，即 34 | 食堂成为出发站，宿舍与自习区将归还 |
| E5 晚饭 | 18:00 | 三苑 k6=20 | 三苑 k3=28、k4=28、k7=24 | 教学区与场馆出发，避免食堂集中 |
| E6 图书馆闭馆 | 22:00 | 三苑 k1=20、k2=20 | 三苑 k5=+8、k6=24，即 32、24 | 自习区与晚餐站出发，宿舍留还车空间 |

事件目标可为 `ABSOLUTE` 直接指定或 `DELTA` 相对基础目标调整；同站同截止只允许一个生效目标，重叠窗口取最早截止，全部结束后恢复基础目标。事件目标低于解除量时必须在场景中声明方向、数值与原因，且不得超过容量。

### 4.2 planner 输入、输出与确定性 Dijkstra

`planner` 接收显式仿真时刻、站点列表（节点、库存、预留、目标、容量）、只读距离矩阵、任务快照、车辆位置与可用时间、单周期剩余额度与时间参数，输出有序趟次、分配明细、每站计划结束库存、各任务可行性、未满足原因、总里程与搬运量摘要。输入非法（缺配置、重复站点、未知节点、负距离）立即抛异常；道路不通、无来源、无空位、时间不足与额度耗尽分别返回显式原因码。

`ShortestPathSolver` 对每个节点运行一次 Dijkstra，保存距离与路径前驱，形成全源距离矩阵。优先队列按累计距离升序；距离相同时比较完整节点序列的字典序，再比较节点数，确保相同输入在任意运行环境下得到相同路径。不可达以空值显式表示，绝不当作零距离。24 站规模允许矩阵常驻内存，路网或配置版本变化时重算。

### 4.3 四级统一任务池

任务池顺序固定，只在趟次之间调整，不抢占已发车趟次：

| 顺位 | 分类 | 判定条件 | 组内排序 |
|---:|---|---|---|
| 1 | 临近截止预调度 | 预调度任务，距截止不超过 10 分钟且未过期 | 截止时间升序、剩余缺口降序、任务编号升序 |
| 2 | 高紧急实时补车 | `urgency = HIGH` | 缺口降序、创建时间升序、任务编号升序 |
| 3 | 普通预调度 | 其余未过期预调度 | 截止时间升序、缺口降序、任务编号升序 |
| 4 | 低紧急实时补车 | `urgency = LOW` | 缺口降序、创建时间升序、任务编号升序 |

同一任务的来源保留首次触发者，后续触发只追加审计；事件需求按 `(event_instance_id, demand_round)` 在轮次和站点内隔离。任务终态后同窗出现新缺口才递增 `demand_round`；已取消的相同需求不会自动重建。

### 4.4 实时补车阈值、滞回与冷却

- 默认 `urgent_pct = 10`、`trigger_pct = 20`、`clear_pct = 40`、`cooldown_minutes = 10`；
- 百分比按容量向上取整为辆数，且必须满足 `0 < 触发量 < 解除量 ≤ 基础目标 ≤ 容量`；
- 库存低于触发量时开启告警周期，低于紧急量为 `HIGH`，否则为 `LOW`；
- 库存回到解除量才关闭告警；处于触发量与解除量之间时保持同一告警周期，避免抖动建单；
- 任务结束后冷却 10 个仿真分钟，冷却只限制新实时任务，已有任务的续趟不受影响；
- 活动事件站点的未发车实时需求由事件接管，在途车辆照常卸车，承诺只扣一次；
- 没有活动事件时，补车目标与调出保护量均取基础目标。

积压上报只登记候选来源，匹配已有净缺口；它不会单独创建清运任务，也不会改变实物库存。

### 4.5 多趟贪心与时间窗试算

单趟默认 20 辆、上限 30 辆，单方案每仿真分钟累计最多 120 辆。候选顺序为：

```text
完成时间升序 → 总距离升序 → 本区域优先 → 车辆编号升序 → 来源站编号升序
```

时间计算使用平均车速 15 km/h、每辆装车 15 秒、每辆卸车 15 秒：

```text
行驶秒数 = ceil(距离米 × 3.6 ÷ 15) = ceil(距离米 × 6 ÷ 25)
完成时刻 = max(当前仿真时刻, 车辆可用时刻) + 空驶秒数 + 装车秒数 + 载货行驶秒数 + 卸车秒数
```

试算从期望装载量开始逐辆下调，直到完成时刻不晚于截止；无截止的实时任务仍返回预计完成时刻。示例：07:50 出发，空驶 500 m、载货 1,000 m，行驶共 360 秒；8 辆装卸共 240 秒，恰好在 08:00 完成；第 9 辆需要 630 秒，整趟不能排入，剩余 1 辆留待其他可行安排。

一个任务可分多趟完成。下一趟从上一趟最后卸车站计算空驶和出发时间；新需求或更高优先级任务到来时，在下一趟发车前重新排序。超出本周期 120 辆额度的部分留池，下一周期继续认领；禁止在同一分钟拆成多个方案规避上限。

### 4.6 同源同路合趟与区域优先

合趟必须同时满足：

1. **同源**：所有任务从同一取车站装车；
2. **同路**：目的站位于当前最短路径上，或路径延伸后仍以原路线为前缀；不得为合趟绕路；
3. **授权兼容**：任务的授权键一致，手动与自动授权不混用；
4. **载重合法**：合计装载量不超过车辆容量与周期剩余额度；
5. **时间可行**：每一站的空驶、行驶、装车与卸车完成时刻都不晚于该任务适用截止；
6. **不重复满足**：同一任务不会在同趟被加入两次，同一缺口不被重复承诺。

同站多个任务可合并为一次卸车，但按任务分别保存分配数量。完成时间与总里程相同时，优先取车站属于车辆优先区域的候选；跨区车辆在独自可行时仍可派出。`planner` 先枚举可行候选，再按 4.5 的顺序选择，避免“先到先得”造成局部次优。

### 4.7 执行、护栏与撤销补偿

执行护栏：

- 规划在事务外完成，只有实际认领的趟次才建方案；未认领量留池；
- 自动模式允许事件、巡检和有效上报自动入池；手动模式停止自动生成和自动发车，只登记上报；
- 暂停优先于模式开关：冻结业务进度，允许查询、撤销未发车任务和检查已提交批次；
- 单趟不超过 30 辆、单方案不超过 120 辆、车辆容量 1–30；
- 任务只允许一个当前认领者，车辆只允许一个活动趟次；
- 认领时复核时钟、模式授权、版本、可取实物、目的空位与周期额度，任一不符返回 `2001` 或 `2004` 并重新读取；
- 未发车任务可取消并释放预留；已发车趟次不可中断，撤销只停止其后趟次；已完成部分通过反向补偿处理。

撤销与补偿：

- 撤销未发车份额时释放对应预留，保留原流水；
- 已送达部分创建 `COMPENSATE` 反向任务，内部关联原分配 `allocation_id` 并要求指定取车站 `pickup_id`，重新校验当前可用量、目标与时间；
- 累计补偿承诺与已补数量之和不得超过原已送达量，超额返回 `409/4002`；
- 部分补偿记录已补与未补数量，未补额度扣除在办承诺后才可再次申请；
- 合趟中只撤销对应任务的份额，并复核剩余路线，不覆写历史流水；
- 撤销事实写入 `reversal` 与 `operation_log`，可按 `requestKey` 追踪；原方案和原任务结果保持不变。

## 5. 全量 HTTP API 接口清单（49 / 49）

### 5.1 统一响应、鉴权与错误码

所有正常响应使用统一封装：

```json
{"code":0,"message":"已受理","requestId":"r71","data":{"id":"71","state":"PENDING"}}
```

- `code`：业务结果码，成功为 `0`；失败时 `data` 可为 `null`；
- `message`：中文原因；
- `requestId`：与响应头 `X-Request-Id` 一致；
- `data`：业务数据；列表统一为 `page`、`size`、`total`、`items`。

鉴权与会话：

- 除 `GET /api/v1/auth/csrf`、`POST /api/v1/auth/login`、`GET /api/v1/health` 外，所有接口要求有效 `ADMIN` 会话；
- 所有写请求要求请求头 `X-CSRF-TOKEN`；其中 `POST /api/v1/auth/login` 无需已有 `ADMIN` 身份，但按 `openapi.yaml` 契约须先调用 `GET /api/v1/auth/csrf` 建立登录前会话，再携带该 `JSESSIONID` Cookie 与 `X-CSRF-TOKEN` 提交登录，登录成功后刷新 CSRF，退出即撤销会话；
- 普通配置更新用 `If-Match` 携带带双引号的版本号；一般资源用 `version`，模式与仿真控制用 `configVersion`；
- 高风险写入用 `Idempotency-Key`；同键同参返回原引用，同键异参返回 `2002`；
- 数据库主键以正十进制字符串传输；时间使用带偏移的 ISO 8601；距离为米、时长为秒、数量为整辆。

错误码分段：

| 分段 | HTTP | 代码与含义 |
|---|---|---|
| 成功 | 200、201、202 | `0` 成功或已受理 |
| 输入与访问 | 400、401、403、404、429 | `1001` 参数无效、`1002` 未登录、`1003` 权限或 CSRF 拒绝、`1004` 资源不存在、`1005` 过频 |
| 并发与幂等 | 409 | `2001` 版本过期、`2002` 幂等键异参、`2003` 状态或模式不允许、`2004` 认领或资源冲突 |
| 调度 | 409 | `3001` 无可用量或空位、`3002` 路线不通、`3003` 时间不足、`3004` 冷却或事件接管、`3005` 额度耗尽 |
| 恢复与补偿 | 409 | `4001` 批次不可重试或次数耗尽、`4002` 补偿超过可撤销量 |
| 服务 | 503、500 | `5001` 依赖未就绪、`5002` 守恒异常冻结、`5003` 未预期错误 |

### 5.2 按模块分组的 49 个接口

记号：`会话` = 需要 `ADMIN` 会话；`CSRF` = 写请求携带 `X-CSRF-TOKEN`；`版` = 携带 `If-Match`；`键` = 携带 `Idempotency-Key`。

#### 5.2.1 认证与健康（5）

| 序号 | Method | Path | 鉴权与防护 | 核心用途 |
|---:|---|---|---|---|
| 1 | GET | `/api/v1/auth/csrf` | 公开 | 获取当前会话的写入凭据 `header` 与 `token` |
| 2 | POST | `/api/v1/auth/login` | 登录前会话（`JSESSIONID`）+ CSRF（无需 `ADMIN`） | 先调 `/auth/csrf` 建登录前会话，再携 Cookie 与 CSRF 头登录并刷新 CSRF；失败限流 `429/1005` |
| 3 | GET | `/api/v1/auth/me` | 会话 | 读取当前管理员 `id`、`username`、`role` |
| 4 | POST | `/api/v1/auth/logout` | 会话 + CSRF | 退出并撤销当前会话，效果幂等 |
| 5 | GET | `/api/v1/health` | 公开 | 读取 `ready`；依赖异常 `503/5001`，守恒冻结 `5002` |

#### 5.2.2 站点、库存与策略（7）

| 序号 | Method | Path | 鉴权与防护 | 核心用途 |
|---:|---|---|---|---|
| 6 | GET | `/api/v1/stations` | 会话 | 按 `keyword`、`area` 筛选并分页查询站点 |
| 7 | GET | `/api/v1/stations/{id}` | 会话 | 查看站点详情、容量与版本 |
| 8 | PATCH | `/api/v1/stations/{id}` | 会话 + CSRF + 版 | 修改站名或容量；禁止提交库存字段，未知字段 `400/1001` |
| 9 | GET | `/api/v1/inventory` | 会话 | 读取全校一致库存快照，含站内、在途、合计与逐站目标/缺口 |
| 10 | GET | `/api/v1/stations/{id}/rides` | 会话 | 查询单站模拟借还曲线，仅统计 `RIDE`，按仿真分钟升序 |
| 11 | GET | `/api/v1/stations/{id}/policy` | 会话 | 查询基础目标、紧急/触发/解除阈值与冷却 |
| 12 | PATCH | `/api/v1/stations/{id}/policy` | 会话 + CSRF + 版 | 更新目标与阈值；百分比换算后不满足约束返回 `400/1001` |

#### 5.2.3 作息事件与调度车队（7）

| 序号 | Method | Path | 鉴权与防护 | 核心用途 |
|---:|---|---|---|---|
| 13 | GET | `/api/v1/events` | 会话 | 按类型、启停、站点分页检索作息事件 |
| 14 | POST | `/api/v1/events` | 会话 + CSRF + 键 | 新增事件，至少包含一个站点目标；同站同日同截止冲突 `409/2004` |
| 15 | GET | `/api/v1/events/{id}` | 会话 | 读取事件与各站目标配置、版本 |
| 16 | PATCH | `/api/v1/events/{id}` | 会话 + CSRF + 版 | 修改事件或启停；传入 `targets` 时完整替换 |
| 17 | GET | `/api/v1/trucks` | 会话 | 查询车队状态、区域、容量、载货与可用时刻 |
| 18 | POST | `/api/v1/trucks` | 会话 + CSRF + 键 | 新增调度车，起点须在路网，初始空载 |
| 19 | PATCH | `/api/v1/trucks/{id}` | 会话 + CSRF + 版 | 修改容量、优先区域或启停；仅空闲空载可变更，容量 1–30 |

#### 5.2.4 仿真时钟与轮次（8）

| 序号 | Method | Path | 鉴权与防护 | 核心用途 |
|---:|---|---|---|---|
| 20 | GET | `/api/v1/simulation` | 会话 | 查询当前轮次、时钟、倍速、模式与提交点 |
| 21 | PATCH | `/api/v1/simulation/config` | 会话 + CSRF + 版 | 调整仿真倍速；非故障状态可用，非法倍速 `400/1001` |
| 22 | POST | `/api/v1/simulation/start` | 会话 + CSRF + 版 + 键 | `STOPPED/PAUSED → RUNNING`，启动前核对 720 守恒 |
| 23 | POST | `/api/v1/simulation/pause` | 会话 + CSRF + 版 + 键 | `RUNNING → PAUSED`，冻结业务时间 |
| 24 | POST | `/api/v1/simulation/stop` | 会话 + CSRF + 版 + 键 | 停止时钟与生成器驱动，保留轮次与载货 |
| 25 | POST | `/api/v1/simulation/step` | 会话 + CSRF + 版 + 键 | 仅 `PAUSED` 单步推进 60 个仿真秒，结束仍暂停 |
| 26 | GET | `/api/v1/simulation/rounds` | 会话 | 分页查询当前与历史归档轮次 |
| 27 | POST | `/api/v1/simulation/rounds` | 会话 + CSRF + 版 + 键 | 确认在途摘要后归档当前轮次并初始化新一轮标准场景 |

#### 5.2.5 实时上报、巡检与模式开关（4）

| 序号 | Method | Path | 鉴权与防护 | 核心用途 |
|---:|---|---|---|---|
| 28 | POST | `/api/v1/reports` | 会话 + CSRF | 上报 `SHORTAGE_REPORT` 或 `SURPLUS_REPORT`，同步登记与归并，不直接改库存 |
| 29 | POST | `/api/v1/inspections` | 会话 + CSRF | 主动巡检单站或全校，同步返回检查数与缺车数 |
| 30 | GET | `/api/v1/dispatch-mode` | 会话 | 读取 `AUTO/MANUAL`、`modeEpoch` 与 `configVersion` |
| 31 | PATCH | `/api/v1/dispatch-mode` | 会话 + CSRF + 版 | 切换自动/手动；旧版本 `409/2001`，在途趟次继续 |

#### 5.2.6 任务池、方案、批次与撤销（12）

| 序号 | Method | Path | 鉴权与防护 | 核心用途 |
|---:|---|---|---|---|
| 32 | GET | `/api/v1/tasks` | 会话 | 分页查询统一任务池，默认按调度优先级排序 |
| 33 | POST | `/api/v1/tasks` | 会话 + CSRF + 键 | 管理员主动发起单站补车，按实时净缺口核算 |
| 34 | GET | `/api/v1/tasks/{id}` | 会话 | 查询任务详情、当前认领与历史分配 |
| 35 | POST | `/api/v1/tasks/{id}/cancel` | 会话 + CSRF + 键 | 停止任务余量，或对已送达部分申请反向补偿 |
| 36 | GET | `/api/v1/batches/{id}` | 会话 | 查询批次状态、尝试次数与脱敏失败历史 |
| 37 | POST | `/api/v1/batches/{id}/retry` | 会话 + CSRF + 键 | 人工领取到期 `RETRY_WAIT` 批次，异步执行返回 `202` |
| 38 | GET | `/api/v1/plans` | 会话 | 分页查询调度方案 |
| 39 | GET | `/api/v1/plans/{id}` | 会话 | 查询方案详情、趟次、分配与路线快照 |
| 40 | GET | `/api/v1/plans/{id}/progress` | 会话 | 查询送达量、在途量与各批次状态 |
| 41 | POST | `/api/v1/plans/pre-dispatch` | 会话 + CSRF + 键 | 主动发起或补跑窗口内作息预调度 |
| 42 | POST | `/api/v1/plans/{id}/revoke` | 会话 + CSRF + 键 | 撤销方案，停止未出发分配并按需发起补偿 |
| 43 | GET | `/api/v1/reversals/{requestKey}` | 会话 | 按撤销请求键追踪各条分配的撤销与补偿状态 |

#### 5.2.7 驾驶舱、效果归因与审计（6）

| 序号 | Method | Path | 鉴权与防护 | 核心用途 |
|---:|---|---|---|---|
| 44 | GET | `/api/v1/dashboard` | 会话 | 同一快照聚合时钟、模式、站点库存、车队、任务与在途摘要 |
| 45 | GET | `/api/v1/map` | 会话 | 读取离线校园地图与路网，支持按 `roundId` 回看归档轮次 |
| 46 | GET | `/api/v1/trips/{id}/route` | 会话 | 读取单趟原始路网版本的节点序列、边长与总里程 |
| 47 | GET | `/api/v1/plans/{id}/effects` | 会话 | 读取已结算方案四项指标与逐站归因对比 |
| 48 | GET | `/api/v1/audit-logs` | 会话 | 分页查询脱敏操作与审计流水，无删除入口 |
| 49 | GET | `/api/v1/operations/{requestId}` | 会话 | 按请求编号核实异步或超时写操作的最终状态 |

### 5.3 契约一致性

`docs/openapi.yaml` 是接口的唯一真相源，共 49 个操作（5 + 7 + 7 + 8 + 4 + 12 + 6）。最终交付前用脚本逐条比对本文第 5.2 节与 OpenAPI 的 `METHOD`、路径、数量：49 / 49 全部匹配；集成测试同时用 OpenAPI 校验器覆盖全部操作契约。若 `docs/API.md` 与 OpenAPI 冲突，以 OpenAPI 为准。

## 6. 前端离线交互与可视化设计

### 6.1 页面与组件结构

| 页面 | 路径 | 核心组件 | 主要能力 |
|---|---|---|---|
| 登录页 | 未登录时任意路径 | `CampusBikeApp`、`ServiceStatus` | 健康状态、账号密码、登录失败原因与请求编号 |
| 调度首页 | `/` | `DispatchDashboardView`、`CampusMapSvg`、`TaskPoolPanel`、`StationDrawer` | 全校统计、SVG 地图、任务池、巡检/上报/主动发起、站点详情 |
| 站点管理 | `/stations` | `StationManagementView`、`EventsAndTrucksSection`、`TruckFleetPanel`、`EventEditorModal`、`StationRidesChart` | 站点筛选与只读库存、站名/容量、目标与阈值、作息事件、车队、借还曲线 |
| 调度记录 | `/dispatch-records` | `DispatchRecordsView`、`PlanEffectsPanel`、`RoundReplayBar` | 方案/趟次/批次、失败重试、撤销补偿、四项效果归因、审计、历史回放 |

`/stations` 与 `/dispatch-records` 由后端 `AdminPagesController` 转发到 `index.html`，刷新页面不会丢失路由；登录页与三页共用顶部导航。

### 6.2 顶栏、仿真控制与场景重建

顶栏 `SimulationBar` 常驻展示轮次、仿真时刻、运行状态、倍速与调度模式，并提供：

- 启动/恢复、暂停、停止；
- 仅 `PAUSED` 可用的“单步 60 秒”，不可用时显示可聚焦的原因；
- 倍速选项 1x、10x、60x、300x、600x；
- 自动/手动模式切换；手动模式明确提示“在途趟次继续运输，不再自动生成与发车”；
- “场景重建…”入口。

`RebuildRoundDialog` 在重建前读取首页快照，展示旧轮次、起点、配置版本、在途趟次、在途车辆、在途单车数与故障待处置载货；管理员必须勾选“已核对在途与故障待处置载货摘要”后确认。提交使用 `If-Match` 与 `Idempotency-Key`；旧轮次只读，可继续历史回放与审计。

### 6.3 2440×760 m 离线 SVG 地图与车辆插值

`createMapProjection` 以场景 2440×760 m 为基准，四周留白 24 px，输出 `viewBox="0 0 2488 808"`。x 直接平移，y 轴翻转使上方为北；一个 SVG 单位恒等于一米，业务里程只使用后端米制字段，禁止按屏幕像素反算。

- 24 个站点标记、站号、现有量与状态色；选中后显示站名、容量、目标、预留与净缺口；
- 主干路与支路分层，建筑浅灰，站点与文字位于路线之上；
- 选中趟次后按 `route.nodeIds` 高亮路线，空驶虚线、载货实线与方向箭头，合趟显示卸车次序；
- 车辆位置按仿真时刻、阶段和边长插值；`PAUSED` 冻结，倍速变化按当前仿真时刻重算，不累积动画状态；
- 缺少位置数据时停在最后确认节点并标明时间；减少动态效果时按节点离散更新；
- 地图动画只影响视觉，不修改库存、载货或送达状态。

### 6.4 本地 ECharts SVG 借还曲线

`StationRidesChart` 只从本地依赖导入 `echarts/core`、`LineChart`、`GridComponent`、`TooltipComponent`、`LegendComponent` 与 `SVGRenderer`，由 Vite 打入 JAR，不请求 CDN。曲线按仿真分钟升序展示 `RIDE` 的借出与归还，数据点非法时稳定排到末尾；无真实布局的环境（如 jsdom）降级为数据表，不初始化图表。曲线只统计骑行，不包含 `LOAD/UNLOAD`。

### 6.5 轮次防串数据、超时核实与异常恢复

- 每个跨轮次视图使用 `createLatestGuard()`：请求带递增序号与当前 `roundId`；切换轮次、退出回放或重置后，旧响应（含失败）被丢弃，永远不能重新生效。
- 写请求等待上限 `WRITE_TIMEOUT_MS = 5000`。超时抛出 `ApiTimeoutError`：若已收到响应头 `X-Request-Id`，提示查询 `GET /api/v1/operations/{requestId}`；若未收到，携带原 `Idempotency-Key` 引导核实，禁止用新键自动重发。
- 任意业务请求返回 `401` 或 `code=1002` 时触发全局会话失效，退回登录页；`BroadcastChannel` 在标签页间同步退出。
- 页面在 `visibilitychange` 时刷新当前可见页数据并复查会话；根组件在 `focus`、`pageshow` 时复查登录状态；读取失败保留最近成功时间与请求编号，不把旧数据当成新结果。
- 失败批次展示原因、尝试序号、下次重试条件与实际载货；受理状态与实际送达量分开显示，不把 `202` 当作送达。

### 6.6 无障碍与双分辨率适配

- 主要操作有可见文字与 `aria-label`；键盘焦点使用 2 px 可见轮廓；禁用控件提供可聚焦原因；弹窗关闭后焦点返回入口。
- 1366×768：顶栏 56 px，两侧 20 px，任务池 340 px；地图容器实测 `970 × 440 px`（满足 970 × ≥440）。
- 1920×1080：顶栏 64 px，两侧 32 px，任务池 420 px；地图容器实测 `1412 × 620 px`（满足 1412 × ≥620）。
- 窄窗口任务池移到底部，宽表格只在表内滚动，不遮挡时钟与导航。

## 7. 测试验证、性能基准与全量验收结果

### 7.1 验收基线与环境

| 项目 | 实测值 |
|---|---|
| 验收日期 | 2026-12-21（`Asia/Shanghai`） |
| 基线提交 | `main` `e50b75b047470645e53eae630bf940a8c1fbff62` |
| JDK | Eclipse Temurin `21.0.13.1` |
| Node.js | `v24.22.1` |
| MySQL | `8.0.45`，独立实例，InnoDB，`utf8mb4_0900_ai_ci`，UTC 会话 |
| 交付包 | `backend/app/target/campus-bike.jar`，`32,275,188` 字节（约 30.78 MiB） |
| 日志安全 | 应用日志未发现管理员密码、数据库密码或 `JSESSIONID` 泄露 |
| 验收记录 | 主工作区 `.work/acceptance-report.md`（按规范不入库） |

### 7.2 自动化测试明细

| 套件 | 命令 | 规模 | 结果 |
|---|---|---|---|
| 前端静态检查与单元测试 | `(cd web && npm ci && npm run lint && npm run typecheck && npm run test:unit && npm run build)` | ESLint + Prettier、`vue-tsc --noEmit`、Vitest 19 文件 115 项、Vite 构建 | 全部通过，0 失败 0 跳过 |
| 纯 Java 规划器 | `(cd backend && ./mvnw -B clean verify)` 的 `planner` 模块 | JUnit 5，4 类 33 项 | 全部通过，0 失败 0 跳过 |
| 后端应用单元测试 | `(cd backend && ./mvnw -B clean verify)` 的 `app` Surefire | JUnit 5，6 类 71 项 | 全部通过，0 失败 0 跳过 |
| 真实 MySQL 8 集成测试 | `(cd backend && ./mvnw -B clean verify)` 的 `app` Failsafe | 21 类 125 项，含 49/49 OpenAPI 契约与 6 时段固定方向对照；Spotless 158 文件 | 全部通过，0 失败 0 跳过，格式零违例 |
| 浏览器端到端 | `npm run test:e2e` | Playwright 6 文件 7 场景 | 全部通过，0 跳过 |

合计 351 项（115 + 33 + 71 + 125 + 7），零失败、零跳过。E2E 覆盖登录与退出、07:30 事件预调度与上报/模式/暂停单步、站点策略与事件车队、真实锁超时失败追踪与重试恢复、历史回放、双分辨率离线无外网。

### 7.3 单包离线实测与 720 守恒

在无前端开发服务器、为 JVM 与 Chromium 配置不可达 HTTP/HTTPS 代理（仅放行 `127.0.0.1`/`localhost`）并由浏览器拦截全部非同源请求的条件下，直接运行 `java -jar backend/app/target/campus-bike.jar` 连接空库实测（实测浏览器外网请求数为 `0`；自动化环境未物理断开宿主机网卡，宿主机物理断网演示需在答辩机现场复核）：

| 指标 | 要求 | 实测 | 结论 |
|---|---|---|---|
| 冷启动至 `/api/v1/health` 返回 `ready=true` | — | `1,932 ms`（补测 `1,906 ms`） | 已测 |
| 冷启动进程至管理员登录成功并渲染首页 24 站 SVG | 小于 10 分钟 | `2,716 ms` | 本机隔离通过 |
| PRD 3 分钟完整演示流程 | 小于 3 分钟 | `15,225 ms` | 本机隔离通过 |
| 1366×768 地图容器 | ≥ 970 × 440 px | `970 × 440 px` | 通过 |
| 1920×1080 地图容器 | ≥ 1412 × 620 px | `1412 × 620 px` | 通过 |
| 浏览器非同源外网请求 | 0 | 0 | 通过 |
| 请求失败 / 未捕获页面错误 / 登录后控制台错误 | 0 | 0 / 0 / 0 | 通过 |
| 密钥日志泄露 | 0 | 0 | 通过 |

彩排全程守恒采样：

| 阶段 | `roundId` | 站内 `atStation` | 在途 `inTransit` | 合计 | 结论 |
|---|---:|---:|---:|---:|---|
| 登录后默认初始化 | 1 | 720 | 0 | 720 | 通过 |
| 07:29→07:42，60x 预调度与早课骑行 | 2 | 719 | 1 | 720 | 通过 |
| S02 缺口上报后 | 2 | 719 | 1 | 720 | 通过 |
| 核查调度记录与审计后 | 2 | 719 | 1 | 720 | 通过 |
| 连续 10 次响应与模式切换后 | 2 | 719 | 1 | 720 | 通过 |

### 7.4 NF-05 连续 10 次响应

| 指标 | 阈值 | 10 次实测（ms） | 最小值 | 平均值 | 最大值 | 结论 |
|---|---|---:|---:|---:|---:|---|
| 打开首页（页面加载 + 24 站 SVG 渲染） | < 2,000 ms | `54, 65, 54, 47, 51, 50, 50, 50, 50, 49` | 47 ms | 52.0 ms | 65 ms | 通过 |
| 页面展开方案/任务详情（`/dispatch-records` `data-plan-detail` 渲染就绪） | < 2,000 ms | `52, 57, 57, 57, 58, 58, 57, 57, 58, 57` | 52 ms | 56.8 ms | 58 ms | 通过 |
| 首页任务池选中联动详情与路线就绪 | < 2,000 ms | `59, 48, 51, 50, 50, 51, 50, 49, 50, 51` | 48 ms | 50.9 ms | 59 ms | 通过 |
| 任务详情接口 `/api/v1/tasks/{id}`（辅助对照） | < 2,000 ms | `5, 3, 2, 2, 2, 2, 2, 2, 2, 2` | 2 ms | 2.4 ms | 5 ms | 通过 |
| 切换 `AUTO ↔ MANUAL`（界面状态反馈） | < 3,000 ms | `73, 66, 65, 66, 67, 65, 64, 66, 67, 66` | 64 ms | 66.5 ms | 73 ms | 通过 |

### 7.5 GitHub Actions 主分支交付

| 项目 | 结果 |
|---|---|
| 工作流 | `.github/workflows/ci.yml`，名称 `Build and test` |
| 触发 | `pull_request` 的 opened / reopened / synchronize；`push` 仅 `main` |
| 运行环境 | `ubuntu-24.04`，Temurin Java 21，Node.js 24，MySQL 8.0.45 Docker |
| 主分支运行 | Run [`50813978878`](https://github.com/autumnpig/campus-bike/actions/runs/50813978878)，`main` 提交 `e50b75b` |
| 结论 | `success`（CI-04） |
| 产物 | `campus-bike`（含内嵌前端静态资源的 `campus-bike.jar`）与 `test-reports` |
| 部署 | 无自动部署步骤 |

CI 步骤依次为：前端检查、单测与构建；启动独立 MySQL 8 并创建集成、浏览器、空库三个数据库；`./mvnw -B clean verify`；管理员初始化与重启校验；安装 Chromium；对真实 JAR 运行 Playwright；上传报告与 JAR。

### 7.6 验收维度总表

复核 [ACCEPTANCE](ACCEPTANCE.md) 全部 74 条验收编号（基础用例 62 条 + 跨模块补充 12 条）：其中 **73 项**已在自动化测试与实测中全部通过，**1 项（`NF-04`）**已完成本机隔离离线链路实测（冷启动至登录 `2,716 ms`、3 分钟彩排 `15,225 ms`、双投影分辨率与 0 浏览器外网请求均通过），仅宿主机物理断网卡一项待答辩机现场验收；0 失败、0 未执行：

| 分组 | 编号范围 | 条数 | 结论 |
|---|---|---:|---|
| 库存不变量 | INV-01–INV-05 | 5 | 全部通过 |
| 仿真时钟与骑行 | SIM-01–SIM-08 | 8 | 全部通过 |
| 预调度 | PRE-01–PRE-09 | 9 | 全部通过 |
| 实时补车 | RT-01–RT-07 | 7 | 全部通过 |
| 积压处理 | SUR-01–SUR-03 | 3 | 全部通过 |
| 任务池与排程 | QUE-01–QUE-06 | 6 | 全部通过 |
| 路径与时间窗 | PATH-01–PATH-04 | 4 | 全部通过 |
| 执行与事务 | EXE-01–EXE-07 | 7 | 全部通过 |
| 自动执行护栏 | SAFE-01–SAFE-09 | 9 | 全部通过 |
| 权限与管理能力 | AUTH-01–AUTH-04 | 4 | 全部通过 |
| 配置 | CFG-01 | 1 | 通过 |
| 效果归因 | MET-01 | 1 | 通过 |
| 首页一致性 | UI-01 | 1 | 通过 |
| CI 与测试 | CI-01–CI-04 | 4 | 通过 |
| 非功能 | NF-01–NF-05 | 5 | 4 项通过；NF-04 本机隔离通过、物理断网待现场验收 |
| **合计** |  | **74** | **73 项通过 + 1 项（NF-04）本机隔离通过/物理断网待验收；0 失败、0 未执行** |

结论：73 项功能、异常、并发、恢复、性能、CI 与安全维度均已实测通过；`NF-04` 本机单包离线链路实测通过，仅宿主机物理断网卡待答辩演示机现场复核；`NF-03`、`NF-04`、`NF-05` 的实测数字与范围说明见 7.3 与 7.4。

## 8. 总结与后续展望

### 8.1 总结

本课程设计完成了一个可离线运行、可复现、可追溯的校园共享单车调度系统：

- **业务闭环**：登录后观察仿真库存，事件预调度与实时补车进入统一任务池，自动或手动发起，执行、重试、撤销、补偿与审计形成闭环；
- **确定性算法**：纯 Java `planner` 的全源 Dijkstra、四级优先级、多趟贪心、时间窗与同源同路合趟，均有单元测试和可解释的失败原因；
- **并发安全**：唯一库存写入口、720 守恒、固定升序行锁、条件更新、唯一活动分配/车辆约束、`If-Match` 版本锁与幂等键共同保证不重复搬运；
- **可恢复**：装车与逐站卸车分事务提交，批次按真实时间退避重试，崩溃后先查流水再补状态，耗尽后保留待处置载货；
- **离线交付**：Vue 三页、SVG 地图、ECharts 曲线与场景资源全部打入 JAR，断网可用；
- **证据完整**：351 项自动化测试零失败、零跳过，真实 MySQL 8 集成与浏览器全流程验收通过，CI 主分支实测成功。

### 8.2 当前边界与不足

1. **单一管理员与单实例**：系统面向本机演示，未实现多租户、多角色审批或多实例协调；
2. **仿真驱动**：骑行由固定种子生成器产生，尚未接入真实共享单车平台的库存与订单流；
3. **按数量记账**：不追踪逐车编号、GPS 轨迹与真实车辆状态，无法支持单车级调度或找回；
4. **启发式排程**：多趟贪心与合趟保证局部可行和可解释，不保证全局最优；大规模路网或多约束场景需要更强的优化器；
5. **演示边界**：性能数据来自单机、24 站、3 车规模；高并发或多实例部署前需要重新压测与协调设计；
6. **运维能力**：无自动部署、集中日志、指标告警与备份恢复编排，交付形态以课程演示为主。

### 8.3 后续展望

| 方向 | 可扩展点 |
|---|---|
| 真实数据接入 | 以 `InventorySource` 适配器替换模拟生成器，接入真实借还流水，启用前核对基准库存与游标，排除已记账的调度搬运 |
| 车辆精细化 | 在保留聚合账本的前提下增加逐车编号与扫码事件，扩展盘点、维修与失联车辆处理 |
| 算法优化 | 在现有 `planner` 接口后替换为带时间窗的车辆路径优化或列生成，保留同一快照对比不同策略 |
| 多实例与高可用 | 引入跨进程唯一执行权、分布式锁与选主，重新验证认领、重试、会话与故障恢复 |
| 观测与运维 | 增加结构化日志、指标、链路追踪、告警与自动备份；CI 增加部署流水线 |
| 体验与无障碍 | 增加移动端适配、更多图表与导出、细粒度键盘导航和屏幕阅读器回归 |

## 附录 A 答辩要点

**问：为什么说 720 一定守恒？**
答：所有实物变化只能经 `InventoryService` 的 `INIT`、`RIDE`、`LOAD`、`UNLOAD` 四类流水；骑行是站到站等量转移，装车是站到车、卸车是车到站，每次库存事务提交前都在事务内校验站内合计加车载合计为 720，失败则回滚本次库存事务并在独立事务中置轮次 `FAULTED`、抛出 `5002`。预留不是实物，不参与该等式，因此不会被重复计数。

**问：为什么把排程放在事务外？**
答：Dijkstra、候选枚举、多趟贪心和时间窗试算耗时且只依赖只读快照；放在事务外可以避免长时间持锁。真正落库时用短事务复核版本、模式、额度与资源，冲突就回滚重算。

**问：120 辆限额如何防止绕过？**
答：`dispatch_plan(run_id, cycle_no)` 唯一约束保证每个仿真分钟只有一个方案，`claimed` 限制 1–120；同一分钟的新需求只能留池到下一周期，不能拆成多个方案。

**问：失败后为什么不会重复卸车？**
答：装车和每个卸车站是独立批次，`execution_batch(trip_id, stage, stop_no)` 唯一；`inventory_movement(batch_id)` 唯一。恢复时先按批次查流水，已提交就补状态，未提交才允许重试；重试沿用同一批次行并递增 `retry_count`。

**问：手动模式与暂停有什么区别？**
答：手动模式停止自动生成和自动发车，但在途趟次继续，管理员可主动发起；暂停冻结全部业务进度，包括骑行、装卸和冷却，重试计时仍按真实时间继续，恢复后立即处理到期项。

**问：系统为什么能离线演示？**
答：Vite 构建产物、ECharts、SVG 地图和场景 JSON 都打入 JAR，浏览器只访问同源 `/api/v1` 与静态资源；T-36 在拦截全部非同源请求的条件下完成登录、调度、记录、曲线与双分辨率验收。

## 附录 B 证据与复现入口

- 构建、启动、测试命令与产物路径：[README](../README.md)
- 验收条件与 74 条编号：[ACCEPTANCE](ACCEPTANCE.md)
- 接口契约（49 个操作）：[openapi.yaml](openapi.yaml)
- 场景与种子：[SCENARIO](SCENARIO.md)
- 架构与事务边界：[ARCHITECTURE](ARCHITECTURE.md)
- 表结构与并发约束：[DATABASE](DATABASE.md)
- T-36 实测原始记录：主工作区 `.work/acceptance-report.md`（按 .gitignore 不入库）