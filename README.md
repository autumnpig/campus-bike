# 校骑潮汐 · 校园共享单车高峰调度与仿真系统

以南京信息工程大学浦口校区为原型的校园共享单车高峰调度与仿真平台，采用 **Java 21 + Spring Boot 3.5 + MyBatis-Plus 3.5 + MySQL 8 + Vue 3 + ECharts** 单模块三层架构实现，支持校园路网与高峰骑行仿真、多车多趟动态派车、库存预占与守恒校验、以及离线地图监控与历史路线复盘。

---

## 一、核心功能与架构设计

1. **路网建模与确定性仿真**
   - 基于 [nuist-pukou-v1.json](backend/src/main/resources/scenarios/nuist-pukou-v1.json) 建模 **24 个站点（1440 个车位、720 辆单车）**、**24 栋楼宇**、**104 个路口**、**3 个车库**（共 **155 个节点、414 条有向边**）、**6 个作息事件**与 **6 个工作日高峰时段**（约 20% 跨苑骑行）。
   - 支持倍速推进（`1~3600` 可配）、单步 `+60s`、整分钟事件边界处理、固定随机种子复现及 **120 步内存快照回退（`STEP_BACK`）**。
2. **多车多趟调度规划引擎**
   - 启动时基于 `ShortestPathSolver`（Dijkstra）预计算全源最短路径矩阵，等长路径按节点编码字典序确定性打破。
   - `DispatchPlanner` 采用 **4 级优先级**（10 分钟内到期事件 > 紧急缺车 > 其他事件 > 普通缺车）与**分组束搜索（宽度 640）**，结合载重、装卸耗时与截止时间规划单趟多站配送。
   - 通过 `TidalRideFlow.netWithdrawals` 预判截止前学生净借出量，用于修正需求并保护供车库存；自动模式下每分钟结合在途车辆预计空闲位置与时间滚动重规划。
3. **库存预占与全链路守恒**
   - 派车时在事务内先记账供车站 `reserved_out` 与目的站 `reserved_in`，学生借还实时校验可用库存与空位（避免借空预留车辆或还满预留车位）。
   - 同站自动巡检与作息事件任务合并去重，并扣除待办人工上报量。
   - 装卸到站时在同一 `@Transactional` 事务中成对更新站点库存与车载货量并释放预留，全程保持 `SUM(station.on_hand) + SUM(dispatch_truck.cargo) === 720`；单实例下通过 `synchronized` 协调仿真时钟与控制入口。
4. **离线 SVG 监控与历史复盘**
   - 内置南信大浦口校区贴路折线底图（无需外网地图 Key），首页按需每秒轮询动态快照（页面不可见或已有在途请求时跳过）。
   - 按后端逐边里程插值与跨趟队列平滑播放调度车轨迹，联动 ECharts 单站借还趋势曲线与历史调度方案路线回放。

---

## 二、调度效率实测对比

在隔离双库环境下，使用固定随机种子 `20261219` 分别运行早课前（`07:29`）、午高峰（`11:55`）、晚高峰（`17:50`）3 个 1 小时窗口（每个窗口 60 次单步推进，207 笔学生骑行的时间与起终点逐条一致），对比基准贪心策略（`86a45ef`）与分组束搜索策略（`c2adab4`）：

| 指标 | 基准贪心策略 | 分组束搜索策略 | 变化 |
| --- | ---: | ---: | ---: |
| 实际送达量 | 155 辆 | 229 辆 | **+47.7%** |
| 完整计划里程 | 25,484 m | 15,443 m | **-39.4%** |
| 空驶里程 | 13,265 m | 6,904 m | **-48.0%** |
| 出车趟数 | 40 趟 | 23 趟 | **-42.5%** |
| 各窗口装载率 | 16.6% – 24.3% | 40.0% – 56.8% | 显著提升 |
| 全校累计缺车量 | 5,379 辆·分钟 | 4,714 辆·分钟 | **-12.4%** |
| 单次推进最长耗时（含网络与 DB） | 约 42 ms | 约 158 ms | 延迟换收益 |

- 优化版本重复运行 2 次，23 趟行程的路线、装载量与停靠时间逐条一致。
- 晚高峰 540 秒极限窗口内送达 32 辆，达到一车一趟独立枚举上界。
- 完整实验口径与分窗口明细见 [三个高峰场景的调度效率实测](docs/调度效率实测.md)。

---

## 三、技术栈

