<script setup lang="ts">
/**
 * 底部居中极简悬浮条：合并仿真播放控制（播放/暂停、播放早高峰、+60s 单步、统一倍速、
 * 关键事件自动暂停、重建）与可点击跳转的关键潮汐时间轴。
 * 所有仿真写操作均复用真实后端 API 并携带 If-Match 与 Idempotency-Key。
 */
import { computed, ref, shallowRef } from "vue";
import { Pause, Play, RotateCcw, StepForward } from "lucide-vue-next";
import { ApiError, ApiTimeoutError } from "@/api/client";
import {
  getSimulation,
  jumpSimulation,
  pauseSimulation,
  startSimulation,
  stepSimulation,
  updateSimulationConfig,
} from "@/api/simulation";
import type { SimulationState } from "@/api/types";
import {
  dashboardHudState,
  resolveCampusMinutes,
} from "@/stores/dashboardHudState";
import RebuildRoundDialog from "./RebuildRoundDialog.vue";

const props = withDefaults(
  defineProps<{
    simAt?: string | null;
    autoPause?: boolean;
  }>(),
  {
    simAt: null,
    autoPause: false,
  },
);

const emit = defineEmits<{
  updated: [];
  "update:autoPause": [value: boolean];
}>();

interface TidalNode {
  code: string;
  label: string;
  timeText: string;
  targetTime: string;
  startMin: number;
  endMin: number;
}

const TIDAL_NODES: readonly TidalNode[] = [
  {
    code: "M1",
    label: "07:40 早高峰",
    timeText: "07:40",
    targetTime: "07:40",
    startMin: 460,
    endMin: 479,
  },
  {
    code: "E1",
    label: "早课",
    timeText: "08:00",
    targetTime: "08:00",
    startMin: 480,
    endMin: 489,
  },
  {
    code: "M2",
    label: "开馆",
    timeText: "08:40",
    targetTime: "08:40",
    startMin: 520,
    endMin: 529,
  },
  {
    code: "D1",
    label: "下课",
    timeText: "11:40",
    targetTime: "11:40",
    startMin: 700,
    endMin: 729,
  },
  {
    code: "E3",
    label: "午饭",
    timeText: "12:40",
    targetTime: "12:40",
    startMin: 760,
    endMin: 789,
  },
  {
    code: "E5",
    label: "晚饭",
    timeText: "17:40",
    targetTime: "17:40",
    startMin: 1060,
    endMin: 1079,
  },
  {
    code: "E6",
    label: "闭馆",
    timeText: "21:40",
    targetTime: "21:40",
    startMin: 1300,
    endMin: 1329,
  },
];

const SPEED_PRESETS = [1, 2, 5, 10, 60, 300, 600] as const;

const busy = ref(false);
const errorHint = ref("");
const infoHint = ref("");
const rebuildOpen = ref(false);
const rebuildReturnTo = shallowRef<HTMLElement | null>(null);

const clock = computed(() => dashboardHudState.clock);
const speed = computed(() => dashboardHudState.speed ?? 1);
const configVersion = computed(() => dashboardHudState.configVersion);
const isRunning = computed(() => clock.value === "RUNNING");
const canStep = computed(
  () => clock.value === "PAUSED" && configVersion.value !== null,
);
const canPlayPause = computed(
  () =>
    configVersion.value !== null &&
    (clock.value === "RUNNING" ||
      clock.value === "PAUSED" ||
      clock.value === "STOPPED"),
);

const effectiveSimAt = computed(() => props.simAt ?? dashboardHudState.simAt);
const currentMin = computed(() => resolveCampusMinutes(effectiveSimAt.value));
const quickPlayLabel = computed(() =>
  currentMin.value !== null && currentMin.value < 490
    ? "播放早高峰"
    : "60× 继续播放",
);

function canJump(node: TidalNode) {
  return currentMin.value !== null && currentMin.value < node.startMin;
}

function nodeState(node: TidalNode): "active" | "done" | "upcoming" {
  const min = currentMin.value;
  if (min === null) {
    return node.code === "E1" ? "active" : "upcoming";
  }
  if (min >= node.startMin && min <= node.endMin) {
    return "active";
  }
  if (min > node.endMin) {
    return "done";
  }
  return "upcoming";
}

