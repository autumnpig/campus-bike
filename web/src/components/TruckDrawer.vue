<script setup lang="ts">
/**
 * 右侧滑出调度车详情抽屉（默认隐藏，点击地图车辆胶囊或右上角迷你车条时滑出）。
 * 展示车辆载货、实时状态、位置节点、多趟路线停靠与预计剩余时间（ETA），
 * 并提供查看调度记录与撤销关联任务的快捷入口。
 */
import { computed, nextTick, ref, watch } from "vue";
import { ArrowRight, ExternalLink, Route, Truck, X } from "lucide-vue-next";
import type { TaskItem, TripRoute, TruckItem, TruckState } from "@/api/types";
import { Badge } from "./ui/badge";
import { Button } from "./ui/button";
import { Progress } from "./ui/progress";

const props = withDefaults(
  defineProps<{
    open: boolean;
    truck?: TruckItem | null;
    route?: TripRoute | null;
    routeLoading?: boolean;
    linkedTask?: TaskItem | null;
    returnFocusTo?: HTMLElement | null;
  }>(),
  {
    truck: null,
    route: null,
    routeLoading: false,
    linkedTask: null,
    returnFocusTo: null,
  },
);

const emit = defineEmits<{
  close: [];
  "select-task": [taskId: string];
}>();

const closeButton = ref<HTMLButtonElement | null>(null);
let focusTarget: HTMLElement | null = null;

const AREA_LABELS: Record<string, string> = {
  WEST: "西苑",
  CENTRAL: "中苑",
  EAST: "东苑",
};

const STATE_LABELS: Record<TruckState, string> = {
  IDLE: "空闲待命",
  TO_PICKUP: "前往取车",
  LOADING: "装车中",
  IN_TRANSIT: "载货在途",
  UNLOADING: "卸车中",
  BLOCKED: "故障冻结",
};

const truckAccent = computed(() => {
  const code = props.truck?.code ?? "";
  if (props.truck?.state === "BLOCKED") {
    return { bar: "bg-[#86198F]", color: "#86198F", badge: "fault" as const };
  }
  if (/2$/.test(code)) {
    return { bar: "bg-[#F59E0B]", color: "#F59E0B", badge: "backlog" as const };
  }
  if (/3$/.test(code)) {
    return { bar: "bg-[#0EA5E9]", color: "#0EA5E9", badge: "transit" as const };
  }
  return { bar: "bg-[#10B981]", color: "#10B981", badge: "normal" as const };
});

const remainingDistanceM = computed(() => {
  if (!props.route) {
    return null;
  }
  return Math.max(0, Math.round(props.route.distanceM - props.route.traveledM));
});

const linkedTaskDeadline = computed(
  () => props.linkedTask?.deadlineAt ?? props.linkedTask?.deadline ?? null,
);

const linkedTaskOvertimeMinutes = computed(() => {
  const task = props.linkedTask;
  if (!task) {
    return null;
  }
  if (
    typeof task.overtimeMinutes === "number" &&
    Number.isFinite(task.overtimeMinutes)
  ) {
    return task.overtimeMinutes;
  }
  const dl = task.deadlineAt ?? task.deadline;
  if (!dl || !task.estimatedCompletionAt) {
    return null;
  }
  const diff =
    new Date(task.estimatedCompletionAt).getTime() - new Date(dl).getTime();
  return Number.isFinite(diff) && diff > 0 ? Math.ceil(diff / 60_000) : null;
});

function formatShortTime(value: string | null | undefined): string {
  if (!value) {
    return "—";
  }
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) {
    return value;
  }
  return new Intl.DateTimeFormat("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).format(d);
}

const decisionBasisSummary = computed(() => {
  const ds = props.linkedTask?.decisionSummary;
  const distText = props.route ? `${props.route.distanceM} m` : "—";
  const capText = props.truck ? `${props.truck.capacity} 辆` : "—";
  if (ds) {
    return [
      ds.supplyStationName ? `供车站 ${ds.supplyStationName}` : "",
      ds.supplySelectionReason ?? "优先本区且预留后续需求",
      `最短路 ${ds.shortestPathDistanceM ?? props.route?.distanceM ?? "—"} m`,
      `车容量 ${ds.truckCapacity ?? props.truck?.capacity ?? "—"} 辆`,
      ds.strategyNote ?? "多趟贪心分配",
    ]
      .filter(Boolean)
      .join(" · ");
  }
  return `供车依据：优先本区且预留后续需求 · 最短路 ${distText} · 车容量 ${capText} · 多趟贪心分配`;
});

