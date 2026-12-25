<script setup lang="ts">
/**
 * 顶部常驻仿真状态与控制栏。
 * 单行嵌入 AdminLayout 顶栏：默认仅展示状态与“仿真控制”折叠入口，
 * 展开后以绝对定位浮层呈现启动/恢复、暂停、停止、单步、倍速与模式切换，
 * 不撑高 56/64px 顶栏；场景重建由独立确认弹窗完成。
 */
import {
  computed,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowRef,
  watch,
} from "vue";
import { ApiError, ApiTimeoutError, createLatestGuard } from "../api/client";
import { updateDispatchMode } from "../api/dispatch";
import {
  getSimulation,
  pauseSimulation,
  startSimulation,
  stepSimulation,
  stopSimulation,
  updateSimulationConfig,
} from "../api/simulation";
import type { Clock, Mode, SimulationState } from "../api/types";
import RebuildRoundDialog from "./RebuildRoundDialog.vue";

const CLOCK_LABELS: Record<Clock, string> = {
  STOPPED: "已停止",
  RUNNING: "运行中",
  PAUSED: "已暂停",
  FAULTED: "故障冻结",
};

const CLOCK_SYMBOLS: Record<Clock, string> = {
  STOPPED: "■",
  RUNNING: "▶",
  PAUSED: "⏸",
  FAULTED: "⚠",
};

const CLOCK_CLASS: Record<Clock, string> = {
  STOPPED: "clock-stopped",
  RUNNING: "clock-running",
  PAUSED: "clock-paused",
  FAULTED: "clock-faulted",
};

const MODE_LABELS: Record<Mode, string> = {
  AUTO: "自动派车",
  MANUAL: "手动发起",
};

const SPEED_OPTIONS = [1, 2, 5, 10, 60, 300, 600] as const;
const STEP_REASON_ID = "simulation-step-disabled-reason";

interface UiError {
  message: string;
  requestId: string;
  pending: boolean;
}

const simulation = ref<SimulationState | null>(null);
const panelOpen = ref(false);
const busy = ref(false);
const polling = ref(false);
const error = ref<UiError | null>(null);
const lastSuccessAt = ref("");
const rebuildOpen = ref(false);
const rebuildReturnTarget = shallowRef<HTMLElement | null>(null);
/** 超时待核实的写操作原幂等键与操作前快照，防止以新键重复提交。 */
const pendingTimeoutAction = ref<{
  actionKey: string;
  idempotencyKey: string;
  beforeSimAt: string;
  beforeConfigVersion: number;
  beforeRoundId: string;
} | null>(null);
const verifyNotice = ref("");
const POLL_INTERVAL_MS = 1_000;
let pollTimer: ReturnType<typeof setInterval> | null = null;
const guard = createLatestGuard();

const clock = computed<Clock | null>(() => simulation.value?.clock ?? null);
const isManual = computed(() => simulation.value?.mode === "MANUAL");
const canStart = computed(
  () => clock.value === "STOPPED" || clock.value === "PAUSED",
);
const canPause = computed(() => clock.value === "RUNNING");
const canStop = computed(
  () => simulation.value !== null && clock.value !== "STOPPED",
);
const stepBlockedByClock = computed(() => clock.value !== "PAUSED");

const stepBlockedReason = computed(() => {
  if (!simulation.value) {
    return "仿真状态尚未加载，仅暂停状态可单步推进。";
  }
  const current = clock.value ? CLOCK_LABELS[clock.value] : "未知";
  return `仅暂停状态可单步推进，当前为${current}。`;
});

const runtimeItems = computed(() => [
  {
    label: "轮次",
    value: simulation.value?.roundId ?? "暂无轮次",
  },
  {
    label: "仿真时刻",
    value: simulation.value ? formatSimTime(simulation.value.simAt) : "—",
  },
  {
    label: "运行状态",
    value: clock.value
      ? `${CLOCK_SYMBOLS[clock.value]} ${CLOCK_LABELS[clock.value]}`
      : "尚未初始化",
  },
  {
    label: "倍速",
    value: simulation.value ? `${simulation.value.speed}x` : "—",
  },
  {
    label: "调度模式",
    value: simulation.value ? MODE_LABELS[simulation.value.mode] : "—",
  },
]);

const clockClass = computed(() =>
  clock.value ? CLOCK_CLASS[clock.value] : "clock-unknown",
);

const modeToggleLabel = computed(() => {
  if (!simulation.value) {
    return "切换调度模式";
  }
  return simulation.value.mode === "AUTO" ? "切换为手动发起" : "切换为自动派车";
});

function formatSimTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return "—";
  }
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(date);
}

