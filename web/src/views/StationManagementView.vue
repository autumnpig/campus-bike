<script setup lang="ts">
/**
 * 站点管理主视图（T-30）。
 * - 关键字与苑区筛选站点；库存与预留严格只读展示。
 * - 选中站点后编辑站名/容量与目标阈值策略，写请求携带 If-Match。
 * - 展示当天模拟借还曲线，并挂载作息事件与调度车队占位区块。
 * - 页面标题由根壳 AdminLayout 统一渲染。
 */
import {
  computed,
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
  watch,
} from "vue";
import {
  getInventory,
  getStationPolicy,
  getStationRides,
  listStations,
  updateStation,
  updateStationPolicy,
} from "../api/campus";
import { ApiError, createLatestGuard } from "../api/client";
import type {
  EntityId,
  InventorySnapshot,
  StationDetail,
  StationInventoryItem,
  StationPolicy,
  StationRidePoint,
} from "../api/types";
import EventsAndTrucksSection from "../components/EventsAndTrucksSection.vue";
import StationRidesChart from "../components/StationRidesChart.vue";

interface ErrorInfo {
  message: string;
  requestId: string;
  code?: number;
  status?: number;
  fields: Record<string, string>;
}

const AREAS = [
  { code: "WEST", label: "西苑" },
  { code: "CENTRAL", label: "中区" },
  { code: "EAST", label: "东苑" },
] as const;

const PAGE_SIZE = 100;
const ACTIVE_ERROR = "—";

/* ------------------------------ 请求守卫 ------------------------------ */

const listGuard = createLatestGuard();
const detailGuard = createLatestGuard();
const ridesGuard = createLatestGuard();

/* ------------------------------ 错误解析 ------------------------------ */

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

