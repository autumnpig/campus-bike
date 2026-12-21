# 校骑潮汐｜数据库设计

## 1. 文档信息与已确认约束

| 版本 | 日期 | 状态 | 依据 | 配套契约 |
|---|---|---|---|---|
| 1.0 | 2026-12-19 | 待审阅 | [PRD 2.0](PRD.md)、[架构 1.1](ARCHITECTURE.md) | [API 1.0](API.md) |

以下五项业务规则已确认。第 4 节另行标注作息重复周期和初始倍速的设计假设。

| 编号 | 业务边界 | 已确认规则 |
|---|---|---|
| A1 | 管理员干预边界 | 可以手动发起，禁止逐单确认和直接修改库存。执行中只允许暂停后续派车、查看、撤销、按条件重试。 |
| A2 | 积压是否单独清运 | 只标记候选来源，匹配实际缺口，不单独造出目的站和清运量。 |
| A3 | 是否追踪单车编号 | 按站点和调度车聚合数量，保留每次转移，不建立逐车档案。 |
| A4 | 区域是否硬限制 | 允许跨区，同等完成时间、里程下优先取车站所属区域。 |
| A5 | 重试额度 | 自动与人工共用首次失败后的 3 次机会，耗尽后保留异常和在途实物。 |

## 2. 设计约定

- MySQL 8.0.16 及以上、InnoDB、utf8mb4、utf8mb4_0900_ai_ci。标识符、枚举、摘要、幂等键使用 ascii_bin，中文名称和说明使用默认字符集。应用迁移按版本管理。
- 表格中的 **ID** 为 BIGINT UNSIGNED，**N** 为 INT UNSIGNED，**T** 为 DATETIME(3)，**B** 为 TINYINT UNSIGNED 且仅取 0、1。V(n) 为 VARCHAR(n)，E(名称) 为 VARCHAR(32)，用 CHECK 限制为第 3 节对应集合。全部数量为整辆，距离为米，时长为秒，阈值为整数百分比。涉及减法先转有符号数。
- 每张表按标注引入下列公共字段。PK 为主键，UQ 为唯一索引，IX 为普通索引，FK 指向所列实体的 id。未标可空均为 NOT NULL；“必填”表示没有默认值。可空列默认 NULL。FK 使用 RESTRICT，外键缺少最左前缀索引时补单列索引。业务记录不级联删除。
- 真实时间与仿真时间均转 UTC 存储，数据库连接使用 UTC；校园显示及作息按 Asia/Shanghai。sim_at、deadline、due_at、available_at、cooldown_until、depart_at、finish_at、eta 均为仿真时刻。created_at、updated_at、retry_at 和审计发生时间为真实时间。作息日期和本地时间分别用 DATE、TIME 存储。
- 配置采用 enabled 停用；固定站点不物理删除。任务、方案、批次通过状态收尾，历史快照不随改名变化。流水、失败尝试、审计只追加。配置修改关联审计记录。单机 Session 由应用管理。路网节点、道路及场景参数来自本地版本化资源。

### 2.1 公共字段组

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| id | ID | PK，自增 | 自增 | 组 R；未特别声明时使用。 |
| created_at | T | 非空 | CURRENT_TIMESTAMP(3) | 组 R；记录创建时刻。 |
| updated_at | T | 非空 | CURRENT_TIMESTAMP(3) | 组 M 额外字段，更新时自动刷新。 |
| version | ID | 非空 | 0 | 组 M 额外字段，写入时比较旧版本并递增。 |
| run_id | ID | FK simulation_run | 必填 | 组 S；限定仿真轮次。 |

M 包含 R。R+S 表示同时引入两组。每张表均有 id 主键。下文以英文列名定义物理字段，API 使用对应的小驼峰名。跨轮次关联在同一事务校验。审计身份由 operation_log.admin_id 指向账号，系统触发时为空。

## 3. 枚举与错误码字典

此节是 [API](API.md) 的唯一枚举定义。大小写固定；Q1 至 Q4 在数据库及 HTTP 传输中均用数字 1 至 4。

