import axios from "axios";

/**
 * 统一 HTTP 客户端：
 * - baseURL 指向 /api（由 Vite 代理到本地 Spring Boot 8080 端口）
 * - withCredentials: true 自动携带 HttpSession Cookie
 * - 统一解包后端 Result<T> ({ code, message, data })
 * - 遇到 401 自动回调未登录处理函数并跳转 /login
 */
const http = axios.create({
  baseURL: "/api",
  withCredentials: true,
  timeout: 15000,
});

let unauthorizedHandler = null;

/** 注册全局 401 未登录跳转处理器（由 router/index.js 注入） */
export function setUnauthorizedHandler(fn) {
  unauthorizedHandler = fn;
}

function buildError(message, code, status) {
  const err = new Error(message || "请求失败");
  err.code = code;
  err.status = status;
  return err;
}

http.interceptors.response.use(
  (response) => {
    const body = response.data;
    if (body && typeof body === "object" && typeof body.code === "number") {
      if (body.code === 0) {
        return body.data;
      }
      if (body.code === 401 && !response.config?.skipAuthRedirect) {
        unauthorizedHandler?.();
      }
      return Promise.reject(
        buildError(body.message || "请求失败", body.code, response.status),
      );
    }
    return body;
  },
  (error) => {
    const status = error.response?.status;
    const body = error.response?.data;
    const message =
      (body && typeof body === "object" && body.message) ||
      (status === 401 ? "登录已失效，请重新登录" : error.message || "网络请求失败");

    if (status === 401 && !error.config?.skipAuthRedirect) {
      unauthorizedHandler?.();
    }
    return Promise.reject(buildError(message, body?.code ?? status, status));
  },
);

/* ======================== 1. 认证接口（3 个） ======================== */

/** 1. 管理员登录 */
export function login(username, password) {
  return http.post(
    "/auth/login",
    { username, password },
    { skipAuthRedirect: true },
  );
}

/** 2. 退出登录 */
export function logout() {
  return http.post("/auth/logout");
}

/** 3. 获取当前登录管理员 */
export function getMe(options = {}) {
  return http.get("/auth/me", options);
}

/* ======================== 2. 地图与首页快照（2 个） ======================== */

/** 4. 获取南信大静态路网与站点拓扑 */
export function getMap() {
  return http.get("/map");
}

/** 5. 获取调度首页完整快照（仿真状态、720 守恒、站点、车辆、任务、在途路线） */
export function getDashboard() {
  return http.get("/dashboard");
}

/* ======================== 3. 仿真控制（1 个） ======================== */

/**
 * 6. 控制仿真时钟与运行参数
 * @param {object} payload - { action: 'START'|'PAUSE'|'STEP'|'RESET'|'CONFIG', speed?, mode?, targetTime? }
 */
export function controlSimulation(payload) {
  return http.post("/simulation/control", payload);
}

/* ======================== 4. 调度闭环（3 个） ======================== */

/**
 * 7. 人工上报缺口 / 创建调度任务
 * @param {object} payload - { stationId, quantity?, urgency?, note? }
 */
export function reportDispatch(payload) {
  return http.post("/dispatch/report", payload);
}

/**
 * 8. 执行 Dijkstra + 贪心调度规划并立即派车
 * @param {object} [payload] - { taskIds?: number[] }
 */
export function executeDispatch(payload = {}) {
  return http.post("/dispatch/execute", payload);
}

/**
 * 9. 查询调度记录（含方案汇总与每趟路线明细）
 * @param {object} [params] - { source?, state?, keyword? }
 */
export function getDispatchPlans(params = {}) {
  return http.get("/dispatch/plans", { params });
}

/* ======================== 5. 站点与借还曲线（3 个） ======================== */

/**
 * 10. 查询站点列表
 * @param {object} [params] - { area?, keyword? }
 */
export function getStations(params = {}) {
  return http.get("/stations", { params });
}

/**
 * 11. 编辑站点配置（名称、容量、基础目标与阈值）
 * @param {number} id
 * @param {object} payload - { name, capacity, baseTarget, urgentPct, triggerPct, clearPct }
 */
export function updateStation(id, payload) {
  return http.put(`/stations/${id}`, payload);
}

/**
 * 12. 获取单站借还趋势曲线数据（供 ECharts 展示）
 * @param {number} id
 */
export function getStationRides(id) {
  return http.get(`/stations/${id}/rides`);
}

/* ======================== 6. 作息事件与调度车管理（4 个） ======================== */

/** 13. 查询全部校园作息事件 */
export function getEvents() {
  return http.get("/events");
}

/** 14. 新增校园作息事件 */
export function createEvent(payload) {
  return http.post("/events", payload);
}

/** 15. 编辑或启停校园作息事件 */
export function updateEvent(id, payload) {
  return http.put(`/events/${id}`, payload);
}

/**
 * 16. 更新调度车配置（片区、容量、启停）
 * @param {number} id
 * @param {object} payload - { area, capacity, enabled }
 */
export function updateTruck(id, payload) {
  return http.put(`/trucks/${id}`, payload);
}

export default http;
