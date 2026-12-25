<script setup lang="ts">
/**
 * 历史轮次回放控制条（T-32，对齐 DESIGN.md 第 4、5 节）。
 * - 通过 listSimulationRounds() 展示当前活动轮次与历史归档轮次；
 * - 进入历史回放时明确标识“历史回放（只读）”、回放轮次、回放方案号与当前步进时刻；
 * - 提供播放、暂停、上一步、下一步与退出回放；退出时通知父页面刷新活动轮次并丢弃旧轮次响应。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { createLatestGuard } from "../api/client";
import { listSimulationRounds } from "../api/simulation";
import type { EntityId, SimulationRoundItem } from "../api/types";

const props = withDefaults(
  defineProps<{
    replayRoundId?: EntityId | null;
    replayPlanId?: EntityId | null;
    replaySimAt?: string | null;
    minSimAt?: string | null;
    maxSimAt?: string | null;
    stepSeconds?: number;
  }>(),
  {
    replayRoundId: null,
    replayPlanId: null,
    replaySimAt: null,
    minSimAt: null,
    maxSimAt: null,
    stepSeconds: 60,
  },
);

const emit = defineEmits<{
  "select-round": [roundId: EntityId];
  "step-change": [simAt: string];
  "exit-replay": [];
}>();

const ROUND_PAGE_SIZE = 100;
const PLAY_INTERVAL_MS = 800;
const CAMPUS_TIMEZONE = "Asia/Shanghai";

const rounds = ref<SimulationRoundItem[]>([]);
const roundsLoading = ref(false);
const roundsError = ref<string | null>(null);
const playing = ref(false);
const guard = createLatestGuard();
let playTimer: ReturnType<typeof setInterval> | null = null;

const replayMode = computed(
  () => props.replayRoundId !== null && props.replayRoundId !== undefined,
);

const replayRound = computed(
  () =>
    rounds.value.find((round) => round.roundId === props.replayRoundId) ?? null,
);

const activeRound = computed(
  () => rounds.value.find((round) => round.active) ?? null,
);

const selectedRoundValue = computed(
  () => props.replayRoundId ?? activeRound.value?.roundId ?? "",
);

const effectiveMin = computed(
  () => props.minSimAt ?? replayRound.value?.startAt ?? null,
);

const effectiveMax = computed(
  () => props.maxSimAt ?? replayRound.value?.simAt ?? null,
);

const currentSimAt = computed(
  () => props.replaySimAt ?? effectiveMin.value ?? effectiveMax.value ?? null,
);

function parseTime(value: string | null | undefined): number | null {
  if (!value) {
    return null;
  }
  const ms = Date.parse(value);
  return Number.isNaN(ms) ? null : ms;
}

function formatCampusDateTime(value: string | null | undefined): string {
  const ms = parseTime(value);
  if (ms === null) {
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
  }).formatToParts(new Date(ms));
  const lookup = new Map(parts.map((part) => [part.type, part.value]));
  return `${lookup.get("year")}-${lookup.get("month")}-${lookup.get("day")} ${lookup.get("hour")}:${lookup.get("minute")}:${lookup.get("second")}`;
}

function formatIsoCampus(ms: number): string {
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: CAMPUS_TIMEZONE,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  }).formatToParts(new Date(ms));
  const lookup = new Map(parts.map((part) => [part.type, part.value]));
  return `${lookup.get("year")}-${lookup.get("month")}-${lookup.get("day")}T${lookup.get("hour")}:${lookup.get("minute")}:${lookup.get("second")}+08:00`;
}

function shiftSimTime(base: string, deltaSeconds: number): string | null {
  const baseMs = parseTime(base);
  if (baseMs === null) {
    return null;
  }
  let target = baseMs + deltaSeconds * 1000;
  const minMs = parseTime(effectiveMin.value);
  const maxMs = parseTime(effectiveMax.value);
  if (minMs !== null) {
    target = Math.max(minMs, target);
  }
  if (maxMs !== null) {
    target = Math.min(maxMs, target);
  }
  return formatIsoCampus(target);
}

const canPrev = computed(() => {
  if (!replayMode.value) {
    return false;
  }
  const current = parseTime(currentSimAt.value);
  const min = parseTime(effectiveMin.value);
  return current !== null && min !== null && current > min;
});

const canNext = computed(() => {
  if (!replayMode.value) {
    return false;
  }
  const current = parseTime(currentSimAt.value);
  const max = parseTime(effectiveMax.value);
  return current !== null && max !== null && current < max;
});

const statusHint = computed(() => {
  if (!replayMode.value) {
    return "当前为活动轮次；选择历史归档轮次进入只读回放。";
  }
  if (playing.value) {
    return `正在播放历史回放，每步 ${props.stepSeconds} 仿真秒。`;
  }
  if (canNext.value) {
    return "可播放或逐步回放历史轮次，历史回放（只读）不可执行写操作。";
  }
  if (canPrev.value) {
    return "已到达回放终点，可上一步或退出回放。";
  }
  return "已位于回放起点或终点，暂无可步进范围。";
});

const playDisabledReason = computed(() => {
  if (!replayMode.value) {
    return "当前不在历史回放模式。";
  }
  if (playing.value) {
    return "回放正在播放，请先暂停。";
  }
  if (!canNext.value) {
    return "已到达回放终点，无法继续播放。";
  }
  return "";
});

const prevDisabledReason = computed(() => {
  if (!replayMode.value) {
    return "当前不在历史回放模式。";
  }
  return canPrev.value ? "" : "已位于回放起点，无法继续上一步。";
});

const nextDisabledReason = computed(() => {
  if (!replayMode.value) {
    return "当前不在历史回放模式。";
  }
  return canNext.value ? "" : "已到达回放终点，无法继续下一步。";
});

async function loadRounds() {
  const token = guard.begin();
  roundsLoading.value = true;
  roundsError.value = null;
  try {
    const result = await guard.guard(
      token,
      listSimulationRounds({ page: 1, size: ROUND_PAGE_SIZE }),
    );
    if (result === undefined) {
      return;
    }
    rounds.value = result.items;
  } catch (error) {
    if (guard.isCurrent(token)) {
      roundsError.value =
        error instanceof Error && error.message
          ? error.message
          : "轮次列表读取失败";
    }
  } finally {
    if (guard.isCurrent(token)) {
      roundsLoading.value = false;
    }
  }
}

function pausePlayback() {
  playing.value = false;
  if (playTimer !== null) {
    clearInterval(playTimer);
    playTimer = null;
  }
}

function onRoundChange(event: Event) {
  const select = event.target as HTMLSelectElement;
  const next = select.value;
  if (!next) {
    return;
  }
  const round = rounds.value.find((item) => item.roundId === next);
  if (round?.active) {
    if (replayMode.value) {
      pausePlayback();
      emit("exit-replay");
    }
    return;
  }
  pausePlayback();
  emit("select-round", next);
}

function onPrev() {
  if (!canPrev.value) {
    return;
  }
  const base = currentSimAt.value;
  if (!base) {
    return;
  }
  const next = shiftSimTime(base, -props.stepSeconds);
  if (next) {
    emit("step-change", next);
  }
}

function onNext() {
  if (!canNext.value) {
    return;
  }
  const base = currentSimAt.value;
  if (!base) {
    return;
  }
  const next = shiftSimTime(base, props.stepSeconds);
  if (next) {
    emit("step-change", next);
  }
}

function onPlay() {
  if (!replayMode.value || playing.value || !canNext.value) {
    return;
  }
  const startBase = currentSimAt.value;
  if (!startBase) {
    return;
  }
  playing.value = true;
  let cursor = startBase;
  playTimer = setInterval(() => {
    if (!replayMode.value) {
      pausePlayback();
      return;
    }
    const next = shiftSimTime(cursor, props.stepSeconds);
    if (!next || next === cursor) {
      pausePlayback();
      return;
    }
    cursor = next;
    emit("step-change", next);
    const nextMs = parseTime(next);
    const maxMs = parseTime(effectiveMax.value);
    if (nextMs !== null && maxMs !== null && nextMs >= maxMs) {
      pausePlayback();
    }
  }, PLAY_INTERVAL_MS);
}

function onPause() {
  pausePlayback();
}

function onExit() {
  pausePlayback();
  emit("exit-replay");
}

watch(
  () => props.replayRoundId,
  () => {
    pausePlayback();
  },
);

onMounted(() => {
  void loadRounds();
});

onBeforeUnmount(() => {
  pausePlayback();
  guard.reset();
});
</script>

<template>
  <div class="replay-bar">
    <div class="round-row">
      <label class="round-field">
        <span>回放轮次</span>
        <select
          name="replayRound"
          aria-label="回放轮次"
          :value="selectedRoundValue"
          :disabled="roundsLoading && rounds.length === 0"
          @change="onRoundChange"
        >
          <option v-if="rounds.length === 0" value="">
            {{ roundsLoading ? "读取中…" : "暂无轮次" }}
          </option>
          <option
            v-for="round in rounds"
            :key="round.roundId"
            :value="round.roundId"
          >
            {{ round.roundId }}
            {{ round.active ? "（当前活动轮次）" : "（历史归档 · 只读回放）" }}
          </option>
        </select>
      </label>
      <p v-if="roundsError" class="round-error" role="alert">
        轮次列表读取失败：{{ roundsError }}
      </p>
      <p v-else class="status-hint" role="status">{{ statusHint }}</p>
    </div>

    <section
      v-if="replayMode"
      class="replay-banner"
      aria-label="历史回放状态"
      role="status"
    >
      <strong class="replay-badge">历史回放（只读）</strong>
      <span class="replay-item">
        回放轮次：<span class="numeric">{{ replayRoundId }}</span>
      </span>
      <span class="replay-item">
        回放方案号：<span class="numeric">{{
          replayPlanId ?? "未选择方案"
        }}</span>
      </span>
      <span class="replay-item">
        当前步进时刻：
        <span class="numeric">{{ formatCampusDateTime(currentSimAt) }}</span>
      </span>
      <span class="replay-readonly">
        历史归档轮次只读，禁止重试批次与撤销方案。
      </span>
    </section>

    <div
      v-if="replayMode"
      class="replay-controls"
      role="group"
      aria-label="历史回放控制"
    >
      <button
        type="button"
        class="primary"
        :disabled="playing || !canNext"
        :title="playDisabledReason || undefined"
        :aria-describedby="!playing && !canNext ? 'replay-hint' : undefined"
        @click="onPlay"
      >
        播放
      </button>
      <button
        type="button"
        class="secondary"
        :disabled="!playing"
        @click="onPause"
      >
        暂停
      </button>
      <button
        type="button"
        class="secondary"
        :disabled="!canPrev"
        :title="prevDisabledReason || undefined"
        @click="onPrev"
      >
        上一步
      </button>
      <button
        type="button"
        class="secondary"
        :disabled="!canNext"
        :title="nextDisabledReason || undefined"
        @click="onNext"
      >
        下一步
      </button>
      <button type="button" class="secondary exit-btn" @click="onExit">
        退出回放
      </button>
      <span id="replay-hint" class="hint" tabindex="0">
        {{ statusHint }}
      </span>
    </div>
  </div>
</template>

<style scoped>
.replay-bar {
  display: grid;
  gap: var(--space-3);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
}

.round-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
}

.round-field {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-muted);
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
  font-variant-numeric: tabular-nums;
}

.status-hint,
.round-error,
.hint {
  margin: 0;
  color: var(--color-text-muted);
}

.round-error {
  color: var(--color-shortage);
}

.replay-banner {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2) var(--space-4);
  padding: var(--space-3);
  border: 1px solid #bfdbfe;
  border-radius: var(--radius-control);
  background: #eff6ff;
}

.replay-badge {
  padding: 2px var(--space-2);
  border-radius: var(--radius-tag);
  background: var(--color-transit);
  color: var(--color-bg);
  font-weight: var(--font-weight-strong);
}

.replay-item {
  color: var(--color-text);
}

.replay-readonly {
  color: var(--color-text-muted);
}

.replay-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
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

button:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}

.exit-btn {
  border-color: var(--control-border-color);
}
</style>
