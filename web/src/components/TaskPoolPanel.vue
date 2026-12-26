<script setup lang="ts">
/**
 * 统一任务池面板（T-29）。
 * - 按后端调度顺序展示来源、站点、截止/紧急度、需求量、已认领未完成、已送达、
 *   可认领余额、认领车辆与状态；空池固定保留“暂无任务。”。
 * - 提供主动巡检、上报缺口/积压、主动发起单站补车与取消/撤销选中任务入口。
 * - 严禁提供直接修改库存或逐单确认执行的按钮；所有写操作异步等待真实结果。
 * - 写请求超时后记录原 Idempotency-Key，重试沿用原键，禁止换新键重复提交。
 */
import { computed, ref, watch } from "vue";
import { PanelLeftClose, Shield } from "lucide-vue-next";
import { ApiError, ApiTimeoutError } from "../api/client";
import { Progress } from "./ui/progress";
import {
  cancelTask,
  createManualTask,
  runInspection,
  submitReport,
} from "../api/dispatch";
import type {
  InspectionResult,
  ReportDisposition,
  ReportReason,
  ReverseState,
  Source,
  StationInventoryItem,
  TaskItem,
  TaskState,
  TruckItem,
  TruckState,
  Urgency,
} from "../api/types";

const props = withDefaults(
  defineProps<{
    tasks: TaskItem[];
    stations?: StationInventoryItem[];
    trucks?: TruckItem[];
    selectedTaskId?: string | null;
    loading?: boolean;
    busy?: boolean;
    error?: { message: string; requestId?: string } | null;
    routeNotice?: string | null;
    collapsible?: boolean;
  }>(),
  {
    stations: () => [],
    trucks: () => [],
    selectedTaskId: null,
    loading: false,
    busy: false,
    error: null,
    routeNotice: null,
    collapsible: false,
  },
);

const emit = defineEmits<{
  "select-task": [taskId: string];
  refresh: [];
  collapse: [];
}>();

const SOURCE_LABELS: Readonly<Record<Source, string>> = {
  EVENT: "作息事件",
  PATROL: "主动巡检",
  REPORT: "管理员上报",
  MANUAL: "手动发起",
  COMPENSATION: "反向补偿",
};

const TASK_STATE_LABELS: Readonly<Record<TaskState, string>> = {
  WAITING: "等待认领",
  CLAIMED: "已认领",
  EXECUTING: "执行中",
  COMPLETED: "已完成",
  CANCELLED: "已取消",
  EXPIRED: "已过期",
  FAILED: "失败",
};

const URGENCY_LABELS: Readonly<Record<Urgency, string>> = {
  HIGH: "高紧急",
  NORMAL: "普通",
  LOW: "低紧急",
};

const TRUCK_STATE_LABELS: Readonly<Record<TruckState, string>> = {
  IDLE: "空闲",
  TO_PICKUP: "空驶",
  LOADING: "装车",
  IN_TRANSIT: "载货",
  UNLOADING: "卸车",
  BLOCKED: "冻结",
};

const REPORT_REASON_LABELS: Readonly<Record<ReportReason, string>> = {
  SHORTAGE_REPORT: "上报缺口",
  SURPLUS_REPORT: "上报积压候选",
};

const DISPOSITION_LABELS: Readonly<Record<ReportDisposition, string>> = {
  CREATED_TASK: "已创建任务",
  MERGED_TASK: "已归并现有任务",
  LINKED_EVENT: "关联有效事件",
  RECORDED_ONLY: "仅登记",
  SUPPRESSED: "已抑制，不生成任务",
  DEDUPLICATED: "已去重，未重复派车",
};

const REVERSE_STATE_LABELS: Readonly<Record<ReverseState, string>> = {
  REQUESTED: "已受理",
  CANCELLED: "已撤销",
  COMPENSATING: "补偿中",
  COMPENSATED: "已补偿",
  PARTIAL: "部分完成",
  FAILED: "失败",
};

