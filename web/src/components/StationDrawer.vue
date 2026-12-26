<script setup lang="ts">
/**
 * 站点详情侧栏（T-29）。
 * - 展示站号、站名、苑区、容量、现存量（只读）、取/送预留、有效目标及来源、
 *   净缺口、可供余量、告警与冷却状态。
 * - 提供快捷上报本站缺口/积压与主动发起本站补车入口；严禁任何改库存操作。
 * - 关闭侧栏后焦点返回打开前的入口（由调用方传入 returnFocusTo）。
 */
import { computed, nextTick, ref, watch } from "vue";
import { X } from "lucide-vue-next";
import { ApiError, ApiTimeoutError } from "../api/client";
import { createManualTask, submitReport } from "../api/dispatch";
import type {
  ReportDisposition,
  ReportReason,
  StationInventoryItem,
} from "../api/types";

const props = withDefaults(
  defineProps<{
    open: boolean;
    station?: StationInventoryItem | null;
    returnFocusTo?: HTMLElement | null;
    busy?: boolean;
  }>(),
  {
    station: null,
    returnFocusTo: null,
    busy: false,
  },
);

const emit = defineEmits<{
  close: [];
  changed: [];
}>();

const AREA_LABELS: Readonly<Record<string, string>> = {
  WEST: "西苑",
  CENTRAL: "中苑",
  EAST: "东苑",
};

const TARGET_SOURCE_LABELS = {
  BASE: "基础目标",
  EVENT: "事件目标",
} as const;

const DISPOSITION_LABELS: Readonly<Record<ReportDisposition, string>> = {
  CREATED_TASK: "已创建任务",
  MERGED_TASK: "已归并现有任务",
  LINKED_EVENT: "关联有效事件",
  RECORDED_ONLY: "仅登记",
  SUPPRESSED: "已抑制，不生成任务",
  DEDUPLICATED: "已去重，未重复派车",
};

interface Notice {
  kind: "success" | "error" | "timeout";
  message: string;
  requestId: string;
}

const closeButton = ref<HTMLButtonElement | null>(null);
const executing = ref(false);
const notice = ref<Notice | null>(null);
const pendingManualKey = ref<{ stationId: string; key: string } | null>(null);
const burstExtraDemand = ref(8);
const burstEventKey = ref("");
const lastBurstSubmission = ref<{
  stationId: string;
  extraDemand: number;
  eventKey: string;
  idempotencyKey: string;
} | null>(null);
let focusTarget: HTMLElement | null = null;

const isBusy = computed(() => executing.value || props.busy);

const emptySlots = computed(() => {
  const station = props.station;
  if (!station) {
    return 0;
  }
  if (typeof station.emptySlots === "number") {
    return station.emptySlots;
  }
  return Math.max(0, station.capacity - station.onHand);
});

const onTimeReservedIn = computed(() => {
  const station = props.station;
  if (!station) {
    return 0;
  }
  return typeof station.onTimeReservedIn === "number"
    ? station.onTimeReservedIn
    : station.reservedIn;
});

const lateReservedIn = computed(() => {
  const station = props.station;
  if (!station) {
    return 0;
  }
  return typeof station.lateReservedIn === "number"
    ? station.lateReservedIn
    : 0;
});

const remainingGap = computed(() => {
  const station = props.station;
  if (!station) {
    return 0;
  }
  if (typeof station.remainingGap === "number") {
    return station.remainingGap;
  }
  return Math.max(0, station.gap - onTimeReservedIn.value);
});

const hasOverflowRisk = computed(
  () =>
    Boolean(props.station?.postDeadlineOverflowRisk) ||
    lateReservedIn.value > 0,
);

const canReplayBurst = computed(
  () =>
    lastBurstSubmission.value !== null &&
    lastBurstSubmission.value.stationId === props.station?.stationId,
);

const areaLabel = computed(() => {
  const area = props.station?.area ?? "";
  return AREA_LABELS[area] ?? area;
});

const targetSourceLabel = computed(() => {
  const source = props.station?.targetSource;
  return source ? TARGET_SOURCE_LABELS[source] : "基础目标";
});

const cooldownLabel = computed(() => {
  const until = props.station?.cooldownUntil;
  if (!until) {
    return "未处于冷却";
  }
  const date = new Date(until);
  if (Number.isNaN(date.getTime())) {
    return until;
  }
  return `冷却至 ${formatSimDateTime(until)}`;
});

