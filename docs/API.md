# 校骑潮汐｜管理与调度 API

## 1. 文档信息与已确认约束

| 版本 | 日期 | 状态 | 基础路径 | 配套文档 |
|---|---|---|---|---|
| 1.0 | 2026-12-19 | 契约以 openapi.yaml 为唯一真相源 | /api/v1 | [OpenAPI](openapi.yaml)、[数据库设计](DATABASE.md)、[PRD](PRD.md)、[架构](ARCHITECTURE.md) |

> **契约权威说明**：全量 HTTP 路径、请求头、字段结构与状态码以 [docs/openapi.yaml](openapi.yaml) 为**唯一真相源**；本文档仅作鉴权、幂等时序、业务状态流转与全局错误码补充说明。

沿用 DATABASE.md 第 1 节五项已确认规则。A1 保留管理员手动发起，禁止逐单确认和直接改库存。A2 积压上报只标记候选来源，匹配已有缺口。A3 单车按站内与在途聚合记账。A4 允许跨区，完成时间与里程相同时优先取车站所属区域。A5 人工与自动重试合计最多 3 次，耗尽后仅保留异常记录和待处置载货。

## 2. 通用契约

- HTTP REST，路径均相对 /api/v1，正文使用 UTF-8 JSON。GET 只读，POST 创建资源或发起受控动作，PATCH 局部修改，未传字段保持原值，只有明确可空的字段允许置空。拒绝未声明字段。数据库主键为正十进制字符串，计数和配置版本为整数。requestId、eventInstanceId、地图编号和 transportVersion 均按字符串原样传递。数据库下划线名称对应小驼峰属性。
- 所有正常响应包含 code、message、requestId、data。失败时 data 可为 null，字段校验信息可放入 data.fields。HTTP 201 表示资源已创建，202 表示请求已持久化并受理。任务和方案状态单独读取。响应头 X-Request-Id 与 requestId 相同。布尔值使用 true 或 false。PATCH 至少提交一项允许修改的属性。
- 会话由 Spring Security 管理。先请求 CSRF 凭据，浏览器携带 HttpOnly 会话 Cookie 和写请求头 X-CSRF-TOKEN；登录后刷新 CSRF 凭据，退出使会话失效。仅角色 ADMIN（管理员兼调度员）可操作。内部定时器无公开身份入口。由服务器确定操作者和来源。
- 带键写请求必须使用 Idempotency-Key（假设 UUID 字符串）。按账号与键唯一，比较方法、路径、版本和规范化请求摘要。相同输入返回原操作编号和资源引用，不重新执行；同键异参返回 2002。重复请求先检查当前权限，再查去重记录，再检查业务版本。响应未知时用原键重发相同请求；已知 requestId 可查询操作结果。技术故障尚未受理时允许同键重试。
- 普通配置更新只需 If-Match，值为最近读取的带双引号版本号。一般资源使用 version；模式和仿真控制使用 configVersion。版本缺失为 1001，旧版本为 2001。同步返回新版本，生效时刻见 PRD 7.6。HTTP 超时、页面响应和重试计时按真实秒，业务按仿真秒。
- **假设**：分页参数 page 从 1 开始，size 默认 20、上限 100，sort 使用字段名加 asc 或 desc，例如 createdAt,desc。响应为 items、page、size、total。默认创建时间倒序、id 倒序；任务池默认排程顺序。只允许表中声明的排序字段及 id，最后按 id 稳定排序。列表未命中返回空数组。
- 真实时间和仿真时间均使用带偏移的 ISO 8601。from、to 按真实创建时间左闭右开；simFrom、simTo 按仿真时间左闭右开。校园时区 Asia/Shanghai，作息 localTime 使用 HH:mm:ss，weekdays 从周一 1 到周日 7。距离为米，持续时间为秒，百分比为整数，数量为整辆。默认查询当前轮次，历史列表支持 roundId（数据库 run_id）。归档轮次仅可读取。

成功示例：

```json
{"code":0,"message":"已受理","requestId":"r71","data":{"id":"71","state":"PENDING"}}
```

失败示例：

```json
{"code":2001,"message":"配置已变更，请重新读取","requestId":"r72","data":{"configVersion":8}}
```