interface Notice {
  kind: "success" | "error" | "timeout";
  message: string;
  requestId: string;
}

type ActiveForm = "report" | "manual" | "cancel" | null;

const activeForm = ref<ActiveForm>(null);
const executing = ref(false);
const notice = ref<Notice | null>(null);
const inspectionResult = ref<InspectionResult | null>(null);

const reportStationId = ref("");
const reportReason = ref<ReportReason>("SHORTAGE_REPORT");
const reportNote = ref("");
const manualStationId = ref("");
const manualNote = ref("");
const cancelReason = ref("");
const cancelCompensate = ref(false);

/** 写超时待核实的原幂等键，避免再次提交时更换新键。 */
const pendingManualKey = ref<{ signature: string; key: string } | null>(null);
const pendingCancelKey = ref<{ taskId: string; key: string } | null>(null);

const isBusy = computed(() => executing.value || props.busy);
const isTimeoutPending = computed(
  () =>
    notice.value?.kind === "timeout" &&
    (activeForm.value === "cancel"
      ? pendingCancelKey.value !== null
      : activeForm.value === "manual"
        ? pendingManualKey.value !== null
        : false),
);

const selectedTask = computed(
  () => props.tasks.find((task) => task.id === props.selectedTaskId) ?? null,
);

/** 当前周期已认领/执行中的调度车搬运量与每仿真分钟 120 辆上限护栏。 */
const QUOTA_LIMIT = 120;
const usedQuota = computed(() =>
  props.tasks.reduce(
    (sum, task) => sum + task.claimedPending + task.delivered,
    0,
  ),
);

watch(
  () => props.stations,
  (list) => {
    if (!list.some((item) => item.stationId === reportStationId.value)) {
      reportStationId.value = list[0]?.stationId ?? "";
    }
    if (!list.some((item) => item.stationId === manualStationId.value)) {
      manualStationId.value = list[0]?.stationId ?? "";
    }
  },
  { immediate: true },
);

watch(
  () => props.selectedTaskId,
  () => {
    cancelReason.value = "";
    cancelCompensate.value = false;
    if (activeForm.value === "cancel" && !props.selectedTaskId) {
      activeForm.value = null;
    }
  },
);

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

function stationLabel(stationId: string): string {
  const station = props.stations.find((item) => item.stationId === stationId);
  return station ? `${station.code} ${station.name}` : stationId;
}

function truckLabel(task: TaskItem): string {
  if (!task.truckId) {
    return "未认领车辆";
  }
  const truck = props.trucks.find((item) => item.id === task.truckId);
  return truck
    ? `${truck.code}（${TRUCK_STATE_LABELS[truck.state]}）`
    : task.truckId;
}

function dueLabel(task: TaskItem): string {
  const deadline = task.deadlineAt ?? task.deadline;
  if (deadline) {
    return `截止 ${formatSimDateTime(deadline)}`;
  }
  return `紧急度 ${URGENCY_LABELS[task.urgency]}`;
}

function readableResultReason(task: TaskItem): string {
  if (task.failureReasonText) {
    return task.failureReasonText;
  }
  if (task.resultCode === 3003) {
    return "剩余时间不足，无法按期完成运输";
  }
  return task.reasonText || `任务异常（状态 ${TASK_STATE_LABELS[task.state]}）`;
}

function taskOvertimeMinutes(task: TaskItem): number | null {
  if (
    typeof task.overtimeMinutes === "number" &&
    Number.isFinite(task.overtimeMinutes)
  ) {
    return task.overtimeMinutes;
  }
  const deadline = task.deadlineAt ?? task.deadline;
  if (!deadline || !task.estimatedCompletionAt) {
    return null;
  }
  const diffMs =
    new Date(task.estimatedCompletionAt).getTime() -
    new Date(deadline).getTime();
  if (!Number.isFinite(diffMs) || diffMs <= 0) {
    return null;
  }
  return Math.ceil(diffMs / 60_000);
}

