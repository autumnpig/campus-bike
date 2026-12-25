<script setup lang="ts">
/**
 * 作息事件新增/编辑弹窗（T-31）。
 * - 新增携带 Idempotency-Key；写请求超时后复用原键，禁止换新键重发。
 * - 编辑读取事件详情并以 If-Match 携带事件版本。
 * - 多站点目标实时预览有效目标（绝对值或基础目标 + 调整量）与容量越界提示。
 * - 支持 Escape 关闭、Tab 焦点陷阱与关闭后焦点回归入口。
 */
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
  watch,
} from "vue";
import { ApiError, ApiTimeoutError, createLatestGuard } from "../api/client";
import { createEvent, getEvent, updateEvent } from "../api/campus";
import {
  EVENT_DIRECTIONS,
  EVENT_KINDS,
  TARGET_MODES,
  type EntityId,
  type EventDetail,
  type EventDirection,
  type EventKind,
  type EventTargetInput,
  type StationDetail,
  type StationPolicy,
  type TargetMode,
} from "../api/types";

const props = defineProps<{
  open: boolean;
  eventId?: EntityId | null;
  stations: StationDetail[];
  policies?: Record<string, StationPolicy>;
  defaultStationId?: EntityId | null;
  returnFocusTo?: HTMLElement | null;
}>();

const emit = defineEmits<{
  close: [];
  saved: [event: EventDetail];
}>();

const LEAD_MINUTES = 30;

const KIND_LABELS: Record<EventKind, string> = {
  CLASS_START: "上课",
  CLASS_END: "下课",
  MEAL: "饭点",
  LIBRARY_OPEN: "开馆",
  LIBRARY_CLOSE: "闭馆",
};

const DIRECTION_LABELS: Record<EventDirection, string> = {
  SUPPLY: "供给（送车）",
  DEMAND: "需求（取车）",
};

const MODE_LABELS: Record<TargetMode, string> = {
  ABSOLUTE: "绝对值",
  DELTA: "相对调整量",
};

const WEEKDAYS = [
  { value: 1, label: "周一" },
  { value: 2, label: "周二" },
  { value: 3, label: "周三" },
  { value: 4, label: "周四" },
  { value: 5, label: "周五" },
  { value: 6, label: "周六" },
  { value: 7, label: "周日" },
] as const;

interface TargetDraft {
  stationId: EntityId;
  targetMode: TargetMode;
  targetValue: string | number;
  direction: EventDirection;
  rationale: string;
}

interface UiError {
  message: string;
  requestId: string;
  code?: number;
  status?: number;
  fields: Record<string, string>;
}

const dialogRef = ref<HTMLElement | null>(null);
const form = reactive({
  name: "",
  kind: "CLASS_START" as EventKind,
  localTime: "07:30:00",
  weekdays: [1, 2, 3, 4, 5] as number[],
  enabled: true,
  targets: [] as TargetDraft[],
});

const version = ref<number | null>(null);
const loading = ref(false);
const loadError = ref<UiError | null>(null);
const submitting = ref(false);
const submitError = ref<UiError | null>(null);
const fieldErrors = reactive<Record<string, string>>({});
/** 超时待核实的原幂等键与载荷签名，防止再次点击用新键重复提交。 */
const pendingTimeoutKey = ref<{ signature: string; key: string } | null>(null);

const guard = createLatestGuard();
let focusTarget: HTMLElement | null = null;
let activated = false;

const isEditing = computed(() => Boolean(props.eventId));
const title = computed(() =>
  isEditing.value ? "编辑作息事件" : "新增作息事件",
);

const effectivePreview = computed(() => {
  const match = /^([01]\d|2[0-3]):([0-5]\d)(?::([0-5]\d))?$/.exec(
    form.localTime.trim(),
  );
  if (!match) {
    return null;
  }
  const total = Number(match[1]) * 60 + Number(match[2]) - LEAD_MINUTES;
  const wrapped = total < 0;
  const normalized = ((total % 1440) + 1440) % 1440;
  return {
    time: `${pad(Math.floor(normalized / 60))}:${pad(normalized % 60)}:${match[3] ?? "00"}`,
    wrapped,
  };
});

function pad(value: number): string {
  return String(value).padStart(2, "0");
}