| 名称 | 允许值与语义 |
|---|---|
| Role | ADMIN 管理员兼调度员，单一预设账号 |
| Mode | AUTO 自动，MANUAL 手动 |
| Clock | STOPPED 已停止可续跑，RUNNING 运行，PAUSED 暂停，FAULTED 故障冻结 |
| EventKind | CLASS_START 上课，CLASS_END 下课，MEAL 饭点，LIBRARY_OPEN 开馆，LIBRARY_CLOSE 闭馆 |
| TargetMode | ABSOLUTE 直接指定，DELTA 相对基础目标调整 |
| BikeState | AT_STATION 站内，IN_TRANSIT 调度车载货；由持有方推导 |
| TruckState | IDLE 空闲，TO_PICKUP 空驶，LOADING 装车，IN_TRANSIT 载货，UNLOADING 卸车，BLOCKED 故障冻结 |
| Source | EVENT 作息，PATROL 巡检，REPORT 上报，MANUAL 主动发起，COMPENSATION 补偿 |
| TaskType | PRE_DISPATCH 事件预调度，REPLENISH 补车，COMPENSATE 反向搬运 |
| Reason | EVENT_WINDOW 事件生效，THRESHOLD 阈值，SHORTAGE_REPORT 缺口上报，SURPLUS_REPORT 积压上报，MANUAL_TASK 主动创建，MANUAL_INSPECTION 主动巡检，EVENT_RERUN 事件补跑，REVERSAL 撤销补偿 |
| Urgency | HIGH 高，LOW 低，NORMAL 事件常规 |
| TaskState | WAITING 等待，CLAIMED 已认领，EXECUTING 执行中，COMPLETED 已完成，CANCELLED 已取消，EXPIRED 已过期，FAILED 失败 |
| PlanState | PENDING 待接管，EXECUTING 执行中，SUCCESS 全部成功，PARTIAL_SUCCESS 部分成功，FAILED 零送达 |
| TripState | RESERVED 已预留，DEPARTED 已出发，COMPLETED 已完成，CANCELLED 已取消，BLOCKED 待处置 |
| Stage | LOAD 装车，UNLOAD 卸车 |
| BatchState | PENDING 待处理，PROCESSING 已领取，RETRY_WAIT 等待重试，SUCCESS 已提交，FAILED 终止失败，CANCELLED 取消 |
| Movement | INIT 初始化，RIDE 模拟骑行，LOAD 装车，UNLOAD 卸车 |
| ReverseState | REQUESTED 已登记，CANCELLED 已停止后续趟次，COMPENSATING 补偿中，COMPENSATED 已补足，PARTIAL 部分补偿，FAILED 无法补偿 |
| OpState | ACCEPTED 已受理，SUCCEEDED 成功，REJECTED 拒绝，FAILED 失败 |
| Priority | 1 临近截止预调度，2 高紧急实时，3 普通预调度，4 低紧急实时 |
| Phase | READY 等待推进，CLOCK 推进，TRANSPORT 运输，RETRY 到期重试，RIDE 骑行，EVENT 事件与巡检上报，DISPATCH 需求与派车，AUDIT 审计进度 |

来源记录首次触发者，类型决定调度规则，原因记录具体动作。EVENT 对应 EVENT_WINDOW；PATROL 对应 THRESHOLD；REPORT 对应两种上报；MANUAL 对应 MANUAL_TASK、MANUAL_INSPECTION、EVENT_RERUN；COMPENSATION 对应 REVERSAL。归并请求不覆盖原始来源，追加操作日志。积压上报本身不产生任务。实时任务无硬截止，补偿沿用仍生效的事件期限，否则按实时紧急度排序。

### 3.1 结果码

数值以 INT UNSIGNED 持久化和传输。操作失败码与调度结果用同一字典，正常查询包含失败批次时外层仍为 0。

| 分段 | HTTP 与代码 | 含义 |
|---|---|---|
| 成功 | 200、201、202 → 0 | 已完成或已受理，受理不代表送达 |
| 输入与访问 | 400 → 1001，401 → 1002，403 → 1003，404 → 1004，429 → 1005 | 参数无效、未登录、权限或 CSRF 拒绝、资源不存在、过频 |
| 冲突 | 409 → 2001、2002、2003、2004 | 版本过期、幂等键异参、状态或模式不允许、认领或资源冲突 |
| 调度 | 409 → 3001、3002、3003、3004、3005 | 无可用量或空位、路线不通、时间不足、冷却或事件接管、额度耗尽 |
| 恢复 | 409 → 4001、4002 | 批次不可重试或次数耗尽、补偿超过可撤销量 |
| 服务 | 503 → 5001、5002，500 → 5003 | 依赖未就绪、守恒异常冻结、未预期错误 |

## 4. 表清单与字段