/** 标准校内调度车速约 15 km/h（4.17 m/s），仅作可读估算提示。 */
const estimatedEtaText = computed(() => {
  const remain = remainingDistanceM.value;
  if (remain === null) {
    return "暂无在途趟次";
  }
  if (remain === 0) {
    return "即将到达";
  }
  const minutes = remain / (4.17 * 60);
  return minutes < 1 ? "< 1 min" : `约 ${minutes.toFixed(1)} min`;
});

watch(
  () => props.open,
  async (isOpen) => {
    if (isOpen) {
      focusTarget = props.returnFocusTo ?? null;
      await nextTick();
      closeButton.value?.focus();
      return;
    }
    const target = focusTarget;
    focusTarget = null;
    if (target && typeof target.focus === "function") {
      await nextTick();
      target.focus();
    }
  },
);
</script>

<template>
  <Transition name="drawer-slide">
    <aside
      v-if="open && truck"
      class="truck-drawer"
      role="dialog"
      aria-labelledby="truck-drawer-title"
      data-testid="truck-drawer"
      @keydown.esc.stop.prevent="emit('close')"
    >
      <header class="drawer-head">
        <div class="title-lockup">
          <span
            class="truck-icon-box"
            :style="{ color: truckAccent.color }"
            aria-hidden="true"
          >
            <Truck class="size-4" />
          </span>
          <div>
            <h2 id="truck-drawer-title">调度车 {{ truck.code }}</h2>
            <p class="sub-text">
              {{
                truck.area
                  ? (AREA_LABELS[truck.area] ?? truck.area)
                  : "全校调度"
              }}
              · 当前节点 {{ truck.nodeCode }}
            </p>
          </div>
        </div>
        <button
          ref="closeButton"
          type="button"
          class="icon-close"
          aria-label="关闭调度车详情"
          @click="emit('close')"
        >
          <X class="size-4" aria-hidden="true" />
        </button>
      </header>

      <div class="status-card">
        <div class="status-top">
          <Badge :variant="truckAccent.badge">
            {{ STATE_LABELS[truck.state] }}
          </Badge>
          <span class="cargo-ratio numeric">
            {{ truck.cargo }} / {{ truck.capacity }} 辆
          </span>
        </div>
        <Progress
          :model-value="truck.cargo"
          :max="Math.max(1, truck.capacity)"
          :indicator-class="truckAccent.bar"
          class="h-2"
        />
        <div class="eta-row numeric">
          <span>预计送达（ETA）</span>
          <strong>{{ estimatedEtaText }}</strong>
        </div>
      </div>

      <section class="route-section" aria-label="多趟路线与停靠">
        <div class="section-title">
          <Route class="size-3.5 text-slate-500" aria-hidden="true" />
          <h3>当前激活路线</h3>
        </div>
        <p v-if="routeLoading" class="muted-note" role="status">路线读取中…</p>
        <div v-else-if="route" class="route-body">
          <div class="route-metrics numeric">
            <span>总里程 {{ route.distanceM }} m</span>
            <span>已行驶 {{ route.traveledM }} m</span>
          </div>
          <ol v-if="route.stops.length > 0" class="stops-list">
            <li v-for="stop in route.stops" :key="stop.stopNo" class="stop-row">
              <span
                class="stop-idx numeric"
                :style="{ background: truckAccent.color }"
              >
                {{ stop.stopNo }}
              </span>
              <span class="stop-name">{{ stop.stationName }}</span>
              <span class="stop-qty numeric">卸车 {{ stop.quantity }} 辆</span>
            </li>
          </ol>
          <p v-else class="muted-note">当前路线暂无待卸停靠点。</p>
        </div>
        <p v-else class="muted-note">
          当前车辆无激活在途趟次，处于待命或已完成状态。
        </p>
      </section>

      <section
        class="decision-section"
        aria-label="调度决策依据"
        data-testid="truck-decision-basis"
      >
        <h3>调度决策依据</h3>
        <p class="muted-note">{{ decisionBasisSummary }}</p>
        <div
          v-if="linkedTask && linkedTask.resultCode === 3003"
          class="timeout-3003-box"
          data-testid="truck-3003-reason"
        >
          <strong>剩余时间不足，无法按期完成运输</strong>
          <p class="numeric">
            截止 {{ formatShortTime(linkedTaskDeadline) }} · 预计卸车完成
            {{ formatShortTime(linkedTask.estimatedCompletionAt) }}
            <template v-if="linkedTaskOvertimeMinutes !== null">
              · 预计超时 {{ linkedTaskOvertimeMinutes }} 分钟
            </template>
          </p>
          <details class="tech-details">
            <summary>技术详情</summary>
            <span class="numeric">结果码 {{ linkedTask.resultCode }}</span>
          </details>
        </div>
      </section>

      <div class="drawer-actions">
        <Button
          v-if="linkedTask"
          type="button"
          variant="outline"
          size="sm"
          class="w-full justify-between"
          @click="emit('select-task', linkedTask.id)"
        >
          <span>定位关联任务（任务池）</span>
          <ArrowRight class="size-3.5" aria-hidden="true" />
        </Button>
        <a href="/dispatch-records" class="records-link">
          <span>前往调度记录查看 / 撤销方案</span>
          <ExternalLink class="size-3.5" aria-hidden="true" />
        </a>
      </div>
    </aside>
  </Transition>
