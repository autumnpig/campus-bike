<script setup>
/**
 * 调度车详情抽屉：
 * - 展示车辆片区、状态、载货进度、当前节点
 * - 展示当前在途趟次的取车站、总里程/已行驶、逐站卸车停靠清单
 */
import { computed } from "vue";
import { ExternalLink, Route, Truck, X } from "lucide-vue-next";

const props = defineProps({
  open: { type: Boolean, default: false },
  truck: { type: Object, default: null },
  route: { type: Object, default: null },
  offsetRight: { type: Boolean, default: false },
});

const emit = defineEmits(["close"]);

const AREA_LABELS = {
  WEST: "西苑",
  CENTRAL: "中苑",
  EAST: "东苑",
};

const STATE_LABELS = {
  IDLE: "空闲待命",
  TO_PICKUP: "前往取车",
  LOADING: "装车中",
  IN_TRANSIT: "载货在途",
  UNLOADING: "卸车中",
};

const truckAccent = computed(() => {
  const code = props.truck?.code || "";
  if (/2$/.test(code)) return "#D97706";
  if (/3$/.test(code)) return "#E11D48";
  return "#EA580C";
});

const cargoPct = computed(() => {
  if (!props.truck || !props.truck.capacity) return 0;
  return Math.min(100, Math.round(((props.truck.cargo ?? 0) / props.truck.capacity) * 100));
});

const remainingDistanceM = computed(() => {
  if (!props.route) return null;
  return Math.max(0, Math.round((props.route.distanceM ?? 0) - (props.route.traveledM ?? 0)));
});

const etaText = computed(() => {
  if (remainingDistanceM.value === null) return "暂无在途趟次";
  if (remainingDistanceM.value === 0) return "即将到达";
  const mins = remainingDistanceM.value / (4.17 * 60);
  return mins < 1 ? "< 1 分钟" : `约 ${mins.toFixed(1)} 分钟`;
});
</script>

<template>
  <Transition name="drawer-slide">
    <aside
      v-if="open && truck"
      class="side-drawer"
      :class="{ 'is-offset-right': offsetRight }"
      role="dialog"
      aria-label="调度车详情"
      @keydown.esc.stop.prevent="emit('close')"
    >
      <header class="drawer-head">
        <div class="head-title">
          <span class="truck-icon-box" :style="{ color: truckAccent }">
            <Truck class="icon-sm" />
          </span>
          <div>
            <h2>调度车 {{ truck.code }}</h2>
            <p class="sub-line">
              {{ AREA_LABELS[truck.area] ?? truck.area ?? "全校" }} · 节点 {{ truck.nodeCode }}
            </p>
          </div>
        </div>
        <button type="button" class="close-btn" aria-label="关闭" @click="emit('close')">
          <X class="icon-sm" />
        </button>
      </header>

      <div class="status-card">
        <div class="status-top">
          <span class="badge" :class="truck.state === 'IDLE' ? 'badge-ok' : 'badge-warn'">
            {{ STATE_LABELS[truck.state] ?? truck.state }}
          </span>
          <span class="cargo-ratio numeric">{{ truck.cargo }} / {{ truck.capacity }} 辆</span>
        </div>
        <div class="progress-track">
          <div class="progress-fill" :style="{ width: `${cargoPct}%`, background: truckAccent }" />
        </div>
        <div class="eta-row numeric">
          <span>预计剩余时间</span>
          <strong>{{ etaText }}</strong>
        </div>
      </div>

      <section class="route-section">
        <div class="section-title">
          <Route class="icon-xs" />
          <h3>当前激活路线</h3>
        </div>
        <div v-if="route" class="route-body">
          <div class="route-meta">
            <span>取车站：<strong>{{ route.pickupStationName || route.pickupStationCode }}</strong></span>
          </div>
          <div class="route-metrics numeric">
            <span>总里程 {{ Math.round(route.distanceM ?? 0) }} m</span>
            <span>已行驶 {{ Math.round(route.traveledM ?? 0) }} m</span>
          </div>
          <ol v-if="route.stops?.length" class="stops-list">
            <li v-for="stop in route.stops" :key="stop.stopNo" class="stop-row">
              <span class="stop-idx numeric" :style="{ background: truckAccent }">
                {{ stop.stopNo }}
              </span>
              <span class="stop-name">{{ stop.stationName || stop.stationCode }}</span>
              <span class="stop-qty numeric">卸车 {{ stop.quantity }} 辆</span>
            </li>
          </ol>
        </div>
        <p v-else class="muted-note">当前车辆无在途趟次，处于待命状态。</p>
      </section>

      <div class="drawer-foot">
        <RouterLink to="/records" class="records-link" @click="emit('close')">
          <span>查看全部调度记录</span>
          <ExternalLink class="icon-xs" />
        </RouterLink>
      </div>
    </aside>
  </Transition>
