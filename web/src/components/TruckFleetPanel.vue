<script setup lang="ts">
/**
 * 调度车队配置面板（T-31）。
 * - 按区域、状态与启停筛选车队，展示容量、位置、状态、载货与可用时刻。
 * - 新增调度车携带 Idempotency-Key；修改容量、优先区域与启停携带 If-Match。
 * - 非 IDLE 或载货中的车辆禁用改容与停用，并以可聚焦提示说明原因。
 */
import { onBeforeUnmount, onMounted, reactive, ref, watch } from "vue";
import { ApiError, ApiTimeoutError, createLatestGuard } from "../api/client";
import { createTruck, listTrucks, updateTruck } from "../api/campus";
import {
  TRUCK_STATES,
  type EntityId,
  type StationDetail,
  type TruckItem,
  type TruckState,
  type UpdateTruckRequest,
} from "../api/types";

const props = defineProps<{
  stations?: StationDetail[];
  roundId?: EntityId | null;
}>();

const PAGE_SIZE = 100;

const AREAS = [
  { code: "WEST", label: "西苑" },
  { code: "CENTRAL", label: "中区" },
  { code: "EAST", label: "东苑" },
] as const;

const STATE_LABELS: Record<TruckState, string> = {
  IDLE: "空闲",
  TO_PICKUP: "前往取车",
  LOADING: "装车中",
  IN_TRANSIT: "在途",
  UNLOADING: "卸车中",
  BLOCKED: "阻塞",
};

interface UiError {
  message: string;
  requestId: string;
  code?: number;
  fields: Record<string, string>;
}

const guard = createLatestGuard();

const trucks = ref<TruckItem[]>([]);
const loading = ref(false);
const loaded = ref(false);
const listError = ref<UiError | null>(null);

const areaFilter = ref("");
const stateFilter = ref<"" | TruckState>("");
const enabledFilter = ref<"" | "true" | "false">("");

const capacityDrafts = reactive<Record<string, string>>({});
const areaDrafts = reactive<Record<string, string>>({});
const rowErrors = reactive<Record<string, string>>({});
const rowNotices = reactive<Record<string, string>>({});
const rowSaving = reactive<Record<string, boolean>>({});

const createForm = reactive({
  code: "",
  nodeCode: "",
  area: "",
  capacity: "20",
});
const createErrors = reactive<Record<string, string>>({});
const createError = ref<UiError | null>(null);
const createNotice = ref("");
const creating = ref(false);
const pendingCreateKey = ref<{ signature: string; key: string } | null>(null);

function stateLabel(state: TruckState): string {
  return STATE_LABELS[state] ?? state;
}

function isProtected(truck: TruckItem): boolean {
  return truck.state !== "IDLE" || truck.cargo > 0;
}

function lockReason(truck: TruckItem): string {
  return `仅空闲空载车辆可修改容量或停用；当前状态「${stateLabel(
    truck.state,
  )}」，载货 ${truck.cargo} 辆。`;
}