共 17 张表。身份与校园配置见 4.1–4.5，模拟运行和车队见 4.6–4.8，调度见 4.9–4.14，转移、撤销和审计见 4.15–4.17。外键简写参照各小节表名。

### 4.1 admin_account · 管理员与角色（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| username | V(64) | 非空白，固定为 admin | 必填 | 登录名 |
| password_hash | V(255) | 非空 | 必填 | 密码摘要，禁止输出 |
| role | E(Role) | 固定角色 | ADMIN | 管理与调度共用 |
| enabled | B | 非空 | 1 | 允许登录 |

UQ(username)。空库首次启动创建 admin，从 CAMPUS_ADMIN_PASSWORD 读取非空密码，仅保存密码摘要。缺失时终止初始化，后续启动保留原摘要。应用不提供注册。

### 4.2 station · 站点（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| code | V(16) | 不可变 | 必填 | 校园站点编号 |
| name | V(64) | 非空白 | 必填 | 显示名称 |
| area | V(32) | 场景区域代码 | 必填 | 苑区 |
| node_code | V(32) | 路网节点 | 必填 | 锚定地图 |
| capacity | N | 大于 0 | 必填 | 车位上限 |

UQ(code)，UQ(node_code)，IX(area,name)。容量变更锁定库存与目标配置后检查。

### 4.3 station_policy · 目标与阈值（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| station_id | ID | FK station | 必填 | 一站一份 |
| base_target | N | 不超过容量 | 必填 | 基础目标 |
| urgent_pct | N | 小于 trigger_pct | 10 | 低于该值为高紧急 |
| trigger_pct | N | 小于 clear_pct | 20 | 低于该值告警 |
| clear_pct | N | 至多 100 | 40 | 达到即解除 |
| cooldown_minutes | N | 大于 0 | 10 | 仿真分钟 |

UQ(station_id)。校验 0 < urgent_pct < trigger_pct < clear_pct ≤ 100。百分比乘容量向上取整后，另须 0＜触发辆数＜解除辆数≤base_target≤capacity，修改容量时同查，违规 400/1001。日常保护基础目标。活动事件允许低于解除辆数，必须有方向、原因和合法容量。

### 4.4 campus_event · 校园作息（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| name | V(80) | 非空白 | 必填 | 事件名称 |
| kind | E(EventKind) | 非空 | 必填 | 作息类型 |
| local_time | TIME | 00:00:00 至 23:59:59 | 必填 | 校园当地截止时间 |
| weekdays | N | 1 至 127 | 必填 | 周一最低位，周日最高位 |
| enabled | B | 非空 | 1 | 启停，保留旧任务快照 |

IX(enabled,local_time)。假设作息按周重复，API 使用 1–7 的星期数组。按当地日期展开事件实例，跨午夜须检查次日窗口。

### 4.5 event_target · 事件与站点（R）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| event_id | ID | FK campus_event | 必填 | 所属事件 |
| station_id | ID | FK station | 必填 | 受影响站点 |
| target_mode | E(TargetMode) | 非空 | 必填 | 绝对或相对 |
| target_value | INT | 可为负调整量 | 必填 | 求值后在 0 至容量内 |
| direction | V(12) | SUPPLY 或 DEMAND | 必填 | 可供给或需要保有 |
| rationale | V(256) | 非空白 | 必填 | 事件流向与目标依据 |

UQ(event_id,station_id)，IX(station_id,event_id)。随父事件版本整体更新。串行检查同站同星期同截止时间的启用冲突，重叠窗口取最早截止。

### 4.6 simulation_run · 生成器配置与运行控制（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| active_slot | B | 可空，仅允许 1 或 NULL | NULL | 当前轮次占用 1，历史置空 |
| clock | E(Clock) | 非空 | STOPPED | 业务时钟（表列默认 STOPPED，标准场景初始化与重建落库写入 PAUSED） |
| mode | E(Mode) | 非空 | AUTO | 自动派车总开关 |
| mode_epoch | ID | 单调递增 | 0 | 切换时使旧发车授权过期 |
| sim_at | T | 非空 | 必填 | 已处理的仿真时刻 |
| speed | DECIMAL(8,2) | 大于 0 | 1.00 | 仿真秒与真实秒之比 |
| tick_seconds | N | 固定 60 | 60 | 骑行与巡检的业务间隔 |
| seed | BIGINT | 不可变 | 必填 | 随机种子 |
| scene_version | V(64) | 不可变 | 必填 | 本地场景和路网版本 |
| start_at | T | 不可变 | 必填 | 仿真起点 |
| scene_snapshot | JSON | 非空 | 必填 | 版本、初始站点、路网引用与参数；归档时附最后配置 |
| cursor_no | ID | 单调递增 | 0 | 最后提交的有序输入 |
| phase | E(Phase) | 非空 | READY | 同秒恢复点，见第 6 节 |
| config_version | ID | 单调递增 | 0 | 配置修改版本，与时钟进度分离 |
| step_target_sim_at | T | 可空 | NULL | 未完成单步的目标仿真时刻，推进完成后置空 |
| step_request_id | V(64) | 可空 | NULL | 未完成单步的操作编号，推进完成后置空 |
| last_code | N | 第 3.1 节 | 0 | 最近故障 |