function formatRealTime(date: Date): string {
  return new Intl.DateTimeFormat("zh-CN", {
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(date);
}

function describeError(cause: unknown): UiError {
  if (cause instanceof ApiTimeoutError) {
    return {
      message: cause.message,
      requestId: cause.requestId ?? "",
      pending: true,
    };
  }
  if (cause instanceof ApiError) {
    return {
      message: cause.message || "请求失败",
      requestId: cause.requestId || "",
      pending: false,
    };
  }
  return {
    message:
      cause instanceof Error && cause.message
        ? `请求失败：${cause.message}`
        : "请求失败",
    requestId: "",
    pending: false,
  };
}

function errorText(value: UiError): string {
  return value.requestId
    ? `${value.message}（请求编号 ${value.requestId}）`
    : value.message;
}

function nextIdempotencyKey(): string {
  if (
    typeof crypto !== "undefined" &&
    typeof crypto.randomUUID === "function"
  ) {
    return crypto.randomUUID();
  }
  return `sim-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function broadcastSimulation(next: SimulationState) {
  if (typeof window !== "undefined") {
    window.dispatchEvent(
      new CustomEvent("campus-bike:simulation-updated", { detail: next }),
    );
  }
}

function applyState(next: SimulationState) {
  simulation.value = next;
  lastSuccessAt.value = formatRealTime(new Date());
  error.value = null;
  verifyNotice.value = "";
  pendingTimeoutAction.value = null;
  broadcastSimulation(next);
}

async function loadSimulation(silent = true) {
  if (polling.value || busy.value) {
    return;
  }
  polling.value = true;
  const token = guard.begin();
  try {
    const previous = simulation.value;
    const next = await guard.guard(token, getSimulation());
    if (next) {
      simulation.value = next;
      lastSuccessAt.value = formatRealTime(new Date());
      const changed =
        previous === null ||
        previous.roundId !== next.roundId ||
        previous.simAt !== next.simAt ||
        previous.clock !== next.clock ||
        previous.configVersion !== next.configVersion;
      if (changed && previous !== null) {
        broadcastSimulation(next);
      }
      if (!silent) {
        const pending = pendingTimeoutAction.value;
        if (pending) {
          const applied =
            next.roundId !== pending.beforeRoundId ||
            next.configVersion !== pending.beforeConfigVersion ||
            next.simAt !== pending.beforeSimAt;
          if (applied) {
            pendingTimeoutAction.value = null;
            error.value = null;
            verifyNotice.value = `原操作已生效（轮次 ${next.roundId}，仿真时刻 ${next.simAt}），请勿重复提交。`;
          } else {
            verifyNotice.value =
              "服务端状态尚未变化，如重试该操作将继续复用原幂等键。";
          }
        } else {
          error.value = null;
          verifyNotice.value = "";
        }
      }
    }
  } catch {
    // 初始或轮询加载失败时保留最后已知状态，不抛未捕获异常。
  } finally {
    polling.value = false;
  }
}

function stopPolling() {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function syncPolling() {
  stopPolling();
  if (simulation.value?.clock !== "RUNNING") {
    return;
  }
  pollTimer = setInterval(() => {
    if (
      typeof document !== "undefined" &&
      document.visibilityState === "hidden"
    ) {
      return;
    }
    void loadSimulation(true);
  }, POLL_INTERVAL_MS);
}

async function runMutation(
  actionKey: string,
  run: (
    current: SimulationState,
    idempotencyKey: string,
  ) => Promise<SimulationState>,
) {
  const current = simulation.value;
  if (!current || busy.value) {
    return;
  }
  const existing = pendingTimeoutAction.value;
  if (existing && existing.actionKey !== actionKey) {
    return;
  }
  const token = guard.begin(current.roundId);
  const idempotencyKey = existing?.idempotencyKey ?? nextIdempotencyKey();
  busy.value = true;
  try {
    const next = await guard.guard(token, run(current, idempotencyKey));
    if (next) {
      applyState(next);
    }
  } catch (cause) {
    if (guard.isCurrent(token)) {
      if (cause instanceof ApiTimeoutError) {
        pendingTimeoutAction.value = {
          actionKey,
          idempotencyKey,
          beforeSimAt: current.simAt,
          beforeConfigVersion: current.configVersion,
          beforeRoundId: current.roundId,
        };
      }
      error.value = describeError(cause);
    }
  } finally {
    busy.value = false;
  }
}

function onToggle(event: Event) {
  panelOpen.value = (event.target as HTMLDetailsElement).open;
}

function onStart() {
  void runMutation("start", (current, idempotencyKey) =>
    startSimulation({
      ifMatch: current.configVersion,
      idempotencyKey,
    }),
  );
}

function onPause() {
  void runMutation("pause", (current, idempotencyKey) =>
    pauseSimulation({
      ifMatch: current.configVersion,
      idempotencyKey,
    }),
  );
}

function onStop() {
  void runMutation("stop", (current, idempotencyKey) =>
    stopSimulation({
      ifMatch: current.configVersion,
      idempotencyKey,
    }),
  );
}

function onStep() {
  if (stepBlockedByClock.value) {
    return;
  }
  void runMutation("step", (current, idempotencyKey) =>
    stepSimulation({
      ifMatch: current.configVersion,
      idempotencyKey,
    }),
  );
}

function onSpeedChange(event: Event) {
  const speed = Number((event.target as HTMLSelectElement).value);
  if (!simulation.value || !Number.isFinite(speed) || speed <= 0) {
    return;
  }
  void runMutation("speed", (current) =>
    updateSimulationConfig({ speed }, { ifMatch: current.configVersion }),
  );
}

function onToggleMode() {
  void runMutation("mode", async (current) => {
    const mode: Mode = current.mode === "AUTO" ? "MANUAL" : "AUTO";
    const next = await updateDispatchMode(
      { mode },
      { ifMatch: current.configVersion },
    );
    return {
      ...current,
      mode: next.mode,
      modeEpoch: next.modeEpoch,
      configVersion: next.configVersion,
    };
  });
}

function onVerifyPending() {
  void loadSimulation(false);
}

function onOpenRebuild(event: MouseEvent) {
  const target = event.currentTarget;
  rebuildReturnTarget.value = target instanceof HTMLElement ? target : null;
  rebuildOpen.value = true;
}

function closeRebuild() {
  rebuildOpen.value = false;
}

function onRebuilt(next: SimulationState) {
  rebuildOpen.value = false;
  applyState(next);
}

watch(
  () => simulation.value?.clock,
  () => {
    syncPolling();
  },
);

onMounted(() => {
  void loadSimulation(true);
});

onBeforeUnmount(() => {
  stopPolling();
  guard.reset();
});
</script>

<template>
  <div class="simulation-bar">
    <dl class="runtime" aria-label="仿真运行状态">
      <div v-for="item in runtimeItems" :key="item.label">
        <dt>{{ item.label }}</dt>
        <dd
          class="numeric"
          :class="item.label === '运行状态' ? clockClass : undefined"
        >
          {{ item.value }}
        </dd>
      </div>
    </dl>
    <p v-if="isManual" class="manual-hint" role="status">
      手动模式：在途趟次继续运输，不再自动生成与发车。
    </p>
    <details class="simulation-controls" @toggle="onToggle">
      <summary>仿真控制<span aria-hidden="true"> ▾</span></summary>
      <div
        v-if="panelOpen"
        class="control-panel"
        role="group"
        aria-label="仿真控制操作"
      >
        <div class="button-row">
          <button
            type="button"
            class="primary"
            :disabled="busy || !canStart"
            @click="onStart"
          >
            启动/恢复
          </button>
          <button type="button" :disabled="busy || !canPause" @click="onPause">
            暂停
          </button>
          <button type="button" :disabled="busy || !canStop" @click="onStop">
            停止
          </button>
        </div>
        <div class="step-row">
          <button
            type="button"
            :disabled="busy || stepBlockedByClock"
            :aria-describedby="stepBlockedByClock ? STEP_REASON_ID : undefined"
            :title="stepBlockedByClock ? stepBlockedReason : undefined"
            @click="onStep"
          >
            单步 60 秒
          </button>
          <span
            v-if="stepBlockedByClock"
            :id="STEP_REASON_ID"
            class="reason"
            tabindex="0"
          >
            {{ stepBlockedReason }}
          </span>
        </div>
        <div class="field-row">
          <label>
            倍速
            <select
              aria-label="仿真倍速"
              :value="simulation?.speed"
              :disabled="busy || !simulation || clock === 'FAULTED'"
              @change="onSpeedChange"
            >
              <option
                v-for="option in SPEED_OPTIONS"
                :key="option"
                :value="option"
              >
                {{ option }}×
              </option>
            </select>
          </label>
          <button
            type="button"
            :disabled="busy || !simulation"
            @click="onToggleMode"
          >
            {{ modeToggleLabel }}
          </button>
        </div>
        <div class="field-row">
          <button type="button" @click="onOpenRebuild">场景重建…</button>
          <span v-if="lastSuccessAt" class="meta">
            最近更新 {{ lastSuccessAt }}
          </span>
        </div>
        <p v-if="verifyNotice" class="meta" role="status">
          {{ verifyNotice }}
        </p>
        <p v-if="error" class="error" role="alert">
          {{ errorText(error) }}
          <button
            v-if="pendingTimeoutAction"
            type="button"
            class="verify-btn"
            :disabled="busy"
            @click="onVerifyPending"
          >
            刷新核实状态
          </button>
        </p>
      </div>
    </details>
    <RebuildRoundDialog
      v-if="rebuildOpen"
      :open="true"
      :return-focus-to="rebuildReturnTarget"
      @close="closeRebuild"
      @rebuilt="onRebuilt"
    />
  </div>
</template>

<style scoped>
.simulation-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.runtime {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0;
  padding: 4px 12px;
  border: 1px solid #e5e5e5;
  border-radius: 10px;
  background: #fafafa;
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  white-space: nowrap;
}

.runtime div {
  display: flex;
  align-items: center;
  gap: 4px;
}

.runtime div + div {
  padding-left: 10px;
  border-left: 1px solid #e5e5e5;
}

dt {
  color: var(--color-text-muted);
}

dd {
  margin: 0;
  font-weight: 500;
}

.clock-running {
  color: var(--color-normal);
  font-weight: var(--font-weight-strong);
}

.clock-paused {
  color: var(--color-backlog);
  font-weight: var(--font-weight-strong);
}

.clock-faulted {
  color: var(--color-fault);
  font-weight: var(--font-weight-strong);
}

.clock-stopped,
.clock-unknown {
  color: var(--color-text-muted);
}

.manual-hint {
  margin: 0;
  padding: 3px 10px;
  border: 1px solid #fde68a;
  border-radius: var(--radius-tag);
  background: #fffbeb;
  color: var(--color-backlog);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  font-weight: 500;
  white-space: nowrap;
}

.simulation-controls {
  position: relative;
}

.simulation-controls summary {
  display: inline-flex;
  align-items: center;
  height: 32px;
  padding: 0 10px;
  border: 1px solid #8a8a8a;
  border-radius: 8px;
  background: var(--color-bg);
  color: var(--color-text);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  list-style: none;
  user-select: none;
  transition:
    background-color 150ms ease,
    border-color 150ms ease;
}

.simulation-controls summary:hover {
  background: var(--color-surface);
  border-color: #525252;
}

.simulation-controls[open] summary {
  background: #171717;
  border-color: #171717;
  color: #ffffff;
}

.simulation-controls summary::-webkit-details-marker {
  display: none;
}

.control-panel {
  position: absolute;
  top: calc(100% + var(--space-2));
  right: 0;
  z-index: 50;
  display: grid;
  gap: 12px;
  width: 392px;
  padding: 16px;
  border: 1px solid var(--color-divider);
  border-radius: 12px;
  background: var(--color-bg);
  box-shadow: 0 12px 32px rgb(23 23 23 / 14%);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  white-space: normal;
}

.button-row,
.step-row,
.field-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.step-row {
  align-items: flex-start;
  padding-top: 8px;
  border-top: 1px solid #eeeeee;
}

.field-row {
  padding-top: 8px;
  border-top: 1px solid #eeeeee;
}

.control-panel button,
.control-panel select {
  height: var(--control-height);
  padding: 0 var(--space-3);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color 150ms ease,
    border-color 150ms ease;
}

.control-panel button:hover:not(:disabled) {
  background: var(--color-surface);
  border-color: #525252;
}

.control-panel button.primary {
  background: var(--color-text);
  border-color: var(--color-text);
  color: var(--color-bg);
}

.control-panel button.primary:hover:not(:disabled) {
  background: #2c2c2c;
}

.control-panel button:disabled,
.control-panel select:disabled {
  color: var(--color-text-muted);
  background: var(--color-surface);
  border-color: var(--color-divider);
  cursor: not-allowed;
}

.control-panel label {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-muted);
}

.reason {
  flex: 1 1 180px;
  padding: 6px 10px;
  border: 1px solid #e5e5e5;
  border-radius: 8px;
  background: var(--color-surface);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.meta {
  color: var(--color-text-muted);
}

.error {
  margin: 0;
  padding: 8px 10px;
  border: 1px solid #f5c2be;
  border-radius: 8px;
  background: #fef2f2;
  color: var(--color-danger);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

@media (max-width: 1024px) {
  .simulation-bar {
    order: 2;
    width: 100%;
    flex-wrap: wrap;
  }

  .runtime {
    order: 2;
    width: 100%;
    flex-wrap: wrap;
    padding: 8px 10px;
  }

  .runtime div + div {
    padding-left: 8px;
  }
}
</style>
