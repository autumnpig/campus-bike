<script setup lang="ts">
/**
 * 场景重建确认弹窗。
 * 打开前读取首页快照获取当前轮次、配置版本、在途版本与在途摘要；
 * 明确展示旧轮次只读影响、可选起点与强制确认，确认后提交重建请求。
 */
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
} from "vue";
import { ApiError, ApiTimeoutError, createLatestGuard } from "../api/client";
import { getDashboard } from "../api/reporting";
import { rebuildSimulationRound } from "../api/simulation";
import type { DashboardSnapshot, SimulationState } from "../api/types";

const props = defineProps<{
  open: boolean;
  returnFocusTo?: HTMLElement | null;
}>();

const emit = defineEmits<{
  close: [];
  rebuilt: [state: SimulationState];
}>();

const STANDARD_DATE = "2026-12-21";
const STANDARD_START_TIME = "07:29";
const QUICK_STARTS = [
  { label: "早课起点 07:29", time: "07:29" },
  { label: "午间下课 11:29", time: "11:29" },
  { label: "图书馆闭馆 21:29", time: "21:29" },
] as const;

interface UiError {
  message: string;
  requestId: string;
}

const dialogRef = ref<HTMLElement | null>(null);
const snapshot = ref<DashboardSnapshot | null>(null);
const loading = ref(false);
const loadError = ref<UiError | null>(null);
const submitting = ref(false);
const submitError = ref<UiError | null>(null);
const confirmed = ref(false);
const date = ref(STANDARD_DATE);
const time = ref(STANDARD_START_TIME);
const lastSuccessAt = ref("");
/** 超时待核实的重建原幂等键与载荷签名，防止再次点击用新键重复提交。 */
const pendingTimeoutKey = ref<{ signature: string; key: string } | null>(null);
const guard = createLatestGuard();
let focusTarget: HTMLElement | null = null;
let activated = false;

const summaryItems = computed(() => {
  const data = snapshot.value;
  if (!data) {
    return [];
  }
  const summary = data.transportSummary;
  return [
    { label: "当前轮次", value: data.roundId },
    { label: "场景版本", value: data.scenarioVersion },
    { label: "在途趟次", value: `${summary.activeTrips} 趟` },
    { label: "在途车辆", value: `${summary.inTransitBikes} 辆` },
    { label: "阻塞趟次", value: `${summary.blockedTrips} 趟` },
    { label: "故障待处置载货", value: `${summary.blockedBikes} 辆` },
    { label: "活动预留", value: `${summary.activeReservations} 项` },
    { label: "在途版本", value: data.transportVersion },
  ];
});

const startAtPreview = computed(() => buildStartAt());

const canSubmit = computed(
  () =>
    props.open &&
    snapshot.value !== null &&
    confirmed.value &&
    !submitting.value &&
    startAtPreview.value !== null,
);

function buildStartAt(): string | null {
  const day = date.value.trim();
  const clock = time.value.trim();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) {
    return null;
  }
  if (!/^\d{2}:\d{2}(?::\d{2})?$/.test(clock)) {
    return null;
  }
  const withSeconds = clock.length === 5 ? `${clock}:00` : clock;
  return `${day}T${withSeconds}+08:00`;
}