function nextKey(): string {
  if (
    typeof crypto !== "undefined" &&
    typeof crypto.randomUUID === "function"
  ) {
    return crypto.randomUUID();
  }
  return `dock-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function broadcast(next: SimulationState) {
  dashboardHudState.simAt = next.simAt;
  dashboardHudState.clock = next.clock;
  dashboardHudState.mode = next.mode;
  dashboardHudState.speed = next.speed;
  dashboardHudState.configVersion = next.configVersion;
  if (typeof window !== "undefined") {
    window.dispatchEvent(
      new CustomEvent("campus-bike:simulation-updated", { detail: next }),
    );
  }
  emit("updated");
}

const VERSION_CONFLICT_CODE = 2001;

/**
 * 重新读取服务端仿真状态，用最新 configVersion 覆盖本地缓存。
 * 用于 If-Match 版本冲突（如演示期间其他入口也改过仿真配置）后的自愈。
 */
async function readSimulationFromServer(): Promise<number | null> {
  try {
    const state = await getSimulation();
    broadcast(state);
    return state.configVersion;
  } catch {
    return null;
  }
}

/**
 * 执行仿真写操作；若因 If-Match 版本过期返回 2001，则重新读取版本后重试一次，
 * 避免演示现场因版本冲突让「播放 / +60s / 跳转」直接失败。
 */
async function runWithVersionRetry(
  run: (version: number) => Promise<SimulationState>,
): Promise<SimulationState> {
  const version = configVersion.value;
  if (version === null) {
    throw new ApiError(409, "", "尚未取得仿真版本，请稍后重试。", VERSION_CONFLICT_CODE);
  }
  try {
    return await run(version);
  } catch (cause) {
    if (!(cause instanceof ApiError) || cause.code !== VERSION_CONFLICT_CODE) {
      throw cause;
    }
    const refreshed = await readSimulationFromServer();
    if (refreshed === null) {
      throw cause;
    }
    return await run(refreshed);
  }
}

async function runAction(run: (version: number) => Promise<SimulationState>) {
  if (busy.value || configVersion.value === null) {
    return;
  }
  busy.value = true;
  errorHint.value = "";
  infoHint.value = "";
  try {
    broadcast(await runWithVersionRetry(run));
  } catch (cause) {
    if (cause instanceof ApiTimeoutError || cause instanceof ApiError) {
      errorHint.value = cause.message;
    } else {
      errorHint.value = "仿真操作未完成，请稍后重试";
    }
  } finally {
    busy.value = false;
  }
}

async function onPlayMorningPeak() {
  if (!canPlayPause.value || isRunning.value || busy.value) {
    return;
  }
  if (configVersion.value === null) {
    return;
  }
  busy.value = true;
  errorHint.value = "";
  infoHint.value = "";
  try {
    broadcast(
      await runWithVersionRetry(async (version) => {
        let current = version;
        if (speed.value !== 60) {
          const configured = await updateSimulationConfig(
            { speed: 60 },
            { ifMatch: current },
          );
          broadcast(configured);
          current = configured.configVersion;
        }
        return startSimulation({
          ifMatch: current,
          idempotencyKey: nextKey(),
        });
      }),
    );
  } catch (cause) {
    if (cause instanceof ApiTimeoutError || cause instanceof ApiError) {
      errorHint.value = cause.message;
    } else {
      errorHint.value = "启动仿真未完成，请稍后重试";
    }
  } finally {
    busy.value = false;
  }
}

async function onJumpToNode(node: TidalNode) {
  if (busy.value) {
    return;
  }
  busy.value = true;
  errorHint.value = "";
  infoHint.value = "";
  try {
    broadcast(
      await runWithVersionRetry(async (version) => {
        // 后端要求仿真处于暂停态才允许跳转；播放中时先自动暂停。
        if (clock.value === "RUNNING") {
          broadcast(
            await pauseSimulation({
              ifMatch: version,
              idempotencyKey: nextKey(),
            }),
          );
        }
        const jumpVersion = configVersion.value ?? version;
        return await jumpSimulation(
          { targetTime: node.targetTime },
          { ifMatch: jumpVersion, idempotencyKey: nextKey() },
        );
      }),
    );
    infoHint.value = `已跳转至 ${node.label}（${node.timeText}）`;
  } catch (cause) {
    if (
      cause instanceof ApiError &&
      (cause.status === 404 || cause.status === 405 || cause.status === 501)
    ) {
      infoHint.value = `跳转接口暂不可用，可使用倍速或 +60s 单步前往 ${node.label}`;
    } else if (cause instanceof ApiTimeoutError || cause instanceof ApiError) {
      errorHint.value = cause.message;
    } else {
      infoHint.value = `跳转接口暂不可用，可使用倍速或 +60s 单步前往 ${node.label}`;
    }
  } finally {
    busy.value = false;
  }
}

function onToggleAutoPause(event: Event) {
  const checked = (event.target as HTMLInputElement).checked;
  emit("update:autoPause", checked);
}

function onTogglePlay() {
  if (!canPlayPause.value) {
    return;
  }
  const key = nextKey();
  if (isRunning.value) {
    void runAction((version) =>
      pauseSimulation({ ifMatch: version, idempotencyKey: key }),
    );
  } else {
    void runAction((version) =>
      startSimulation({ ifMatch: version, idempotencyKey: key }),
    );
  }
}

function onStep() {
  if (!canStep.value) {
    return;
  }
  const key = nextKey();
  void runAction((version) =>
    stepSimulation({ ifMatch: version, idempotencyKey: key }),
  );
}

function onSelectSpeed(nextSpeed: number) {
  if (busy.value || configVersion.value === null || clock.value === "FAULTED") {
    return;
  }
  void runAction((version) =>
    updateSimulationConfig({ speed: nextSpeed }, { ifMatch: version }),
  );
}

function onOpenRebuild(event: MouseEvent) {
  rebuildReturnTo.value =
    event.currentTarget instanceof HTMLElement ? event.currentTarget : null;
  rebuildOpen.value = true;
}

function onRebuilt(next: SimulationState) {
  rebuildOpen.value = false;
  broadcast(next);
}
</script>

<template>
  <div class="bottom-dock" role="region" aria-label="仿真控制与潮汐时间轴">
    <div class="dock-controls" role="group" aria-label="快捷仿真控制">
      <button
        type="button"
        class="dock-play-btn"
        :disabled="busy || !canPlayPause"
        :aria-label="isRunning ? '暂停仿真' : '启动或恢复仿真'"
        :title="isRunning ? '暂停' : '播放/恢复'"
        @click="onTogglePlay"
      >
        <Pause v-if="isRunning" class="size-3.5" aria-hidden="true" />
        <Play v-else class="size-3.5" aria-hidden="true" />
        <span>{{ isRunning ? "暂停" : "播放" }}</span>
      </button>

      <button
        type="button"
        class="dock-btn"
        :disabled="busy || !canStep"
        :title="canStep ? '单步推进 60 仿真秒' : '仅暂停状态可单步推进'"
        @click="onStep"
      >
        <StepForward class="size-3.5" aria-hidden="true" />
        <span class="numeric">+60s</span>
      </button>

      <button
        v-if="!isRunning && canPlayPause"
        type="button"
        class="dock-peak-btn"
        data-testid="play-morning-peak-btn"
        :disabled="busy"
        title="从当前仿真时刻以 60× 播放"
        @click="onPlayMorningPeak"
      >
        <Play class="size-3.5" aria-hidden="true" />
        <span>{{ quickPlayLabel }}</span>
      </button>

      <div class="speed-group" role="group" aria-label="快捷倍速">
        <button
          v-for="preset in SPEED_PRESETS"
          :key="preset"
          type="button"
          class="speed-pill numeric"
          :class="{ 'is-active': speed === preset }"
          :disabled="busy || configVersion === null || clock === 'FAULTED'"
          :aria-pressed="speed === preset"
          @click="onSelectSpeed(preset)"
        >
          {{ preset }}×
        </button>
      </div>

      <label
        class="autopause-toggle"
        title="检测到学生还车、调度卸车或新缺口事件时自动暂停"
      >
        <input
          type="checkbox"
          :checked="autoPause"
          data-testid="auto-pause-toggle"
          @change="onToggleAutoPause"
        />
        <span>关键事件自动暂停</span>
      </label>

      <button
        type="button"
        class="dock-icon-btn"
        aria-label="重建场景轮次"
        title="场景重建…"
        @click="onOpenRebuild"
      >
        <RotateCcw class="size-3.5" aria-hidden="true" />
      </button>
    </div>

    <span class="dock-sep" aria-hidden="true" />

    <ol class="tidal-axis" aria-label="关键潮汐时刻跳转轴">
      <li
        v-for="node in TIDAL_NODES"
        :key="node.code"
        class="tidal-step"
        :class="`is-${nodeState(node)}`"
      >
        <button
          type="button"
          class="tidal-jump-btn"
          :disabled="busy || !canJump(node)"
          :data-jump-time="node.targetTime"
          :title="
            canJump(node)
              ? `跳转到 ${node.timeText}`
              : '仅可跳转到当天尚未到达的时刻'
          "
          @click="onJumpToNode(node)"
        >
          <span class="step-dot" aria-hidden="true" />
          <span class="step-label">{{ node.label }}</span>
          <span v-if="node.code !== 'M1'" class="step-time numeric">{{
            node.timeText
          }}</span>
        </button>
      </li>
    </ol>

    <p v-if="errorHint" class="dock-error" role="alert">{{ errorHint }}</p>
    <p v-else-if="infoHint" class="dock-info" role="status">{{ infoHint }}</p>

    <RebuildRoundDialog
      v-if="rebuildOpen"
      :open="true"
      :return-focus-to="rebuildReturnTo"
      @close="rebuildOpen = false"
      @rebuilt="onRebuilt"
    />
  </div>
</template>

<style scoped>
.bottom-dock {
  position: absolute;
  left: 50%;
  bottom: 16px;
  z-index: 22;
  transform: translateX(-50%);
  display: flex;
  align-items: center;
  gap: 12px;
  max-width: calc(100% - 32px);
  padding: 7px 12px;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 14px;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(12px);
  box-shadow: 0 4px 20px rgb(15 23 42 / 8%);
  overflow-x: auto;
}

.dock-controls {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.dock-play-btn,
.dock-btn,
.dock-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  min-height: 30px;
  height: 30px;
  border-radius: 8px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color 140ms ease,
    border-color 140ms ease;
}

.dock-play-btn {
  padding: 0 11px;
  border: 1px solid #0f172a;
  background: #0f172a;
  color: #ffffff;
}

.dock-play-btn:hover:not(:disabled) {
  background: #1e293b;
}

.dock-btn {
  padding: 0 9px;
  border: 1px solid #cbd5e1;
  background: #ffffff;
  color: #0f172a;
}

.dock-btn:hover:not(:disabled),
.dock-icon-btn:hover:not(:disabled) {
  background: #f1f5f9;
}

.dock-icon-btn {
  width: 30px;
  padding: 0;
  border: 1px solid transparent;
  background: transparent;
  color: #64748b;
}

.dock-play-btn:disabled,
.dock-btn:disabled,
.speed-pill:disabled {
  opacity: 0.42;
  cursor: not-allowed;
}

.speed-group {
  display: inline-flex;
  align-items: center;
  padding: 2px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
}

.speed-pill {
  min-height: 24px;
  height: 24px;
  padding: 0 7px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: #64748b;
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
}

.speed-pill.is-active {
  background: #ffffff;
  color: #0f172a;
  box-shadow: 0 1px 2px rgb(15 23 42 / 10%);
}

.dock-sep {
  width: 1px;
  height: 24px;
  background: #e2e8f0;
  flex-shrink: 0;
}

.dock-peak-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 30px;
  height: 30px;
  padding: 0 10px;
  border: 1px solid #d97706;
  border-radius: 8px;
  background: #f59e0b;
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 140ms ease;
}

.dock-peak-btn:hover:not(:disabled) {
  background: #d97706;
}

.dock-peak-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.autopause-toggle {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 8px;
  height: 28px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  color: #334155;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
}

.autopause-toggle input {
  width: 13px;
  height: 13px;
  accent-color: #0f172a;
}

.tidal-axis {
  position: relative;
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
  flex-shrink: 0;
}

.tidal-axis::before {
  content: "";
  position: absolute;
  top: 9px;
  left: 16px;
  right: 16px;
  height: 1.5px;
  background: #e2e8f0;
}

.tidal-step {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
}

.tidal-jump-btn {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 1px;
  padding: 2px 6px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  cursor: pointer;
  transition:
    background-color 120ms ease,
    border-color 120ms ease;
}

.tidal-jump-btn:hover:not(:disabled) {
  background: #f1f5f9;
  border-color: #cbd5e1;
}

.tidal-jump-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.step-dot {
  position: relative;
  z-index: 1;
  width: 10px;
  height: 10px;
  border-radius: 9999px;
  border: 2px solid #cbd5e1;
  background: #ffffff;
}

.tidal-step.is-done .step-dot {
  border-color: #10b981;
  background: #10b981;
}

.tidal-step.is-active .step-dot {
  border-color: #f59e0b;
  background: #f59e0b;
  box-shadow: 0 0 0 3px rgb(245 158 11 / 22%);
}

.step-label {
  font-size: 11px;
  line-height: 14px;
  font-weight: 500;
  color: #475569;
  white-space: nowrap;
}

.tidal-step.is-active .step-label {
  color: #0f172a;
  font-weight: 700;
}

.step-time {
  font-size: 9.5px;
  line-height: 12px;
  color: #94a3b8;
}

.dock-error,
.dock-info {
  position: absolute;
  bottom: calc(100% + 6px);
  left: 50%;
  transform: translateX(-50%);
  margin: 0;
  padding: 4px 10px;
  border-radius: 8px;
  font-size: 11px;
  white-space: nowrap;
}

.dock-error {
  border: 1px solid #fecaca;
  background: #fef2f2;
  color: #b91c1c;
}

.dock-info {
  border: 1px solid #bfdbfe;
  background: #eff6ff;
  color: #1d4ed8;
}

@media (max-width: 1280px) {
  .bottom-dock {
    max-width: calc(100% - 260px);
    gap: 10px;
    padding: 6px 10px;
  }

  .tidal-axis {
    grid-template-columns: repeat(6, minmax(38px, auto));
    gap: 6px;
  }
}

@media (max-width: 1080px) {
  .bottom-dock {
    position: static;
    transform: none;
    max-width: 100%;
    flex-wrap: wrap;
    justify-content: center;
  }
}
</style>