</template>

<style scoped>
.truck-drawer {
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
  border: 1px solid rgb(203 213 225 / 90%);
  border-radius: 14px;
  background: rgb(255 255 255 / 95%);
  backdrop-filter: blur(14px);
  box-shadow: 0 14px 36px rgb(15 23 42 / 14%);
  transform-origin: top right;
}

.drawer-slide-enter-active,
.drawer-slide-leave-active {
  transition:
    transform 180ms cubic-bezier(0.16, 1, 0.3, 1),
    opacity 150ms ease;
}

.drawer-slide-enter-from,
.drawer-slide-leave-to {
  opacity: 0;
  transform: translateY(-8px) scale(0.985);
}

.drawer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 12px;
  border-bottom: 1px solid #eef2f6;
}

.title-lockup {
  display: flex;
  align-items: center;
  gap: 10px;
}

.truck-icon-box {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
}

.drawer-head h2 {
  margin: 0;
  font-size: 15px;
  line-height: 20px;
  font-weight: 700;
  color: #0f172a;
}

.sub-text {
  margin: 2px 0 0;
  font-size: 11.5px;
  color: #64748b;
}

.icon-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  min-height: 30px;
  height: 30px;
  padding: 0;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #ffffff;
  color: #475569;
  cursor: pointer;
}

.icon-close:hover {
  background: #f1f5f9;
  color: #0f172a;
}

.status-card {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px solid #eef2f6;
  border-radius: 10px;
  background: #f8fafc;
}

.status-top,
.eta-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.cargo-ratio {
  font-size: 13px;
  font-weight: 700;
  color: #0f172a;
}

.eta-row {
  font-size: 12px;
  color: #64748b;
}

.eta-row strong {
  color: #0f172a;
  font-weight: 600;
}

.route-section {
  display: grid;
  gap: 8px;
}

.section-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.section-title h3 {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: #0f172a;
}

.route-body {
  display: grid;
  gap: 8px;
}

.route-metrics {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  color: #64748b;
}

.stops-list {
  display: grid;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.stop-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid #eef2f6;
  border-radius: 8px;
  background: #ffffff;
  font-size: 12px;
}

.stop-idx {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 9999px;
  color: #ffffff;
  font-size: 10px;
  font-weight: 700;
  flex-shrink: 0;
}

.stop-name {
  flex: 1;
  font-weight: 500;
  color: #0f172a;
}

.stop-qty {
  font-size: 11.5px;
  color: #475569;
}

.muted-note {
  margin: 0;
  padding: 10px;
  border-radius: 8px;
  background: #f8fafc;
  font-size: 12px;
  color: #64748b;
}

.decision-section {
  display: grid;
  gap: 6px;
}

.decision-section h3 {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: #0f172a;
}

.timeout-3003-box {
  display: grid;
  gap: 4px;
  padding: 8px 10px;
  border: 1px solid #fecaca;
  border-radius: 8px;
  background: #fef2f2;
  color: #991b1b;
  font-size: 11.5px;
}

.timeout-3003-box p {
  margin: 0;
}

.tech-details {
  color: #64748b;
  font-size: 11px;
}

.tech-details summary {
  cursor: pointer;
}

.drawer-actions {
  display: grid;
  gap: 8px;
  padding-top: 8px;
  border-top: 1px solid #eef2f6;
}

.records-link {
  display: inline-flex;
  align-items: center;
  justify-content: space-between;
  height: 36px;
  padding: 0 12px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #ffffff;
  color: #0f172a;
  font-size: 12px;
  font-weight: 500;
  text-decoration: none;
  transition: background-color 140ms ease;
}

.records-link:hover {
  background: #f8fafc;
}
</style>