| 层级 | 技术选型 | 说明 |
| --- | --- | --- |
| 后端 | `Java 21` + `Spring Boot 3.5.16` | 单模块标准三层 Maven 工程 |
| 持久层 | `MyBatis-Plus 3.5.12` + `MySQL 8` | 单库 + 单份幂等 `schema.sql` 自动建表 |
| 会话鉴权 | `HttpSession` + `HandlerInterceptor` | 拦截 `/api/**`，放行 `/api/auth/login` 与 `/api/health` |
| 调度与仿真算法 | 纯 Java 包 `cn.campusbike.algorithm` | Dijkstra、分组束搜索、潮汐骑行模型 |
| 前端 | `Vue 3.5` + `Vite 8.4` + `vue-router 4.5` + `axios` + `reka-ui` | 纯 JavaScript + 原生 CSS，开发端口 `5173` 代理 `/api` 到 `8080` |
| 可视化 | 离线 SVG 校园地图 + `ECharts 6.1` + `lucide-vue-next` | 实时监控看板 + 单站借还趋势折线图 |
| 测试 | `JUnit`（`spring-boot-starter-test`）+ Node 内置 `node:test` | 后端算法/守恒单测 + 前端路网几何与动画单测 |

---

## 四、项目目录结构

```text
campus-bike/
├── .env.example                 # 单库 MySQL 连接示例（复制为 .env 使用）
├── AGENTS.md                    # Windows 本机原生自动部署说明
├── campus_bike.sql              # 演示数据库快照（停在 07:42，24 站 / 720 车）
├── run-demo.sh                  # macOS 一键启动脚本
├── deploy/                      # Windows 原生一键部署脚本
│   ├── native.ps1               # Start / Stop / Verify 入口
│   ├── windows-tools.ps1        # 运行环境检测与工具下载校验
│   ├── launch.mjs               # 进程启动管理
│   └── verify.ps1               # 健康检查、登录与数据守恒验收
├── docs/                        # 项目文档
│   ├── 调度效率实测.md           # 三高峰窗口对照实验明细
│   └── Windows部署.md           # Windows 原生部署与故障排查
├── backend/                     # 单模块 Spring Boot 后端（47 主 Java + 3 单测 + 3 资源）
│   ├── pom.xml
│   ├── mvnw / mvnw.cmd          # 内置 Maven Wrapper
│   └── src/
│       ├── main/java/cn/campusbike/
│       │   ├── CampusBikeApplication.java
│       │   ├── common/          # 统一响应、异常处理、密码与时间工具（5）
│       │   ├── config/          # 鉴权拦截、Web 配置、MyBatis-Plus、场景与初始化（5）
│       │   ├── algorithm/       # RoadGraph、ShortestPathSolver、DispatchPlanner、TidalRideFlow 等（5）
│       │   ├── entity/          # 9 张 MySQL 表实体类（9）
│       │   ├── mapper/          # 9 个 MyBatis-Plus BaseMapper（9）
│       │   ├── dto/             # 请求与响应 DTO（2）
│       │   ├── service/         # 仿真引擎、调度服务、首页快照、基础配置（4）
│       │   └── controller/      # 7 个 REST Controller（7）
│       ├── main/resources/
│       │   ├── application.yml
│       │   ├── schema.sql       # 9 张核心表幂等建表脚本
│       │   └── scenarios/nuist-pukou-v1.json
│       └── test/java/cn/campusbike/algorithm/
│           ├── ShortestPathSolverTest.java
│           ├── DispatchPlannerTest.java
│           └── RideFlowConservationTest.java
└── web/                         # Vue 3 纯 JS 前端（web/src 共 24 个源码文件）
    ├── package.json             # 6 个运行依赖 + 2 个构建依赖
    ├── vite.config.js           # 5173 端口 + /api -> 127.0.0.1:8080 代理
    ├── native.mjs               # Windows 原生模式数据库初始化与服务托管
    ├── tests/
    │   └── realRouteGeometry.test.js # 7 项路网投影、连续转弯与跨趟动画测试
    └── src/
        ├── main.js / App.vue
        ├── router/index.js      # 4 个路由与登录守卫
        ├── api/index.js         # axios 接口封装与 401 跳转
        ├── stores/appState.js   # 全局响应式状态
        ├── styles/main.css      # 原生 CSS 样式
        ├── data/                # 离线底图坐标与紧急度映射（2）
        ├── utils/               # 贴路展开、里程插值、跨趟动画与底图渲染（6）
        ├── components/          # 地图、趋势图、下拉控件、侧栏与事件弹窗（6）
        └── views/               # LoginView、DashboardView、StationsView、RecordsView（4）
```