function decisionSummaryText(task: TaskItem): string {
  const dr = task.decisionRationale;
  if (dr) {
    const parts: string[] = [];
    if (dr.donorStationCode) {
      parts.push(`供车站 ${dr.donorStationCode}`);
    }
    if (dr.donorAvailableSupply > 0 || dr.donorReservedBorrow > 0) {
      parts.push(
        `可供 ${dr.donorAvailableSupply} 辆（预留借出 ${dr.donorReservedBorrow} 辆）`,
      );
    }
    if (dr.donorDistanceM > 0) {
      parts.push(`距离 ${dr.donorDistanceM} m`);
    }
    if (dr.truckCode || dr.truckCapacity > 0) {
      parts.push(
        `${dr.truckCode ?? "调度车"}（容量 ${dr.truckCapacity} 辆，计划 ${dr.plannedQuantity} 辆）`,
      );
    }
    if (dr.sameAreaPreferred) {
      parts.push("本区优先");
    }
    if (dr.strategy) {
      parts.push(dr.strategy);
    }
    if (parts.length > 0) {
      return parts.join(" · ");
    }
  }
  const ds = task.decisionSummary;
  if (ds) {
    const parts: string[] = [];
    if (ds.supplyStationName || ds.supplyStationCode) {
      parts.push(
        `供车站 ${[ds.supplyStationCode, ds.supplyStationName].filter(Boolean).join(" ")}`,
      );
    }
    if (ds.supplySelectionReason) {
      parts.push(ds.supplySelectionReason);
    }
    if (typeof ds.reservedFutureDemand === "number") {
      parts.push(`预留后续需求 ${ds.reservedFutureDemand} 辆`);
    }
    if (typeof ds.shortestPathDistanceM === "number") {
      parts.push(`最短路 ${ds.shortestPathDistanceM} m`);
    }
    if (typeof ds.truckCapacity === "number") {
      parts.push(`车容量 ${ds.truckCapacity} 辆`);
    }
    if (ds.strategyNote) {
      parts.push(ds.strategyNote);
    }
    if (parts.length > 0) {
      return parts.join(" · ");
    }
  }
  const truck = task.truckId
    ? props.trucks.find((item) => item.id === task.truckId)
    : undefined;
  const capacityText = truck ? `车容量 ${truck.capacity} 辆` : "按车辆容量约束";
  return `供车依据：优先本区且预留后续需求 · Dijkstra 最短路径 · ${capacityText} · 多趟贪心分配`;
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

function nextIdempotencyKey(): string {
  if (
    typeof crypto !== "undefined" &&
    typeof crypto.randomUUID === "function"
  ) {
    return crypto.randomUUID();
  }
  return `task-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function selectTask(taskId: string) {
  emit("select-task", taskId);
}

function toggleForm(form: Exclude<ActiveForm, null>) {
  if (form === "cancel" && !selectedTask.value) {
    return;
  }
  activeForm.value = activeForm.value === form ? null : form;
  notice.value = null;
  inspectionResult.value = null;
}

async function onInspect() {
  if (isBusy.value) {
    return;
  }
  executing.value = true;
  notice.value = null;
  inspectionResult.value = null;
  try {
    const result = await runInspection();
    inspectionResult.value = result;
    notice.value = {
      kind: "success",
      message: `巡检完成：检查 ${result.checked} 站，缺车 ${result.shortages} 站（模式 ${result.mode}）。`,
      requestId: "",
    };
    emit("refresh");
  } catch (cause) {
    notice.value = describeError(cause);
  } finally {
    executing.value = false;
  }
}

async function onSubmitReport() {
  if (isBusy.value) {
    return;
  }
  if (!reportStationId.value) {
    notice.value = {
      kind: "error",
      message: "请先选择上报站点。",
      requestId: "",
    };
    return;
  }
  executing.value = true;
  notice.value = null;
  try {
    const result = await submitReport({
      stationId: reportStationId.value,
      reason: reportReason.value,
      note: reportNote.value.trim() || null,
    });
    notice.value = {
      kind: "success",
      message: `上报结果：${DISPOSITION_LABELS[result.disposition]}，结果码 ${result.resultCode}${result.detail ? `，${result.detail}` : ""}。`,
      requestId: "",
    };
    reportNote.value = "";
    emit("refresh");
  } catch (cause) {
    notice.value = describeError(cause);
  } finally {
    executing.value = false;
  }
}

async function onSubmitManualTask() {
  if (isBusy.value) {
    return;
  }
  if (!manualStationId.value) {
    notice.value = {
      kind: "error",
      message: "请先选择补车站点。",
      requestId: "",
    };
    return;
  }
  const note = manualNote.value.trim();
  const signature = `${manualStationId.value}|${note}`;
  const idempotencyKey =
    pendingManualKey.value?.signature === signature
      ? pendingManualKey.value.key
      : nextIdempotencyKey();
  executing.value = true;
  notice.value = null;
  try {
    const task = await createManualTask(
      { stationId: manualStationId.value, note: note || null },
      { idempotencyKey },
    );
    pendingManualKey.value = null;
    notice.value = {
      kind: "success",
      message: `已发起补车：任务 ${task.id}，需求 ${task.quantity} 辆，状态 ${TASK_STATE_LABELS[task.state]}。`,
      requestId: "",
    };
    manualNote.value = "";
    activeForm.value = null;
    emit("refresh");
  } catch (cause) {
    if (cause instanceof ApiTimeoutError) {
      pendingManualKey.value = { signature, key: idempotencyKey };
    }
    notice.value = describeError(cause);
  } finally {
    executing.value = false;
  }
}

async function onSubmitCancel() {
  const task = selectedTask.value;
  if (!task || isBusy.value) {
    return;
  }
  const reasonText = cancelReason.value.trim();
  if (!reasonText) {
    notice.value = {
      kind: "error",
      message: "请填写撤销原因。",
      requestId: "",
    };
    return;
  }
  const idempotencyKey =
    pendingCancelKey.value?.taskId === task.id
      ? pendingCancelKey.value.key
      : nextIdempotencyKey();
  executing.value = true;
  notice.value = null;
  try {
    const result = await cancelTask(
      task.id,
      { reasonText, compensate: cancelCompensate.value },
      { idempotencyKey },
    );
    pendingCancelKey.value = null;
    notice.value = {
      kind: "success",
      message: `撤销已受理：任务 ${task.id}，状态 ${REVERSE_STATE_LABELS[result.state]}${
        result.lineCount ? `，补偿行 ${result.lineCount}` : ""
      }。`,
      requestId: "",
    };
    cancelReason.value = "";
    cancelCompensate.value = false;
    activeForm.value = null;
    emit("refresh");
  } catch (cause) {
    if (cause instanceof ApiTimeoutError) {
      pendingCancelKey.value = { taskId: task.id, key: idempotencyKey };
    }
    notice.value = describeError(cause);
  } finally {
    executing.value = false;
  }
}
</script>

<template>
  <section class="panel task-pool" aria-labelledby="task-pool-title">
    <div class="pool-head">
      <div>
        <h2 id="task-pool-title">统一四级任务池</h2>
        <p class="pool-sub">Unified Task Pool</p>
      </div>
      <div class="pool-head-right">
        <span v-if="loading" class="pool-loading" role="status">读取中…</span>
        <span v-else class="pool-count numeric">{{ tasks.length }} 项</span>
        <button
          v-if="collapsible"
          type="button"
          class="collapse-btn"
          aria-label="收起任务池"
          title="收起任务池"
          @click="emit('collapse')"
        >
          <PanelLeftClose class="size-3.5" aria-hidden="true" />
        </button>
      </div>
    </div>

    <div class="pool-actions" role="group" aria-label="任务池操作">
      <button
        type="button"
        class="primary"
        :disabled="isBusy"
        @click="onInspect"
      >
        主动巡检
      </button>
      <button
        type="button"
        :disabled="isBusy"
        :aria-expanded="activeForm === 'report'"
        @click="toggleForm('report')"
      >
        上报缺口/积压
      </button>
      <button
        type="button"
        :disabled="isBusy"
        :aria-expanded="activeForm === 'manual'"
        @click="toggleForm('manual')"
      >
        主动发起补车
      </button>
      <button
        type="button"
        :disabled="isBusy || !selectedTask"
        :aria-expanded="activeForm === 'cancel'"
        :aria-describedby="!selectedTask ? 'task-cancel-reason' : undefined"
        @click="toggleForm('cancel')"
      >
        取消/撤销选中任务
      </button>
    </div>
    <p v-if="!selectedTask" id="task-cancel-reason" class="hint">
      先在任务列表选中一条任务，才能取消或撤销。
    </p>

    <form
      v-if="activeForm === 'report'"
      class="inline-form"
      @submit.prevent="onSubmitReport"
    >
      <label>
        上报站点
        <select v-model="reportStationId" aria-label="上报站点">
          <option
            v-for="station in stations"
            :key="station.stationId"
            :value="station.stationId"
          >
            {{ station.code }} {{ station.name }}
          </option>
        </select>
      </label>
      <label>
        上报类型
        <select v-model="reportReason" aria-label="上报类型">
          <option value="SHORTAGE_REPORT">
            {{ REPORT_REASON_LABELS.SHORTAGE_REPORT }}
          </option>
          <option value="SURPLUS_REPORT">
            {{ REPORT_REASON_LABELS.SURPLUS_REPORT }}
          </option>
        </select>
      </label>
      <label>
        备注
        <input
          v-model="reportNote"
          type="text"
          maxlength="256"
          aria-label="上报备注"
        />
      </label>
      <button type="submit" :disabled="isBusy">提交上报</button>
    </form>

    <form
      v-if="activeForm === 'manual'"
      class="inline-form"
      @submit.prevent="onSubmitManualTask"
    >
      <label>
        补车站点
        <select v-model="manualStationId" aria-label="补车站点">
          <option
            v-for="station in stations"
            :key="station.stationId"
            :value="station.stationId"
          >
            {{ station.code }} {{ station.name }}
          </option>
        </select>
      </label>
      <label>
        备注
        <input
          v-model="manualNote"
          type="text"
          maxlength="256"
          aria-label="补车备注"
        />
      </label>
      <button type="submit" :disabled="isBusy">
        {{ pendingManualKey ? "按原幂等键重试补车" : "提交补车任务" }}
      </button>
    </form>

    <form
      v-if="activeForm === 'cancel' && selectedTask"
      class="inline-form"
      @submit.prevent="onSubmitCancel"
    >
      <p class="cancel-target">
        撤销对象：任务 {{ selectedTask.id }}（{{
          stationLabel(selectedTask.stationId)
        }}）
      </p>
      <label>
        撤销原因
        <input
          v-model="cancelReason"
          type="text"
          maxlength="256"
          aria-label="撤销原因"
        />
      </label>
      <label class="checkbox">
        <input v-model="cancelCompensate" type="checkbox" />
        对已送达部分申请反向补偿
      </label>
      <button type="submit" :disabled="isBusy">
        {{
          pendingCancelKey?.taskId === selectedTask.id
            ? "按原幂等键重试撤销"
            : "提交撤销"
        }}
      </button>
    </form>

    <p v-if="error" class="notice notice--error" role="alert">
      {{ error.message }}
      <span v-if="error.requestId">（请求编号 {{ error.requestId }}）</span>
    </p>
    <p v-if="routeNotice" class="notice route-notice" role="status">
      {{ routeNotice }}
    </p>
    <p
      v-if="notice"
      class="notice"
      :class="`notice--${notice.kind}`"
      role="alert"
    >
      {{ notice.message }}
      <span v-if="notice.requestId">（请求编号 {{ notice.requestId }}）</span>
      <span v-if="isTimeoutPending" class="timeout-hint">
        请使用原 Idempotency-Key 重试核实，禁止更换新键。
      </span>
    </p>

    <ol v-if="tasks.length" class="task-list">
      <li v-for="(task, index) in tasks" :key="task.id">
        <button
          type="button"
          class="task-item"
          :class="{ 'task-item--selected': task.id === selectedTaskId }"
          :aria-pressed="task.id === selectedTaskId"
          data-testid="task-item"
          :data-task-id="task.id"
          @click="selectTask(task.id)"
        >
          <span class="task-order numeric">{{ index + 1 }}</span>
          <span class="task-main">
            <span class="task-line task-line--head">
              <span class="source-tag" :data-source="task.source">
                {{ SOURCE_LABELS[task.source] }}
              </span>
              <span class="task-station">{{
                stationLabel(task.stationId)
              }}</span>
              <span class="task-due numeric">{{ dueLabel(task) }}</span>
            </span>
            <span class="task-line numeric">
              需求 {{ task.quantity }} · 已认领未完成
              {{ task.claimedPending }} · 已送达 {{ task.delivered }} · 可认领
              {{ task.claimable }}
            </span>
            <span class="task-line task-line--foot">
              <span>认领车辆 {{ truckLabel(task) }}</span>
              <span class="state-tag" :data-state="task.state">
                {{ TASK_STATE_LABELS[task.state] }}
              </span>
              <span v-if="task.cancelRequested" class="cancel-flag">
                撤销已请求
              </span>
            </span>
            <span
              v-if="task.resultCode === 3003"
              class="task-reason-box"
              data-testid="task-3003-reason"
            >
              <strong class="reason-headline">
                {{ readableResultReason(task) }}
              </strong>
              <span class="reason-meta numeric">
                截止
                {{
                  (task.deadlineAt ?? task.deadline)
                    ? formatSimDateTime(
                        (task.deadlineAt ?? task.deadline) as string,
                      )
                    : "—"
                }}
                · 预计卸车完成
                {{
                  task.estimatedCompletionAt
                    ? formatSimDateTime(task.estimatedCompletionAt)
                    : "—"
                }}
                <template v-if="taskOvertimeMinutes(task) !== null">
                  · 预计超时 {{ taskOvertimeMinutes(task) }} 分钟
                </template>
              </span>
              <details class="tech-details" @click.stop>
                <summary>技术详情</summary>
                <span class="numeric">结果码 {{ task.resultCode }}</span>
              </details>
            </span>
            <span v-else-if="task.resultCode !== 0" class="task-reason-box">
              <span class="reason-headline">{{
                readableResultReason(task)
              }}</span>
              <details class="tech-details" @click.stop>
                <summary>技术详情</summary>
                <span class="numeric">结果码 {{ task.resultCode }}</span>
              </details>
            </span>
            <span
              v-if="
                task.id === selectedTaskId ||
                task.decisionRationale ||
                task.decisionSummary
              "
              class="decision-basis"
              data-testid="task-decision-basis"
            >
              决策依据：{{ decisionSummaryText(task) }}
            </span>
          </span>
        </button>
      </li>
    </ol>
    <p v-else class="pool-empty">暂无任务。</p>

    <footer class="quota-guardrail" aria-label="搬运限额护栏">
      <div class="quota-head">
        <span class="quota-label">
          <Shield class="size-3.5 text-[#166534]" aria-hidden="true" />
          <span>搬运限额护栏</span>
        </span>
        <span class="quota-val numeric">
          {{ usedQuota }} / {{ QUOTA_LIMIT }} 辆/分
        </span>
      </div>
      <Progress
        :model-value="usedQuota"
        :max="QUOTA_LIMIT"
        :indicator-class="
          usedQuota >= QUOTA_LIMIT * 0.85
            ? 'bg-[#B42318]'
            : 'bg-gradient-to-r from-[#10B981] to-[#0EA5E9]'
        "
        class="h-1.5"
      />
    </footer>
  </section>
</template>

<style scoped>
.task-pool {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  max-height: 440px;
  padding: 14px;
  overflow: hidden;
  border: 1px solid rgb(226 232 240 / 92%);
  border-radius: 14px;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(10px);
  box-shadow: 0 8px 24px rgb(15 23 42 / 7%);
}

/* 头部、操作区、提示与限额护栏保持固有高度，只有任务列表参与伸缩与内部滚动。 */
.task-pool > :not(.task-list) {
  flex-shrink: 0;
}

.pool-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-2);
}

.pool-head h2 {
  font-size: 15px;
  line-height: 20px;
}

.pool-sub {
  margin: 1px 0 0;
  font-size: 11px;
  line-height: 14px;
  color: #737373;
}

.pool-head-right {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.collapse-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  min-height: 26px;
  height: 26px;
  padding: 0;
  border: 1px solid #e2e8f0;
  border-radius: 7px;
  background: #ffffff;
  color: #64748b;
  cursor: pointer;
}

.collapse-btn:hover {
  background: #f1f5f9;
  color: #0f172a;
}

.pool-count {
  padding: 2px 8px;
  border-radius: 16px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  font-size: 11px;
  font-weight: 600;
  color: #475569;
}

.pool-loading {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.pool-actions {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
}

.pool-actions button,
.inline-form button {
  min-height: 34px;
  height: 34px;
  padding: 0 10px;
  border: 1px solid #d4d8df;
  border-radius: 9px;
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color 150ms ease,
    border-color 150ms ease;
}

.pool-actions button:hover:not(:disabled),
.inline-form button:hover:not(:disabled) {
  background: var(--color-surface);
  border-color: #525252;
}

.pool-actions button.primary {
  border-color: var(--color-text);
  background: var(--color-text);
  color: var(--color-bg);
}

.pool-actions button.primary:hover:not(:disabled) {
  background: #2c2c2c;
}

.pool-actions button:disabled,
.inline-form button:disabled {
  color: var(--color-text-muted);
  background: var(--color-surface);
  border-color: var(--color-divider);
  cursor: not-allowed;
}

.hint,
.cancel-target {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.inline-form {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: #fafafa;
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.inline-form label {
  display: grid;
  gap: var(--space-1);
  color: var(--color-text-muted);
  font-weight: 500;
}

.inline-form label.checkbox {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.inline-form select,
.inline-form input[type="text"] {
  width: 100%;
  min-width: 0;
  height: var(--control-height);
  padding: 0 var(--space-3);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
}

.inline-form input[type="checkbox"] {
  height: auto;
}

.notice {
  margin: 0;
  padding: 8px 12px;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: var(--color-surface);
  color: var(--color-text);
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

.route-notice {
  border-color: #fde68a;
  background: #fffbeb;
  color: var(--color-backlog);
}

.timeout-hint {
  display: block;
  margin-top: var(--space-1);
}

.task-list {
  display: grid;
  align-content: start;
  gap: 8px;
  flex: 1 1 0;
  min-height: 120px;
  margin: 0;
  padding: 0;
  list-style: none;
  overflow-y: auto;
}

.task-item {
  display: flex;
  align-items: flex-start;
  width: 100%;
  height: auto;
  min-height: var(--table-row-height);
  gap: 8px;
  padding: 10px;
  border: 1px solid #e7eaef;
  border-radius: 10px;
  background: #fafbfc;
  color: inherit;
  font: inherit;
  text-align: left;
  white-space: normal;
  cursor: pointer;
  transition:
    background-color 150ms ease,
    border-color 150ms ease,
    box-shadow 150ms ease;
}

.task-item:hover {
  background: #ffffff;
  border-color: #cbd5e1;
}

.task-item--selected {
  background: #f0f6ff;
  border-color: #60a5fa;
  box-shadow: 0 0 0 1px rgb(29 78 216 / 14%);
}

.task-order {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  width: 20px;
  height: 20px;
  margin-top: 1px;
  border-radius: 9999px;
  background: var(--color-surface);
  color: var(--color-text-muted);
  font-size: 11px;
  font-weight: 600;
}

.task-item--selected .task-order {
  background: #1d4ed8;
  color: #ffffff;
}

.task-main {
  display: grid;
  min-width: 0;
  flex: 1;
  gap: 4px;
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.task-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  overflow-wrap: anywhere;
}

.task-line--head {
  color: var(--color-text);
  font-weight: var(--font-weight-strong);
}

.task-line--foot {
  color: var(--color-text-muted);
}

.source-tag,
.state-tag {
  padding: 1px 8px;
  border: 1px solid #e5e5e5;
  border-radius: var(--radius-tag);
  background: var(--color-surface);
  color: var(--color-text-muted);
  font-size: 11px;
  line-height: 17px;
  font-weight: 500;
  white-space: nowrap;
}

.task-item--selected .source-tag,
.task-item--selected .state-tag {
  background: var(--color-bg);
}

.source-tag[data-source="EVENT"] {
  border-color: #fecaca;
  background: #fef2f2;
  color: #b42318;
}

.source-tag[data-source="PATROL"] {
  border-color: #bae6fd;
  background: #f0f9ff;
  color: #0369a1;
}

.source-tag[data-source="COMPENSATION"] {
  border-color: #e9d5ff;
  background: #faf5ff;
  color: #7e22ce;
}

.source-tag[data-source="MANUAL"] {
  border-color: #c7d2fe;
  background: #eef2ff;
  color: #3730a3;
}

.state-tag[data-state="EXECUTING"],
.state-tag[data-state="CLAIMED"] {
  border-color: #bfdbfe;
  background: #eff6ff;
  color: var(--color-transit);
}

.state-tag[data-state="COMPLETED"] {
  border-color: #bbf7d0;
  background: #f0fdf4;
  color: var(--color-normal);
}

.state-tag[data-state="FAILED"] {
  border-color: #f5c2be;
  background: #fef2f2;
  color: var(--color-shortage);
}

.cancel-flag {
  color: var(--color-backlog);
  font-weight: 500;
}

.result-code {
  color: var(--color-shortage);
}

.pool-empty {
  margin: 0;
  padding: 24px 12px;
  border-radius: 10px;
  background: #f8fafc;
  color: var(--color-text-muted);
  text-align: center;
  flex: 1 1 auto;
}

.task-reason-box {
  display: grid;
  gap: 2px;
  padding: 5px 7px;
  border: 1px solid #fecaca;
  border-radius: 6px;
  background: #fef2f2;
  color: #991b1b;
  font-size: 11px;
  line-height: 1.4;
}

.reason-headline {
  font-weight: 700;
}

.reason-meta {
  color: #7f1d1d;
  font-size: 10.5px;
}

.tech-details {
  margin-top: 2px;
  color: #64748b;
  font-size: 10.5px;
}

.tech-details summary {
  cursor: pointer;
  user-select: none;
  color: #475569;
}

.decision-basis {
  padding: 4px 7px;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #f8fafc;
  color: #475569;
  font-size: 10.5px;
  line-height: 1.4;
}

.quota-guardrail {
  display: grid;
  gap: 6px;
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px solid #e7eaef;
}

.quota-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
}

.quota-label {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 600;
  color: #334155;
}

.quota-val {
  font-weight: 600;
  color: #0f172a;
}

@media (min-width: 1600px) {
  .task-pool {
    max-height: 620px;
  }
}

/* 左侧栏高度不足时，优先收起低优先级的操作提示，把高度让给任务清单与流水面板。 */
@container (max-height: 480px) {
  .hint {
    display: none;
  }
}
</style>
