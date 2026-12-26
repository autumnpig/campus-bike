<script setup lang="ts">
/**
 * 三组同条件对照实验面板：
 * 一键调用 POST /api/v1/experiments/compare，并列对比
 * 无调度 / 固定搬运（单独标注） / 自动调度 三组结果。
 * 醒目展示同条件参数与算法局限说明（不宣称贪心全局最优）。
 */
import { ref, watch } from "vue";
import { ApiError } from "@/api/client";
import { runComparisonExperiment } from "@/api/reporting";
import { formatCampusClock } from "@/stores/dashboardHudState";
import type {
  ExperimentCompareResult,
  ExperimentScenarioSummary,
} from "@/api/types";

const seed = ref(20261219);
const windowStart = ref("07:30");
const windowEnd = ref("08:30");
const loading = ref(false);
const error = ref("");
const result = ref<ExperimentCompareResult | null>(null);

watch([seed, windowStart, windowEnd], () => {
  result.value = null;
  error.value = "";
});

const GROUP_TAG_MAP: Record<ExperimentScenarioSummary["key"], string> = {
  NO_DISPATCH: "基准组",
  FIXED_REBALANCE: "固定搬运（规则对照）",
  AUTO_DISPATCH: "实验组（贪心多趟）",
};

async function onRunExperiment() {
  if (loading.value) {
    return;
  }
  if (!Number.isSafeInteger(seed.value) || seed.value <= 0) {
    error.value = "请输入正整数作为随机种子";
    return;
  }
  const start = Date.parse(`2000-01-01T${windowStart.value}Z`);
  const end = Date.parse(`2000-01-01T${windowEnd.value}Z`);
  if (!Number.isFinite(start) || !Number.isFinite(end)) {
    error.value = "请填写完整的起始时刻和结束时刻";
    return;
  }
  if (end <= start || end - start > 8 * 3600000) {
    error.value = "结束时刻须晚于当天的起始时刻，实验时长不能超过 8 小时";
    return;
  }
  result.value = null;
  loading.value = true;
  error.value = "";
  try {
    result.value = await runComparisonExperiment({
      seed: seed.value,
      windowStart: windowStart.value,
      windowEnd: windowEnd.value,
    });
  } catch (cause) {
    if (
      cause instanceof ApiError &&
      (cause.status === 404 || cause.status === 405 || cause.status === 501)
    ) {
      error.value =
        "对照实验接口暂不可用，请确认后端已升级到包含 /experiments/compare 的版本。";
    } else if (cause instanceof ApiError) {
      error.value = cause.message || "对照实验执行失败";
    } else {
      error.value = "对照实验执行失败，请稍后重试。";
    }
  } finally {
    loading.value = false;
  }
}
</script>

<template>
  <section
    class="compare-panel"
    aria-label="同条件对照实验"
    data-testid="comparison-experiment-panel"
  >
    <header class="compare-head">
      <div>
        <h3>同条件对照实验</h3>
        <p class="compare-sub">
          相同随机种子、相同仿真时段与初始库存下，并列对比三组调度策略
        </p>
      </div>
      <div class="compare-controls">
        <label>
          随机种子
          <input
            v-model.number="seed"
            :disabled="loading"
            type="number"
            class="numeric"
            aria-label="实验随机种子"
          />
        </label>
        <label>
          起始时刻
          <input
            v-model="windowStart"
            :disabled="loading"
            type="time"
            class="numeric start-input"
            aria-label="实验起始时刻"
          />
        </label>
        <label>
          结束时刻
          <input
            v-model="windowEnd"
            :disabled="loading"
            type="time"
            class="numeric duration-input"
            aria-label="实验结束时刻"
          />
        </label>
        <button
          type="button"
          class="run-btn"
          :disabled="loading"
          data-testid="run-comparison-btn"
          @click="onRunExperiment"
        >
          {{ loading ? "实验中…" : "运行三组对照实验" }}
        </button>
      </div>
    </header>

    <p class="limit-banner" role="note" data-testid="algorithm-limitation-note">
      <strong>算法局限说明：</strong>自动调度采用
      <strong>Dijkstra 最短路径 + 多趟贪心分配</strong
      >，仅在当前周期约束下求可行优解，
      <strong>不宣称全局最优</strong>；固定搬运组作为规则对照单独标注。
    </p>

    <p v-if="error" class="compare-error" role="alert">{{ error }}</p>

    <div v-if="result" class="compare-result">
      <div class="params-strip numeric" data-testid="comparison-params">
        <span>种子 {{ result.conditions.seed }}</span>
        <span>
          窗口 {{ result.conditions.windowMinutes }} 分（{{
            formatCampusClock(result.conditions.windowStart).slice(0, 5)
          }}–{{ formatCampusClock(result.conditions.windowEnd).slice(0, 5) }}）
        </span>
        <span>场景 {{ result.conditions.scenarioVersion }}</span>
        <span>单车总量 {{ result.conditions.initialBikesTotal }} 辆</span>
        <span>站点数 {{ result.conditions.stationCount }}</span>
        <span>
          调度车 {{ result.conditions.truckCount }} 辆（总载重
          {{ result.conditions.truckCapacityTotal }} 辆）
        </span>
      </div>

      <div class="groups-grid">
        <article
          v-for="group in result.scenarios"
          :key="group.key"
          class="group-card"
          :class="`group-card--${group.key.toLowerCase()}`"
          :data-group="group.key"
        >
          <div class="group-head">
            <h4>{{ group.label }}</h4>
            <span class="group-tag">{{ GROUP_TAG_MAP[group.key] }}</span>
          </div>
          <dl class="group-metrics numeric">
            <div>
              <dt>借车失败次数</dt>
              <dd>{{ group.borrowFailures }} 次</dd>
            </div>
            <div>
              <dt>还车失败次数</dt>
              <dd>{{ group.returnFailures }} 次</dd>
            </div>
            <div>
              <dt>各站累计缺车</dt>
              <dd>{{ group.shortageMinutes }} 站·分钟</dd>
            </div>
            <div>
              <dt>搬运数量</dt>
              <dd>{{ group.relocatedBikes }} 辆</dd>
            </div>
            <div>
              <dt>运输里程</dt>
              <dd>{{ group.truckDistanceMeters }} m</dd>
            </div>
          </dl>
          <p v-if="group.algorithmNote" class="group-note">
            {{ group.algorithmNote }}
          </p>
        </article>
      </div>

      <p
        v-if="
          result.unimprovedStations.length > 0 ||
          result.capacityLimitedStations.length > 0
        "
        class="result-note"
      >
        <span v-if="result.unimprovedStations.length > 0">
          基线有问题但仍未改善的站点：{{
            result.unimprovedStations.join("、")
          }}；
        </span>
        <span v-if="result.capacityLimitedStations.length > 0">
          自动调度期间曾低于目标或发生借还失败的站点：{{
            result.capacityLimitedStations.join("、")
          }}
        </span>
      </p>

      <p class="result-note">
        每个站点的库存低于基础目标 1 分钟，累计计入 1 站·分钟。步行不计入实验。
      </p>
      <details v-if="result.limitationsNote" class="result-note">
        <summary>查看完整实验说明</summary>
        {{ result.limitationsNote }}
      </details>
    </div>

    <p v-else-if="!loading && !error" class="compare-empty">
      点击「运行三组对照实验」即可在同一条件下并列生成无调度、固定搬运与自动调度三组指标。
    </p>
  </section>