### 2.1 错误码

与 DATABASE.md 第 3.1 节一一对应。下表按段列出完整集合。各接口表只补充主要业务错误。所有接口均可能返回 1001、1005、5001、5003；管理接口另有 1002、1003；路径资源不存在为 1004；带键接口均可能返回 2002，带版本接口均可能返回 2001。守恒异常冻结写入时返回 5002。

| 分段 | HTTP | 代码与含义 |
|---|---|---|
| 成功 | 200、201、202 | 0 成功或受理 |
| 输入与访问 | 400、401、403、404、429 | 1001 参数无效，1002 未登录或登录失败，1003 权限或 CSRF 拒绝，1004 资源不存在，1005 过频 |
| 并发 | 409 | 2001 版本过期，2002 幂等键异参，2003 状态或模式不允许，2004 认领或资源冲突 |
| 调度 | 409 | 3001 无可用量或空位，3002 路线不通，3003 时间不足，3004 冷却或事件接管，3005 额度耗尽 |
| 恢复 | 409 | 4001 不可重试或已耗尽，4002 超出可撤销量 |
| 服务 | 503、500 | 5001 依赖未就绪，5002 守恒异常冻结，5003 未预期错误 |

已受理后才发现的业务阻碍通过 resultCode 返回。成功读取失败记录时外层仍为 0。枚举只在 DATABASE.md 第 3 节定义；以下示例是契约示例，不代表运行记录。

### 2.2 阅读接口表

| 标记 | 解释 |
|---|---|
| 公开、管理 | 无需登录、需要 ADMIN 会话。写入均检查 CSRF。 |
| 读、键、版、键版、归并、会话 | 天然只读、幂等键、仅版本、幂等键加版本、按需求合并且每次留痕、会话动作。 |
| 请求 | 路径花括号为必填 ID。GET 列出查询参数，其余列出 JSON 正文。问号表示可选。分页指第 2 节通用参数。 |
| 示例 | 仅展示 data 的关键字段，默认 HTTP 200。列表省略分页元数据时仍遵守统一分页格式。无请求体标为“无”。 |

## 3. 认证、会话与健康

全量接口的机器可读契约见 [OpenAPI](openapi.yaml)。

首次空库启动创建 admin，从 CAMPUS_ADMIN_PASSWORD 读取非空密码，缺失时终止初始化。后续启动保留原密码摘要。禁止通过 HTTP 初始化账号。

登录成功后更换会话编号并作废登录前的 CSRF 凭据。默认同一请求来源每 60 秒最多提交 10 次登录校验，可通过 `campus.identity.login-window-seconds` 与 `campus.identity.login-max-attempts` 配置。

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| GET /auth/csrf | 获取写入凭据 | 公开 | 无 | `{"header":"X-CSRF-TOKEN","token":"…"}` | 5001 | 读 | 登录前后均可 |
| POST /auth/login | 建立会话 | 公开 | username、password | `{"id":"1","role":"ADMIN"}` | 1002、1003 | 会话，非幂等 | 账号启用，失败不泄露账号存在性 |
| GET /auth/me | 当前身份 | 管理 | 无 | `{"id":"1","username":"admin","role":"ADMIN"}` | 1002 | 读 | 有效会话 |
| POST /auth/logout | 退出 | 管理 | 无 | `{"loggedOut":true}` | 1002 | 会话，效果幂等 | 再次调用可返回未登录，后台继续 |
| GET /health | 读取就绪状态 | 公开 | 无 | `{"ready":true}` | 5001、5002 | 读 | 无；只公开是否就绪 |

