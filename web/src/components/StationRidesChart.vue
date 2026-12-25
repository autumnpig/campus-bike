<script setup lang="ts">
/**
 * 单站当天模拟借还曲线（仅统计 RIDE：out 借出 / in 归还）。
 * - ECharts 按需从本地依赖导入，随 Vite 构建离线打入产物，无 CDN。
 * - 坐标点按仿真分钟升序；数字使用等宽样式。
 * - jsdom 等无真实布局/画布环境只渲染数据表，不初始化图表，避免抛异常。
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
import type { EChartsCoreOption, EChartsType } from "echarts/core";
import type { StationRidePoint } from "../api/types";

echarts.use([
  LineChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  SVGRenderer,
]);

const props = withDefaults(
  defineProps<{
    points: StationRidePoint[];
    loading?: boolean;
    error?: string | null;
  }>(),
  { loading: false, error: null },
);

/** 按仿真分钟升序，非法时刻排到末尾但保持稳定。 */
const sortedPoints = computed(() => {
  const toTime = (point: StationRidePoint) => {
    const time = Date.parse(point.simAt);
    return Number.isNaN(time) ? Number.MAX_SAFE_INTEGER : time;
  };
  return [...props.points].sort((left, right) => toTime(left) - toTime(right));
});

const totalOut = computed(() =>
  sortedPoints.value.reduce((sum, point) => sum + point.out, 0),
);
const totalIn = computed(() =>
  sortedPoints.value.reduce((sum, point) => sum + point.in, 0),
);

const CAMPUS_MINUTE_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  timeZone: "Asia/Shanghai",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});

/** 按校园时区 Asia/Shanghai 把 ISO 仿真时刻格式化为 HH:mm，保留等宽数字。 */
function formatRideMinute(simAt: string): string {
  const date = new Date(simAt);
  if (Number.isNaN(date.getTime())) {
    return simAt;
  }
  return CAMPUS_MINUTE_FORMATTER.format(date);
}

function buildOption(points: StationRidePoint[]): EChartsCoreOption {
  const categories = points.map((point) => formatRideMinute(point.simAt));
  return {
    animation: false,
    grid: { top: 36, right: 16, bottom: 28, left: 40 },
    tooltip: {
      trigger: "axis",
      textStyle: { fontVariantNumeric: "tabular-nums" },
    },
    legend: { top: 0, right: 0, data: ["借出", "归还"] },
    xAxis: {
      type: "category",
      boundaryGap: false,
      data: categories,
      axisLabel: { color: "#525252" },
    },
    yAxis: {
      type: "value",
      minInterval: 1,
      axisLabel: { color: "#525252" },
    },
    series: [
      {
        name: "借出",
        type: "line",
        showSymbol: false,
        data: points.map((point) => point.out),
        lineStyle: { width: 2, color: "#b42318" },
        itemStyle: { color: "#b42318" },
      },
      {
        name: "归还",
        type: "line",
        showSymbol: false,
        data: points.map((point) => point.in),
        lineStyle: { width: 2, color: "#1d4ed8" },
        itemStyle: { color: "#1d4ed8" },
      },
    ],
  };
}

const host = ref<HTMLDivElement | null>(null);
let chart: EChartsType | null = null;
let resizeObserver: ResizeObserver | null = null;

function canRenderChart(element: HTMLElement): boolean {
  // jsdom 没有真实布局，clientWidth/clientHeight 恒为 0；
  // 部分无画布实现也没有 ResizeObserver，此时只用数据表降级展示。
  return (
    typeof window !== "undefined" &&
    typeof ResizeObserver !== "undefined" &&
    element.clientWidth > 0 &&
    element.clientHeight > 0
  );
}

function disposeChart() {
  resizeObserver?.disconnect();
  resizeObserver = null;
  chart?.dispose();
  chart = null;
}

function syncChart() {
  const element = host.value;
  if (
    !element ||
    props.loading ||
    props.error ||
    sortedPoints.value.length === 0
  ) {
    disposeChart();
    return;
  }
  if (!canRenderChart(element)) {
    disposeChart();
    return;
  }
  try {
    if (!chart) {
      chart = echarts.init(element, undefined, { renderer: "svg" });
      resizeObserver = new ResizeObserver(() => chart?.resize());
      resizeObserver.observe(element);
    }
    chart.setOption(buildOption(sortedPoints.value), true);
  } catch {
    // 环境不支持渲染时保持数据表可用，不向页面抛错。
    disposeChart();
  }
}

watch(
  () => [sortedPoints.value, props.loading, props.error] as const,
  () => {
    void nextTick(syncChart);
  },
  { immediate: true, flush: "post" },
);

onBeforeUnmount(disposeChart);
</script>

<template>
  <section class="rides-chart" aria-label="当天模拟借还曲线">
    <header class="header">
      <h3>当天模拟借还曲线</h3>
      <p v-if="!loading && !error && sortedPoints.length > 0" class="summary">
        借出 <span class="numeric">{{ totalOut }}</span> 次 · 归还
        <span class="numeric">{{ totalIn }}</span> 次
      </p>
    </header>

    <p v-if="loading" class="state" role="status">读取中…</p>
    <p v-else-if="error" class="state error" role="alert">{{ error }}</p>
    <p v-else-if="sortedPoints.length === 0" class="state">
      当天暂无模拟借还记录。
    </p>

    <template v-else>
      <div ref="host" class="chart-host" data-testid="rides-chart-host" />
      <table class="data-table">
        <caption>
          当天模拟借还数据
        </caption>
        <thead>
          <tr>
            <th scope="col">仿真时刻</th>
            <th scope="col">借出（次）</th>
            <th scope="col">归还（次）</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="point in sortedPoints" :key="point.simAt">
            <td class="numeric">{{ formatRideMinute(point.simAt) }}</td>
            <td class="numeric">{{ point.out }}</td>
            <td class="numeric">{{ point.in }}</td>
          </tr>
        </tbody>
      </table>
    </template>
  </section>
</template>

<style scoped>
.rides-chart {
  display: grid;
  gap: var(--space-2);
  padding: 12px;
  border: 1px solid #eaeaea;
  border-radius: var(--radius-control);
  background: #fafafa;
}

.header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
}

h3 {
  margin: 0;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
  font-weight: var(--font-weight-strong);
}

.summary,
.state {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.state.error {
  color: var(--color-shortage);
}

.summary span {
  color: var(--color-text);
}

.chart-host {
  width: 100%;
  height: 220px;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.data-table caption {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
  border: 0;
}

.data-table th,
.data-table td {
  padding: var(--space-2) var(--space-1);
  border-bottom: 1px solid var(--color-divider);
  text-align: right;
}

.data-table th:first-child,
.data-table td:first-child {
  text-align: left;
}

.data-table th {
  color: var(--color-text-muted);
  font-weight: var(--font-weight-regular);
}
</style>