const alertLabel = computed(() => {
  const station = props.station;
  if (!station) {
    return "—";
  }
  return station.alertOpen ? `告警中（第 ${station.alertCycle} 轮）` : "无告警";
});

const dateTimeFormatter = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  second: "2-digit",
  hourCycle: "h23",
});

function formatSimDateTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  const parts = dateTimeFormatter.formatToParts(date);
  const pick = (type: Intl.DateTimeFormatPartTypes) =>
    parts.find((part) => part.type === type)?.value ?? "";
  return `${pick("month")}-${pick("day")} ${pick("hour")}:${pick("minute")}:${pick("second")}`;
}

function nextIdempotencyKey(): string {
  if (
    typeof crypto !== "undefined" &&
    typeof crypto.randomUUID === "function"
  ) {
    return crypto.randomUUID();
  }
  return `station-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function describeError(cause: unknown): Notice {
  if (cause instanceof ApiTimeoutError) {
    return {
      kind: "timeout",
      message: cause.message,
      requestId: cause.requestId ?? "",
    };
  }
  if (cause instanceof ApiError) {
    return {
      kind: "error",
      message: cause.message || "请求失败",
      requestId: cause.requestId || "",
    };
  }
  return {
    kind: "error",
    message:
      cause instanceof Error && cause.message
        ? `请求失败：${cause.message}`
        : "请求失败",
    requestId: "",
  };
}

watch(
  () => props.open,
  async (open) => {
    if (open) {
      focusTarget = props.returnFocusTo ?? null;
      notice.value = null;
      await nextTick();
      closeButton.value?.focus();
      return;
    }
    const target = focusTarget;
    focusTarget = null;
    if (target) {
      await nextTick();
      if (typeof target.focus === "function") {
        target.focus();
      }
    }
  },
  { immediate: true },
);

watch(
  () => props.station?.stationId,
  () => {
    notice.value = null;
    pendingManualKey.value = null;
  },
);

function close() {
  emit("close");
}

async function report(reason: ReportReason) {
  const station = props.station;
  if (!station || isBusy.value) {
    return;
  }
  executing.value = true;
  notice.value = null;
  try {
    const result = await submitReport({
      stationId: station.stationId,
      reason,
      note: null,
    });
    notice.value = {
      kind: "success",
      message: `上报结果：${DISPOSITION_LABELS[result.disposition]}，结果码 ${result.resultCode}${result.detail ? `，${result.detail}` : ""}。`,
      requestId: "",
    };
    emit("changed");
  } catch (cause) {
    notice.value = describeError(cause);
  } finally {
    executing.value = false;
  }
}

const BURST_EXTRA_DEMAND_MIN = 1;
const BURST_EXTRA_DEMAND_MAX = 120;

function parseBurstExtraDemand(raw: unknown): number | null {
  if (typeof raw === "number") {
    return Number.isInteger(raw) &&
      raw >= BURST_EXTRA_DEMAND_MIN &&
      raw <= BURST_EXTRA_DEMAND_MAX
      ? raw
      : null;
  }
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  if (!/^\d+$/.test(trimmed)) {
    return null;
  }
  const value = Number(trimmed);
  return Number.isInteger(value) &&
    value >= BURST_EXTRA_DEMAND_MIN &&
    value <= BURST_EXTRA_DEMAND_MAX
    ? value
    : null;
}

async function submitBurstReport(replaySameEvent = false) {
  const station = props.station;
  if (!station || isBusy.value) {
    return;
  }
  let extraDemand: number;
  let eventKey: string;
  let idempotencyKey: string;
  if (replaySameEvent) {
    const last = lastBurstSubmission.value;
    if (!last || last.stationId !== station.stationId) {
      return;
    }
    extraDemand = last.extraDemand;
    eventKey = last.eventKey;
    idempotencyKey = last.idempotencyKey;
  } else {
    const parsed = parseBurstExtraDemand(burstExtraDemand.value);
    if (parsed === null) {
      notice.value = {
        kind: "error",
        message: `额外缺口辆数必须是 ${BURST_EXTRA_DEMAND_MIN} 至 ${BURST_EXTRA_DEMAND_MAX} 的整数，未提交请求。`,
        requestId: "",
      };
      return;
    }
    extraDemand = parsed;
    eventKey =
      burstEventKey.value.trim() || `burst-${station.code}-${Date.now()}`;
    idempotencyKey = nextIdempotencyKey();
  }

  if (!eventKey) {
    return;
  }
  burstEventKey.value = eventKey;
  executing.value = true;
  notice.value = null;
  try {
    const result = await submitReport(
      {
        stationId: station.stationId,
        reason: "SHORTAGE_REPORT",
        note: `模拟突发缺车 +${extraDemand} 辆（事件 ${eventKey}）`,
        extraDemand,
        eventKey,
      },
      { idempotencyKey },
    );
    lastBurstSubmission.value = {
      stationId: station.stationId,
      extraDemand,
      eventKey,
      idempotencyKey,
    };
    const dedupHint =
      result.deduplicated && result.disposition !== "DEDUPLICATED"
        ? "（已去重 deduplicated，需求与派车未重复增加）"
        : "";
    notice.value = {
      kind: "success",
      message: `${replaySameEvent ? "重复提交结果" : "突发缺车上报"}：${DISPOSITION_LABELS[result.disposition]}，结果码 ${result.resultCode}${dedupHint}${result.detail ? `，${result.detail}` : ""}。`,
      requestId: "",
    };
    emit("changed");
  } catch (cause) {
    notice.value = describeError(cause);
  } finally {
    executing.value = false;
  }
}

async function startManualTask() {
  const station = props.station;
  if (!station || isBusy.value) {
    return;
  }
  const idempotencyKey =
    pendingManualKey.value?.stationId === station.stationId
      ? pendingManualKey.value.key
      : nextIdempotencyKey();
  executing.value = true;
  notice.value = null;
  try {
    const task = await createManualTask(
      { stationId: station.stationId, note: null },
      { idempotencyKey },
    );
    pendingManualKey.value = null;
    notice.value = {
      kind: "success",
      message: `已发起本站补车：任务 ${task.id}，需求 ${task.quantity} 辆。`,
      requestId: "",
    };
    emit("changed");
  } catch (cause) {
    if (cause instanceof ApiTimeoutError) {
      pendingManualKey.value = {
        stationId: station.stationId,
        key: idempotencyKey,
      };
    }
    notice.value = describeError(cause);
  } finally {
    executing.value = false;
  }
}
</script>

<template>
  <aside
    v-if="open && station"
    class="station-drawer"
    role="dialog"
    aria-labelledby="station-drawer-title"
    data-testid="station-drawer"
    @keydown.esc.stop.prevent="close"
  >
    <header class="drawer-head">
      <h2 id="station-drawer-title">{{ station.code }} {{ station.name }}</h2>
      <button
        ref="closeButton"
        type="button"
        class="close-button"
        aria-label="关闭站点详情"
        @click="close"
      >
        <X class="size-4" aria-hidden="true" />
        <span class="sr-only">关闭</span>
      </button>
    </header>

    <dl class="station-facts">
      <div>
        <dt>站号</dt>
        <dd class="numeric">{{ station.code }}</dd>
      </div>
      <div>
        <dt>站名</dt>
        <dd>{{ station.name }}</dd>
      </div>
      <div>
        <dt>苑区</dt>
        <dd>{{ areaLabel }}</dd>
      </div>
      <div>
        <dt>容量（辆）</dt>
        <dd class="numeric">{{ station.capacity }}</dd>
      </div>
      <div>
        <dt>现存量（只读，辆）</dt>
        <dd class="numeric">{{ station.onHand }}</dd>
      </div>
      <div>
        <dt>取车预留（辆）</dt>
        <dd class="numeric">{{ station.reservedOut }}</dd>
      </div>
      <div>
        <dt>送车预留（辆）</dt>
        <dd class="numeric">{{ station.reservedIn }}</dd>
      </div>
      <div>
        <dt>有效目标（辆）</dt>
        <dd class="numeric">{{ station.target }}（{{ targetSourceLabel }}）</dd>
      </div>
      <div>
        <dt>净缺口（辆）</dt>
        <dd class="numeric gap-value">{{ station.gap }}</dd>
      </div>
      <div>
        <dt>可供余量（辆）</dt>
        <dd class="numeric">
          {{ station.availableSurplus ?? 0 }}
        </dd>
      </div>
      <div>
        <dt>告警状态</dt>
        <dd>{{ alertLabel }}</dd>
      </div>
      <div>
        <dt>冷却状态</dt>
        <dd>{{ cooldownLabel }}</dd>
      </div>
    </dl>

    <section
      class="eta-split-card"
      aria-label="ETA 缺口拆分"
      data-testid="station-eta-split"
    >
      <h3>ETA 缺口拆分</h3>
      <dl class="eta-split-grid numeric">
        <div>
          <dt>当前可借</dt>
          <dd>{{ station.onHand }} 辆</dd>
        </div>
        <div>
          <dt>剩余空位</dt>
          <dd>{{ emptySlots }} 位</dd>
        </div>
        <div>
          <dt>预计缺口</dt>
          <dd>{{ station.gap }} 辆</dd>
        </div>
        <div>
          <dt>预约调入量</dt>
          <dd>{{ station.reservedIn }} 辆</dd>
        </div>
        <div>
          <dt>预计按时送达</dt>
          <dd class="eta-ontime">{{ onTimeReservedIn }} 辆</dd>
        </div>
        <div>
          <dt>预计迟到</dt>
          <dd :class="{ 'eta-late': lateReservedIn > 0 }">
            {{ lateReservedIn }} 辆
          </dd>
        </div>
        <div class="eta-remaining-row">
          <dt>截止前剩余缺口</dt>
          <dd class="gap-value">{{ remainingGap }} 辆</dd>
        </div>
      </dl>
      <p
        v-if="hasOverflowRisk"
        class="overflow-risk-alert"
        role="alert"
        data-testid="overflow-risk-alert"
      >
        存在迟到溢出风险：部分预约调入车辆预计在截止后才送达，请注意截止前剩余缺口。
      </p>
    </section>

    <section
      class="burst-report-card"
      aria-label="模拟突发缺车"
      data-testid="burst-report-card"
    >
      <h3>模拟突发缺车</h3>
      <form class="burst-form" @submit.prevent="submitBurstReport(false)">
        <label>
          额外缺口辆数
          <input
            v-model.number="burstExtraDemand"
            type="number"
            required
            min="1"
            max="120"
            step="1"
            class="numeric"
            aria-label="额外缺口辆数"
            data-testid="burst-extra-demand-input"
          />
        </label>
        <label>
          事件编号
          <input
            v-model="burstEventKey"
            type="text"
            placeholder="留空自动生成"
            aria-label="事件编号"
            data-testid="burst-event-key-input"
          />
        </label>
        <div class="burst-actions">
          <button
            type="submit"
            :disabled="isBusy"
            data-testid="burst-submit-btn"
          >
            提交突发缺车
          </button>
          <button
            type="button"
            :disabled="isBusy || !canReplayBurst"
            data-testid="burst-replay-btn"
            @click="submitBurstReport(true)"
          >
            重复提交同一事件
          </button>
        </div>
      </form>
    </section>

    <div class="drawer-actions" role="group" aria-label="站点快捷操作">
      <button
        type="button"
        :disabled="isBusy"
        @click="report('SHORTAGE_REPORT')"
      >
        上报本站缺口
      </button>
      <button
        type="button"
        :disabled="isBusy"
        @click="report('SURPLUS_REPORT')"
      >
        上报本站积压
      </button>
      <button
        type="button"
        class="primary"
        :disabled="isBusy"
        @click="startManualTask"
      >
        {{ pendingManualKey ? "按原幂等键重试补车" : "主动发起本站补车" }}
      </button>
    </div>

    <p
      v-if="notice"
      class="notice"
      :class="`notice--${notice.kind}`"
      role="alert"
    >
      {{ notice.message }}
      <span v-if="notice.requestId">（请求编号 {{ notice.requestId }}）</span>
      <span v-if="pendingManualKey" class="timeout-hint">
        请使用原 Idempotency-Key 重试核实，禁止更换新键。
      </span>
    </p>

    <p class="readonly-note">库存与预留由仿真与调度执行维护，此处只读。</p>
  </aside>
</template>

<style scoped>
.station-drawer {
  position: fixed;
  top: 124px;
  right: 16px;
  z-index: 45;
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: min(340px, calc(100vw - 32px));
  max-height: calc(100dvh - 208px);
  padding: 16px;
  overflow-y: auto;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 14px;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(12px);
  box-shadow: 0 12px 32px rgb(15 23 42 / 12%);
  animation: drawer-slide-in 190ms cubic-bezier(0.16, 1, 0.3, 1);
}

@keyframes drawer-slide-in {
  from {
    opacity: 0;
    transform: translateX(18px);
  }
  to {
    opacity: 1;
    transform: translateX(0);
  }
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}

.drawer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  padding-bottom: 12px;
  border-bottom: 1px solid #eeeeee;
}

.drawer-head h2 {
  margin: 0;
}

.close-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  width: 30px;
  min-height: 30px;
  height: 30px;
  padding: 0;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #ffffff;
  color: #475569;
  cursor: pointer;
  transition: background-color 150ms ease;
}

.close-button:hover {
  background: var(--color-surface);
}

.station-facts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin: 0;
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.station-facts div {
  display: grid;
  gap: 2px;
  padding: 8px 10px;
  border: 1px solid #ececec;
  border-radius: 8px;
  background: #fafafa;
}

.station-facts dt {
  color: var(--color-text-muted);
}

.station-facts dd {
  margin: 0;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.gap-value {
  color: var(--color-shortage);
  font-weight: var(--font-weight-strong);
}

.drawer-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.drawer-actions button {
  height: var(--control-height);
  padding: 0 var(--space-3);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color 150ms ease,
    border-color 150ms ease;
}

.drawer-actions button:hover:not(:disabled) {
  background: var(--color-surface);
  border-color: #525252;
}

.drawer-actions button.primary {
  border-color: var(--color-text);
  background: var(--color-text);
  color: var(--color-bg);
}

.drawer-actions button.primary:hover:not(:disabled) {
  background: #2c2c2c;
}

.drawer-actions button:disabled {
  color: var(--color-text-muted);
  background: var(--color-surface);
  border-color: var(--color-divider);
  cursor: not-allowed;
}

.notice {
  margin: 0;
  padding: 8px 12px;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: var(--color-surface);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  overflow-wrap: anywhere;
}

.notice--success {
  border-color: #bbf7d0;
  background: #f0fdf4;
  color: var(--color-normal);
}

.notice--error {
  border-color: #f5c2be;
  background: #fef2f2;
  color: var(--color-shortage);
}

.notice--timeout {
  border-color: #fde68a;
  background: #fffbeb;
  color: var(--color-backlog);
}

.timeout-hint {
  display: block;
  margin-top: var(--space-1);
}

.readonly-note {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.eta-split-card,
.burst-report-card {
  display: grid;
  gap: 8px;
  padding: 10px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
}

.eta-split-card h3,
.burst-report-card h3 {
  margin: 0;
  font-size: 12.5px;
  font-weight: 700;
  color: #0f172a;
}

.eta-split-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
  margin: 0;
  font-size: 11.5px;
}

.eta-split-grid div {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 4px 6px;
  border-radius: 6px;
  background: #ffffff;
  border: 1px solid #eef2f6;
}

.eta-split-grid dt {
  color: #64748b;
}

.eta-split-grid dd {
  margin: 0;
  font-weight: 700;
}

.eta-remaining-row {
  grid-column: span 2;
  background: #fef2f2 !important;
  border-color: #fecaca !important;
}

.eta-ontime {
  color: #15803d;
}

.eta-late {
  color: #b45309;
}

.overflow-risk-alert {
  margin: 0;
  padding: 6px 8px;
  border: 1px solid #fbbf24;
  border-radius: 6px;
  background: #fffbeb;
  color: #92400e;
  font-size: 11px;
  font-weight: 600;
}

.burst-form {
  display: grid;
  gap: 8px;
}

.burst-form label {
  display: grid;
  gap: 3px;
  font-size: 11px;
  color: #475569;
}

.burst-form input {
  height: 30px;
  padding: 0 8px;
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  background: #ffffff;
  font-size: 12px;
  color: #0f172a;
}

.burst-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.burst-actions button {
  height: 30px;
  padding: 0 10px;
  border: 1px solid #cbd5e1;
  border-radius: 7px;
  background: #ffffff;
  color: #0f172a;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.burst-actions button:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

@media (max-width: 640px) {
  .station-facts {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