## 4. 站点、库存与阈值

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| GET /stations | 站点筛选 | 管理 | keyword?、area?、分页 | `{"items":[{"id":"7","name":"滨江楼"}]}` | 1001 | 读 | 无 |
| GET /stations/{id} | 查看站点和版本 | 管理 | 无 | `{"id":"7","capacity":60,"version":2}` | 1004 | 读 | 无 |
| PATCH /stations/{id} | 修改站名、容量 | 管理 | name?、capacity?，至少一项 | `{"id":"7","version":3}` | 1001、2004 | 版 | 容量须覆盖实物、预留车位及所有目标，同时复核阈值 |
| GET /inventory | 首页一致快照 | 管理 | stationId?、roundId? | `{"atStation":712,"inTransit":8,"total":720,"items":[{"stationId":"7","onHand":14,"reservedIn":8,"reservedOut":0,"target":22,"gap":0}]}` | 5002 | 读 | 全校汇总不随站点筛选改变 |
| GET /stations/{id}/rides | 模拟借还曲线 | 管理 | simFrom、simTo、roundId? | `{"items":[{"simAt":"2026-12-21T07:40:00+08:00","out":1,"in":0}]}` | 1001 | 读 | 仅统计 RIDE，按仿真分钟升序 |
| GET /stations/{id}/policy | 查询目标、阈值与冷却 | 管理 | 无 | `{"baseTarget":24,"urgentPct":10,"triggerPct":20,"clearPct":40,"cooldownMinutes":10,"version":1}` | 1004 | 读 | 无 |
| PATCH /stations/{id}/policy | 更新站点规则 | 管理 | baseTarget?、urgentPct?、triggerPct?、clearPct?、cooldownMinutes? | `{"version":2,"triggerPct":20}` | 1001、2004 | 版 | 百分比按容量向上取整，0＜触发量＜解除量≤基础目标≤容量；违规 400/1001 |

库存持有语义使用 BikeState。atStation 为全校 onHand 合计，inTransit 为车载总量。可用量按 onHand − reservedOut + reservedIn 计算，gap 为目标减可用量后的非负数。不得在请求中提交库存、载货量或预留量。

## 5. 校园事件与调度车

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| GET /events | 检索作息 | 管理 | kind?、enabled?、stationId?、分页 | `{"items":[{"id":"4","kind":"CLASS_START","enabled":true}]}` | 1001 | 读 | 无 |
| GET /events/{id} | 读取目标配置 | 管理 | 无 | `{"id":"4","localTime":"08:00:00","weekdays":[1,2,3,4,5],"targets":[{"stationId":"1","targetMode":"ABSOLUTE","targetValue":24,"direction":"SUPPLY","rationale":"宿舍余量可调出"},{"stationId":"2","targetMode":"DELTA","targetValue":2,"direction":"DEMAND","rationale":"早课集中借车"}],"version":1}` | 1004 | 读 | 无 |
| POST /events | 新增事件 | 管理 | name、kind、localTime、weekdays、targets、enabled? | 201 `{"id":"4","version":0}` | 1001、2004 | 键 | 至少一站，启用时同站同日同截止不得冲突 |
| PATCH /events/{id} | 修改事件或启停 | 管理 | 新增字段任选，targets 传入时完整替换 | `{"enabled":false,"version":2}` | 1001、2004 | 版 | 下次事件检查释放停用事件未出发占用，在途继续 |
| GET /trucks | 车队状态与配置 | 管理 | area?、enabled?、state?、分页 | `{"items":[{"id":"2","capacity":20,"area":"WEST","state":"IDLE","cargo":0,"version":1}]}` | 1001 | 读 | 无 |
| POST /trucks | 增加运力 | 管理 | code、nodeCode、area?、capacity? | 201 `{"id":"4","state":"IDLE","capacity":20}` | 1001、2004 | 键 | 起点必须在路网，车号唯一，初始空载 |
| PATCH /trucks/{id} | 设置容量、优先区、启停 | 管理 | capacity?、area?、enabled? | `{"id":"2","capacity":18,"version":2}` | 1001、2003 | 版 | 仅空闲且空载，容量 1–30，不可停用最后一辆 |

kind 取 EventKind。targets 每项必含 stationId、targetMode（ABSOLUTE 或 DELTA）、targetValue、direction（SUPPLY 或 DEMAND）、rationale。按绝对覆盖或相对基础值调整，事件可低于解除量，必须说明原因且在容量内。配置同步返回，下一次事件检查生效。启用车辆默认 3 辆，area 为空表示全校。

