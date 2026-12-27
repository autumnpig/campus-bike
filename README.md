# 校骑潮汐 · 校园共享单车潮汐调度系统

面向高校校园早/午/晚高峰潮汐用车场景的共享单车仿真与智能调度系统（以南京信息工程大学浦口校区为原型），采用清晰标准的 **Spring Boot 3.5 + MyBatis-Plus 3.5 + MySQL 8 + Vue 3 (纯 JavaScript) + ECharts** 架构实现，无多余企业级中间件依赖，适合课程设计与毕业答辩演示。

## Windows 一键部署

将下面这句话发给能在这台电脑上运行 PowerShell 的 Agent。

> 请在我的 Windows 电脑上部署 https://github.com/autumnpig/campus-bike

Agent 请按 [AGENTS.md](AGENTS.md) 执行。默认使用本机原生部署，无需 Docker。脚本自动补装缺少的工具、导入 [campus_bike.sql](campus_bike.sql)、启动项目、验证登录并打开网页。首次运行需要联网。若 Windows 提示安装 Visual C++ 运行库，请本人确认。

已经下载源码时，可在项目根目录打开 PowerShell 执行以下命令。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Start
```

使用 **admin / 123456** 登录。首次启动从 **07:42** 的暂停状态开始。再次启动会保留进度。停止时将命令末尾的 `Start` 改为 `Stop`。详见 [Windows 部署与排查](docs/Windows部署.md)。

## 手动部署

按照[手动部署教程](#manual-setup)导入根目录的 [campus_bike.sql](campus_bike.sql)，即可从 **07:42** 的暂停状态继续演示。快照包含站点配置、调度任务、调度方案、行程和骑行记录。系统登录账号为 `admin`，密码为 `123456`，仅供本机演示。

## 可选的 Docker 部署

根目录的 `启动项目.bat`、`停止项目.bat` 和 `重置数据.bat` 专用于 [Docker 部署](docs/Windows部署.md#docker)。该方式使用独立数据卷，首次启动从 **07:29** 的初始场景开始。

---

## 一、系统核心亮点

1. **真实校园路网与潮汐仿真**使用 `nuist-pukou-v1.json` 场景数据，覆盖三苑的 **24 个站点**、**1440 个车位**、**720 辆单车**、**104 个路口**、**414 条有向边**、**6 个校园作息事件**与 **3 辆调度车**。地图按当前时段的起终点权重估算苑内学生流向，骑行记录按实际完成的借还车统计。
2. **全程 720 辆单车严格守恒**：实时监控并校验 `站点在桩总数 (SUM station.on_hand) + 调度车在途货量 (SUM dispatch_truck.cargo) === 720`，装车、在途、卸车与骑行全链路守恒。
3. **Dijkstra 最短路与车队调度**使用 414 条有向边构建全源距离矩阵，支持自动（`AUTO`）与手动（`MANUAL`）派车。调度程序结合学生骑行需求，统一规划多辆调度车的多趟行程，支持一趟配送多个站点。参见[三个场景的调度效率实测](docs/调度效率实测.md)。
4. **高精度离线 SVG 校园地图 + 实时动画**：无需外网地图 Key，内置南信大浦口校区贴路折线底图，实时展示站点水位预警、调度车贴路行驶动画与进度插值，配合 ECharts 单站借还趋势曲线。
5. **标准轻量前后端架构**：
   - 后端单模块标准三层结构（47 个主 Java 文件），使用轻量 `HttpSession` + `HandlerInterceptor` 鉴权，零 Spring Security / Flyway 冗余配置。
   - 前端纯 JS + 原生 CSS（21 个源码/配置文件），零 TypeScript / Tailwind / 代码生成器负担，代码打开即懂。

---

## 二、技术栈一览

| 层级 | 技术选型 | 说明 |
| --- | --- | --- |
| 后端框架 | Spring Boot `3.5.16` (JDK 21) | 单模块标准 Maven 工程 |
| 持久层 | MyBatis-Plus `3.5.12` + MySQL 8 | 单个数据库 + 单份幂等 `schema.sql` 自动建表 |
| 会话鉴权 | `HttpSession` + `HandlerInterceptor` | 拦截 `/api/**`，放行登录与健康检查，预置 `admin / 123456` |
| 核心算法 | 自研纯 Java 算法包 `cn.campusbike.algorithm` | Dijkstra 最短路、距离矩阵、车队多趟束搜索、潮汐骑行模型 |
| 前端框架 | Vue `3.5` + Vite `8` + `vue-router` + `axios` | 纯 JavaScript + 原生 CSS，开发端口 `5173` 代理 `/api` 到 `8080` |
| 数据可视化 | 自绘离线 SVG 校园地图 + ECharts `6` + `lucide-vue-next` | 实时地图监控 + 单站借还趋势折线图 |

---

## 三、项目目录结构

```text
campus-bike/
├── .env.example                 # 单库 MySQL 连接示例（复制为 .env 使用）
├── run-demo.sh                  # 一键启动脚本（MySQL + 后端 8080 + 前端 5173）
├── README.md                    # 项目说明与答辩指南
├── backend/                     # 标准单模块 Spring Boot 后端（47 Java + 3 单测 + 3 资源）
│   ├── pom.xml                  # 单模块依赖（web + mybatis-plus + mysql + test）
│   ├── mvnw / mvnw.cmd          # 内置 Maven Wrapper
│   └── src/
│       ├── main/java/cn/campusbike/
│       │   ├── CampusBikeApplication.java   # 启动类（自动读取根目录 .env、开启定时仿真）
│       │   ├── common/          # Result 统一响应、异常拦截、加盐 SHA-256 密码与时间工具（5）
│       │   ├── config/          # AuthInterceptor、WebConfig、MyBatis-Plus、场景加载与首次初始化（5）
│       │   ├── algorithm/       # RoadGraph、ShortestPathSolver、DispatchPlanner、TidalRideFlow 等（5）
│       │   ├── entity/          # 9 张 MySQL 表对应实体类（9）
│       │   ├── mapper/          # 9 个 MyBatis-Plus BaseMapper 接口（9）
│       │   ├── dto/             # ApiRequests / ApiResponses 前后端传输对象（2）
│       │   ├── service/         # 仿真引擎、调度服务、首页快照、基础配置服务（4）
│       │   └── controller/      # 7 个 REST Controller（覆盖 16 个核心接口 + /api/health）（7）
│       ├── main/resources/
│       │   ├── application.yml  # 端口、单库数据源与 schema.sql 自动初始化配置
│       │   ├── schema.sql       # 9 张核心表幂等建表脚本 + 预置 admin/123456
│       │   └── scenarios/nuist-pukou-v1.json # 南信大浦口校区路网、站点、事件与车队场景
│       └── test/java/cn/campusbike/
│           ├── ShortestPathSolverTest.java   # Dijkstra 最短路与 24 站距离矩阵测试
│           ├── DispatchPlannerTest.java      # 车队多趟调度与多站配送测试
│           └── RideFlowConservationTest.java # 潮汐骑行与 720 辆单车守恒测试
└── web/                         # 极简 Vue 3 纯 JS 前端（21 个核心文件）
    ├── package.json             # 仅 5 个运行依赖 + 2 个构建依赖
    ├── vite.config.js           # 5173 端口 + /api -> 127.0.0.1:8080 代理
    ├── index.html
    └── src/
        ├── main.js / App.vue    # 入口与顶部导航布局
        ├── router/index.js      # 4 个路由与 /api/auth/me 登录守卫
        ├── api/index.js         # 单个 axios 文件集中封装全部 16 个接口与 401 跳转
        ├── stores/appState.js   # 轻量响应式全局状态
        ├── styles/main.css      # 原生 CSS 配色与通用组件样式
        ├── data/nuistRealMap.js # 南信大离线底图与贴路坐标几何数据
        ├── utils/               # 贴路展开、车辆插值、投影与底图渲染（5 个 JS）
        ├── components/          # CampusMapSvg、StationRidesChart、抽屉与事件弹窗（5 个组件）
        └── views/               # LoginView、DashboardView、StationsView、RecordsView（4 个页面）
```

---

<a id="manual-setup"></a>

## 四、手动部署（无需 Docker）

### 1. 准备本机环境

下载并解压仓库源码。在包含 `campus_bike.sql`、`backend` 和 `web` 的项目根目录打开终端。安装 JDK 21、MySQL 8 服务端与命令行客户端、Node.js 24 和 npm，启动 MySQL 服务。以下命令以 Windows PowerShell 为例。

```powershell
java -version
mysql --version
node --version
npm.cmd --version
```

项目自带 Maven Wrapper，首次运行要联网下载依赖。请确保本机的 8080 和 5173 端口可用。

### 2. 首次启动前导入数据库

使用具备建库权限的本机 MySQL 账号。下例使用 `root`，按提示输入自己的 MySQL 密码。SQL 文件会创建 `campus_bike` 数据库、9 张表和演示数据。**无需预先建库，已有同名库时请停止导入。** 若需保留已有数据库并单独导入快照，请在 SQL 副本中将 `CREATE DATABASE` 和 `USE` 的库名改为同一个新名称，并同步修改下一节的连接地址。

Windows PowerShell 中执行以下命令，使用 `cmd.exe` 处理文件输入。

```powershell
cmd.exe /d /c "mysql --default-character-set=utf8mb4 -u root -p < campus_bike.sql"
if ($LASTEXITCODE -ne 0) { throw '导入失败，请检查 MySQL 提示并停止后续操作。' }
```

macOS 或 Linux 终端使用以下命令。

```bash
mysql --default-character-set=utf8mb4 -u root -p < campus_bike.sql
```

也可用 Navicat 或 MySQL Workbench 打开并执行完整 SQL 文件，选择 UTF-8 编码，遇到错误立即停止。请勿启用忽略错误或强制继续执行。

导入后可在数据库客户端执行以下查询，预期结果为 `PAUSED`、`2026-12-21 07:42:00`、24 个站点和 720 辆单车。

```sql
USE campus_bike;
SELECT clock, sim_at,
       (SELECT COUNT(*) FROM station) AS stations,
       (SELECT SUM(on_hand) FROM station) + (SELECT SUM(cargo) FROM dispatch_truck) AS bikes
FROM simulation_state WHERE id = 1;
```

### 3. 配置本机连接

在项目根目录新建 `.env`。如已有配置，保留原文件并核对以下字段。填写自己电脑上的 MySQL 账号和密码，确保该账号有权在目标库中建表和读写数据。`.env` 只保存在本机。

```dotenv
DB_URL='jdbc:mysql://127.0.0.1:3306/campus_bike'
DB_USER='你的本机 MySQL 用户名'
DB_PASSWORD='你的本机 MySQL 密码'
SERVER_PORT=8080
```

若使用了其他 MySQL 端口或库名，请修改 `DB_URL`。已有同名系统环境变量时，后端会优先读取系统环境变量。

### 4. 启动后端和前端

在项目根目录的第一个 PowerShell 窗口启动后端，保持窗口打开。

```powershell
cd backend
$env:SERVER_ADDRESS = '127.0.0.1'
.\mvnw.cmd spring-boot:run
```

在项目根目录的第二个 PowerShell 窗口启动前端。

```powershell
cd web
npm.cmd ci
npm.cmd run dev
```

macOS 或 Linux 用户在 `backend` 目录执行 `SERVER_ADDRESS=127.0.0.1 ./mvnw spring-boot:run`，在 `web` 目录依次执行 `npm ci` 和 `npm run dev`。也可以在 IntelliJ IDEA 中使用 JDK 21 运行 `CampusBikeApplication`，将环境变量 `SERVER_ADDRESS` 设为 `127.0.0.1`。

### 5. 登录和再次启动

打开 `http://127.0.0.1:5173`，使用系统账号 **admin** 和密码 **123456** 登录。首次导入后应显示 07:42、24 个站点和 3 辆调度车。若显示 07:29，请核对后端连接的数据库名称和导入结果。

在两个窗口分别按 `Ctrl+C` 停止服务。再次运行时只需启动 MySQL、后端和前端，无需重复导入。依赖没有变化时可跳过 `npm ci`。macOS 已配置本机环境后，也可以在根目录执行 `./run-demo.sh` 启动。请勿对保留演示数据的库使用 `--reset-db`，该参数会清空数据库中的表。

### 6. 运行后端核心单元测试

单元测试不依赖 MySQL，可独立验证 Dijkstra 最短路、车队调度与 720 辆单车守恒。

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home ./backend/mvnw -f backend/pom.xml test
```

---

## 五、MySQL 9 张核心表速查

建表脚本位于 [schema.sql](backend/src/main/resources/schema.sql)，全部使用 `InnoDB` + `utf8mb4`：

| 表名 | 用途 | 关键字段 |
| --- | --- | --- |
| `sys_admin` | 管理员账号表 | `username`, `password_hash`（加盐 SHA-256，预置 `admin/123456`）, `role` |
| `simulation_state` | 全局仿真时钟状态（固定 `id=1`） | `clock`, `mode`, `sim_at`, `start_at`, `speed`, `cursor_no` |
| `station` | 24 个校园站点配置与实时库存 | `code`, `name`, `area`, `capacity`, `base_target`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open` |
| `campus_event` | 作息事件配置（早课/午休/放学等） | `code`, `name`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json` |
| `dispatch_truck` | 3 辆调度车配置与实时状态 | `code`, `area`, `capacity`, `enabled`, `state`, `node_code`, `cargo`, `active_trip_id` |
| `dispatch_task` | 统一调度任务池 | `source`, `task_type`, `station_id`, `priority`, `urgency`, `quantity`, `delivered`, `state` |
| `dispatch_plan` | 调度方案汇总 | `source`, `state`, `total_bikes`, `delivered_bikes`, `total_distance_m`, `sim_at` |
| `dispatch_trip` | 调度趟次明细与贴路路径 | `plan_id`, `trip_no`, `truck_id`, `pickup_station_id`, `dropoff_station_id`, `quantity`, `distance_m`, `traveled_m`, `route_json`, `stops_json` |
| `ride_record` | 学生潮汐骑行记录（驱动借还曲线） | `from_station_id`, `to_station_id`, `quantity`, `sim_at` |

---

## 六、REST API 速查表（16 个核心接口）

- **统一返回格式**：`{ "code": 0, "message": "ok", "data": ... }`（成功 `code=0`，未登录返回 HTTP `401` + `code=401`，业务冲突 `code=409`）。
- **鉴权说明**：基于 `HttpSession` + `AuthInterceptor`，仅放行 `POST /api/auth/login` 与免登录探活 `GET /api/health`。

| 序号 | 方法与路径 | 说明 | 核心请求参数 / 返回要点 |
| --- | --- | --- | --- |
| 1 | `POST /api/auth/login` | 管理员登录 | `{ username, password }` -> `{ id, username, role }` |
| 2 | `POST /api/auth/logout` | 退出登录 | 清除 Session -> `null` |
| 3 | `GET /api/auth/me` | 获取当前登录用户 | 未登录返回 HTTP 401 -> `{ id, username, role }` |
| 4 | `GET /api/map` | 静态校园路网数据 | 155 个节点、414 条有向边和片区范围，供 `CampusMapSvg` 使用 |
| 5 | `GET /api/dashboard` | 首页实时快照（每秒轮询） | `simulation`、`conservation(720)`、`summary`、`stations`、`trucks`、`tasks`、`activeTripRoutes` |
| 6 | `POST /api/simulation/control` | 仿真控制 | `{ action: START\|PAUSE\|STEP\|RESET\|CONFIG, speed: 1\|10\|60, mode: AUTO\|MANUAL, targetTime }` |
| 7 | `POST /api/dispatch/report` | 人工缺口上报 / 新增任务 | `{ stationId, quantity, urgency, note }` -> `TaskItem` |
| 8 | `POST /api/dispatch/execute` | 执行调度规划并派车 | 可选 `{ taskIds }`（空则调度全部 `WAITING` 任务）-> `PlanItem`（含 `trips`） |
| 9 | `GET /api/dispatch/plans` | 调度记录查询 | Query：`source`, `state`, `keyword` -> `PlanItem[]`（含每趟站点路径与 `stops`） |
| 10 | `GET /api/stations` | 站点列表查询 | Query：`area`, `keyword` -> `StationItem[]` |
| 11 | `PUT /api/stations/{id}` | 更新站点容量与阈值 | `{ name, capacity, baseTarget, urgentPct, triggerPct, clearPct }` -> `StationItem` |
| 12 | `GET /api/stations/{id}/rides` | 单站借还趋势数据 | `{ stationId, stationCode, stationName, items: [{ simAt, out, in }] }` |
| 13 | `GET /api/events` | 作息事件列表 | `EventItem[]`（含关联目标站点 `targets`） |
| 14 | `POST /api/events` | 新增作息事件 | `{ name, kind, localTime, leadMinutes, weekdays, enabled, targets }` -> `EventItem` |
| 15 | `PUT /api/events/{id}` | 编辑 / 启停作息事件 | 同上（后端另提供 `DELETE /api/events/{id}` 删除） |
| 16 | `PUT /api/trucks/{id}` | 配置调度车 | `{ area, capacity, enabled }` -> `TruckItem`（后端另提供 `GET /api/trucks` 查询） |

> 补充：免登录健康探活接口 `GET /api/health` 返回 `{ "code": 0, "message": "ok", "data": { "ready": true } }`。

---

## 七、核心算法与答辩 3 分钟演示讲稿

### 核心算法原理（答辩常问点）

1. **Dijkstra 最短路与距离矩阵（`ShortestPathSolver`）**：
   - 启动时从 `nuist-pukou-v1.json` 载入 414 条有向边，使用 Dijkstra 算法预计算任意两个节点间的最短路。前端根据 `nodeIds` 逐段拼接底图折线，按照 `edgeLengthsM` 和 `traveledM` 定位调度车。每个底图单位对应 1.566 米，场景坐标以左下角为原点。
   - 在项目根目录执行 `node --test web/tests/realRouteGeometry.test.js` 可以检查节点坐标、道路长度、站点和车库之间的路线、卸车位置以及三个预设时段的学生流向。
2. **按优先级规划车队多趟行程（`DispatchPlanner`）**
   - 同站巡检与事件需求共用一条自动任务，扣除在途预留量和待办人工上报量。按未来骑行的净借出量修正事件需求和可调库存。
   - 依次最大化十分钟内到期的事件、紧急缺车、其他事件和普通缺车的计划送达量。同等送达量下，比较整支车队的行驶时间、空驶时间、出车次数、缺车等待时间及最后一趟的完成时间。
   - 束搜索同时比较多车并行和单车多站配送，每段使用校园最短路，逐站核算装卸时间与截止时间。自动模式每分钟结合在途车预计空闲的位置和时间重新规划，只派出当前批次。
3. **潮汐骑行仿真与 720 辆单车守恒（`TidalRideFlow` + `SimulationService`）**：
   - 后台 `@Scheduled(fixedDelay = 1000)` 根据仿真倍速（1x / 10x / 60x）推进虚拟时钟：早高峰宿舍区（西苑/中苑）流向教学楼，午休教学楼流向食堂与宿舍，晚高峰回流宿舍。
   - 每次骑行成对扣减起点 `on_hand`、增加终点 `on_hand`；每次调度车装车同步扣减供车站 `on_hand` 并增加 `truck.cargo`，到达后卸入目标站 `on_hand` 并清零 `cargo`——从数学上保证 `atStation + inTransit === 720` 永不漂移。

### 答辩 3 分钟现场演示流程

- **0:00 - 0:35｜登录与全景介绍（调度首页）**：
  - 使用 `admin / 123456` 登录，展示南信大浦口校区地图与车辆统计。导入演示快照后从 `07:42` 继续，使用初始场景时从 `07:29` 开始。两种情况下均可核对 24 个站点的在桩车辆与调度车在途货量合计为 **720 辆**。
- **0:35 - 1:30｜潮汐仿真与自动/手动调度闭环**：
  - 在底部控制条切到 `60x` 倍速并点击**开始仿真**，演示宿舍区借车量上升、教学区积压与缺口预警点亮。
  - 切换到**手动模式**，在右侧任务池点击**人工上报缺口**（例如给缺车站点上报 10 辆紧急需求），再点击**执行调度**。查看车队调度方案，观察调度车沿校园道路行驶、装车、逐站卸车。站点库存与在途货量合计保持 **720** 辆。
  - 再切回 **自动模式**，说明系统能够根据作息事件提前量自动触发预调度。
- **1:30 - 2:20｜站点管理、借还曲线与车队配置（站点管理页）**：
  - 切换到「站点管理」，筛选片区并选中热门站点，展示 **ECharts 借还趋势折线图**；演示修改站点预警阈值、启停作息事件及调整调度车容量。
- **2:20 - 3:00｜调度记录追溯与架构总结（调度记录页）**：
  - 切换到「调度记录」，按来源筛选刚生成的调度方案，展开趟次详情展示**起点 → 终点、搬运量、总里程与途经站点路径列表**。
  - 收尾总结：单模块 Spring Boot + MyBatis-Plus + 纯 JS Vue 3，结构清晰、算法独立可测（可展示 `mvnw test` 全绿）、全程 720 守恒无漂移。
