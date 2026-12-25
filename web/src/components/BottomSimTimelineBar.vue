<script setup lang="ts">
/**
 * 底部居中极简悬浮条：合并仿真播放控制（播放/暂停、+60s 单步、1x/2x/5x 倍速、重建）
 * 与横向 6 大潮汐时间轴（早课/开馆/下课/午饭/晚饭/闭馆）。
 * 所有仿真写操作均复用真实后端 API 并携带 If-Match 与 Idempotency-Key。
 */
import { computed, ref, shallowRef } from "vue";
import { Pause, Play, RotateCcw, StepForward } from "lucide-vue-next";
import { ApiError, ApiTimeoutError } from "@/api/client";
import {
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

const props = defineProps<{
  simAt?: string | null;
}>();

const emit = defineEmits<{
  updated: [];
}>();

interface TidalNode {
  code: string;
  label: string;
  timeText: string;
  startMin: number;
  endMin: number;
}

const TIDAL_NODES: readonly TidalNode[] = [
  { code: "E1", label: "早课", timeText: "08:00", startMin: 450, endMin: 480 },
  { code: "E2", label: "开馆", timeText: "09:00", startMin: 510, endMin: 540 },
  { code: "E3", label: "下课", timeText: "12:00", startMin: 690, endMin: 720 },
  { code: "E4", label: "午饭", timeText: "13:00", startMin: 750, endMin: 780 },
  {
    code: "E5",
    label: "晚饭",
    timeText: "18:00",
    startMin: 1050,
    endMin: 1080,
  },
  {
    code: "E6",
    label: "闭馆",
    timeText: "22:00",
    startMin: 1290,
    endMin: 1320,
  },
];

const SPEED_PRESETS = [1, 2, 5] as const;

const busy = ref(false);
const errorHint = ref("");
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

async function runAction(run: (version: number) => Promise<SimulationState>) {
  if (busy.value || configVersion.value === null) {
    return;
  }
  busy.value = true;
  errorHint.value = "";
  try {
    const next = await run(configVersion.value);
    broadcast(next);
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
          {{ preset }}x
        </button>
      </div>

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

    <ol class="tidal-axis" aria-label="6大潮汐事件时间轴">
      <li
        v-for="node in TIDAL_NODES"
        :key="node.code"
        class="tidal-step"
        :class="`is-${nodeState(node)}`"
      >
        <span class="step-dot" aria-hidden="true" />
        <span class="step-label">{{ node.label }}</span>
        <span class="step-time numeric">{{ node.timeText }}</span>
      </li>
    </ol>

    <p v-if="errorHint" class="dock-error" role="alert">{{ errorHint }}</p>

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
  gap: 14px;
  max-width: calc(100% - 420px);
  padding: 7px 14px;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 14px;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  box-shadow: 0 4px 20px rgb(15 23 42 / 8%);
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

.tidal-axis {
  position: relative;
  display: grid;
  grid-template-columns: repeat(6, minmax(46px, auto));
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.tidal-axis::before {
  content: "";
  position: absolute;
  top: 5px;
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
  gap: 1px;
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

.dock-error {
  position: absolute;
  bottom: calc(100% + 6px);
  left: 50%;
  transform: translateX(-50%);
  margin: 0;
  padding: 4px 10px;
  border-radius: 8px;
  border: 1px solid #fecaca;
  background: #fef2f2;
  color: #b91c1c;
  font-size: 11px;
  white-space: nowrap;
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