## 6. 实时上报、巡检与总开关

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| POST /reports | 上报缺口或积压 | 管理 | stationId、reason、note? | `{"taskId":null,"disposition":"RECORDED_ONLY","resultCode":0,"detail":"手动模式已登记"}` | 1001、3004 | 归并 | 同步登记 SHORTAGE_REPORT 或 SURPLUS_REPORT，手动模式只登记 |
| POST /inspections | 主动巡检一次 | 管理 | stationId?，省略为全校 | `{"checked":24,"shortages":2}` | 2003、3004 | 归并 | 运行期间同步检查，自动模式将结果纳入分钟归并，手动模式不派车 |
| GET /dispatch-mode | 读取派车开关 | 管理 | 无 | `{"mode":"AUTO","modeEpoch":3,"configVersion":6}` | 5001 | 读 | 无 |
| PATCH /dispatch-mode | 暂停或恢复自动调度 | 管理 | mode | `{"mode":"MANUAL","modeEpoch":4,"configVersion":7}` | 2001、2003 | 版 | 仅实际切换递增授权版本；在途完成，未出发旧授权失效 |

告警按站点独立处理，默认低于 20% 触发，低于 10% 为高紧急，达到 40% 解除。任务结束后冷却 10 个仿真分钟。已有任务合并上报，切勿将上报量累加为库存。活动事件站点关联事件，积压上报只登记可选来源。没有新任务时 taskId 可为空，处理说明随响应同步返回。

### 6.1 来源与原因映射

| 入口 | source | reason | 任务语义 |
|---|---|---|---|
| 作息自动触发 | EVENT | EVENT_WINDOW | PRE_DISPATCH |
| 自动巡检 | PATROL | THRESHOLD | REPLENISH |
| 管理员上报 | REPORT | SHORTAGE_REPORT、SURPLUS_REPORT | 缺口可触发 REPLENISH，积压只记录来源 |
| 主动创建或巡检 | MANUAL | MANUAL_TASK、MANUAL_INSPECTION | REPLENISH 或仅登记 |
| 预调度补跑 | MANUAL | EVENT_RERUN | PRE_DISPATCH |
| 反向补偿 | COMPENSATION | REVERSAL | COMPENSATE |

表中为新建时的来源。已存在的需求保留首次来源，后续触发另记审计。补偿仍关联有效事件时采用该事件期限，否则按实时紧急度排队。

## 7. 统一任务池与失败批次

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| GET /tasks | 查询任务池 | 管理 | state?、source?、taskType?、priority?、stationId?、truckId?、roundId?、分页，sort 可选 deadline 或 createdAt | `{"items":[{"id":"31","state":"WAITING","priority":3}]}` | 1001 | 读 | 默认先按优先级 |
| GET /tasks/{id} | 查询任务、认领和各次分配 | 管理 | 无 | `{"id":"31","state":"EXECUTING","truckId":"2","allocations":[{"id":"51","tripId":"41","quantity":8}]}` | 1004 | 读 | 历史可查 |
| POST /tasks | 主动发起单站补车 | 管理 | stationId、note? | 201 `{"id":"32","source":"MANUAL","reason":"MANUAL_TASK","state":"WAITING"}` | 2003、3001、3004 | 键 | 运行中，按实时缺口核算；活动事件使用补跑，禁止自定库存或认领车辆 |
| POST /tasks/{id}/cancel | 停止任务或补偿已送达部分 | 管理 | reasonText、compensate | `{"requestKey":"v1","state":"REQUESTED"}` | 2003、4002 | 键 | 同步记录，合趟只处理本任务 |
| GET /batches/{id} | 查询执行阶段及尝试历史 | 管理 | 无 | `{"id":"61","stage":"UNLOAD","state":"RETRY_WAIT","retryCount":0,"failures":[{"attemptNo":0,"errorCode":5001}]}` | 1004 | 读 | 仅展示脱敏原因 |
| POST /batches/{id}/retry | 人工领取一次失败批次重试 | 管理 | 无 | 202 `{"id":"61","state":"PROCESSING","retryCount":1}` | 2003、2004、4001 | 键 | 仅 RETRY_WAIT、退避已到、运行中且未耗尽；与自动重试互斥 |

### 7.1 任务池典型响应