function describeError(cause: unknown): UiError {
  if (cause instanceof ApiTimeoutError) {
    return {
      message: `写请求超时，结果待核实：${cause.message}`,
      requestId: cause.requestId ?? "",
    };
  }
  if (cause instanceof ApiError) {
    return {
      message: cause.message || "请求失败",
      requestId: cause.requestId || "",
    };
  }
  return {
    message:
      cause instanceof Error && cause.message
        ? `请求失败：${cause.message}`
        : "请求失败",
    requestId: "",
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
  return `rebuild-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function restoreFocus() {
  const target = focusTarget;
  focusTarget = null;
  if (target && target.isConnected) {
    target.focus();
  }
}

async function loadSnapshot() {
  loading.value = true;
  loadError.value = null;
  const token = guard.begin();
  try {
    const data = await guard.guard(token, getDashboard());
    if (data) {
      snapshot.value = data;
    }
  } catch (cause) {
    if (guard.isCurrent(token)) {
      loadError.value = describeError(cause);
    }
  } finally {
    if (guard.isCurrent(token)) {
      loading.value = false;
    }
  }
}

function activate() {
  if (activated) {
    return;
  }
  activated = true;
  focusTarget =
    props.returnFocusTo ??
    (document.activeElement instanceof HTMLElement
      ? document.activeElement
      : null);
  confirmed.value = false;
  submitError.value = null;
  lastSuccessAt.value = "";
  void loadSnapshot();
  void nextTick(() => {
    dialogRef.value?.focus();
  });
}

function deactivate() {
  if (!activated) {
    return;
  }
  activated = false;
  guard.reset();
  restoreFocus();
}

function close() {
  if (submitting.value) {
    return;
  }
  restoreFocus();
  emit("close");
}

function retryLoad() {
  pendingTimeoutKey.value = null;
  void loadSnapshot();
}

function getFocusableElements(container: HTMLElement): HTMLElement[] {
  const selector =
    'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])';
  return Array.from(container.querySelectorAll<HTMLElement>(selector));
}

function onDialogKeydown(event: KeyboardEvent) {
  if (event.key === "Escape") {
    event.stopPropagation();
    close();
    return;
  }
  if (event.key !== "Tab" || !dialogRef.value) {
    return;
  }
  const focusables = getFocusableElements(dialogRef.value);
  if (focusables.length === 0) {
    event.preventDefault();
    dialogRef.value.focus();
    return;
  }
  const first = focusables[0];
  const last = focusables[focusables.length - 1];
  const active = document.activeElement;
  if (event.shiftKey) {
    if (active === first || active === dialogRef.value) {
      event.preventDefault();
      last.focus();
    }
  } else if (active === last) {
    event.preventDefault();
    first.focus();
  }
}

async function submit() {
  const current = snapshot.value;
  const startAt = buildStartAt();
  if (
    !current ||
    !props.open ||
    submitting.value ||
    !confirmed.value ||
    !startAt
  ) {
    return;
  }
  const signature = `${current.roundId}|${current.configVersion}|${current.transportVersion}|${startAt}`;
  if (
    pendingTimeoutKey.value &&
    pendingTimeoutKey.value.signature !== signature
  ) {
    submitError.value = {
      message:
        "上一次重建请求仍在核实中，请先点击重新读取摘要确认当前轮次后再修改参数。",
      requestId: "",
    };
    return;
  }
  submitting.value = true;
  submitError.value = null;
  const token = guard.begin(current.roundId);
  const idempotencyKey = pendingTimeoutKey.value?.key ?? nextIdempotencyKey();
  try {
    const next = await guard.guard(
      token,
      rebuildSimulationRound(
        {
          roundId: current.roundId,
          transportVersion: current.transportVersion,
          scenarioVersion: current.scenarioVersion,
          startAt,
          confirmed: true,
        },
        {
          ifMatch: current.configVersion,
          idempotencyKey,
        },
      ),
    );
    if (next) {
      pendingTimeoutKey.value = null;
      lastSuccessAt.value = next.simAt;
      restoreFocus();
      emit("rebuilt", next);
    }
  } catch (cause) {
    if (guard.isCurrent(token)) {
      if (cause instanceof ApiTimeoutError) {
        pendingTimeoutKey.value = { signature, key: idempotencyKey };
      }
      submitError.value = describeError(cause);
    }
  } finally {
    submitting.value = false;
  }
}

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      activate();
    } else {
      deactivate();
    }
  },
);

onMounted(() => {
  if (props.open) {
    activate();
  }
});

onBeforeUnmount(() => {
  guard.reset();
  restoreFocus();
});
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="rebuild-backdrop" @click.self="close">
      <section
        ref="dialogRef"
        class="rebuild-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="rebuild-round-title"
        aria-describedby="rebuild-round-desc"
        tabindex="-1"
        @keydown="onDialogKeydown"
      >
        <header class="dialog-header">
          <h2 id="rebuild-round-title">重建场景轮次</h2>
          <button
            type="button"
            class="icon-close"
            aria-label="关闭重建场景弹窗"
            :disabled="submitting"
            @click="close"
          >
            ×
          </button>
        </header>
        <p id="rebuild-round-desc" class="description">
          确认在途摘要后，系统将归档当前轮次并初始化新一轮标准场景。旧轮次数据保持只读，仅用于历史回放与审计，不会删除历史记录。
        </p>

        <p v-if="loading" class="loading" role="status">
          正在读取当前轮次与在途摘要…
        </p>
        <div v-else-if="loadError" class="error-block" role="alert">
          <p>{{ errorText(loadError) }}</p>
          <button type="button" @click="retryLoad">重新读取</button>
        </div>
        <template v-else-if="snapshot">
          <dl class="summary" aria-label="在途摘要">
            <div v-for="item in summaryItems" :key="item.label">
              <dt>{{ item.label }}</dt>
              <dd class="numeric">{{ item.value }}</dd>
            </div>
          </dl>

          <fieldset class="start-field">
            <legend>新轮次起点（Asia/Shanghai）</legend>
            <div class="quick-starts">
              <button
                v-for="option in QUICK_STARTS"
                :key="option.time"
                type="button"
                :aria-pressed="time === option.time"
                @click="time = option.time"
              >
                {{ option.label }}
              </button>
            </div>
            <div class="start-inputs">
              <label>
                日期
                <input v-model="date" type="date" />
              </label>
              <label>
                时刻
                <input v-model="time" type="time" />
              </label>
            </div>
            <p class="preview">
              将提交起点：<span class="numeric">{{
                startAtPreview ?? "请填写有效日期与时刻"
              }}</span>
            </p>
          </fieldset>

          <label class="confirm-row">
            <input v-model="confirmed" type="checkbox" />
            <span>
              我已核对在途与故障待处置载货摘要，确认归档旧轮次并重建标准场景
            </span>
          </label>

          <p v-if="submitError" class="error-block" role="alert">
            {{ errorText(submitError) }}
          </p>
          <p v-if="lastSuccessAt" class="success" role="status">
            已重建轮次，新仿真时刻 {{ lastSuccessAt }}。
          </p>
        </template>

        <footer class="dialog-footer">
          <button type="button" :disabled="submitting" @click="close">
            取消
          </button>
          <button
            type="button"
            class="primary"
            :disabled="!canSubmit"
            @click="submit"
          >
            {{ submitting ? "正在重建…" : "确认重建轮次" }}
          </button>
        </footer>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.rebuild-backdrop {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-4);
  background: rgb(23 23 23 / 48%);
  backdrop-filter: blur(2px);
}

.rebuild-dialog {
  display: grid;
  gap: var(--space-4);
  width: min(640px, 100%);
  max-height: calc(100vh - 32px);
  overflow-y: auto;
  padding: var(--space-6);
  border: 1px solid var(--color-divider);
  border-radius: 12px;
  background: var(--color-bg);
  color: var(--color-text);
  box-shadow: 0 20px 48px rgb(23 23 23 / 22%);
}

.dialog-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
}

.dialog-header h2 {
  margin: 0;
  font-size: var(--font-size-section-title);
  line-height: var(--line-height-section-title);
  font-weight: var(--font-weight-strong);
}

.icon-close {
  width: 40px;
  height: var(--control-height);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font-size: var(--font-size-section-title);
  line-height: 1;
  cursor: pointer;
}

.description {
  margin: 0;
  color: var(--color-text-muted);
}

.summary {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2) var(--space-4);
  margin: 0;
  padding: var(--space-3);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: var(--color-surface);
}

.summary div {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-2);
}

.summary dt {
  color: var(--color-text-muted);
}

.summary dd {
  margin: 0;
  font-weight: var(--font-weight-strong);
  text-align: right;
  word-break: break-all;
}

.start-field {
  display: grid;
  gap: var(--space-2);
  margin: 0;
  padding: var(--space-3);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

.start-field legend {
  padding: 0 var(--space-1);
  font-weight: var(--font-weight-strong);
}

.quick-starts,
.start-inputs {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.start-inputs label {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-muted);
}

.rebuild-dialog button,
.rebuild-dialog input,
.rebuild-dialog select {
  min-height: var(--control-height);
  padding: 0 var(--space-3);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
}

.rebuild-dialog button {
  cursor: pointer;
}

.rebuild-dialog button:disabled {
  color: var(--color-text-muted);
  background: var(--color-surface);
  border-color: var(--color-divider);
  cursor: not-allowed;
}

.rebuild-dialog button[aria-pressed="true"] {
  border-color: var(--color-text);
  background: var(--color-text);
  color: var(--color-bg);
  font-weight: var(--font-weight-strong);
}

.rebuild-dialog input[type="checkbox"] {
  min-height: auto;
  width: 20px;
  height: 20px;
  padding: 0;
  accent-color: var(--color-text);
}

.confirm-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: #fafafa;
  cursor: pointer;
}

.preview {
  margin: 0;
  color: var(--color-text-muted);
}

.error-block {
  margin: 0;
  padding: 10px 12px;
  border: 1px solid #f5c2be;
  border-radius: var(--radius-control);
  background: #fef2f2;
  color: var(--color-danger);
}

.error-block p {
  margin: 0 0 var(--space-2);
}

.success {
  margin: 0;
  color: var(--color-normal);
}

.loading {
  margin: 0;
  color: var(--color-text-muted);
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: var(--space-2);
}

.dialog-footer .primary {
  background: var(--color-text);
  border-color: var(--color-text);
  color: var(--color-bg);
}

.dialog-footer .primary:disabled {
  color: var(--color-text-muted);
  background: var(--color-surface);
  border-color: var(--color-divider);
}
</style>