UQ(active_slot)，IX(created_at)。只维护一条当前运行记录，停止保留原轮次。假设初始倍速为 1。模式、倍速、启动、暂停、停止与单步共用 config_version，控制变化或单步完成后递增。普通定时推进只递增 version。单步受理时将目标仿真时刻与操作编号写入 `step_target_sim_at`、`step_request_id`（`operation_log.detail` 同步留存审计副本）；异常恢复后推进到该目标即停并置空，不重新增加 60 秒。

### 4.7 station_inventory · 当前库存与告警（M+S）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| station_id | ID | FK station | 必填 | 持有方 |
| on_hand | N | 不超过站点容量 | 必填 | AT_STATION 数量 |
| reserved_out | N | ≤ on_hand | 0 | 已承诺取走 |
| reserved_in | N | ≤ 剩余车位 | 0 | 已承诺送入，含在途 |
| alert_open | B | 非空 | 0 | 滞回状态 |
| alert_cycle | ID | 单调递增 | 0 | 告警周期 |
| cooldown_until | T | 可空 | NULL | 允许新实时任务的时刻 |
| sim_at | T | 非空 | 必填 | 最近变更 |

UQ(run_id,station_id)。站点详情和全校汇总共用此索引。每轮按站点初始化。

### 4.8 dispatch_truck · 调度车与载货（M+S）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| code | V(16) | 非空 | 必填 | 车号 |
| area | V(32) | 可空 | NULL | 优先区域，空为全校 |
| capacity | N | 1 至 30 | 20 | 单趟上限 |
| enabled | B | 非空 | 1 | 参与分配 |
| state | E(TruckState) | 非空 | IDLE | 车辆阶段 |
| node_code | V(32) | 路网节点 | 必填 | 最近确定位置 |
| cargo | N | ≤ capacity | 0 | IN_TRANSIT 数量 |
| available_at | T | 非空 | 必填 | 最早可用时刻 |

UQ(run_id,code)，IX(run_id,enabled,state,available_at)。默认初始化 3 辆。启用数量由车辆记录推导。非空闲或载货时禁止停用和变更运力。

### 4.9 dispatch_task · 统一任务池（M+S）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| demand_key | V(160) | 轮次内唯一 | 必填 | 事件实例、告警周期或补偿分配键 |
| event_instance_id | V(96) | 可空，预调度必填 | NULL | 当地日期、事件 ID、窗口起止，跨午夜使用完整日期 |
| demand_round | N | ≥1 | 1 | 同一实例同站的新缺口序号 |
| source | E(Source) | 非空 | 必填 | 首次触发来源 |
| task_type | E(TaskType) | 非空 | 必填 | 需求类型 |
| reason | E(Reason) | 非空 | 必填 | 原因 |
| station_id | ID | FK station | 必填 | 送达站 |
| pickup_id | ID | 可空 FK station | NULL | 指定来源，补偿必填 |
| event_id | ID | 可空 FK campus_event | NULL | 事件关联 |
| priority | TINYINT UNSIGNED | 1 至 4 | 必填 | 数字越小越优先 |
| deadline | T | 可空 | NULL | 事件任务必填 |
| urgency | E(Urgency) | 非空 | 必填 | 紧急度 |
| state | E(TaskState) | 非空 | WAITING | 当前状态 |
| quantity | N | 正整数 | 必填 | 核定需求总量，含已送达 |
| delivered | N | ≤ quantity | 0 | 累计已卸车 |
| claimed_pending | N | 与 delivered 之和≤quantity | 0 | 已认领未完成，含冻结承诺 |
| truck_id | ID | 可空 FK dispatch_truck | NULL | 唯一当前认领者 |
| cancel_requested | B | 非空 | 0 | 当前趟后停止 |
| sim_at | T | 非空 | 必填 | 首次需求时刻 |
| result_code | N | 第 3.1 节 | 0 | 最近结果或未满足原因 |
| snapshot | JSON | 非空 | 必填 | 目标、配置版本与到期核算依据 |