function normalizeLocalTime(value: string): string | null {
  const match = /^([01]\d|2[0-3]):([0-5]\d)(?::([0-5]\d))?$/.exec(value.trim());
  if (!match) {
    return null;
  }
  return `${match[1]}:${match[2]}:${match[3] ?? "00"}`;
}

function parseInteger(value: string | number): number | null {
  if (typeof value === "number") {
    return Number.isSafeInteger(value) ? value : null;
  }
  const trimmed = value.trim();
  if (!/^-?\d+$/.test(trimmed)) {
    return null;
  }
  const parsed = Number(trimmed);
  return Number.isSafeInteger(parsed) ? parsed : null;
}

function stationById(id: EntityId): StationDetail | null {
  return props.stations.find((station) => station.id === id) ?? null;
}

function baseTargetOf(id: EntityId): number | null {
  return props.policies?.[id]?.baseTarget ?? null;
}

interface TargetPreview {
  formula: string;
  effective: number | null;
  capacity: number | null;
  outOfRange: boolean;
  message: string;
}

function previewTarget(target: TargetDraft): TargetPreview {
  const station = stationById(target.stationId);
  const capacity = station?.capacity ?? null;
  const value = parseInteger(target.targetValue);
  if (value === null) {
    return {
      formula: "请填写整数目标值",
      effective: null,
      capacity,
      outOfRange: false,
      message: "",
    };
  }
  let effective: number;
  let formula: string;
  if (target.targetMode === "ABSOLUTE") {
    effective = value;
    formula = `绝对值 ${value}`;
  } else {
    const base = baseTargetOf(target.stationId);
    if (base === null) {
      return {
        formula: `基础目标未知 + 调整量 ${value}`,
        effective: null,
        capacity,
        outOfRange: false,
        message: "尚未读取该站点基础目标，暂时无法换算有效目标。",
      };
    }
    effective = base + value;
    formula = `基础目标 ${base} + 调整量 ${value} = ${effective}`;
  }
  const overCapacity = capacity !== null && effective > capacity;
  const negative = effective < 0;
  const outOfRange = overCapacity || negative;
  const message = negative
    ? `有效目标 ${effective} 低于 0，超出 [0, ${capacity ?? "容量"}] 范围。`
    : overCapacity
      ? `有效目标 ${effective} 超过站点容量 ${capacity}，超出 [0, ${capacity}] 范围。`
      : "";
  return { formula, effective, capacity, outOfRange, message };
}

function clearRecord(record: Record<string, string>) {
  for (const key of Object.keys(record)) {
    delete record[key];
  }
}

function extractFields(error: unknown): Record<string, string> {
  const candidate = error as {
    fields?: unknown;
    data?: { fields?: unknown } | null;
  } | null;
  const raw = candidate?.fields ?? candidate?.data?.fields;
  if (!raw || typeof raw !== "object") {
    return {};
  }
  const result: Record<string, string> = {};
  for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
    result[key] =
      typeof value === "string"
        ? value
        : value === null || value === undefined
          ? ""
          : JSON.stringify(value);
  }
  return result;
}

function toErrorInfo(error: unknown): UiError {
  if (error instanceof ApiTimeoutError) {
    return {
      message: `写请求超时，结果待核实：${error.message}`,
      requestId: error.requestId ?? "",
      fields: {},
    };
  }
  if (error instanceof ApiError) {
    return {
      message: error.message || "请求失败",
      requestId: error.requestId || "",
      code: error.code,
      status: error.status,
      fields: extractFields(error),
    };
  }
  if (error instanceof Error) {
    return {
      message: error.message || "请求失败",
      requestId: "",
      fields: extractFields(error),
    };
  }
  return { message: "请求失败", requestId: "", fields: {} };
}

/** 模块级保存未核实超时的新增事件幂等键，关闭并重开弹窗填入同参数时仍复用原键。 */
const pendingCreateTimeoutKeys = new Map<string, string>();

