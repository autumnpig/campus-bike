import { reactive } from "vue";
import type { Clock, Mode } from "@/api/types";

/**
 * 顶部极简悬浮 HUD 与首页态势的轻量响应式桥接状态。
 * 避免顶部状态条重复轮询 /dashboard 与 /simulation 接口。
 */
export interface DashboardHudState {
  scenarioVersion: string;
  simAt: string | null;
  clock: Clock | null;
  mode: Mode | null;
  speed: number | null;
  configVersion: number | null;
  atStation: number | null;
  inTransit: number | null;
  total: number | null;
  totalGap: number | null;
  normalStations: number;
  backlogStations: number;
  shortageStations: number;
}

export const dashboardHudState = reactive<DashboardHudState>({
  scenarioVersion: "nuist-pukou-v1",
  simAt: null,
  clock: null,
  mode: null,
  speed: null,
  configVersion: null,
  atStation: null,
  inTransit: null,
  total: null,
  totalGap: null,
  normalStations: 0,
  backlogStations: 0,
  shortageStations: 0,
});

export interface TidalPeriodInfo {
  code: string;
  label: string;
  active: boolean;
}

const TIDAL_WINDOWS = [
  { code: "E1", label: "早课潮汐", startMin: 450, endMin: 480 },
  { code: "E2", label: "开馆潮汐", startMin: 510, endMin: 540 },
  { code: "E3", label: "下课潮汐", startMin: 690, endMin: 720 },
  { code: "E4", label: "午饭潮汐", startMin: 750, endMin: 780 },
  { code: "E5", label: "晚饭潮汐", startMin: 1050, endMin: 1080 },
  { code: "E6", label: "闭馆潮汐", startMin: 1290, endMin: 1320 },
] as const;

export function resolveCampusMinutes(
  iso: string | null | undefined,
): number | null {
  if (!iso) {
    return null;
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return null;
  }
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

export function resolveTidalPeriod(
  iso: string | null | undefined,
): TidalPeriodInfo {
  const min = resolveCampusMinutes(iso);
  if (min === null) {
    return { code: "E1", label: "早课预备", active: false };
  }
  const hit = TIDAL_WINDOWS.find((w) => min >= w.startMin && min <= w.endMin);
  if (hit) {
    return { code: hit.code, label: hit.label, active: true };
  }
  const next = TIDAL_WINDOWS.find((w) => min < w.startMin);
  if (next) {
    return { code: next.code, label: `待${next.label}`, active: false };
  }
  return { code: "E6", label: "夜间平稳", active: false };
}

export function formatCampusClock(iso: string | null | undefined): string {
  if (!iso) {
    return "--:--:--";
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return "--:--:--";
  }
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(date);
}
