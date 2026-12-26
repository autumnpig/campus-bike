<script setup>
/**
 * 单站借还趋势曲线（本地离线 ECharts SVG 渲染，展示借出 out 与归还 in）
 */
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import * as echarts from "echarts/core";
import { LineChart } from "echarts/charts";
import {
  GridComponent,
  LegendComponent,
  TooltipComponent,
} from "echarts/components";
import { SVGRenderer } from "echarts/renderers";

echarts.use([
  LineChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  SVGRenderer,
]);

const props = defineProps({
  stationName: { type: String, default: "" },
  points: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  error: { type: String, default: "" },
});

const sortedPoints = computed(() => {
  const toTime = (pt) => {
    const t = Date.parse(pt.simAt);
    return Number.isNaN(t) ? Number.MAX_SAFE_INTEGER : t;
  };
  return [...props.points].sort((a, b) => toTime(a) - toTime(b));
});

const totalOut = computed(() =>
  sortedPoints.value.reduce((sum, pt) => sum + (pt.out ?? 0), 0),
);
const totalIn = computed(() =>
  sortedPoints.value.reduce((sum, pt) => sum + (pt.in ?? 0), 0),
);

const MINUTE_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  timeZone: "Asia/Shanghai",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});

function formatMinute(simAt) {
  const d = new Date(simAt);
  if (Number.isNaN(d.getTime())) return simAt;
  return MINUTE_FORMATTER.format(d);
}

function buildOption(points) {
  return {
    animation: false,
    grid: { top: 34, right: 16, bottom: 28, left: 38 },
    tooltip: { trigger: "axis" },
    legend: { top: 0, right: 0, data: ["借出", "归还"] },
    xAxis: {
      type: "category",
      boundaryGap: false,
      data: points.map((p) => formatMinute(p.simAt)),
      axisLabel: { color: "#64748b", fontSize: 11 },
    },
    yAxis: {
      type: "value",
      minInterval: 1,
      axisLabel: { color: "#64748b", fontSize: 11 },
      splitLine: { lineStyle: { color: "#e2e8f0" } },
    },
    series: [
      {
        name: "借出",
        type: "line",
        smooth: true,
        showSymbol: points.length <= 16,
        data: points.map((p) => p.out ?? 0),
        lineStyle: { width: 2.2, color: "#dc2626" },
        itemStyle: { color: "#dc2626" },
        areaStyle: { color: "rgba(220, 38, 38, 0.08)" },
      },
      {
        name: "归还",
        type: "line",
        smooth: true,
        showSymbol: points.length <= 16,
        data: points.map((p) => p.in ?? 0),
        lineStyle: { width: 2.2, color: "#2563eb" },
        itemStyle: { color: "#2563eb" },
        areaStyle: { color: "rgba(37, 99, 235, 0.08)" },
      },
    ],
  };
}

const host = ref(null);
let chart = null;
let resizeObserver = null;

function disposeChart() {
  resizeObserver?.disconnect();
  resizeObserver = null;
  chart?.dispose();
  chart = null;
}

function syncChart() {
  const el = host.value;
  if (!el || props.loading || props.error || sortedPoints.value.length === 0) {
    disposeChart();
    return;
  }
  if (el.clientWidth <= 0 || el.clientHeight <= 0) return;

  if (!chart) {
    chart = echarts.init(el, undefined, { renderer: "svg" });
    if (typeof ResizeObserver !== "undefined") {
      resizeObserver = new ResizeObserver(() => chart?.resize());
      resizeObserver.observe(el);
    }
  }
  chart.setOption(buildOption(sortedPoints.value), true);
}

watch(
  () => [sortedPoints.value, props.loading, props.error],
  () => {
    void nextTick(syncChart);
  },
  { immediate: true, flush: "post" },
);

onBeforeUnmount(disposeChart);
</script>

<template>
  <section class="rides-chart-box">
    <div class="chart-head">
      <h3>
        {{ stationName ? `${stationName} · 当天借还趋势` : "当天借还趋势" }}
      </h3>
      <span v-if="!loading && !error && sortedPoints.length > 0" class="chart-summary numeric">
        累计借出 <strong class="out-num">{{ totalOut }}</strong> 次 · 归还
        <strong class="in-num">{{ totalIn }}</strong> 次
      </span>
    </div>

    <p v-if="loading" class="chart-state">曲线加载中…</p>
    <p v-else-if="error" class="chart-state is-error">{{ error }}</p>
    <p v-else-if="sortedPoints.length === 0" class="chart-state">
      当前暂无模拟借还记录，启动仿真后将自动累计。
    </p>
    <div v-else ref="host" class="chart-host" />
  </section>
</template>

<style scoped>
.rides-chart-box {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-md);
  background: var(--color-surface);
}

.chart-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.chart-head h3 {
  font-size: 14px;
  font-weight: 600;
}

.chart-summary {
  font-size: 12px;
  color: var(--color-text-muted);
}

.out-num {
  color: var(--color-shortage);
}

.in-num {
  color: var(--color-transit);
}

.chart-state {
  padding: 24px 0;
  text-align: center;
  font-size: 13px;
  color: var(--color-text-muted);
}

.chart-state.is-error {
  color: var(--color-shortage);
}

.chart-host {
  width: 100%;
  height: 230px;
}
</style>
