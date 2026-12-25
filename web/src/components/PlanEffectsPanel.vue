<script setup lang="ts">
/**
 * 方案四项效果归因对比面板（T-32，对齐 DESIGN.md 第 5 节与 MET-01）。
 * - 并列展示需求生成基线时刻与结算终态时刻（Asia/Shanghai、等宽数字）；
 * - 展示基线 / 终态 / 仅本方案归因的缺车站数与总缺口、完成率与已行驶去重总里程；
 * - 逐站明细表分开列示本方案装卸贡献、其他方案净变化与自然骑行净变化。
 * 仅展示后端归因字段，不在前端重算或改动任何库存。
 */
import { computed } from "vue";
import type { PlanEffects } from "../api/types";

const props = withDefaults(
  defineProps<{
    effects: PlanEffects | null;
    loading?: boolean;
    error?: string | null;
  }>(),
  {
    loading: false,
    error: null,
  },
);

const CAMPUS_TIMEZONE = "Asia/Shanghai";

function formatCampusDateTime(value: string | null | undefined): string {
  if (!value) {
    return "—";
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return "—";
  }
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: CAMPUS_TIMEZONE,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).formatToParts(date);
  const lookup = new Map(parts.map((part) => [part.type, part.value]));
  return `${lookup.get("year")}-${lookup.get("month")}-${lookup.get("day")} ${lookup.get("hour")}:${lookup.get("minute")}:${lookup.get("second")}`;
}

const completionRateText = computed(() => {
  const rate = props.effects?.completionRate;
  if (rate === undefined || rate === null || !Number.isFinite(rate)) {
    return "—";
  }
  return `${(rate * 100).toFixed(1)}%`;
});

const stations = computed(() => props.effects?.stations ?? []);

const traveledText = computed(() =>
  props.effects ? `${props.effects.traveledM} m` : "—",
);
</script>

<template>
  <section class="effects-panel" aria-label="方案效果归因对比">
    <header class="panel-head">
      <h3>效果归因对比</h3>
      <p v-if="effects" class="meta">
        方案号：<span class="numeric">{{ effects.planId }}</span>
      </p>
    </header>

    <p v-if="loading" class="state" role="status">读取中…</p>
    <div v-else-if="error" class="error-banner" role="alert">
      {{ error }}
    </div>
    <p v-else-if="!effects" class="state">
      暂无效果归因数据（仅已结算方案可查看）。
    </p>

    <div v-else class="effects-body">
      <dl class="times" aria-label="归因基线时刻与结算终态时刻">
        <div>
          <dt>需求生成基线时刻（Asia/Shanghai）</dt>
          <dd class="numeric">
            {{ formatCampusDateTime(effects.baselineAt) }}
          </dd>
        </div>
        <div>
          <dt>结算终态时刻（Asia/Shanghai）</dt>
          <dd class="numeric">{{ formatCampusDateTime(effects.finalAt) }}</dd>
        </div>
      </dl>

      <dl class="metrics" aria-label="四项效果指标">
        <div class="metric" data-metric="shortage-stations">
          <dt>缺车站数（座）</dt>
          <dd class="metric-values">
            <span class="metric-value">
              <span class="value-label">基线</span>
              <strong class="numeric">{{
                effects.baselineShortageStations
              }}</strong>
            </span>
            <span class="metric-value">
              <span class="value-label">终态</span>
              <strong class="numeric">{{
                effects.finalShortageStations
              }}</strong>
            </span>
            <span class="metric-value">
              <span class="value-label">仅本方案归因</span>
              <strong class="numeric">{{
                effects.attributableShortageStations
              }}</strong>
            </span>
          </dd>
        </div>
        <div class="metric" data-metric="total-gap">
          <dt>总缺口（辆）</dt>
          <dd class="metric-values">
            <span class="metric-value">
              <span class="value-label">基线</span>
              <strong class="numeric">{{ effects.baselineTotalGap }}</strong>
            </span>
            <span class="metric-value">
              <span class="value-label">终态</span>
              <strong class="numeric">{{ effects.finalTotalGap }}</strong>
            </span>
            <span class="metric-value">
              <span class="value-label">仅本方案归因</span>
              <strong class="numeric">{{
                effects.attributableTotalGap
              }}</strong>
            </span>
          </dd>
        </div>
        <div class="metric" data-metric="completion-rate">
          <dt>方案完成率</dt>
          <dd>
            <strong class="numeric metric-single">{{
              completionRateText
            }}</strong>
          </dd>
        </div>
        <div class="metric" data-metric="traveled-m">
          <dt>已行驶去重总里程（米）</dt>
          <dd>
            <strong class="numeric metric-single">{{ traveledText }}</strong>
          </dd>
        </div>
      </dl>

      <div class="table-wrap">
        <table class="station-effects-table">
          <caption>
            逐站基线、贡献拆分与终态明细
          </caption>
          <thead>
            <tr>
              <th scope="col">站点</th>
              <th scope="col" class="number-col">基线现存（辆）</th>
              <th scope="col" class="number-col">目标（辆）</th>
              <th scope="col" class="number-col">基线缺口（辆）</th>
              <th scope="col" class="number-col">本方案装车贡献（辆）</th>
              <th scope="col" class="number-col">本方案卸车贡献（辆）</th>
              <th scope="col" class="number-col">本方案净变化（辆）</th>
              <th scope="col" class="number-col">其他方案净变化（辆）</th>
              <th scope="col" class="number-col">自然骑行净变化（辆）</th>
              <th scope="col" class="number-col">终态现存（辆）</th>
              <th scope="col" class="number-col">终态缺口（辆）</th>
              <th scope="col" class="number-col">仅本方案归因终态现存（辆）</th>
              <th scope="col" class="number-col">仅本方案归因终态缺口（辆）</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="station in stations"
              :key="station.stationId"
              :data-station-id="station.stationId"
            >
              <td>
                <span class="station-name">{{ station.stationName }}</span>
                <span class="station-id numeric">{{ station.stationId }}</span>
              </td>
              <td class="numeric number-col">{{ station.baselineOnHand }}</td>
              <td class="numeric number-col">{{ station.target }}</td>
              <td class="numeric number-col">{{ station.baselineGap }}</td>
              <td class="numeric number-col">{{ station.planLoadDelta }}</td>
              <td class="numeric number-col">{{ station.planUnloadDelta }}</td>
              <td class="numeric number-col">{{ station.planNetDelta }}</td>
              <td class="numeric number-col">
                {{ station.otherPlansNetDelta }}
              </td>
              <td class="numeric number-col">{{ station.rideNetDelta }}</td>
              <td class="numeric number-col">{{ station.finalOnHand }}</td>
              <td class="numeric number-col">{{ station.finalGap }}</td>
              <td class="numeric number-col">
                {{ station.attributableFinalOnHand }}
              </td>
              <td class="numeric number-col">
                {{ station.attributableFinalGap }}
              </td>
            </tr>
            <tr v-if="stations.length === 0">
              <td colspan="13" class="state">暂无逐站效果明细。</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </section>