UQ(run_id,demand_key)，UQ(run_id,station_id,event_instance_id,demand_round)，IX(run_id,state,priority,deadline)，IX(run_id,station_id,state)，IX(truck_id,state)。站点和仿真轮次提供隔离范围，事件需求键为 (eventInstanceId,demandRound)。非事件类实例留空，补偿按原分配和请求去重。终态可认领量为 0；其他任务为 quantity − claimed_pending − delivered。未完成分配持有期间仍须遵守唯一认领，禁止并发再领。归并时只更新自由余额，不重复减预留。snapshot 保存生成时刻、相关站点实物基线、目标和流水位置。

### 4.10 dispatch_plan · 方案（M+S）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| execution_key | V(128) | 轮次内唯一 | 必填 | 一次执行的稳定标识 |
| cycle_no | ID | 非空 | 必填 | 统一派车周期 |
| mode_epoch | ID | 非空 | 必填 | 授权版本 |
| source | E(Source) | 非空 | 必填 | 启动来源 |
| state | E(PlanState) | 非空 | PENDING | 方案结果 |
| claimed | N | 1 至 120 | 必填 | 本周期实际认领总量，取消不退额度 |
| delivered | N | ≤ claimed | 0 | 已卸车总量 |
| sim_at | T | 非空 | 必填 | 方案生成时间 |
| finish_at | T | 可空 | NULL | 结算时刻 |
| cancel_requested | B | 非空 | 0 | 关闭未发车授权 |
| result_code | N | 第 3.1 节 | 0 | 执行结果 |
| snapshot | JSON | 非空 | 必填 | 仅已认领分配的版本、授权、基线与全部趟次终态时的站点快照 |

UQ(run_id,execution_key)，UQ(run_id,cycle_no)，IX(run_id,state,created_at)。cycle_no 为仿真 UTC 秒数整除 60，按分钟边界统一认领。无认领不建方案。同周期不可拆单突破 120 辆。任务跨方案的实际份额查分配明细。全部趟次完成、取消或冻结并登记异常即按 delivered 与 claimed 结算，不等待任务余额。

### 4.11 dispatch_trip · 趟次（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| plan_id | ID | FK dispatch_plan | 必填 | 方案 |
| trip_no | N | 正整数 | 必填 | 方案内序号 |
| truck_id | ID | FK dispatch_truck | 必填 | 实际承运车 |
| active_truck_id | ID | 可空 FK dispatch_truck | NULL | 活动时等于 truck_id，结束释放 |
| pickup_id | ID | FK station | 必填 | 共同取车站 |
| state | E(TripState) | 非空 | RESERVED | 运输进度 |
| quantity | N | 1 至 30 | 必填 | 不超过车辆容量 |
| depart_at | T | 可空 | NULL | 实际出发 |
| eta | T | 非空 | 必填 | 最后一次卸车预计完成 |
| finish_at | T | 可空 | NULL | 实际结束 |
| distance_m | N | 非空 | 必填 | 含空驶和载货 |
| traveled_m | N | ≤ distance_m | 0 | 已行驶路段米数，按经过的边序号去重 |
| route | JSON | 非空 | 必填 | 节点、停靠顺序、路网版本和站名快照 |

UQ(plan_id,trip_no)，UQ(active_truck_id)，IX(truck_id,depart_at)。RESERVED、DEPARTED、BLOCKED 必须持有活动车号，其余状态置空。

### 4.12 trip_allocation · 趟次与任务分配（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| trip_id | ID | FK dispatch_trip | 必填 | 趟次 |
| task_id | ID | FK dispatch_task | 必填 | 原任务 |
| active_task_id | ID | 可空 FK dispatch_task | NULL | 活动时等于 task_id |
| station_id | ID | FK station | 必填 | 卸车站 |
| stop_no | N | 从 1 开始 | 必填 | 路线停靠序号 |
| quantity | N | 正整数 | 必填 | 分配数量 |
| delivered | N | ≤ quantity | 0 | 已卸数量 |
| eta | T | 非空 | 必填 | 本站预计卸完 |

