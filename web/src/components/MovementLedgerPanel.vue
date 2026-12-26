<script setup lang="ts">
/**
 * 双记录流水面板：分开保留「学生借还记录」与「调度运输记录」。
 * 点击任意记录可高亮/定位到对应站点或关联调度任务。
 */
import { computed, ref } from "vue";
import type { SimulationMovementItem } from "@/api/types";

const props = withDefaults(
  defineProps<{
    movements: SimulationMovementItem[];
    highlightedStationId?: string | null;
  }>(),
  {
    highlightedStationId: null,
  },
);

const emit = defineEmits<{
  "select-station": [stationId: string];
  "select-task": [taskId: string];
}>();

const activeTab = ref<"student" | "dispatch">("student");

const studentRecords = computed(() =>
  props.movements.filter(
    (item) =>
      item.kind === "BORROW" ||
      item.kind === "RETURN" ||
      item.kind === "STUDENT_BORROW" ||
      item.kind === "STUDENT_RETURN" ||
      item.kind === "RIDE",
  ),
);

const dispatchRecords = computed(() =>
  props.movements.filter(
    (item) =>
      item.kind === "DISPATCH_LOAD" ||
      item.kind === "DISPATCH_UNLOAD" ||
      item.kind === "LOAD" ||
      item.kind === "UNLOAD",
  ),
);

function formatClock(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return iso;
  }
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(date);
}

function recordLabel(item: SimulationMovementItem): string {
  if (item.reasonLabel) {
    return item.reasonLabel;
  }
  if (item.label) {
    return item.label;
  }
  const abs = Math.abs(item.delta || 1);
  if (item.kind === "BORROW" || item.kind === "STUDENT_BORROW") {
    return `学生借车 −${abs}`;
  }
  if (item.kind === "RETURN" || item.kind === "STUDENT_RETURN") {
    return `学生还车 +${abs}`;
  }
  if (item.kind === "RIDE") {
    return item.delta < 0 ? `学生借车 −${abs}` : `学生还车 +${abs}`;
  }
  if (item.kind === "DISPATCH_LOAD" || item.kind === "LOAD") {
    return `调度装车 −${abs}`;
  }
  if (item.kind === "DISPATCH_UNLOAD" || item.kind === "UNLOAD") {
    return `调度卸车 +${abs}`;
  }
  return `${item.kind} ${item.delta >= 0 ? "+" : "−"}${abs}`;
}

function onSelectRecord(item: SimulationMovementItem) {
  if (item.stationId) {
    emit("select-station", item.stationId);
  }
  if (item.taskId) {
    emit("select-task", item.taskId);
  }
}
</script>