---

## 五、快速开始

### 方式一：Windows 本机原生一键部署

可将下面这句话发送给能在目标电脑运行 PowerShell 的 Agent（按 [AGENTS.md](AGENTS.md) 执行）：

> 请在我的 Windows 电脑上部署 https://github.com/autumnpig/campus-bike

或已下载源码时，在项目根目录打开 PowerShell 执行：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Start
```

- 自动检测并按需下载校验 JDK 21、Node.js 24、MySQL 8，创建独立数据目录与随机凭据并导入 [campus_bike.sql](campus_bike.sql)。
- 首次启动从 **07:42** 暂停状态开始，登录账号 **`admin`**、密码 **`123456`**（仅供本机演示）。
- 复核状态或停止服务时将末尾参数分别改为 `Verify` 或 `Stop`。详细说明与排查见 [Windows 原生部署与排查](docs/Windows部署.md)。

<a id="manual-setup"></a>

### 方式二：手动部署（Windows / macOS / Linux）

#### 1. 环境准备

安装 **JDK 21**、**MySQL 8**、**Node.js 24** 与 **npm**，启动 MySQL 服务并确保 `8080`、`5173` 端口空闲。

```bash
java -version
mysql --version
node --version
npm --version
```

#### 2. 导入数据库快照

在包含 `campus_bike.sql` 的项目根目录执行导入（会创建 `campus_bike` 库、9 张表及 `07:42` 演示数据；**已有同名库时请先停止导入**）。

Windows PowerShell：

```powershell
cmd.exe /d /c "mysql --default-character-set=utf8mb4 -u root -p < campus_bike.sql"
if ($LASTEXITCODE -ne 0) { throw '导入失败，请检查 MySQL 提示并停止后续操作。' }
```

macOS / Linux：

```bash
mysql --default-character-set=utf8mb4 -u root -p < campus_bike.sql
```

导入后可执行以下查询确认，预期为 `PAUSED`、`2026-12-21 07:42:00`、`24`、`720`：

```sql
USE campus_bike;
SELECT clock, sim_at,
       (SELECT COUNT(*) FROM station) AS stations,
       (SELECT SUM(on_hand) FROM station) + (SELECT SUM(cargo) FROM dispatch_truck) AS bikes
FROM simulation_state WHERE id = 1;
```

#### 3. 配置本机连接

参考 `.env.example` 在项目根目录创建 `.env`（仅保存在本机，勿提交）：

```dotenv
DB_URL='jdbc:mysql://127.0.0.1:3306/campus_bike'
DB_USER='你的本机 MySQL 用户名'
DB_PASSWORD='你的本机 MySQL 密码'
SERVER_PORT=8080
```

#### 4. 启动后端与前端

macOS / Linux：

```bash
# 终端 1：后端
cd backend && SERVER_ADDRESS=127.0.0.1 ./mvnw spring-boot:run

# 终端 2：前端
cd web && npm ci && npm run dev
```

Windows PowerShell：

```powershell
# 窗口 1：后端
cd backend
$env:SERVER_ADDRESS = '127.0.0.1'
.\mvnw.cmd spring-boot:run

# 窗口 2：前端
cd web
npm.cmd ci
npm.cmd run dev
```

浏览器打开 `http://127.0.0.1:5173`，使用 **`admin` / `123456`** 登录。macOS 环境就绪后也可直接执行 `./run-demo.sh` 启动（保留演示数据时勿传 `--reset-db`）。

---

## 六、自动化测试

- **后端单元测试**（不依赖 MySQL，覆盖 `ShortestPathSolverTest`、`DispatchPlannerTest`、`RideFlowConservationTest`）：

  ```bash
  # macOS / Linux
  ./backend/mvnw -f backend/pom.xml test

  # Windows PowerShell
  .\backend\mvnw.cmd -f backend\pom.xml test
  ```

- **前端几何与动画测试**（7 项，校验米制投影、有向道路长度、连续转弯、跨趟必经卸车站及高峰流向）：

  ```bash
  node --test web/tests/realRouteGeometry.test.js
  ```

---

## 七、数据库表结构（9 张核心表）

建表脚本位于 [schema.sql](backend/src/main/resources/schema.sql)，统一使用 `InnoDB` + `utf8mb4`：