UQ(trip_id,task_id)，UQ(active_task_id)，IX(task_id,trip_id)，IX(trip_id,stop_no)。同一任务同时至多一笔活动分配，趟末释放。不同任务可合趟，同站多份额合为一次卸车。

### 4.13 execution_batch · 独立提交单元（M）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| trip_id | ID | FK dispatch_trip | 必填 | 趟次 |
| stage | E(Stage) | 非空 | 必填 | 执行阶段 |
| stop_no | N | 装车 0，卸车 ≥1 | 必填 | 批次顺序 |
| station_id | ID | FK station | 必填 | 当前取送站 |
| quantity | N | 正整数 | 必填 | 本次变动数量 |
| due_at | T | 非空 | 必填 | 最早执行时间 |
| state | E(BatchState) | 非空 | PENDING | 当前处理状态 |
| retry_count | N | 0 至 3 | 0 | 首次之外已领取重试数 |
| retry_at | T | 可空 | NULL | 真实时间，允许下次重试 |
| result_code | N | 第 3.1 节 | 0 | 最近结果 |
| finish_at | T | 可空 | NULL | 成功或终止时间 |

UQ(trip_id,stage,stop_no)，IX(state,due_at)，IX(state,retry_at)。按趟次、阶段、站序幂等，重试沿用同一行。

### 4.14 batch_failure · 失败尝试（R）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| batch_id | ID | FK execution_batch | 必填 | 原批次 |
| attempt_no | N | 0 至 3 | 必填 | 0 首次，1–3 重试 |
| error_code | N | 第 3.1 节非零 | 必填 | 失败原因 |
| retryable | B | 非空 | 必填 | 是否属暂时故障 |
| detail | V(512) | 非空 | 必填 | 脱敏说明 |
| request_id | V(64) | 非空 | 必填 | 日志关联 |

UQ(batch_id,attempt_no)，IX(created_at)。只记录确定未提交的失败。

### 4.15 inventory_movement · 车辆转移与模拟运行流水（R+S）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| movement_key | V(160) | 轮次内唯一 | 必填 | 初始化站号、输入序号加行号或批次号 |
| kind | E(Movement) | 非空 | 必填 | 实物变化类型 |
| cursor_no | ID | 可空 | NULL | 生成器输入序号 |
| batch_id | ID | 可空 FK execution_batch | NULL | 调度执行时必填 |
| from_station_id | ID | 可空 FK station | NULL | 借车或装车来源 |
| to_station_id | ID | 可空 FK station | NULL | 初始化、归还或卸车目的 |
| truck_id | ID | 可空 FK dispatch_truck | NULL | 装卸车时必填 |
| quantity | N | 正整数 | 必填 | 转移量 |
| sim_at | T | 非空 | 必填 | 生效时刻 |
| balances | JSON | 非空 | 必填 | 各参与方前后数量、站名和版本快照 |

UQ(run_id,movement_key)，UQ(batch_id)，IX(run_id,from_station_id,sim_at)，IX(run_id,to_station_id,sim_at)，IX(run_id,cursor_no)。INIT 仅目的站；RIDE 起终站不同且无调度车；LOAD 仅来源站和车；UNLOAD 仅车和目的站。站点骑行曲线只统计 RIDE。

### 4.16 reversal · 撤销与补偿（M+S）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| request_key | V(128) | 非空 | 必填 | 同次请求分组 |
| line_no | N | 正整数 | 必填 | 逐分配处理 |
| admin_id | ID | FK admin_account | 必填 | 操作者 |
| plan_id | ID | 可空 FK dispatch_plan | NULL | 方案级请求 |
| task_id | ID | 可空 FK dispatch_task | NULL | 任务级请求，与 plan_id 二选一 |
| allocation_id | ID | 可空 FK trip_allocation | NULL | 补偿时必须指定已送达分配 |
| compensation_task_id | ID | 可空 FK dispatch_task | NULL | 反向任务 |
| quantity | N | 非负 | 0 | 仅停止后续趟次时为 0 |
| compensated | N | ≤ quantity | 0 | 反向送达量 |
| state | E(ReverseState) | 非空 | REQUESTED | 独立撤销结果 |
| reason_text | V(256) | 非空白 | 必填 | 人工说明 |
| result_code | N | 第 3.1 节 | 0 | 未补足原因 |

UQ(run_id,request_key,line_no)，UQ(compensation_task_id)，IX(allocation_id,state)，IX(plan_id,created_at)，IX(task_id,created_at)。按原分配锁定后校验已补偿量与未结束补偿承诺之和。