```json
{
  "code":0,"message":"查询成功","requestId":"r90",
  "data":{"page":1,"size":20,"total":1,"items":[{
    "id":"31","roundId":"1","source":"EVENT","taskType":"PRE_DISPATCH",
    "eventInstanceId":"20261221-4-0730-0800","demandRound":1,
    "reason":"EVENT_WINDOW","stationId":"2","pickupId":null,
    "priority":3,"urgency":"NORMAL","deadline":"2026-12-21T08:00:00+08:00",
    "simAt":"2026-12-21T07:30:00+08:00","createdAt":"2026-12-19T15:01:00+08:00",
    "state":"WAITING","quantity":8,"claimedPending":0,"delivered":0,"claimable":8,
    "truckId":null,"cancelRequested":false,"resultCode":0
  }]}
}
```

任务 claimable 为 quantity − claimedPending − delivered，终态为 0。仍有活动分配时不得被另一辆车同时认领。事件实例由日期、事件 ID 与窗口确定，按 roundId 和站点隔离 (eventInstanceId,demandRound)，首次为 1，终态后新缺口递增。取消后的相同需求禁止自动重建。优先级依次为临近截止事件、高紧急实时、普通事件、低紧急实时。车辆按完成时间、总距离、本区优先、车号、来源站号排序。

## 8. 方案、进度与撤销

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| GET /plans | 查询方案 | 管理 | state?、source?、from?、to?、roundId?、分页 | `{"items":[{"id":"71","state":"EXECUTING","claimed":8}]}` | 1001 | 读 | 无 |
| GET /plans/{id} | 查询方案与路线 | 管理 | 无 | `{"id":"71","trips":[{"id":"41","truckId":"2","pickupId":"1","distanceM":1500,"allocations":[{"taskId":"31","stopNo":1,"stationId":"7","quantity":8}]}]}` | 1004 | 读 | 使用建单时路线和站名 |
| GET /plans/{id}/progress | 查询送达与异常 | 管理 | 无 | `{"id":"71","state":"EXECUTING","claimed":8,"delivered":0,"inTransit":8}` | 1004 | 读 | 以已提交阶段为准 |
| POST /plans/pre-dispatch | 主动发起或补跑事件 | 管理 | eventId、localDate | `{"items":[{"stationId":"2","demandRound":1,"taskId":"31"}]}` | 2003、2004、3003、3005 | 键 | 同步登记，按站点返回需求引用，运行中、事件启用、窗口内并校验供给，进入统一分钟调度 |
| POST /plans/{id}/revoke | 撤销方案 | 管理 | reasonText、compensate | `{"requestKey":"v2","state":"REQUESTED"}` | 2003、4002 | 键 | 同步登记，只影响原方案分配，反向运输另行追踪 |
| GET /reversals/{requestKey} | 追踪撤销及反向任务 | 管理 | 无 | `{"requestKey":"v2","lines":[{"lineNo":1,"allocationId":"51","compensationTaskId":"39","state":"COMPENSATING","quantity":8,"compensated":0}]}` | 1004 | 读 | 原任务和方案结果保留 |

### 8.1 方案进度典型响应

```json
{
  "code":0,"message":"查询成功","requestId":"r94",
  "data":{"id":"71","state":"EXECUTING","claimed":8,"delivered":0,
    "inTransit":8,"remaining":8,"cancelRequested":false,"resultCode":0,
    "trips":[{"id":"41","state":"DEPARTED","truckId":"2",
      "batches":[{"id":"60","stage":"LOAD","stopNo":0,"state":"SUCCESS"},
                 {"id":"61","stage":"UNLOAD","stopNo":1,"state":"PENDING"}]}]}
}
```

claimed 是当分钟实际认领量，合计上限 120 辆，不含未来估算。delivered 只统计实际卸车。remaining = claimed − delivered，含在途。全部已认领趟次终态即结算，未认领量跨方案留池。成功批次禁止重做，失败批次复用原 id，自动与人工最多重试 3 次，含首次最多 4 次尝试。

**撤销语义**：compensate 必填。false 只停止未出发部分，已出发的趟次继续到达。true 另对申请时已送达且可撤销的份额申请反向搬运。当前在途部分送达后可另行申请。无可停任务且无可补数量时返回 4002。已承诺和已完成的补偿不得重复申请。每条撤销记录保留原分配编号与反向任务编号，受相同库存、限额、时间和授权校验。