| 表名 | 用途 | 关键字段 |
| --- | --- | --- |
| `sys_admin` | 管理员账号 | `username`, `password_hash`（加盐 SHA-256，预置 `admin/123456`）, `role` |
| `simulation_state` | 全局仿真时钟（固定 `id=1`） | `clock`, `mode`, `sim_at`, `start_at`, `speed`, `cursor_no` |
| `station` | 24 个站点配置与实时库存 | `code`, `name`, `area`, `capacity`, `base_target`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open` |
| `campus_event` | 作息事件配置 | `code`, `name`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json` |
| `dispatch_truck` | 3 辆调度车配置与状态 | `code`, `area`, `capacity`, `enabled`, `state`, `node_code`, `cargo`, `active_trip_id` |
| `dispatch_task` | 统一调度任务池 | `source`, `task_type`, `station_id`, `priority`, `urgency`, `quantity`, `delivered`, `state` |
| `dispatch_plan` | 调度方案汇总 | `source`, `state`, `total_bikes`, `delivered_bikes`, `total_distance_m`, `sim_at` |
| `dispatch_trip` | 调度趟次与路线明细 | `plan_id`, `trip_no`, `truck_id`, `pickup_station_id`, `dropoff_station_id`, `quantity`, `distance_m`, `traveled_m`, `route_json`, `stops_json` |
| `ride_record` | 学生骑行记录 | `from_station_id`, `to_station_id`, `quantity`, `sim_at` |

---

## 八、REST API 概览（16 个核心接口）

- **统一响应**：`{ "code": 0, "message": "ok", "data": ... }`（成功 `code=0`，未登录返回 HTTP `401` + `code=401`，业务冲突 `code=409`）。
- **鉴权规则**：基于 `HttpSession` + `AuthInterceptor`，仅放行 `POST /api/auth/login` 与健康探活 `GET /api/health`。

| 序号 | 方法与路径 | 说明 | 核心参数 / 返回要点 |
| --- | --- | --- | --- |
| 1 | `POST /api/auth/login` | 管理员登录 | `{ username, password }` -> `{ id, username, role }` |
| 2 | `POST /api/auth/logout` | 退出登录 | 清除 Session -> `null` |
| 3 | `GET /api/auth/me` | 获取当前登录用户 | 未登录返回 HTTP 401 -> `{ id, username, role }` |
| 4 | `GET /api/map` | 静态校园路网数据 | 155 个节点、414 条有向边和片区范围 |
| 5 | `GET /api/dashboard` | 首页实时快照 | `simulation`、`conservation(720)`、`summary`、`stations`、`trucks`、`tasks`、`activeTripRoutes` |
| 6 | `POST /api/simulation/control` | 仿真控制 | `{ action: START\|PAUSE\|STEP\|STEP_BACK\|RESET\|CONFIG, speed: 1~3600, mode: AUTO\|MANUAL, targetTime }` |
| 7 | `POST /api/dispatch/report` | 人工缺口上报 | `{ stationId, quantity, urgency, note }` -> `TaskItem` |
| 8 | `POST /api/dispatch/execute` | 执行调度规划并派车 | 可选 `{ taskIds }`（空则调度全部 `WAITING` 任务）-> `PlanItem` |
| 9 | `GET /api/dispatch/plans` | 调度记录查询 | Query：`source`, `state`, `keyword` -> `PlanItem[]` |
| 10 | `GET /api/stations` | 站点列表查询 | Query：`area`, `keyword` -> `StationItem[]` |
| 11 | `PUT /api/stations/{id}` | 更新站点容量与阈值 | `{ name, capacity, baseTarget, urgentPct, triggerPct, clearPct }` -> `StationItem` |
| 12 | `GET /api/stations/{id}/rides` | 单站借还趋势数据 | `{ stationId, stationCode, stationName, items: [{ simAt, out, in }] }` |
| 13 | `GET /api/events` | 作息事件列表 | `EventItem[]` |
| 14 | `POST /api/events` | 新增作息事件 | `{ name, kind, localTime, leadMinutes, weekdays, enabled, targets }` -> `EventItem` |
| 15 | `PUT /api/events/{id}` | 编辑 / 启停作息事件 | 同上（另提供 `DELETE /api/events/{id}`） |
| 16 | `PUT /api/trucks/{id}` | 配置调度车 | `{ area, capacity, enabled }` -> `TruckItem`（另提供 `GET /api/trucks`） |

> 补充：免登录健康探活接口 `GET /api/health` 返回 `{ "code": 0, "message": "ok", "data": { "ready": true } }`。

---

## 九、相关文档

- [三个高峰场景的调度效率实测](docs/调度效率实测.md)
- [Windows 原生部署与排查](docs/Windows部署.md)
- [Agent 自动部署说明](AGENTS.md)