### 4.17 operation_log · 请求去重、上报与审计（R）

| 字段名 | 类型 | 约束 | 默认值 | 说明 |
|---|---|---|---|---|
| run_id | ID | 可空 FK simulation_run | NULL | 登录可无轮次 |
| admin_id | ID | 可空 FK admin_account | NULL | 未登录或系统为空 |
| request_id | V(64) | 非空 | 必填 | 关联请求与结果 |
| dedup_key | V(160) | 可空 | NULL | 仅首次受理行保存主体与操作键 |
| payload_hash | CHAR(64) | 可空 | NULL | 方法、路径、版本及规范化输入的摘要 |
| action | V(64) | 非空 | 必填 | 资源与操作名 |
| source | E(Source) | 可空 | NULL | 调度来源 |
| reason | E(Reason) | 可空 | NULL | 触发原因 |
| station_id | ID | 可空 FK station | NULL | 上报站点 |
| task_id | ID | 可空 FK dispatch_task | NULL | 关联任务 |
| plan_id | ID | 可空 FK dispatch_plan | NULL | 关联方案 |
| batch_id | ID | 可空 FK execution_batch | NULL | 关联批次 |
| state | E(OpState) | 非空 | 必填 | 受理或最终结果 |
| result_code | N | 第 3.1 节 | 0 | 结果码 |
| sim_at | T | 可空 | NULL | 业务发生时刻 |
| detail | JSON | 非空 | 必填 | 脱敏参数、变更、响应引用和身份类别 |

UQ(dedup_key)，IX(request_id,id)，IX(plan_id,created_at)，IX(run_id,station_id,reason,sim_at)，IX(admin_id,created_at)，IX(created_at,id)。首次受理与操作同提交；后续结果追加同 request_id 的新行。请求键按管理员隔离，系统键按轮次隔离。不可记录密码、Cookie 或 CSRF 值。detail 对单步保存目标时刻，对上报保存备注与归并结果，对写入保存可重放的资源引用。上报为候选提示，实时供给仍取库存与目标差额。

## 5. 关系与 ER 图

主干关系如下。省略各表重复的轮次外键和日志旁路引用，完整关系以第 4 节为准。

```mermaid
erDiagram
    admin_account o|--o{ operation_log : acts
    simulation_run ||--o{ station_inventory : owns
    station ||--o{ station_inventory : holds
    station ||--|| station_policy : configures
    campus_event ||--|{ event_target : sets
    station ||--o{ event_target : receives
    station ||--o{ dispatch_task : requests
    simulation_run ||--o{ dispatch_truck : operates
    dispatch_plan ||--o{ dispatch_trip : schedules
    dispatch_truck ||--o{ dispatch_trip : carries
    dispatch_trip ||--|{ trip_allocation : allocates
    dispatch_task ||--o{ trip_allocation : fulfills
    dispatch_trip ||--|{ execution_batch : commits
    execution_batch ||--o{ batch_failure : records
    execution_batch o|--o| inventory_movement : transfers
    trip_allocation o|--o{ reversal : compensates
    dispatch_task o|--o{ reversal : references
```

## 6. 库存、任务与并发

1. **唯一写入方**为模拟生成器（INIT、RIDE）和调度执行（LOAD、UNLOAD），共用库存服务。管理员上报、调整目标、暂停、补跑均不得直接写实物数量。AT_STATION 为 on_hand 合计，IN_TRANSIT 为 cargo 合计，两者恒为 720。预留永不重复计数。
2. **时钟**按仿真秒依次处理 CLOCK、TRANSPORT、RETRY、RIDE、EVENT、DISPATCH、AUDIT，再回 READY。骑行、事件巡检上报归并及新认领仅在分钟边界。输入按场景版本、种子、时刻和站序生成，禁止把新轮次 ID 混入随机数。游标随提交推进，暂停保留真实时间退避，恢复立即处理到期重试。
3. **短写锁**按当前轮次、任务、方案、车辆、趟次与批次、站点编号升序获取，相关写入比较 version 与原状态。读快照后在事务外运行 Dijkstra 路径查询和贪心排程。落库时复核时钟、模式授权、预计时间、可取实物和空位，条件不符返回 2001 或 2004 并重新读取。配置修改同样锁运行记录，避免改变承诺中的约束。
4. **去重**按 4.9 的事件需求键或站点和告警周期归并。终态后同窗再次出现新缺口才递增 demand_round，幂等键必须含需求轮次。取消记录带冷却及实例抑制标记，相同需求禁止自动重建。净缺口为目标减去 (on_hand − reserved_out + reserved_in) 后取非负。已装车时来源预留转实扣，目的预留直到卸车才释放。
5. **认领**在同一事务条件更新 WAITING 且无认领车的任务、IDLE 空车，写入唯一活动车号与活动任务号，预留取送资源。合趟须同源、同路、各站时间可行、装载合法且不延误优先任务；任一任务冲突则整次认领不生效。不同车辆只在趟次间调整顺序。车辆故障保持占用。
6. **任务迁移**：WAITING → CLAIMED → EXECUTING。趟末足量进入 COMPLETED，尚有有效缺口返回 WAITING。未出发释放认领后可重排、CANCELLED 或 EXPIRED；在途撤销只设置 cancel_requested，当前趟完成后停止余量。全部实际送达仍记 COMPLETED。不可恢复失败记 FAILED。终态不复用，补偿另建任务。