## 9. 审计、操作结果与模拟生成器

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| GET /audit-logs | 查询脱敏审计 | 管理 | planId?、taskId?、requestId?、action?、from?、to?、roundId?、分页 | `{"items":[{"id":"91","planId":"71","action":"LOAD","state":"SUCCEEDED","resultCode":0}]}` | 1001 | 读 | 无删除入口 |
| GET /operations/{requestId} | 核实异步或超时结果 | 管理 | 无 | `{"requestId":"r93","state":"SUCCEEDED","planId":"71","resultCode":0}` | 1004 | 读 | 查询最近操作结果，运输进度另查方案 |
| GET /simulation | 查询生成器配置与状态 | 管理 | 无 | `{"roundId":"1","clock":"RUNNING","simAt":"2026-12-21T07:30:00+08:00","speed":1,"tickSeconds":60,"configVersion":4}` | 5001 | 读 | 故障时仍可查最近提交点 |
| PATCH /simulation/config | 调整实际更新频率 | 管理 | speed，正数，最多两位小数 | `{"speed":60,"tickSeconds":60,"configVersion":5}` | 1001、2003 | 版 | 非故障；下次推进生效 |
| POST /simulation/start | 启动或恢复 | 管理 | 无 | `{"clock":"RUNNING","configVersion":6}` | 2003、5002 | 键版 | STOPPED 或 PAUSED，先核对守恒 |
| POST /simulation/pause | 暂停仿真 | 管理 | 无 | `{"clock":"PAUSED","configVersion":7}` | 2003 | 键版 | RUNNING，完成正在提交的短事务后冻结 |
| POST /simulation/stop | 停止调度时钟与生成器 | 管理 | 无 | `{"clock":"STOPPED","configVersion":8}` | 2003 | 键版 | RUNNING 或 PAUSED，保留轮次与载货，不清空库存 |
| POST /simulation/step | 手动推进一次 | 管理 | 无 | `{"clock":"PAUSED","simAt":"2026-12-21T07:31:00+08:00","configVersion":9}` | 2003、2004、5002 | 键版 | 仅 PAUSED，推进 60 个仿真秒并处理所有到期阶段，结束仍暂停 |

**假设**：初始 speed 为 1，每 60 个仿真秒发生一次骑行和巡检，实际更新间隔为 60 / speed 秒。停止释放定时驱动，暂停保留单步能力。单步只授权本次推进，遵守自动开关。模式与仿真控制共用 configVersion，控制变化或单步完成后递增，定时推进不改变该版本。FAULTED 必须恢复数据一致性并经启动检查，不提供强制解除接口。

## 10. 调度时序与状态机

### 10.1 自动预调度

```mermaid
sequenceDiagram
    participant C as 仿真时钟
    participant E as 事件服务
    participant Q as 统一任务池
    participant P as 排程器
    participant X as 执行器
    C->>E: 截止前30分钟检查
    E->>E: 读取站点目标和已承诺数量
    E->>Q: 按事件实例归并净缺口
    Q->>P: 获取任务和空车快照
    P->>P: 最短路和多趟时间窗校验
    alt 模式允许且资源有效
        P->>X: 认领车辆与任务并预留
        X->>X: 到期分批装车和卸车
        X->>Q: 更新送达量并释放认领
    else 不可行或版本冲突
        P->>Q: 保留原因与剩余需求
    end
```

### 10.2 实时补车

```mermaid
sequenceDiagram
    participant C as 巡检或管理员
    participant R as 实时服务
    participant Q as 统一任务池
    participant X as 执行器
    C->>R: 分钟巡检或缺车上报
    alt 站点存在活动事件
        R->>Q: 关联事件并复核缺口
    else 无活动事件
        R->>R: 检查滞回与冷却及净缺口
        alt 自动模式且允许补车
            R->>Q: 按告警周期归并
            Q->>X: 按优先级和可用运力派车
            X->>Q: 趟末重排或结束并进入冷却
        else 手动模式或被抑制
            R-->>C: 返回登记结果与原因
        end
    end
```