</template>

<style scoped>
.effects-panel {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: var(--color-bg);
}

.panel-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-2);
}

h3 {
  margin: 0;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
  font-weight: var(--font-weight-strong);
}

.meta {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.state {
  margin: 0;
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.error-banner {
  padding: var(--space-3);
  border: 1px solid var(--color-shortage);
  border-radius: var(--radius-control);
  color: var(--color-shortage);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.effects-body {
  display: grid;
  gap: var(--space-4);
}

.times {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: var(--space-3);
  margin: 0;
  padding: var(--space-3);
  border-radius: var(--radius-control);
  background: var(--color-surface);
}

.times dt {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.times dd {
  margin: var(--space-1) 0 0;
  font-weight: var(--font-weight-strong);
}

.metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: var(--space-3);
  margin: 0;
}

.metric {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
  background: #fafafa;
}

.metric dt {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.metric dd {
  margin: 0;
}

.metric-values {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-3);
}

.metric-value {
  display: grid;
  gap: 2px;
}

.value-label {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.metric-value strong {
  font-size: var(--font-size-section-title);
  line-height: var(--line-height-section-title);
  font-weight: var(--font-weight-strong);
}

.metric-single {
  font-size: var(--font-size-metric);
  line-height: var(--line-height-metric);
  font-weight: var(--font-weight-strong);
}

.table-wrap {
  overflow-x: auto;
}

.station-effects-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--font-size-body);
  line-height: var(--line-height-body);
}

.station-effects-table caption {
  padding-bottom: var(--space-2);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  text-align: left;
}

.station-effects-table th,
.station-effects-table td {
  height: var(--table-row-height);
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-divider);
  text-align: left;
  white-space: nowrap;
}

.station-effects-table th {
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  font-weight: 500;
  background: #fafafa;
}

.station-effects-table .number-col {
  text-align: right;
}

.station-name {
  font-weight: var(--font-weight-strong);
}

.station-id {
  margin-left: var(--space-2);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
}
</style>