function nextIdempotencyKey(): string {
  if (
    typeof crypto !== "undefined" &&
    typeof crypto.randomUUID === "function"
  ) {
    return crypto.randomUUID();
  }
  return `event-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function defaultTarget(): TargetDraft {
  return {
    stationId: props.defaultStationId ?? props.stations[0]?.id ?? "",
    targetMode: "ABSOLUTE",
    targetValue: "",
    direction: "DEMAND",
    rationale: "",
  };
}

function resetForm() {
  form.name = "";
  form.kind = "CLASS_START";
  form.localTime = "07:30:00";
  form.weekdays = [1, 2, 3, 4, 5];
  form.enabled = true;
  form.targets = [defaultTarget()];
  version.value = null;
  submitError.value = null;
  loadError.value = null;
  clearRecord(fieldErrors);
  pendingTimeoutKey.value = null;
}

function applyDetail(detail: EventDetail) {
  form.name = detail.name;
  form.kind = detail.kind;
  form.localTime = detail.localTime;
  form.weekdays = [...detail.weekdays].sort((left, right) => left - right);
  form.enabled = detail.enabled;
  form.targets =
    detail.targets.length > 0
      ? detail.targets.map((target) => ({
          stationId: target.stationId,
          targetMode: target.targetMode,
          targetValue: String(target.targetValue),
          direction: target.direction,
          rationale: target.rationale,
        }))
      : [defaultTarget()];
  version.value = detail.version;
}

async function loadDetail(id: EntityId) {
  const token = guard.begin();
  loading.value = true;
  loadError.value = null;
  try {
    const detail = await guard.guard(token, getEvent(id));
    if (detail) {
      applyDetail(detail);
    }
  } catch (error) {
    if (guard.isCurrent(token)) {
      loadError.value = toErrorInfo(error);
    }
  } finally {
    if (guard.isCurrent(token)) {
      loading.value = false;
    }
  }
}

function addTarget() {
  form.targets.push(defaultTarget());
}

function removeTarget(index: number) {
  if (form.targets.length <= 1) {
    return;
  }
  form.targets.splice(index, 1);
}

function toggleWeekday(value: number, checked: boolean) {
  const has = form.weekdays.includes(value);
  if (checked && !has) {
    form.weekdays = [...form.weekdays, value].sort(
      (left, right) => left - right,
    );
  } else if (!checked && has) {
    form.weekdays = form.weekdays.filter((day) => day !== value);
  }
}

function validate(): boolean {
  clearRecord(fieldErrors);
  if (!form.name.trim()) {
    fieldErrors.name = "事件名称不能为空。";
  } else if (form.name.trim().length > 80) {
    fieldErrors.name = "事件名称不能超过 80 个字符。";
  }
  if (normalizeLocalTime(form.localTime) === null) {
    fieldErrors.localTime = "截止时刻须为 HH:mm:ss 格式。";
  }
  if (form.weekdays.length === 0) {
    fieldErrors.weekdays = "至少选择一个星期。";
  }
  if (form.targets.length === 0) {
    fieldErrors.targets = "至少包含一个站点目标。";
  }
  form.targets.forEach((target, index) => {
    if (!target.stationId) {
      fieldErrors[`targets[${index}].stationId`] = "请选择目标站点。";
    }
    if (parseInteger(target.targetValue) === null) {
      fieldErrors[`targets[${index}].targetValue`] = "目标值必须为整数。";
    }
    if (!target.rationale.trim()) {
      fieldErrors[`targets[${index}].rationale`] = "请填写目标依据说明。";
    } else if (target.rationale.trim().length > 256) {
      fieldErrors[`targets[${index}].rationale`] =
        "依据说明不能超过 256 个字符。";
    }
  });
  return Object.keys(fieldErrors).length === 0;
}

function buildTargets(): EventTargetInput[] {
  return form.targets.map((target) => ({
    stationId: target.stationId,
    targetMode: target.targetMode,
    targetValue: parseInteger(target.targetValue) ?? 0,
    direction: target.direction,
    rationale: target.rationale.trim(),
  }));
}

function buildPayload() {
  return {
    name: form.name.trim(),
    kind: form.kind,
    localTime: normalizeLocalTime(form.localTime) ?? form.localTime,
    weekdays: [...form.weekdays].sort((left, right) => left - right),
    enabled: form.enabled,
    targets: buildTargets(),
  };
}

function errorSignature(idempotencyKey: string): string {
  return JSON.stringify({ idempotencyKey, payload: buildPayload() });
}

function getFocusableElements(container: HTMLElement): HTMLElement[] {
  const selector =
    'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])';
  return Array.from(container.querySelectorAll<HTMLElement>(selector));
}

function restoreFocus() {
  const target = focusTarget;
  focusTarget = null;
  if (target && target.isConnected) {
    target.focus();
  }
}

function close() {
  if (submitting.value) {
    return;
  }
  restoreFocus();
  emit("close");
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
  if (!props.open || submitting.value || !validate()) {
    return;
  }
  const payload = buildPayload();
  const payloadKey = JSON.stringify(payload);
  const persistedKey = !props.eventId
    ? pendingCreateTimeoutKeys.get(payloadKey)
    : undefined;
  const signature = errorSignature(
    pendingTimeoutKey.value?.key ?? persistedKey ?? "__new__",
  );
  if (
    pendingTimeoutKey.value &&
    pendingTimeoutKey.value.signature !== signature
  ) {
    submitError.value = {
      message:
        "上一次提交仍在核实中，请先关闭弹窗核实结果或保持原内容重试，禁止更换内容用新键重复提交。",
      requestId: "",
      fields: {},
    };
    return;
  }

  submitting.value = true;
  submitError.value = null;
  const token = guard.begin();
  try {
    if (props.eventId) {
      if (version.value === null) {
        submitError.value = {
          message: "尚未读取事件版本，请重新打开弹窗。",
          requestId: "",
          fields: {},
        };
        return;
      }
      const updated = await guard.guard(
        token,
        updateEvent(props.eventId, payload, { ifMatch: version.value }),
      );
      if (updated) {
        restoreFocus();
        emit("saved", updated);
      }
    } else {
      const idempotencyKey =
        pendingTimeoutKey.value?.key ?? persistedKey ?? nextIdempotencyKey();
      const created = await guard.guard(
        token,
        createEvent(payload, { idempotencyKey }),
      );
      if (created) {
        pendingTimeoutKey.value = null;
        pendingCreateTimeoutKeys.delete(payloadKey);
        restoreFocus();
        emit("saved", created);
      }
    }
  } catch (error) {
    if (guard.isCurrent(token)) {
      if (error instanceof ApiTimeoutError && !props.eventId) {
        const timeoutKey = error.idempotencyKey ?? "";
        if (timeoutKey) {
          pendingCreateTimeoutKeys.set(payloadKey, timeoutKey);
        }
        pendingTimeoutKey.value = {
          signature: JSON.stringify({
            idempotencyKey: timeoutKey,
            payload,
          }),
          key: timeoutKey,
        };
      }
      const info = toErrorInfo(error);
      submitError.value = info;
      Object.assign(fieldErrors, info.fields);
    }
  } finally {
    submitting.value = false;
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
  resetForm();
  if (props.eventId) {
    void loadDetail(props.eventId);
  }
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
    <div v-if="open" class="event-backdrop" @click.self="close">
      <section
        ref="dialogRef"
        class="event-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="event-editor-title"
        tabindex="-1"
        @keydown="onDialogKeydown"
      >
        <header class="dialog-header">
          <h2 id="event-editor-title">{{ title }}</h2>
          <button
            type="button"
            class="icon-close"
            aria-label="关闭作息事件弹窗"
            :disabled="submitting"
            @click="close"
          >
            ×
          </button>
        </header>

        <p v-if="loading" class="state" role="status">正在读取事件详情…</p>
        <div v-else-if="loadError" class="error-banner" role="alert">
          <p class="error-message">
            {{ loadError.message }}
            <span v-if="loadError.requestId" class="request-id">
              （请求编号
              <span class="numeric">{{ loadError.requestId }}</span>）
            </span>
          </p>
          <ul
            v-if="Object.keys(loadError.fields).length > 0"
            class="field-list"
          >
            <li v-for="(message, field) in loadError.fields" :key="field">
              {{ field }}：{{ message }}
            </li>
          </ul>
        </div>

        <form
          v-else
          class="event-form"
          aria-label="作息事件表单"
          @submit.prevent="submit"
        >
          <div class="form-grid">
            <label class="field">
              <span>事件名称</span>
              <input
                v-model="form.name"
                name="name"
                type="text"
                maxlength="80"
                :aria-invalid="fieldErrors.name ? 'true' : undefined"
              />
            </label>
            <label class="field">
              <span>作息类型</span>
              <select v-model="form.kind" name="kind">
                <option v-for="kind in EVENT_KINDS" :key="kind" :value="kind">
                  {{ KIND_LABELS[kind] }}（{{ kind }}）
                </option>
              </select>
            </label>
            <label class="field">
              <span>校园当地截止时刻（HH:mm:ss）</span>
              <input
                v-model="form.localTime"
                name="localTime"
                type="time"
                step="1"
                :aria-invalid="fieldErrors.localTime ? 'true' : undefined"
              />
            </label>
            <label class="field checkbox-field">
              <span>启用</span>
              <input v-model="form.enabled" name="enabled" type="checkbox" />
            </label>
          </div>
          <p v-if="fieldErrors.name" class="field-error">
            {{ fieldErrors.name }}
          </p>
          <p v-if="fieldErrors.localTime" class="field-error">
            {{ fieldErrors.localTime }}
          </p>

          <fieldset class="weekdays">
            <legend>适用星期</legend>
            <label
              v-for="day in WEEKDAYS"
              :key="day.value"
              class="weekday-option"
            >
              <input
                type="checkbox"
                :name="`weekday-${day.value}`"
                :value="day.value"
                :checked="form.weekdays.includes(day.value)"
                @change="
                  toggleWeekday(
                    day.value,
                    ($event.target as HTMLInputElement).checked,
                  )
                "
              />
              <span>{{ day.label }}</span>
            </label>
          </fieldset>
          <p v-if="fieldErrors.weekdays" class="field-error">
            {{ fieldErrors.weekdays }}
          </p>
          <p v-if="effectivePreview" class="preview meta">
            提前 {{ LEAD_MINUTES }} 分钟生效：
            <span class="numeric">{{ effectivePreview.time }}</span>
            <span v-if="effectivePreview.wrapped">（前一日）</span>
          </p>
          <p v-else class="field-error">截止时刻无效，无法预览提前生效时间。</p>

          <fieldset class="targets">
            <legend>多站点目标</legend>
            <p v-if="fieldErrors.targets" class="field-error">
              {{ fieldErrors.targets }}
            </p>
            <div
              v-for="(target, index) in form.targets"
              :key="index"
              class="target-row"
            >
              <div class="form-grid">
                <label class="field">
                  <span>目标站点</span>
                  <select
                    v-model="target.stationId"
                    :name="`target-station-${index}`"
                  >
                    <option value="">请选择站点</option>
                    <option
                      v-for="station in stations"
                      :key="station.id"
                      :value="station.id"
                    >
                      {{ station.code }} · {{ station.name }}
                    </option>
                  </select>
                </label>
                <label class="field">
                  <span>方向</span>
                  <select
                    v-model="target.direction"
                    :name="`target-direction-${index}`"
                  >
                    <option
                      v-for="direction in EVENT_DIRECTIONS"
                      :key="direction"
                      :value="direction"
                    >
                      {{ DIRECTION_LABELS[direction] }}
                    </option>
                  </select>
                </label>
                <label class="field">
                  <span>目标模式</span>
                  <select
                    v-model="target.targetMode"
                    :name="`target-mode-${index}`"
                  >
                    <option
                      v-for="mode in TARGET_MODES"
                      :key="mode"
                      :value="mode"
                    >
                      {{ MODE_LABELS[mode] }}
                    </option>
                  </select>
                </label>
                <label class="field">
                  <span>目标值（辆）</span>
                  <input
                    v-model="target.targetValue"
                    :name="`target-value-${index}`"
                    type="number"
                    step="1"
                    inputmode="numeric"
                  />
                </label>
                <label class="field rationale-field">
                  <span>依据说明</span>
                  <input
                    v-model="target.rationale"
                    :name="`target-rationale-${index}`"
                    type="text"
                    maxlength="256"
                  />
                </label>
              </div>
              <p class="effective-preview" aria-live="polite">
                有效目标：{{ previewTarget(target).formula }}
                <span
                  v-if="previewTarget(target).capacity !== null"
                  class="meta"
                >
                  （站点容量 {{ previewTarget(target).capacity }} 辆）
                </span>
              </p>
              <p
                v-if="previewTarget(target).outOfRange"
                class="range-warning"
                role="alert"
              >
                {{ previewTarget(target).message }}
              </p>
              <p v-else-if="previewTarget(target).message" class="meta">
                {{ previewTarget(target).message }}
              </p>
              <p
                v-for="(message, field) in fieldErrors"
                v-show="field.startsWith(`targets[${index}].`)"
                :key="field"
                class="field-error"
              >
                {{ message }}
              </p>
              <div class="target-actions">
                <button
                  type="button"
                  class="secondary"
                  :disabled="form.targets.length <= 1"
                  @click="removeTarget(index)"
                >
                  移除目标
                </button>
              </div>
            </div>
            <button type="button" class="secondary" @click="addTarget">
              添加站点目标
            </button>
          </fieldset>

          <div v-if="submitError" class="error-banner" role="alert">
            <p class="error-message">
              {{ submitError.message }}
              <span v-if="submitError.code !== undefined" class="error-code">
                （错误码 <span class="numeric">{{ submitError.code }}</span>）
              </span>
              <span v-if="submitError.requestId" class="request-id">
                （请求编号
                <span class="numeric">{{ submitError.requestId }}</span>）
              </span>
            </p>
            <ul
              v-if="Object.keys(submitError.fields).length > 0"
              class="field-list"
            >
              <li v-for="(message, field) in submitError.fields" :key="field">
                {{ field }}：{{ message }}
              </li>
            </ul>
          </div>

          <footer class="dialog-footer">
            <button type="button" :disabled="submitting" @click="close">
              取消
            </button>
            <button type="submit" class="primary" :disabled="submitting">
              {{ submitting ? "提交中…" : isEditing ? "保存事件" : "创建事件" }}
            </button>
          </footer>
        </form>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.event-backdrop {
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

.event-dialog {
  display: grid;
  gap: var(--space-4);
  width: min(760px, 100%);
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

.event-form,
fieldset {
  display: grid;
  gap: var(--space-3);
  margin: 0;
}

fieldset {
  padding: var(--space-3);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

legend {
  padding: 0 var(--space-1);
  font-weight: var(--font-weight-strong);
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: var(--space-3);
}

.field {
  display: grid;
  gap: var(--space-1);
}

.field > span {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.checkbox-field {
  align-content: end;
}

.rationale-field {
  grid-column: 1 / -1;
}

input,
select {
  box-sizing: border-box;
  height: var(--control-height);
  padding: 0 var(--space-3);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
  font-variant-numeric: tabular-nums;
}

input[type="checkbox"] {
  width: 20px;
  height: 20px;
  padding: 0;
  accent-color: var(--color-text);
}

.weekdays,
.weekday-option {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.weekday-option {
  cursor: pointer;
}

.targets {
  gap: var(--space-4);
}

.target-row {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: var(--color-surface);
}

.target-actions,
.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: var(--space-2);
}

.effective-preview {
  margin: 0;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
}

.meta {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.range-warning {
  margin: 0;
  padding: var(--space-2);
  border-radius: var(--radius-control);
  background: color-mix(in srgb, var(--color-shortage) 10%, transparent);
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.field-error {
  margin: 0;
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.error-banner {
  padding: var(--space-3);
  border: 1px solid #f5c2be;
  border-radius: var(--radius-control);
  background: #fef2f2;
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.error-message {
  margin: 0;
}

.request-id,
.error-code {
  color: var(--color-text-muted);
}

.field-list {
  margin: var(--space-1) 0 0;
  padding-left: var(--space-4);
}

button {
  box-sizing: border-box;
  min-height: var(--control-height);
  padding: 0 var(--space-4);
  border-radius: var(--radius-control);
  font: inherit;
  font-weight: var(--font-weight-strong);
  cursor: pointer;
}

button:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}

button.primary {
  border: 1px solid var(--color-text);
  background: var(--color-text);
  color: var(--color-bg);
}

button.secondary {
  border: 1px solid var(--color-divider);
  background: var(--color-bg);
  color: var(--color-text);
}

.state {
  margin: 0;
  color: var(--color-text-muted);
}
</style>
