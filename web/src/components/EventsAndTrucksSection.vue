<script setup lang="ts">
/**
 * 作息事件与调度车队配置区块（T-31）。
 * - 作息事件：按类型、启停与当前选中站点筛选，快捷启停并打开新增/编辑弹窗。
 * - 调度车队：承接 TruckFleetPanel 的筛选、新增与行内配置。
 * - 所有读取使用 createLatestGuard 防止乱序响应；未 stub fetch 时静默降级不抛未捕获异常。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { ApiError, createLatestGuard } from "../api/client";
import {
  getStationPolicy,
  listEvents,
  listStations,
  updateEvent,
} from "../api/campus";
import {
  EVENT_KINDS,
  type EntityId,
  type EventDetail,
  type EventKind,
  type EventSummary,
  type StationDetail,
  type StationPolicy,
} from "../api/types";
import EventEditorModal from "./EventEditorModal.vue";
import TruckFleetPanel from "./TruckFleetPanel.vue";

const props = defineProps<{ stationId?: EntityId | null }>();

const PAGE_SIZE = 100;

const KIND_LABELS: Record<EventKind, string> = {
  CLASS_START: "上课",
  CLASS_END: "下课",
  MEAL: "饭点",
  LIBRARY_OPEN: "开馆",
  LIBRARY_CLOSE: "闭馆",
};

const WEEKDAY_LABELS = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];

interface UiError {
  message: string;
  requestId: string;
  code?: number;
  fields: Record<string, string>;
}

const eventsGuard = createLatestGuard();
const stationsGuard = createLatestGuard();

const events = ref<EventSummary[]>([]);
const eventsLoading = ref(false);
const eventsLoaded = ref(false);
const eventsError = ref<UiError | null>(null);
const eventsNotice = ref("");
const eventSavingId = ref<EntityId | null>(null);

const kindFilter = ref<"" | EventKind>("");
const enabledFilter = ref<"" | "true" | "false">("");

const stations = ref<StationDetail[]>([]);
const policies = ref<Record<string, StationPolicy>>({});

const editorOpen = ref(false);
const editingEventId = ref<EntityId | null>(null);
const editorFocus = ref<HTMLElement | null>(null);

const noStations = computed(() => stations.value.length === 0);

function kindLabel(kind: EventKind): string {
  return KIND_LABELS[kind] ?? kind;
}

function weekdayText(weekdays: number[]): string {
  if (weekdays.length === 0) {
    return "—";
  }
  return [...weekdays]
    .sort((left, right) => left - right)
    .map((day) => WEEKDAY_LABELS[day - 1] ?? String(day))
    .join("、");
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
  if (error instanceof ApiError) {
    return {
      message: error.message || "请求失败",
      requestId: error.requestId || "",
      code: error.code,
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

function errorBrief(error: UiError): string {
  const requestId = error.requestId ? `（请求编号 ${error.requestId}）` : "";
  return `${error.message}${requestId}`;
}

function toSummary(detail: EventDetail): EventSummary {
  return {
    id: detail.id,
    name: detail.name,
    kind: detail.kind,
    localTime: detail.localTime,
    weekdays: [...detail.weekdays],
    enabled: detail.enabled,
    targetCount: detail.targets.length,
    version: detail.version,
  };
}

async function loadEvents() {
  const token = eventsGuard.begin();
  eventsLoading.value = true;
  eventsError.value = null;
  try {
    const page = await eventsGuard.guard(
      token,
      listEvents({
        kind: kindFilter.value || undefined,
        enabled:
          enabledFilter.value === ""
            ? undefined
            : enabledFilter.value === "true",
        stationId: props.stationId ?? undefined,
        size: PAGE_SIZE,
      }),
    );
    if (page === undefined) {
      return;
    }
    events.value = page.items;
    eventsLoaded.value = true;
  } catch (error) {
    if (eventsGuard.isCurrent(token)) {
      eventsError.value = toErrorInfo(error);
    }
  } finally {
    if (eventsGuard.isCurrent(token)) {
      eventsLoading.value = false;
    }
  }
}

async function loadStationsAndPolicies() {
  const token = stationsGuard.begin();
  try {
    const page = await stationsGuard.guard(
      token,
      listStations({ size: PAGE_SIZE }),
    );
    if (page === undefined) {
      return;
    }
    stations.value = page.items;
    if (page.items.length === 0) {
      return;
    }
    const results = await Promise.allSettled(
      page.items.map((station) =>
        stationsGuard.guard(token, getStationPolicy(station.id)),
      ),
    );
    if (!stationsGuard.isCurrent(token)) {
      return;
    }
    const next = { ...policies.value };
    results.forEach((result, index) => {
      if (result.status === "fulfilled" && result.value !== undefined) {
        next[page.items[index].id] = result.value;
      }
    });
    policies.value = next;
  } catch {
    // 基础目标仅用于有效值预览，读取失败时弹窗降级为“基础目标未知”。
  }
}

function openCreate() {
  editorFocus.value =
    document.activeElement instanceof HTMLElement
      ? document.activeElement
      : null;
  editingEventId.value = null;
  editorOpen.value = true;
}

function openEdit(event: EventSummary) {
  editorFocus.value =
    document.activeElement instanceof HTMLElement
      ? document.activeElement
      : null;
  editingEventId.value = event.id;
  editorOpen.value = true;
}

function closeEditor() {
  editorOpen.value = false;
}

function onEventSaved(event: EventDetail) {
  editorOpen.value = false;
  eventsNotice.value = `已保存作息事件「${event.name}」。`;
  void loadEvents();
}

async function toggleEvent(event: EventSummary) {
  if (eventSavingId.value !== null) {
    return;
  }
  eventSavingId.value = event.id;
  eventsError.value = null;
  eventsNotice.value = "";
  try {
    const updated = await updateEvent(
      event.id,
      { enabled: !event.enabled },
      { ifMatch: event.version },
    );
    events.value = events.value.map((item) =>
      item.id === updated.id ? toSummary(updated) : item,
    );
    eventsNotice.value = updated.enabled
      ? `已启用作息事件「${updated.name}」。`
      : `已停用作息事件「${updated.name}」。`;
  } catch (error) {
    eventsError.value = toErrorInfo(error);
  } finally {
    eventSavingId.value = null;
  }
}

watch(
  () => props.stationId,
  () => {
    eventsNotice.value = "";
    void loadEvents();
  },
);

watch([kindFilter, enabledFilter], () => {
  void loadEvents();
});

onMounted(() => {
  void loadEvents();
  void loadStationsAndPolicies();
});

onBeforeUnmount(() => {
  eventsGuard.reset();
  stationsGuard.reset();
});
</script>

<template>
  <section class="panel" aria-label="作息事件与调度车队">
    <h2>作息事件与调度车队</h2>

    <div class="section-block event-block" aria-label="作息事件配置">
      <div class="block-header">
        <div>
          <h3>作息事件配置</h3>
          <p class="meta">
            {{
              stationId
                ? "当前按选中站点筛选事件；清除站点选择后显示全部事件。"
                : "当前显示全部站点事件。"
            }}
          </p>
        </div>
        <button type="button" class="primary" @click="openCreate">
          新增作息事件
        </button>
      </div>

      <form class="filter-form" aria-label="作息事件筛选" @submit.prevent>
        <label class="field">
          <span>作息类型</span>
          <select v-model="kindFilter" name="event-kind-filter">
            <option value="">全部类型</option>
            <option v-for="kind in EVENT_KINDS" :key="kind" :value="kind">
              {{ KIND_LABELS[kind] }}（{{ kind }}）
            </option>
          </select>
        </label>
        <label class="field">
          <span>启用状态</span>
          <select v-model="enabledFilter" name="event-enabled-filter">
            <option value="">全部</option>
            <option value="true">已启用</option>
            <option value="false">已停用</option>
          </select>
        </label>
      </form>

      <div v-if="eventsError" class="error-banner" role="alert">
        <p>{{ errorBrief(eventsError) }}</p>
        <ul
          v-if="Object.keys(eventsError.fields).length > 0"
          class="field-list"
        >
          <li v-for="(message, field) in eventsError.fields" :key="field">
            {{ field }}：{{ message }}
          </li>
        </ul>
      </div>
      <p v-if="eventsNotice" class="success" role="status">
        {{ eventsNotice }}
      </p>
      <p v-if="eventsLoading && !eventsLoaded" class="state" role="status">
        读取中…
      </p>
      <p v-else-if="events.length === 0" class="state">暂无作息事件。</p>
      <div v-else class="table-wrap">
        <table class="event-table">
          <thead>
            <tr>
              <th scope="col">事件名称</th>
              <th scope="col">作息类型</th>
              <th scope="col">截止时刻</th>
              <th scope="col">适用星期</th>
              <th scope="col" class="number-col">站点目标数</th>
              <th scope="col">启用状态</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="event in events"
              :key="event.id"
              :class="{ disabled: !event.enabled }"
            >
              <td>{{ event.name }}</td>
              <td>{{ kindLabel(event.kind) }}</td>
              <td class="numeric">{{ event.localTime }}</td>
              <td>{{ weekdayText(event.weekdays) }}</td>
              <td class="numeric number-col">
                {{ event.targetCount ?? "—" }}
              </td>
              <td>
                <span
                  class="enabled-label"
                  :class="{ disabled: !event.enabled }"
                >
                  {{ event.enabled ? "已启用" : "已停用" }}
                </span>
              </td>
              <td class="row-actions">
                <button
                  type="button"
                  class="secondary"
                  :disabled="eventSavingId !== null"
                  @click="toggleEvent(event)"
                >
                  {{ event.enabled ? "停用" : "启用" }}
                </button>
                <button
                  type="button"
                  class="secondary"
                  :disabled="eventSavingId !== null"
                  @click="openEdit(event)"
                >
                  编辑
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="noStations" class="meta">
        尚未读取站点基础目标，事件目标有效值预览可能不完整。
      </p>
    </div>

    <div class="section-block" aria-label="调度车队配置区块">
      <TruckFleetPanel :stations="stations" />
    </div>

    <EventEditorModal
      :open="editorOpen"
      :event-id="editingEventId"
      :stations="stations"
      :policies="policies"
      :default-station-id="stationId"
      :return-focus-to="editorFocus"
      @close="closeEditor"
      @saved="onEventSaved"
    />
  </section>
</template>

<style scoped>
.panel {
  display: grid;
  gap: var(--space-4);
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

h2 {
  margin: 0;
  font-size: var(--font-size-section-title);
  line-height: var(--line-height-section-title);
  font-weight: var(--font-weight-strong);
}

h3 {
  margin: 0;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
  font-weight: var(--font-weight-strong);
}

.section-block {
  display: grid;
  gap: var(--space-3);
  padding-top: var(--space-3);
  border-top: 1px solid var(--color-divider);
}

.block-header {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
}

.block-header > div {
  display: grid;
  gap: var(--space-1);
}

.meta,
.state,
.success {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.success {
  color: var(--color-normal);
}

.filter-form {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: var(--space-3);
}

.field {
  display: grid;
  gap: var(--space-1);
  min-width: 160px;
}

.field > span {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

select {
  box-sizing: border-box;
  height: var(--control-height);
  padding: 0 var(--space-3);
  border: 1px solid var(--control-border-color);
  border-radius: var(--radius-control);
  background: var(--color-bg);
  color: var(--color-text);
  font: inherit;
}

.table-wrap {
  overflow-x: auto;
}

.event-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
}

.event-table th,
.event-table td {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-divider);
  text-align: left;
  white-space: nowrap;
  height: var(--table-row-height);
}

.event-table th {
  color: var(--color-text-muted);
  font-weight: 500;
  font-size: var(--font-size-caption);
  background: #fafafa;
}

.event-table tbody tr {
  transition: background-color 120ms ease;
}

.event-table tbody tr:hover {
  background: #fafafa;
}

.event-table .number-col {
  text-align: right;
}

.event-table tr.disabled td {
  color: var(--color-text-muted);
}

.row-actions {
  display: flex;
  gap: var(--space-2);
}

.enabled-label {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border: 1px solid #bbf7d0;
  border-radius: var(--radius-tag);
  background: #f0fdf4;
  color: var(--color-normal);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  font-weight: 500;
}

.enabled-label.disabled {
  border-color: var(--color-divider);
  background: var(--color-surface);
  color: var(--color-text-muted);
}

button {
  box-sizing: border-box;
  min-height: var(--control-height);
  padding: 0 var(--space-4);
  border-radius: var(--radius-control);
  font: inherit;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color 150ms ease,
    border-color 150ms ease;
}

button:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

button.primary {
  border: 1px solid var(--color-text);
  background: var(--color-text);
  color: var(--color-bg);
}

button.primary:hover:not(:disabled) {
  background: #2c2c2c;
}

button.secondary {
  border: 1px solid var(--control-border-color);
  background: var(--color-bg);
  color: var(--color-text);
}

button.secondary:hover:not(:disabled) {
  background: var(--color-surface);
  border-color: #525252;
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

.error-banner p {
  margin: 0;
}

.field-list {
  margin: var(--space-1) 0 0;
  padding-left: var(--space-4);
}
</style>