<template>
  <section
    class="ledger-panel"
    aria-label="双记录流水"
    data-testid="movement-ledger-panel"
  >
    <div class="ledger-tabs" role="tablist" aria-label="记录类型切换">
      <button
        type="button"
        role="tab"
        class="ledger-tab"
        :class="{ 'is-active': activeTab === 'student' }"
        :aria-selected="activeTab === 'student'"
        data-testid="ledger-tab-student"
        @click="activeTab = 'student'"
      >
        学生借还记录
        <span class="tab-count numeric">{{ studentRecords.length }}</span>
      </button>
      <button
        type="button"
        role="tab"
        class="ledger-tab"
        :class="{ 'is-active': activeTab === 'dispatch' }"
        :aria-selected="activeTab === 'dispatch'"
        data-testid="ledger-tab-dispatch"
        @click="activeTab = 'dispatch'"
      >
        调度运输记录
        <span class="tab-count numeric">{{ dispatchRecords.length }}</span>
      </button>
    </div>

    <ul
      v-if="activeTab === 'student'"
      class="ledger-list"
      data-testid="student-ledger-list"
    >
      <li v-for="item in studentRecords" :key="item.id">
        <button
          type="button"
          class="ledger-item"
          :class="{ 'is-highlighted': item.stationId === highlightedStationId }"
          @click="onSelectRecord(item)"
        >
          <span
            class="ledger-badge"
            :class="item.delta < 0 ? 'is-out' : 'is-in'"
          >
            {{ recordLabel(item) }}
          </span>
          <span class="ledger-station">{{
            item.stationName ?? `站点 ${item.stationId}`
          }}</span>
          <span class="ledger-time numeric">{{ formatClock(item.simAt) }}</span>
        </button>
      </li>
      <li v-if="studentRecords.length === 0" class="ledger-empty">
        暂无学生借还流水。
      </li>
    </ul>

    <ul v-else class="ledger-list" data-testid="dispatch-ledger-list">
      <li v-for="item in dispatchRecords" :key="item.id">
        <button
          type="button"
          class="ledger-item"
          :class="{ 'is-highlighted': item.stationId === highlightedStationId }"
          @click="onSelectRecord(item)"
        >
          <span
            class="ledger-badge"
            :class="item.delta < 0 ? 'is-load' : 'is-unload'"
          >
            {{ recordLabel(item) }}
          </span>
          <span class="ledger-station">
            {{ item.stationName ?? `站点 ${item.stationId}` }}
            <span v-if="item.truckCode" class="ledger-truck">
              · {{ item.truckCode }}
            </span>
          </span>
          <span class="ledger-time numeric">{{ formatClock(item.simAt) }}</span>
        </button>
      </li>
      <li v-if="dispatchRecords.length === 0" class="ledger-empty">
        暂无调度运输流水。
      </li>
    </ul>
  </section>
</template>

<style scoped>
.ledger-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-height: 0;
  overflow: hidden;
  padding: 10px 12px;
  border: 1px solid rgb(226 232 240 / 92%);
  border-radius: 12px;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(10px);
  box-shadow: 0 6px 20px rgb(15 23 42 / 7%);
}

.ledger-tabs {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px;
  padding: 2px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
}

.ledger-tab {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 28px;
  padding: 0 8px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: #475569;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.ledger-tab.is-active {
  background: #ffffff;
  color: #0f172a;
  box-shadow: 0 1px 2px rgb(15 23 42 / 8%);
}

.tab-count {
  padding: 0 5px;
  border-radius: 9999px;
  background: #e2e8f0;
  font-size: 10px;
  color: #334155;
}

.ledger-list {
  display: grid;
  gap: 5px;
  flex: 0 1 auto;
  min-height: 0;
  max-height: 180px;
  overflow-y: auto;
  margin: 0;
  padding: 0;
  list-style: none;
}

.ledger-item {
  width: 100%;
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border: 1px solid #eef2f6;
  border-radius: 7px;
  background: #ffffff;
  text-align: left;
  font-size: 11px;
  cursor: pointer;
  transition:
    background-color 120ms ease,
    border-color 120ms ease;
}

.ledger-item:hover {
  background: #f8fafc;
  border-color: #cbd5e1;
}

.ledger-item.is-highlighted {
  border-color: #2563eb;
  background: #eff6ff;
}

.ledger-badge {
  padding: 1px 5px;
  border-radius: 5px;
  font-weight: 700;
  white-space: nowrap;
}

.ledger-badge.is-out {
  background: #fef2f2;
  color: #b91c1c;
}

.ledger-badge.is-in {
  background: #f0fdf4;
  color: #15803d;
}

.ledger-badge.is-load {
  background: #fff7ed;
  color: #c2410c;
}

.ledger-badge.is-unload {
  background: #eff6ff;
  color: #1d4ed8;
}

.ledger-station {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: #0f172a;
}

.ledger-truck {
  color: #64748b;
}

.ledger-time {
  color: #94a3b8;
  font-size: 10px;
}

.ledger-empty {
  padding: 8px 4px;
  text-align: center;
  font-size: 11px;
  color: #94a3b8;
}
</style>