</template>

<style scoped>
.compare-panel {
  display: grid;
  gap: 12px;
  padding: 16px;
  border: 1px solid var(--color-divider, #e2e8f0);
  border-radius: 12px;
  background: var(--color-bg, #ffffff);
}

.compare-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 10px;
}

.compare-head h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: #0f172a;
}

.compare-sub {
  margin: 2px 0 0;
  font-size: 12px;
  color: #64748b;
}

.compare-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 8px;
}

.compare-controls label {
  display: grid;
  gap: 2px;
  font-size: 11px;
  color: #64748b;
}

.compare-controls input {
  height: 32px;
  padding: 0 8px;
  border: 1px solid #cbd5e1;
  border-radius: 8px;
  font-size: 12px;
  color: #0f172a;
  width: 110px;
}

.compare-controls .start-input,
.compare-controls .duration-input {
  width: 122px;
}

.run-btn {
  height: 32px;
  padding: 0 14px;
  border: 1px solid #0f172a;
  border-radius: 8px;
  background: #0f172a;
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.run-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.limit-banner {
  margin: 0;
  padding: 8px 12px;
  border: 1px solid #fde68a;
  border-radius: 8px;
  background: #fffbeb;
  color: #92400e;
  font-size: 12px;
  line-height: 1.5;
}

.compare-error {
  margin: 0;
  padding: 8px 12px;
  border: 1px solid #fecaca;
  border-radius: 8px;
  background: #fef2f2;
  color: #b91c1c;
  font-size: 12px;
}

.params-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  padding: 8px 12px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  font-size: 12px;
  color: #334155;
}

.groups-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-top: 10px;
}

.group-card {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #ffffff;
}

.group-card--fixed_rebalance {
  border-style: dashed;
  border-color: #f59e0b;
  background: #fffdf5;
}

.group-card--auto_dispatch {
  border-color: #10b981;
  background: #f0fdf4;
}

.group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.group-head h4 {
  margin: 0;
  font-size: 13.5px;
  font-weight: 700;
  color: #0f172a;
}

.group-tag {
  padding: 1px 6px;
  border-radius: 9999px;
  background: #f1f5f9;
  color: #475569;
  font-size: 10px;
  font-weight: 600;
  white-space: nowrap;
}

.group-metrics {
  display: grid;
  gap: 6px;
  margin: 0;
  font-size: 12px;
}

.group-metrics div {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-bottom: 4px;
  border-bottom: 1px dashed #e2e8f0;
}

.group-metrics dt {
  color: #64748b;
}

.group-metrics dd {
  margin: 0;
  font-weight: 700;
  color: #0f172a;
}

.group-note,
.result-note,
.compare-empty {
  margin: 0;
  font-size: 12px;
  color: #64748b;
}

@media (max-width: 900px) {
  .groups-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