function toggleDisabled(truck: TruckItem): boolean {
  return rowSaving[truck.id] === true || (truck.enabled && isProtected(truck));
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

function nextIdempotencyKey(): string {
  if (
    typeof crypto !== "undefined" &&
    typeof crypto.randomUUID === "function"
  ) {
    return crypto.randomUUID();
  }
  return `truck-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function applyTrucks(items: TruckItem[]) {
  trucks.value = items;
  for (const truck of items) {
    capacityDrafts[truck.id] = String(truck.capacity);
    areaDrafts[truck.id] = truck.area ?? "";
    delete rowErrors[truck.id];
    delete rowNotices[truck.id];
  }
}

async function loadTrucks() {
  const token = guard.begin();
  loading.value = true;
  listError.value = null;
  try {
    const page = await guard.guard(
      token,
      listTrucks({
        area: areaFilter.value || undefined,
        state: stateFilter.value || undefined,
        enabled:
          enabledFilter.value === ""
            ? undefined
            : enabledFilter.value === "true",
        roundId: props.roundId ?? undefined,
        size: PAGE_SIZE,
      }),
    );
    if (page === undefined) {
      return;
    }
    applyTrucks(page.items);
    loaded.value = true;
  } catch (error) {
    if (guard.isCurrent(token)) {
      listError.value = toErrorInfo(error);
    }
  } finally {
    if (guard.isCurrent(token)) {
      loading.value = false;
    }
  }
}

watch([areaFilter, stateFilter, enabledFilter], () => {
  void loadTrucks();
});

async function saveRow(truck: TruckItem) {
  if (rowSaving[truck.id]) {
    return;
  }
  const body: UpdateTruckRequest = {};
  const capacity = parseInteger(capacityDrafts[truck.id] ?? "");
  if (!isProtected(truck) && capacity !== null && capacity !== truck.capacity) {
    body.capacity = capacity;
  }
  const area = (areaDrafts[truck.id] ?? "").trim();
  const normalizedArea = area === "" ? null : area;
  if (normalizedArea !== (truck.area ?? null)) {
    body.area = normalizedArea;
  }
  delete rowErrors[truck.id];
  delete rowNotices[truck.id];
  if (Object.keys(body).length === 0) {
    rowNotices[truck.id] = "未检测到容量或优先区域变更。";
    return;
  }
  if (
    !isProtected(truck) &&
    capacity !== null &&
    (capacity < 1 || capacity > 30)
  ) {
    rowErrors[truck.id] = "容量必须为 1–30 的整数。";
    return;
  }
  rowSaving[truck.id] = true;
  try {
    const updated = await updateTruck(truck.id, body, {
      ifMatch: truck.version,
    });
    trucks.value = trucks.value.map((item) =>
      item.id === updated.id ? updated : item,
    );
    capacityDrafts[updated.id] = String(updated.capacity);
    areaDrafts[updated.id] = updated.area ?? "";
    rowNotices[updated.id] = "已保存车辆配置。";
  } catch (error) {
    rowErrors[truck.id] = errorBrief(toErrorInfo(error));
  } finally {
    rowSaving[truck.id] = false;
  }
}

async function toggleTruck(truck: TruckItem) {
  if (rowSaving[truck.id]) {
    return;
  }
  if (truck.enabled && isProtected(truck)) {
    return;
  }
  delete rowErrors[truck.id];
  delete rowNotices[truck.id];
  rowSaving[truck.id] = true;
  try {
    const updated = await updateTruck(
      truck.id,
      { enabled: !truck.enabled },
      { ifMatch: truck.version },
    );
    trucks.value = trucks.value.map((item) =>
      item.id === updated.id ? updated : item,
    );
    rowNotices[updated.id] = updated.enabled ? "已启用车辆。" : "已停用车辆。";
  } catch (error) {
    rowErrors[truck.id] = errorBrief(toErrorInfo(error));
  } finally {
    rowSaving[truck.id] = false;
  }
}

function validateCreate(): boolean {
  clearRecord(createErrors);
  if (!/^[A-Za-z0-9_-]{1,16}$/.test(createForm.code.trim())) {
    createErrors.code = "车号须为 1–16 位字母、数字、下划线或连字符。";
  }
  if (!createForm.nodeCode.trim()) {
    createErrors.nodeCode = "请填写起点节点编号。";
  }
  const capacity = parseInteger(createForm.capacity);
  if (capacity === null || capacity < 1 || capacity > 30) {
    createErrors.capacity = "容量必须为 1–30 的整数。";
  }
  return Object.keys(createErrors).length === 0;
}

function buildCreatePayload() {
  const capacity = parseInteger(createForm.capacity) ?? 20;
  return {
    code: createForm.code.trim(),
    nodeCode: createForm.nodeCode.trim(),
    area: createForm.area || null,
    capacity,
  };
}

async function submitCreate() {
  if (creating.value || !validateCreate()) {
    return;
  }
  const payload = buildCreatePayload();
  const signature = JSON.stringify(payload);
  if (
    pendingCreateKey.value &&
    pendingCreateKey.value.signature !== signature
  ) {
    createError.value = {
      message:
        "上一次新增请求仍在核实中，请保持原内容重试或先核实审计结果，禁止更换内容用新键重复提交。",
      requestId: "",
      fields: {},
    };
    return;
  }
  creating.value = true;
  createError.value = null;
  createNotice.value = "";
  const idempotencyKey = pendingCreateKey.value?.key ?? nextIdempotencyKey();
  const token = guard.begin();
  try {
    const created = await guard.guard(
      token,
      createTruck(payload, { idempotencyKey }),
    );
    if (created) {
      pendingCreateKey.value = null;
      createNotice.value = `已新增调度车 ${created.code}。`;
      createForm.code = "";
      createForm.nodeCode = "";
      createForm.capacity = "20";
      await loadTrucks();
    }
  } catch (error) {
    if (guard.isCurrent(token)) {
      if (error instanceof ApiTimeoutError) {
        pendingCreateKey.value = { signature, key: idempotencyKey };
      }
      const info = toErrorInfo(error);
      createError.value = info;
      Object.assign(createErrors, info.fields);
    }
  } finally {
    creating.value = false;
  }
}

onMounted(() => {
  void loadTrucks();
});

onBeforeUnmount(() => {
  guard.reset();
});
</script>

<template>
  <section class="fleet-panel" aria-label="调度车队配置">
    <header class="panel-header">
      <h3>调度车队</h3>
      <p class="meta">
        车队配置仅空闲空载车辆可改容或停用，载货与在途车辆须先完成当前趟次。
      </p>
    </header>

    <form class="filter-form" aria-label="车队筛选" @submit.prevent>
      <label class="field">
        <span>归属区域</span>
        <select v-model="areaFilter" name="truck-area-filter">
          <option value="">全部区域</option>
          <option v-for="area in AREAS" :key="area.code" :value="area.code">
            {{ area.label }}（{{ area.code }}）
          </option>
        </select>
      </label>
      <label class="field">
        <span>车辆状态</span>
        <select v-model="stateFilter" name="truck-state-filter">
          <option value="">全部状态</option>
          <option v-for="state in TRUCK_STATES" :key="state" :value="state">
            {{ STATE_LABELS[state] }}（{{ state }}）
          </option>
        </select>
      </label>
      <label class="field">
        <span>启用状态</span>
        <select v-model="enabledFilter" name="truck-enabled-filter">
          <option value="">全部</option>
          <option value="true">已启用</option>
          <option value="false">已停用</option>
        </select>
      </label>
    </form>

    <div v-if="listError" class="error-banner" role="alert">
      <p>{{ errorBrief(listError) }}</p>
    </div>
    <p v-if="loading && !loaded" class="state" role="status">读取中…</p>
    <p v-else-if="!loading && trucks.length === 0" class="state">
      暂无调度车。
    </p>

    <div v-else class="table-wrap">
      <table class="truck-table">
        <thead>
          <tr>
            <th scope="col">车号</th>
            <th scope="col">归属区域</th>
            <th scope="col" class="number-col">容量（辆）</th>
            <th scope="col">当前位置节点</th>
            <th scope="col">状态</th>
            <th scope="col" class="number-col">载货量（辆）</th>
            <th scope="col">可用时刻</th>
            <th scope="col">启用状态</th>
            <th scope="col">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="truck in trucks" :key="truck.id">
            <td class="numeric">{{ truck.code }}</td>
            <td>
              <select
                v-model="areaDrafts[truck.id]"
                :name="`truck-area-${truck.id}`"
                :aria-label="`${truck.code} 优先区域`"
              >
                <option value="">全校</option>
                <option
                  v-for="area in AREAS"
                  :key="area.code"
                  :value="area.code"
                >
                  {{ area.label }}
                </option>
              </select>
            </td>
            <td class="number-col">
              <input
                v-model="capacityDrafts[truck.id]"
                :name="`truck-capacity-${truck.id}`"
                type="number"
                min="1"
                max="30"
                step="1"
                inputmode="numeric"
                class="capacity-input"
                :disabled="isProtected(truck)"
                :aria-label="`${truck.code} 容量`"
                :aria-describedby="
                  isProtected(truck) ? `truck-lock-${truck.id}` : undefined
                "
              />
            </td>
            <td class="numeric">{{ truck.nodeCode }}</td>
            <td>
              <span class="state-label">{{ stateLabel(truck.state) }}</span>
            </td>
            <td class="numeric number-col">{{ truck.cargo }}</td>
            <td class="numeric">{{ truck.availableAt }}</td>
            <td>
              <span class="enabled-label" :class="{ disabled: !truck.enabled }">
                {{ truck.enabled ? "已启用" : "已停用" }}
              </span>
            </td>
            <td class="row-actions">
              <button
                type="button"
                class="secondary"
                :disabled="rowSaving[truck.id] === true"
                @click="saveRow(truck)"
              >
                保存配置
              </button>
              <button
                type="button"
                class="secondary"
                :disabled="toggleDisabled(truck)"
                @click="toggleTruck(truck)"
              >
                {{ truck.enabled ? "停用" : "启用" }}
              </button>
              <span
                v-if="isProtected(truck)"
                :id="`truck-lock-${truck.id}`"
                class="lock-note"
                tabindex="0"
                role="note"
                :aria-label="lockReason(truck)"
              >
                仅空闲空载可改容/停用
              </span>
              <p v-if="rowErrors[truck.id]" class="field-error" role="alert">
                {{ rowErrors[truck.id] }}
              </p>
              <p v-if="rowNotices[truck.id]" class="success" role="status">
                {{ rowNotices[truck.id] }}
              </p>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <form
      class="create-form"
      aria-label="新增调度车"
      @submit.prevent="submitCreate"
    >
      <h3>新增调度车</h3>
      <div class="form-grid">
        <label class="field">
          <span>车号</span>
          <input
            v-model="createForm.code"
            name="truck-code"
            type="text"
            maxlength="16"
            :aria-invalid="createErrors.code ? 'true' : undefined"
          />
        </label>
        <label class="field">
          <span>起点节点编号</span>
          <input
            v-model="createForm.nodeCode"
            name="truck-node"
            type="text"
            maxlength="32"
            list="truck-node-options"
            :aria-invalid="createErrors.nodeCode ? 'true' : undefined"
          />
          <datalist id="truck-node-options">
            <option
              v-for="station in props.stations ?? []"
              :key="station.id"
              :value="station.nodeCode"
            >
              {{ station.name }}
            </option>
          </datalist>
        </label>
        <label class="field">
          <span>优先区域</span>
          <select v-model="createForm.area" name="truck-new-area">
            <option value="">全校</option>
            <option v-for="area in AREAS" :key="area.code" :value="area.code">
              {{ area.label }}
            </option>
          </select>
        </label>
        <label class="field">
          <span>容量（1–30 辆）</span>
          <input
            v-model="createForm.capacity"
            name="truck-new-capacity"
            type="number"
            min="1"
            max="30"
            step="1"
            inputmode="numeric"
            :aria-invalid="createErrors.capacity ? 'true' : undefined"
          />
        </label>
      </div>
      <ul
        v-if="Object.keys(createErrors).length > 0"
        class="field-list"
        role="alert"
      >
        <li
          v-for="(message, field) in createErrors"
          :key="field"
          class="field-error"
        >
          {{ message }}
        </li>
      </ul>
      <div v-if="createError" class="error-banner" role="alert">
        <p>{{ errorBrief(createError) }}</p>
      </div>
      <p v-if="createNotice" class="success" role="status">
        {{ createNotice }}
      </p>
      <div class="form-actions">
        <button type="submit" class="primary" :disabled="creating">
          {{ creating ? "新增中…" : "新增调度车" }}
        </button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.fleet-panel {
  display: grid;
  gap: var(--space-3);
}

.panel-header {
  display: grid;
  gap: var(--space-1);
}

h3 {
  margin: 0;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
  font-weight: var(--font-weight-strong);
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

.filter-form,
.create-form {
  display: grid;
  gap: var(--space-3);
}

.filter-form {
  display: flex;
  flex-wrap: wrap;
}

.create-form {
  padding-top: var(--space-3);
  border-top: 1px solid var(--color-divider);
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: var(--space-3);
  align-items: end;
}

.field {
  display: grid;
  gap: var(--space-1);
  min-width: 150px;
}

.field > span {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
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

input:disabled {
  background: var(--color-surface);
  color: var(--color-text-muted);
  cursor: not-allowed;
}

.table-wrap {
  overflow-x: auto;
}

.truck-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
}

.truck-table th,
.truck-table td {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-divider);
  text-align: left;
  white-space: nowrap;
  height: var(--table-row-height);
}

.truck-table th {
  color: var(--color-text-muted);
  font-weight: 500;
  font-size: var(--font-size-caption);
  background: #fafafa;
}

.truck-table tbody tr {
  transition: background-color 120ms ease;
}

.truck-table tbody tr:hover {
  background: #fafafa;
}

.truck-table .number-col {
  text-align: right;
}

.capacity-input {
  width: 88px;
  text-align: right;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.lock-note {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border: 1px solid #e5e5e5;
  border-radius: var(--radius-tag);
  background: var(--color-surface);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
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

.field-error {
  margin: 0;
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.field-list {
  margin: 0;
  padding-left: var(--space-4);
}

.error-banner {
  padding: var(--space-3);
  border: 1px solid var(--color-shortage);
  border-radius: var(--radius-control);
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.error-banner p {
  margin: 0;
}

.form-actions {
  display: flex;
  justify-content: flex-end;
}

.state {
  margin: 0;
}
</style>