### 10.3 方案执行状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> EXECUTING : 执行器接管
    EXECUTING --> EXECUTING : 下一批或重试未提交批次
    EXECUTING --> SUCCESS : 全部送达
    EXECUTING --> PARTIAL_SUCCESS : 结束时部分送达
    EXECUTING --> FAILED : 结束时零送达
    SUCCESS --> [*]
    PARTIAL_SUCCESS --> [*]
    FAILED --> [*]
```

任务状态与方案状态独立。任务从 WAITING 经 CLAIMED 到 EXECUTING，趟末返回 WAITING 或进入 COMPLETED、CANCELLED、EXPIRED、FAILED。终态不重开。撤销由 ReverseState 单独追踪，补偿使用新任务。重试耗尽时载货和预留保持可追溯，故障车不得再次派出。

## 11. 禁止的操作

不提供管理员盘点写库存、指定车载量、修改任务状态、强制抢占认领、人工确认执行、重做整个已执行方案或删除历史的接口。系统自动派车与管理员主动发起均通过统一任务池；手动上报不等于主动发车。后台唯一库存写入来源为模拟生成器与调度执行。浏览器不能冒充定时器或提交系统身份。

## 12. 首页、地图、效果与场景重建

| 方法与路径 | 用途 | 鉴权 | 请求 | 响应示例 | 主要错误 | 幂等 | 状态限制 |
|---|---|---|---|---|---|---|---|
| GET /dashboard | 同一快照聚合时钟、模式、站点库存、车辆、任务与在途摘要 | 管理 | roundId? | `{"roundId":"1","total":720,"inTransit":8,"configVersion":6,"transportVersion":"a3"}` | 5002 | 读 | 冻结时可查最后提交点，历史轮次只读 |
| GET /map | 离线地图 | 管理 | roundId? | `{"nodes":[{"id":"S01","x":100,"y":600}],"edges":[{"from":"S01","to":"B01","lengthM":10}]}` | 1004 | 读 | 可回看归档轮次 |
| GET /trips/{id}/route | 回放趟次 | 管理 | 无 | `{"nodeIds":["S01","B01"],"edgeLengthsM":[10],"distanceM":10}` | 1004 | 读 | 使用趟次原版本，支持未完路线 |
| GET /plans/{id}/effects | 读取四项指标 | 管理 | 无 | `{"planId":"71","baselineShortageStations":1,"finalShortageStations":1,"attributableShortageStations":0,"baselineTotalGap":8,"finalTotalGap":3,"attributableTotalGap":0,"completionRate":1,"traveledM":900,"stations":[]}` | 2003 | 读 | 仅结算后提供最终对比 |
| GET /simulation/rounds | 查询当前与归档轮次列表 | 管理 | 分页 | `{"items":[{"roundId":"1","active":true,"scenarioVersion":"nuist-pukou-v1","clock":"PAUSED"}]}` | 1001 | 读 | 用于只读回放与轮次切换 |
| POST /simulation/rounds | 确认并开启新一轮 | 管理 | roundId、transportVersion、scenarioVersion、startAt?、confirmed | 201 `{"roundId":"2","clock":"PAUSED"}` | 1001、2001、2003、2004 | 键版 | 必须先核对首页在途摘要，明确 confirmed=true，再次校验一致才生效 |

地图返回 scenarioVersion、nodes（稳定字符串编号、类型、x、y）、edges（端点、通行方向、米数）、stations（站号、节点及绑定）、buildings、areas。路线返回相同版本、依次经过的节点、边长及总米数，地图对象编号按 [SCENARIO](SCENARIO.md)。效果返回每站需求生成与方案终态的仿真时刻、固定目标、前后数量、本站本方案装卸净变化、其他方案及 RIDE 净变化，完成率取 0 至 1。

重建默认标准起点，指定 startAt 须为场景允许时刻。transportVersion 标识在途任务、预留、载货及冻结摘要，发生变化时返回 2004 并要求重新查看。服务端同步归档、初始化、写审计。重复请求返回同一新轮次。禁止通过旧轮次请求执行或补偿。只有运输和批次重试需要异步追踪；执行与认领使用内部周期键和唯一分配约束，普通上报与巡检直接返回结果。