function toErrorInfo(error: unknown): ErrorInfo {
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

function briefError(info: ErrorInfo): string {
  const requestId = info.requestId ? `（请求编号：${info.requestId}）` : "";
  return `${info.message}${requestId}`;
}

function clearRecord(record: Record<string, string>) {
  for (const key of Object.keys(record)) {
    delete record[key];
  }
}

function parseIntegerInput(value: string | number): number | null {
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

/* ------------------------------ 列表与库存 ------------------------------ */

const keyword = ref("");
const area = ref("");
const appliedKeyword = ref("");
const appliedArea = ref("");

const stations = ref<StationDetail[]>([]);
const inventoryByStation = ref<Record<string, StationInventoryItem>>({});
const inventoryRoundId = ref<EntityId | null>(null);
const inventorySimAt = ref<string | null>(null);
const policies = ref<Record<string, StationPolicy>>({});

const listLoading = ref(false);
const listLoaded = ref(false);
const listError = ref<ErrorInfo | null>(null);

const selectedId = ref<EntityId | null>(null);

const selectedStation = computed(
  () =>
    stations.value.find((station) => station.id === selectedId.value) ?? null,
);
const selectedInventory = computed(() =>
  selectedId.value
    ? (inventoryByStation.value[selectedId.value] ?? null)
    : null,
);
const selectedPolicy = computed(() =>
  selectedId.value ? (policies.value[selectedId.value] ?? null) : null,
);

function areaLabel(code: string): string {
  return AREAS.find((item) => item.code === code)?.label ?? code;
}

function inventoryValue(
  stationId: EntityId,
  field: "onHand" | "reservedOut" | "reservedIn" | "target",
): string {
  const item = inventoryByStation.value[stationId];
  if (item) {
    return String(item[field]);
  }
  return listLoading.value ? "读取中" : ACTIVE_ERROR;
}

function applyInventory(snapshot: InventorySnapshot) {
  const previousRoundId = inventoryRoundId.value;
  const previousDay = inventorySimAt.value
    ? campusDateKey(inventorySimAt.value)
    : null;
  const next: Record<string, StationInventoryItem> = {};
  for (const item of snapshot.items) {
    next[item.stationId] = item;
  }
  inventoryByStation.value = next;
  inventoryRoundId.value = snapshot.roundId;
  inventorySimAt.value = snapshot.simAt;
  const nextDay = campusDateKey(snapshot.simAt);
  if (
    selectedId.value &&
    ((previousRoundId !== null && previousRoundId !== snapshot.roundId) ||
      (previousDay !== null && previousDay !== nextDay))
  ) {
    void loadRides(selectedId.value);
  }
}

async function loadPolicies(
  ids: EntityId[],
  token: ReturnType<typeof listGuard.begin>,
) {
  if (ids.length === 0) {
    return;
  }
  const results = await Promise.allSettled(
    ids.map((id) => listGuard.guard(token, getStationPolicy(id))),
  );
  if (!listGuard.isCurrent(token)) {
    return;
  }
  const next = { ...policies.value };
  results.forEach((result, index) => {
    if (result.status === "fulfilled" && result.value !== undefined) {
      next[ids[index]] = result.value;
    }
  });
  policies.value = next;
}

async function loadList() {
  const token = listGuard.begin();
  listLoading.value = true;
  try {
    const [stationResult, inventoryResult] = await Promise.allSettled([
      listGuard.guard(
        token,
        listStations({
          keyword: appliedKeyword.value || undefined,
          area: appliedArea.value || undefined,
          size: PAGE_SIZE,
        }),
      ),
      listGuard.guard(token, getInventory()),
    ]);
    if (!listGuard.isCurrent(token)) {
      return;
    }

    if (stationResult.status === "fulfilled") {
      if (stationResult.value === undefined) {
        return;
      }
      stations.value = stationResult.value.items;
      listLoaded.value = true;
      listError.value = null;
    } else {
      listError.value = toErrorInfo(stationResult.reason);
    }

    if (inventoryResult.status === "fulfilled") {
      if (inventoryResult.value !== undefined) {
        applyInventory(inventoryResult.value);
      }
    } else if (listError.value === null) {
      listError.value = toErrorInfo(inventoryResult.reason);
    }

    ensureSelection();
    const ids = stations.value.map((station) => station.id);
    if (ids.length > 0) {
      await loadPolicies(ids, token);
    }
  } catch (error) {
    if (listGuard.isCurrent(token)) {
      listError.value = toErrorInfo(error);
    }
  } finally {
    if (listGuard.isCurrent(token)) {
      listLoading.value = false;
    }
  }
}

function ensureSelection() {
  const current = selectedId.value;
  if (current && stations.value.some((station) => station.id === current)) {
    return;
  }
  selectedId.value = stations.value[0]?.id ?? null;
}

function applyFilters() {
  appliedKeyword.value = keyword.value.trim();
  appliedArea.value = area.value;
  void loadList();
}

function resetFilters() {
  keyword.value = "";
  area.value = "";
  appliedKeyword.value = "";
  appliedArea.value = "";
  void loadList();
}

watch(area, (next) => {
  appliedArea.value = next;
  void loadList();
});

function selectStation(id: EntityId) {
  if (selectedId.value !== id) {
    selectedId.value = id;
  }
}

/* ------------------------------ 详情：策略与曲线 ------------------------------ */

const policyLoading = ref(false);
const policyError = ref<ErrorInfo | null>(null);

const rides = ref<StationRidePoint[]>([]);
const ridesLoading = ref(false);
const ridesError = ref<string | null>(null);

const CAMPUS_TIMEZONE = "Asia/Shanghai";

function campusDateKey(simAt: string | null): string {
  const base = simAt ? new Date(simAt) : new Date();
  const valid = Number.isNaN(base.getTime()) ? new Date() : base;
  return new Intl.DateTimeFormat("en-CA", {
    timeZone: CAMPUS_TIMEZONE,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(valid);
}

function nextCampusDateKey(dateKey: string): string {
  const [year, month, day] = dateKey.split("-").map(Number);
  const next = new Date(Date.UTC(year, month - 1, day + 1));
  return `${next.getUTCFullYear()}-${String(next.getUTCMonth() + 1).padStart(2, "0")}-${String(next.getUTCDate()).padStart(2, "0")}`;
}

function simDayRange(simAt: string | null): { simFrom: string; simTo: string } {
  const today = campusDateKey(simAt);
  const tomorrow = nextCampusDateKey(today);
  return {
    simFrom: `${today}T00:00:00+08:00`,
    simTo: `${tomorrow}T00:00:00+08:00`,
  };
}

async function loadPolicy(id: EntityId) {
  const token = detailGuard.begin();
  policyLoading.value = true;
  policyError.value = null;
  try {
    const result = await detailGuard.guard(token, getStationPolicy(id));
    if (result === undefined) {
      return;
    }
    policies.value = { ...policies.value, [id]: result };
  } catch (error) {
    if (selectedId.value === id) {
      policyError.value = toErrorInfo(error);
    }
  } finally {
    if (detailGuard.isCurrent(token)) {
      policyLoading.value = false;
    }
  }
}

async function loadRides(id: EntityId) {
  const token = ridesGuard.begin();
  ridesLoading.value = true;
  ridesError.value = null;
  rides.value = [];
  try {
    const range = simDayRange(inventorySimAt.value);
    const query = inventoryRoundId.value
      ? { ...range, roundId: inventoryRoundId.value }
      : range;
    const result = await ridesGuard.guard(token, getStationRides(id, query));
    if (result === undefined) {
      return;
    }
    rides.value = [...result.items].sort(
      (left, right) => Date.parse(left.simAt) - Date.parse(right.simAt),
    );
  } catch (error) {
    if (selectedId.value === id) {
      ridesError.value = briefError(toErrorInfo(error));
    }
  } finally {
    if (ridesGuard.isCurrent(token)) {
      ridesLoading.value = false;
    }
  }
}

watch(selectedId, (id) => {
  stationSubmitError.value = null;
  policySubmitError.value = null;
  clearRecord(stationFieldErrors);
  clearRecord(policyFieldErrors);
  stationSuccess.value = "";
  policySuccess.value = "";
  if (!id) {
    detailGuard.reset();
    ridesGuard.reset();
    policyLoading.value = false;
    policyError.value = null;
    ridesLoading.value = false;
    ridesError.value = null;
    rides.value = [];
    return;
  }
  void loadPolicy(id);
  void loadRides(id);
});

/* ------------------------------ 编辑站点信息 ------------------------------ */

const stationForm = reactive<{ name: string; capacity: string | number }>({
  name: "",
  capacity: "",
});
const stationFieldErrors = reactive<Record<string, string>>({});
const stationSubmitError = ref<ErrorInfo | null>(null);
const stationSuccess = ref("");
const stationSaving = ref(false);

watch(
  selectedStation,
  (station) => {
    if (!station) {
      stationForm.name = "";
      stationForm.capacity = "";
      return;
    }
    stationForm.name = station.name;
    stationForm.capacity = String(station.capacity);
  },
  { immediate: true },
);

async function submitStation() {
  const station = selectedStation.value;
  if (!station || stationSaving.value) {
    return;
  }
  clearRecord(stationFieldErrors);
  stationSubmitError.value = null;
  stationSuccess.value = "";

  const name = stationForm.name.trim();
  const capacity = parseIntegerInput(stationForm.capacity);
  if (!name) {
    stationFieldErrors.name = "站名不能为空。";
  } else if (name.length > 64) {
    stationFieldErrors.name = "站名不能超过 64 个字符。";
  }
  if (capacity === null || capacity < 1) {
    stationFieldErrors.capacity = "容量必须为不小于 1 的整数。";
  }
  if (Object.keys(stationFieldErrors).length > 0 || capacity === null) {
    return;
  }

  const targetId = station.id;
  stationSaving.value = true;
  try {
    const updated = await updateStation(
      targetId,
      { name, capacity },
      { ifMatch: station.version },
    );
    stations.value = stations.value.map((item) =>
      item.id === updated.id ? updated : item,
    );
    if (selectedId.value === targetId) {
      stationSuccess.value = `已保存站点「${updated.name}」的设置。`;
    }
  } catch (error) {
    if (selectedId.value === targetId) {
      const info = toErrorInfo(error);
      stationSubmitError.value = info;
      Object.assign(stationFieldErrors, info.fields);
    }
  } finally {
    stationSaving.value = false;
  }
}

/* ------------------------------ 编辑站点策略 ------------------------------ */

const policyForm = reactive<{
  baseTarget: string | number;
  urgentPct: string | number;
  triggerPct: string | number;
  clearPct: string | number;
  cooldownMinutes: string | number;
}>({
  baseTarget: "",
  urgentPct: "",
  triggerPct: "",
  clearPct: "",
  cooldownMinutes: "",
});
const policyFieldErrors = reactive<Record<string, string>>({});
const policySubmitError = ref<ErrorInfo | null>(null);
const policySuccess = ref("");
const policySaving = ref(false);

watch(
  selectedPolicy,
  (policy) => {
    if (!policy) {
      policyForm.baseTarget = "";
      policyForm.urgentPct = "";
      policyForm.triggerPct = "";
      policyForm.clearPct = "";
      policyForm.cooldownMinutes = "";
      return;
    }
    policyForm.baseTarget = String(policy.baseTarget);
    policyForm.urgentPct = String(policy.urgentPct);
    policyForm.triggerPct = String(policy.triggerPct);
    policyForm.clearPct = String(policy.clearPct);
    policyForm.cooldownMinutes = String(policy.cooldownMinutes);
  },
  { immediate: true },
);

async function submitPolicy() {
  const station = selectedStation.value;
  const policy = selectedPolicy.value;
  if (!station || !policy || policySaving.value) {
    return;
  }
  clearRecord(policyFieldErrors);
  policySubmitError.value = null;
  policySuccess.value = "";

  const baseTarget = parseIntegerInput(policyForm.baseTarget);
  const urgentPct = parseIntegerInput(policyForm.urgentPct);
  const triggerPct = parseIntegerInput(policyForm.triggerPct);
  const clearPct = parseIntegerInput(policyForm.clearPct);
  const cooldownMinutes = parseIntegerInput(policyForm.cooldownMinutes);

  if (baseTarget === null || baseTarget < 1) {
    policyFieldErrors.baseTarget = "基础目标必须为不小于 1 的整数。";
  }
  if (urgentPct === null || urgentPct < 1 || urgentPct > 98) {
    policyFieldErrors.urgentPct = "高紧急百分比必须为 1–98 的整数。";
  }
  if (triggerPct === null || triggerPct < 2 || triggerPct > 99) {
    policyFieldErrors.triggerPct = "触发百分比必须为 2–99 的整数。";
  }
  if (clearPct === null || clearPct < 3 || clearPct > 100) {
    policyFieldErrors.clearPct = "解除百分比必须为 3–100 的整数。";
  }
  if (cooldownMinutes === null || cooldownMinutes < 1) {
    policyFieldErrors.cooldownMinutes = "冷却分钟必须为不小于 1 的整数。";
  }
  if (
    Object.keys(policyFieldErrors).length > 0 ||
    baseTarget === null ||
    urgentPct === null ||
    triggerPct === null ||
    clearPct === null ||
    cooldownMinutes === null
  ) {
    return;
  }

  const targetId = station.id;
  policySaving.value = true;
  try {
    const updated = await updateStationPolicy(
      targetId,
      { baseTarget, urgentPct, triggerPct, clearPct, cooldownMinutes },
      { ifMatch: policy.version },
    );
    policies.value = { ...policies.value, [targetId]: updated };
    if (selectedId.value === targetId) {
      policySuccess.value = "已保存站点目标与阈值策略。";
    }
  } catch (error) {
    if (selectedId.value === targetId) {
      const info = toErrorInfo(error);
      policySubmitError.value = info;
      Object.assign(policyFieldErrors, info.fields);
    }
  } finally {
    policySaving.value = false;
  }
}

/* ------------------------------ 生命周期 ------------------------------ */

onMounted(() => {
  void loadList();
});

onBeforeUnmount(() => {
  listGuard.reset();
  detailGuard.reset();
  ridesGuard.reset();
});
</script>

<template>
  <div class="station-management">
    <section class="panel filters" aria-label="站点筛选面板">
      <form
        class="filter-form"
        aria-label="站点筛选"
        @submit.prevent="applyFilters"
      >
        <label class="field">
          <span>关键字（站名或站号）</span>
          <input
            v-model="keyword"
            name="keyword"
            type="search"
            maxlength="64"
            placeholder="例如 西苑或 S01"
          />
        </label>
        <label class="field">
          <span>苑区</span>
          <select v-model="area" name="area">
            <option value="">全部苑区</option>
            <option v-for="item in AREAS" :key="item.code" :value="item.code">
              {{ item.label }}（{{ item.code }}）
            </option>
          </select>
        </label>
        <div class="filter-actions">
          <button type="submit" class="primary">筛选</button>
          <button type="button" class="secondary" @click="resetFilters">
            重置
          </button>
        </div>
      </form>
      <p v-if="inventorySimAt" class="meta">
        最后成功刷新仿真时刻：
        <span class="numeric">{{ inventorySimAt }}</span>
      </p>
    </section>

    <section class="panel" aria-label="站点列表">
      <h2>站点列表</h2>
      <p v-if="listLoading && !listLoaded" class="state" role="status">
        读取中…
      </p>
      <div v-if="listError" class="error-banner" role="alert">
        <p class="error-message">
          {{ listError.message }}
          <span v-if="listError.requestId" class="request-id">
            请求编号：<span class="numeric">{{ listError.requestId }}</span>
          </span>
        </p>
        <ul v-if="Object.keys(listError.fields).length > 0" class="field-list">
          <li v-for="(message, field) in listError.fields" :key="field">
            {{ field }}：{{ message }}
          </li>
        </ul>
      </div>

      <p v-if="stations.length === 0" class="state">暂无站点。</p>
      <div v-else class="table-wrap">
        <table class="station-table">
          <thead>
            <tr>
              <th scope="col">站号</th>
              <th scope="col">站名</th>
              <th scope="col">苑区</th>
              <th scope="col" class="number-col">容量（辆）</th>
              <th scope="col" class="number-col">现存量（辆）</th>
              <th scope="col" class="number-col">已预留取（辆）</th>
              <th scope="col" class="number-col">已预留送（辆）</th>
              <th scope="col" class="number-col">当前有效目标（辆）</th>
              <th scope="col" class="number-col">基础目标（辆）</th>
              <th scope="col">阈值（高紧急 / 触发 / 解除）</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="station in stations"
              :key="station.id"
              :class="{ selected: selectedId === station.id }"
            >
              <td class="numeric">{{ station.code }}</td>
              <td>
                <button
                  type="button"
                  class="station-link"
                  :aria-pressed="selectedId === station.id"
                  @click="selectStation(station.id)"
                >
                  {{ station.name }}
                </button>
              </td>
              <td>{{ areaLabel(station.area) }}</td>
              <td class="numeric number-col">{{ station.capacity }}</td>
              <td class="numeric number-col">
                {{ inventoryValue(station.id, "onHand") }}
              </td>
              <td class="numeric number-col">
                {{ inventoryValue(station.id, "reservedOut") }}
              </td>
              <td class="numeric number-col">
                {{ inventoryValue(station.id, "reservedIn") }}
              </td>
              <td class="numeric number-col">
                {{ inventoryValue(station.id, "target") }}
              </td>
              <td class="numeric number-col">
                {{
                  policies[station.id]
                    ? policies[station.id].baseTarget
                    : ACTIVE_ERROR
                }}
              </td>
              <td class="numeric threshold-cell">
                <template v-if="policies[station.id]">
                  {{ policies[station.id].urgentPct }}% /
                  {{ policies[station.id].triggerPct }}% /
                  {{ policies[station.id].clearPct }}%
                </template>
                <template v-else>{{ ACTIVE_ERROR }}</template>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section class="panel detail" aria-label="站点详情与编辑">
      <h2>站点详情</h2>
      <p v-if="!selectedStation" class="state">
        请选择站点以查看详情与编辑配置。
      </p>
      <div v-else class="detail-body">
        <dl class="inventory-readonly" aria-label="只读库存快照">
          <div>
            <dt>站点</dt>
            <dd>{{ selectedStation.code }} · {{ selectedStation.name }}</dd>
          </div>
          <div>
            <dt>现存量（辆）</dt>
            <dd class="numeric">
              {{ selectedInventory?.onHand ?? ACTIVE_ERROR }}
            </dd>
          </div>
          <div>
            <dt>已预留取（辆）</dt>
            <dd class="numeric">
              {{ selectedInventory?.reservedOut ?? ACTIVE_ERROR }}
            </dd>
          </div>
          <div>
            <dt>已预留送（辆）</dt>
            <dd class="numeric">
              {{ selectedInventory?.reservedIn ?? ACTIVE_ERROR }}
            </dd>
          </div>
          <div>
            <dt>当前有效目标（辆）</dt>
            <dd class="numeric">
              {{ selectedInventory?.target ?? ACTIVE_ERROR }}
            </dd>
          </div>
          <div>
            <dt>净缺口（辆）</dt>
            <dd class="numeric">
              {{ selectedInventory?.gap ?? ACTIVE_ERROR }}
            </dd>
          </div>
        </dl>
        <p class="hint">
          库存与预留仅只读展示，由借还与调度执行更新，此处不可修改。
        </p>

        <StationRidesChart
          :points="rides"
          :loading="ridesLoading"
          :error="ridesError"
        />

        <form
          class="edit-form"
          aria-label="编辑站点信息"
          @submit.prevent="submitStation"
        >
          <h3>编辑站点信息</h3>
          <div v-if="stationSubmitError" class="error-banner" role="alert">
            <p class="error-message">
              {{ stationSubmitError.message }}
              <span v-if="stationSubmitError.requestId" class="request-id">
                请求编号：<span class="numeric">{{
                  stationSubmitError.requestId
                }}</span>
              </span>
            </p>
            <ul
              v-if="Object.keys(stationSubmitError.fields).length > 0"
              class="field-list"
            >
              <li
                v-for="(message, field) in stationSubmitError.fields"
                :key="field"
              >
                {{ field }}：{{ message }}
              </li>
            </ul>
          </div>
          <p v-if="stationSuccess" class="success" role="status">
            {{ stationSuccess }}
          </p>
          <div class="form-grid">
            <label class="field">
              <span>站名</span>
              <input
                v-model="stationForm.name"
                name="name"
                type="text"
                maxlength="64"
                :aria-invalid="stationFieldErrors.name ? 'true' : undefined"
                :aria-describedby="
                  stationFieldErrors.name ? 'station-name-error' : undefined
                "
              />
            </label>
            <label class="field">
              <span>容量（辆）</span>
              <input
                v-model="stationForm.capacity"
                name="capacity"
                type="number"
                min="1"
                step="1"
                inputmode="numeric"
                :aria-invalid="stationFieldErrors.capacity ? 'true' : undefined"
                :aria-describedby="
                  stationFieldErrors.capacity
                    ? 'station-capacity-error'
                    : undefined
                "
              />
            </label>
          </div>
          <p
            v-if="stationFieldErrors.name"
            id="station-name-error"
            class="field-error"
          >
            {{ stationFieldErrors.name }}
          </p>
          <p
            v-if="stationFieldErrors.capacity"
            id="station-capacity-error"
            class="field-error"
          >
            {{ stationFieldErrors.capacity }}
          </p>
          <div class="form-actions">
            <button type="submit" class="primary" :disabled="stationSaving">
              {{ stationSaving ? "保存中…" : "保存站点" }}
            </button>
          </div>
        </form>

        <form
          class="edit-form"
          aria-label="编辑站点策略"
          @submit.prevent="submitPolicy"
        >
          <h3>编辑目标与阈值策略</h3>
          <p
            v-if="policyLoading && !selectedPolicy"
            class="state"
            role="status"
          >
            读取中…
          </p>
          <div v-if="policyError" class="error-banner" role="alert">
            <p class="error-message">
              {{ policyError.message }}
              <span v-if="policyError.requestId" class="request-id">
                请求编号：<span class="numeric">{{
                  policyError.requestId
                }}</span>
              </span>
            </p>
            <ul
              v-if="Object.keys(policyError.fields).length > 0"
              class="field-list"
            >
              <li v-for="(message, field) in policyError.fields" :key="field">
                {{ field }}：{{ message }}
              </li>
            </ul>
          </div>
          <template v-if="selectedPolicy">
            <div v-if="policySubmitError" class="error-banner" role="alert">
              <p class="error-message">
                {{ policySubmitError.message }}
                <span v-if="policySubmitError.requestId" class="request-id">
                  请求编号：<span class="numeric">{{
                    policySubmitError.requestId
                  }}</span>
                </span>
              </p>
              <ul
                v-if="Object.keys(policySubmitError.fields).length > 0"
                class="field-list"
              >
                <li
                  v-for="(message, field) in policySubmitError.fields"
                  :key="field"
                >
                  {{ field }}：{{ message }}
                </li>
              </ul>
            </div>
            <p v-if="policySuccess" class="success" role="status">
              {{ policySuccess }}
            </p>
            <div class="form-grid">
              <label class="field">
                <span>基础目标（辆）</span>
                <input
                  v-model="policyForm.baseTarget"
                  name="baseTarget"
                  type="number"
                  min="1"
                  step="1"
                  inputmode="numeric"
                />
              </label>
              <label class="field">
                <span>高紧急阈值（%）</span>
                <input
                  v-model="policyForm.urgentPct"
                  name="urgentPct"
                  type="number"
                  min="1"
                  max="98"
                  step="1"
                  inputmode="numeric"
                />
              </label>
              <label class="field">
                <span>触发阈值（%）</span>
                <input
                  v-model="policyForm.triggerPct"
                  name="triggerPct"
                  type="number"
                  min="2"
                  max="99"
                  step="1"
                  inputmode="numeric"
                />
              </label>
              <label class="field">
                <span>解除阈值（%）</span>
                <input
                  v-model="policyForm.clearPct"
                  name="clearPct"
                  type="number"
                  min="3"
                  max="100"
                  step="1"
                  inputmode="numeric"
                />
              </label>
              <label class="field">
                <span>冷却（分钟）</span>
                <input
                  v-model="policyForm.cooldownMinutes"
                  name="cooldownMinutes"
                  type="number"
                  min="1"
                  step="1"
                  inputmode="numeric"
                />
              </label>
            </div>
            <ul
              v-if="Object.keys(policyFieldErrors).length > 0"
              class="field-list"
              role="alert"
            >
              <li
                v-for="(message, field) in policyFieldErrors"
                :key="field"
                class="field-error"
              >
                {{ message }}
              </li>
            </ul>
            <div class="form-actions">
              <button type="submit" class="primary" :disabled="policySaving">
                {{ policySaving ? "保存中…" : "保存策略" }}
              </button>
            </div>
          </template>
        </form>
      </div>
    </section>

    <EventsAndTrucksSection :station-id="selectedId" />
  </div>
</template>

<style scoped>
.station-management {
  display: grid;
  gap: var(--space-4);
}

.panel {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: var(--color-bg);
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

.filter-form {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: var(--space-3);
}

.filter-actions,
.form-actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.field {
  display: grid;
  gap: var(--space-1);
  min-width: 180px;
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
  transition: border-color 150ms ease;
}

input:hover:not(:disabled),
select:hover:not(:disabled) {
  border-color: #525252;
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

.meta,
.hint,
.state {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.table-wrap {
  overflow-x: auto;
}

.station-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
}

.station-table th,
.station-table td {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-divider);
  text-align: left;
  white-space: nowrap;
  height: var(--table-row-height);
}

.station-table th {
  color: var(--color-text-muted);
  font-weight: 500;
  font-size: var(--font-size-caption);
  background: #fafafa;
}

.station-table tbody tr {
  transition: background-color 120ms ease;
}

.station-table tbody tr:hover {
  background: #fafafa;
}

.station-table .number-col {
  text-align: right;
}

.station-table tr.selected {
  background: #eff6ff;
}

.station-link {
  min-height: 0;
  padding: 0;
  border: 0;
  background: none;
  color: var(--color-text);
  font-weight: var(--font-weight-strong);
  text-decoration: underline;
  text-underline-offset: 2px;
}

.station-link[aria-pressed="true"] {
  color: var(--color-transit);
}

.detail-body {
  display: grid;
  gap: var(--space-4);
}

.inventory-readonly {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 10px;
  margin: 0;
  padding: 12px;
  border: 1px solid #eaeaea;
  background: #fafafa;
  border-radius: var(--radius-control);
}

.inventory-readonly > div {
  padding: 8px 10px;
  border: 1px solid #ececec;
  border-radius: 8px;
  background: var(--color-bg);
}

.inventory-readonly dt {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.inventory-readonly dd {
  margin: var(--space-1) 0 0;
  font-weight: var(--font-weight-strong);
}

.edit-form {
  display: grid;
  gap: var(--space-3);
  padding-top: var(--space-3);
  border-top: 1px solid var(--color-divider);
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: var(--space-3);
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

.request-id {
  color: var(--color-text-muted);
}

.field-list {
  margin: var(--space-1) 0 0;
  padding-left: var(--space-4);
}

.field-error {
  margin: 0;
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.success {
  margin: 0;
  color: var(--color-normal);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}
</style>