</template>

<style scoped>
.side-drawer {
  position: fixed;
  top: 76px;
  right: 16px;
  z-index: 50;
  width: min(340px, calc(100vw - 32px));
  max-height: calc(100dvh - 166px);
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
  border: 1px solid rgb(203 213 225 / 90%);
  border-radius: var(--radius-lg);
  background: rgb(255 255 255 / 96%);
  backdrop-filter: blur(14px);
  box-shadow: var(--shadow-md);
  transition: right 180ms ease;
}

.side-drawer.is-offset-right {
  right: 344px;
}

@media (max-width: 960px) {
  .side-drawer.is-offset-right {
    right: 16px;
  }
}

.drawer-slide-enter-active,
.drawer-slide-leave-active {
  transition: transform 180ms ease, opacity 160ms ease;
}

.drawer-slide-enter-from,
.drawer-slide-leave-to {
  opacity: 0;
  transform: translateX(18px);
}

.drawer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--color-divider);
}

.head-title {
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
  background: var(--color-surface);
  border: 1px solid var(--color-divider);
}

.drawer-head h2 {
  font-size: 15px;
  font-weight: 700;
}

.sub-line {
  margin-top: 2px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: #ffffff;
  color: #475569;
  cursor: pointer;
}

.status-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border: 1px solid #eef2f6;
  border-radius: 10px;
  background: var(--color-surface);
}

.status-top,
.eta-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.cargo-ratio {
  font-size: 13px;
  font-weight: 700;
}

.progress-track {
  height: 8px;
  border-radius: 9999px;
  background: #e2e8f0;
  overflow: hidden;
}

.progress-fill {
  height: 100%;
  border-radius: 9999px;
  transition: width 200ms ease;
}

.eta-row {
  font-size: 12px;
  color: var(--color-text-muted);
}

.eta-row strong {
  color: var(--color-text);
}

.route-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.section-title {
  display: flex;
  align-items: center;
  gap: 6px;
  color: #475569;
}

.section-title h3 {
  font-size: 13px;
  font-weight: 600;
}

.route-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.route-meta {
  font-size: 12.5px;
  color: #334155;
}

.route-metrics {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--color-text-muted);
}

.stops-list {
  display: flex;
  flex-direction: column;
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
  font-size: 12.5px;
}

.stop-idx {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 9999px;
  color: #ffffff;
  font-size: 10.5px;
  font-weight: 700;
  flex-shrink: 0;
}

.stop-name {
  flex: 1;
  font-weight: 500;
}

.stop-qty {
  font-size: 12px;
  color: #475569;
}

.muted-note {
  padding: 10px;
  border-radius: 8px;
  background: var(--color-surface);
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.drawer-foot {
  padding-top: 10px;
  border-top: 1px solid var(--color-divider);
}

.records-link {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 36px;
  padding: 0 12px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: #ffffff;
  font-size: 12.5px;
  font-weight: 500;
}

.records-link:hover {
  background: var(--color-surface);
}

.icon-sm {
  width: 16px;
  height: 16px;
}

.icon-xs {
  width: 14px;
  height: 14px;
}
</style>
