import { reactive } from "vue";

/**
 * 全局轻量响应式状态：
 * 1. 保存当前登录管理员信息（供顶部导航栏与路由守卫共享）；
 * 2. 保存首页 HUD 顶部条所需的仿真时钟、720 守恒与站况汇总，避免重复轮询。
 */
export const appState = reactive({
  user: null,
  authChecked: false,

  // 顶部 HUD 实时态势
  scenarioVersion: "nuist-pukou-v1",
  simAt: null,
  clock: "PAUSED",
  mode: "AUTO",
  speed: 10,
  atStation: 720,
  inTransit: 0,
  total: 720,
  expectedTotal: 720,
  conserved: true,
  normalStations: 0,
  backlogStations: 0,
  shortageStations: 0,
});

/** 将 /api/dashboard 返回的快照同步到顶部 HUD 状态 */
export function syncDashboardToHud(snapshot) {
  if (!snapshot) return;

  if (snapshot.simulation) {
    appState.simAt = snapshot.simulation.simAt ?? null;
    appState.clock = snapshot.simulation.clock ?? "PAUSED";
    appState.mode = snapshot.simulation.mode ?? "AUTO";
    appState.speed = snapshot.simulation.speed ?? 10;
  }

  if (snapshot.conservation) {
    appState.atStation = snapshot.conservation.atStation ?? 0;
    appState.inTransit = snapshot.conservation.inTransit ?? 0;
    appState.total = snapshot.conservation.total ?? 0;
    appState.expectedTotal = snapshot.conservation.expectedTotal ?? 720;
    appState.conserved = Boolean(snapshot.conservation.conserved);
  }

  const stations = snapshot.stations ?? [];
  let normal = 0;
  let backlog = 0;
  let shortage = 0;
  for (const st of stations) {
    const surplus = Math.max(0, (st.onHand ?? 0) - (st.reservedOut ?? 0) - (st.target ?? 0));
    if ((st.gap ?? 0) > 0) {
      shortage += 1;
    } else if (surplus > 0) {
      backlog += 1;
    } else {
      normal += 1;
    }
  }
  appState.normalStations = normal;
  appState.backlogStations = backlog;
  appState.shortageStations = shortage;
}

const TIDAL_WINDOWS = [
  { code: "E1", label: "早课高峰", startMin: 445, endMin: 490 },
  { code: "E2", label: "开馆潮汐", startMin: 515, endMin: 540 },
  { code: "E3", label: "午间下课", startMin: 700, endMin: 735 },
  { code: "E4", label: "午饭高峰", startMin: 740, endMin: 790 },
  { code: "E5", label: "晚饭高峰", startMin: 1055, endMin: 1110 },
  { code: "E6", label: "晚间闭馆", startMin: 1290, endMin: 1335 },
];

/** 解析 ISO 仿真时间为当天校园分钟数（Asia/Shanghai） */
export function resolveCampusMinutes(iso) {
  if (!iso) return null;
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return null;
  const parts = new Intl.DateTimeFormat("en-GB", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }).formatToParts(date);
  const h = Number(parts.find((p) => p.type === "hour")?.value ?? "NaN");
  const m = Number(parts.find((p) => p.type === "minute")?.value ?? "NaN");
  return Number.isFinite(h) && Number.isFinite(m) ? h * 60 + m : null;
}

/** 识别当前仿真时间对应的校园潮汐时段 */
export function resolveTidalPeriod(iso) {
  const min = resolveCampusMinutes(iso);
  if (min === null) {
    return { code: "E1", label: "早课预备", active: false };
  }
  const hit = TIDAL_WINDOWS.find((w) => min >= w.startMin && min <= w.endMin);
  if (hit) return { ...hit, active: true };
  const next = TIDAL_WINDOWS.find((w) => min < w.startMin);
  if (next) return { code: next.code, label: `${next.label}前`, active: false };
  return { code: "E6", label: "夜间平稳", active: false };
}

/** 将 ISO 仿真时间格式化为 HH:mm:ss */
export function formatCampusClock(iso) {
  if (!iso) return "--:--:--";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return String(iso);
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(date);
}

/** 将 ISO 仿真时间格式化为 MM-dd HH:mm:ss */
export function formatCampusDateTime(iso) {
  if (!iso) return "—";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return String(iso);
  const parts = new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).formatToParts(date);
  const pick = (type) => parts.find((p) => p.type === type)?.value ?? "";
  return `${pick("month")}-${pick("day")} ${pick("hour")}:${pick("minute")}:${pick("second")}`;
}