## 7. 事务、失败与补偿

- 方案 PENDING → EXECUTING → SUCCESS / PARTIAL_SUCCESS / FAILED。只按实际卸车量结算全部、部分、零送达。无可行方案只记原因。零交付的撤销经执行器接管后结算 FAILED，撤销事实另查 reversal。未发车授权受 mode_epoch 约束，已发车照常结束。
- 一次装车和每个目的站卸车分别提交。仅可按停靠顺序领取到期批次。领取由 PENDING 或 RETRY_WAIT 条件改为 PROCESSING；实际提交事务内更新实物、预留、流水、分配、任务、方案和成功审计，最后一站同步释放活动分配和车号。不得跨运输等待持锁。
- 失败事务结束后以独立事务追加 batch_failure，写入 RETRY_WAIT、retry_at 或 FAILED。人工与自动领取重试使用同一条件更新并递增 retry_count，按真实时间退避。首次加三次共最多四次。提交结果不明时先按 batch_id 查唯一流水和状态；恢复时对 PROCESSING 逐条核对，禁止重新执行已成功批次。暂停时不推进装卸。
- 重试耗尽且已经装车时车辆和趟次进入 BLOCKED，保留载货、目的预留及关联记录。异常登记后结算，禁止释放车号再次派车。未发车撤销的阶段置 CANCELLED。确认送达的分配可按剩余额度申请反向补偿，锁定原分配后创建 reversal 与 COMPENSATE 任务。已补数量与在办承诺合计不得超过原送达数量。

## 8. 索引与查询场景

| 查询 | 索引路径与补充排序 |
|---|---|
| 任务池 | dispatch_task(run_id,state,priority,deadline) 选取活动候选。每次排程先刷新临近截止优先级，组内按剩余缺口降序、创建时间和 id 升序稳定排序。 |
| 校园概览 | station_inventory(run_id,station_id) 与 dispatch_truck 按轮次一致读取，全校与单站共用同一快照。 |
| 方案进度 | dispatch_trip(plan_id,trip_no) 连接分配和批次。先分组再汇总，避免一对多连接重复累加。 |
| 审计追踪 | operation_log(plan_id,created_at) 和 (request_id,id) 连接受理及最终结果；日期按左闭右开查询。 |
| 重试与恢复 | execution_batch(state,retry_at) 仅取到期失败项，batch_failure(batch_id,attempt_no) 展开原因。 |

## 9. 轮次隔离与查询边界

simulation_run.id 对外为 roundId；run_id 为内部外键，scene_version 对外为 scenarioVersion。重建前检查管理员、确认标记、旧轮次和在途摘要，锁定运行记录后再次核对，原子归档旧轮次并初始化新轮次。只按当前轮次核算 720 辆。禁止修改归档数据。历史路线以 scene_snapshot 引用的版本和趟次节点序列回放。

候选车依次按完成时间升序、总距离升序、本区域优先、车辆编号升序、来源站编号升序。效果统计按架构 11.8，用分配关联的 LOAD、UNLOAD 与 traveled_m 归因，RIDE 和其他方案分别列示。

operation_log 的 dedup_key 只承担高风险写入去重；认领另有唯一活动分配与车辆约束。审计按 action、主体、真实与仿真时间查询；上报按站点、reason、处理结果查询；异步进度仅按 request_id 追踪运输执行及重试。配置更新检查资源 version；模式和仿真控制用 config_version；mode_epoch 仅用于发车授权。表间关系保持完整，不增加独立缓存或阶段恢复表。
