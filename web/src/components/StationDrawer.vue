<script setup>
/**
 * 站点详情侧边抽屉：
 * - 展示站点实时库存、目标、缺口、预留量、告警与阈值配置
 * - 支持一键快捷上报缺口（POST /api/dispatch/report）
 */
import { computed, ref, watch } from "vue";
import { AlertTriangle, MapPin, Send, X } from "lucide-vue-next";
import { reportDispatch } from "../api";

const props = defineProps({
  open: { type: Boolean, default: false },
  station: { type: Object, default: null },
  offsetRight: { type: Boolean, default: false },
});

const emit = defineEmits(["close", "reported"]);

const AREA_LABELS = {
  WEST: "西苑",
  CENTRAL: "中苑",
  EAST: "东苑",
};

const quantity = ref(10);
const urgency = ref("HIGH");
const note = ref("");
const submitting = ref(false);
const notice = ref(null);

watch(
  () => props.station?.id,
  () => {
    notice.value = null;
    note.value = "";
    const suggested = props.station?.gap > 0 ? props.station.gap : 10;
    quantity.value = suggested;
    urgency.value = props.station?.gap > 0 ? "HIGH" : "NORMAL";
  },
  { immediate: true },
);

const areaLabel = computed(
  () => AREA_LABELS[props.station?.area] ?? props.station?.area ?? "—",
);

const surplus = computed(() => {
  const st = props.station;
  if (!st) return 0;
  return Math.max(0, (st.onHand ?? 0) - (st.reservedOut ?? 0) - (st.target ?? 0));
});

const statusBadge = computed(() => {
  const st = props.station;
  if (!st) return { text: "正常", cls: "badge-info" };
  if ((st.gap ?? 0) > 0) return { text: `缺车 ${st.gap} 辆`, cls: "badge-err" };
  if (surplus.value > 0) return { text: `可调出 ${surplus.value} 辆`, cls: "badge-ok" };
  return { text: "库存正常", cls: "badge-info" };
});

async function submitReport() {
  if (!props.station || submitting.value) return;
  const qty = Number(quantity.value);
  if (!Number.isInteger(qty) || qty < 1 || qty > 100) {
    notice.value = { type: "error", text: "上报数量请填写 1~100 的整数" };
    return;
  }

  submitting.value = true;
  notice.value = null;
  try {
    await reportDispatch({
      stationId: props.station.id,
      quantity: qty,
      urgency: urgency.value,
      note: note.value.trim() || `${props.station.name} 人工上报缺口`,
    });
    notice.value = { type: "success", text: `已成功创建 ${qty} 辆补车任务` };
    note.value = "";
    emit("reported");
  } catch (err) {
    notice.value = { type: "error", text: err.message || "上报失败" };
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <Transition name="drawer-slide">
    <aside
      v-if="open && station"
      class="side-drawer"
      :class="{ 'is-offset-right': offsetRight }"
      role="dialog"
      aria-label="站点详情"
      @keydown.esc.stop.prevent="emit('close')"
    >
      <header class="drawer-head">
        <div class="head-title">
          <span class="icon-badge"><MapPin class="icon-sm" /></span>
          <div>
            <h2>{{ station.code }} {{ station.name }}</h2>
            <p class="sub-line">{{ areaLabel }} · 节点 {{ station.nodeCode }}</p>
          </div>
        </div>
        <button type="button" class="close-btn" aria-label="关闭" @click="emit('close')">
          <X class="icon-sm" />
        </button>
      </header>

      <div class="status-row">
        <span class="badge" :class="statusBadge.cls">{{ statusBadge.text }}</span>
        <span v-if="station.alertOpen" class="badge badge-warn">
          <AlertTriangle class="icon-xs" />告警中
        </span>
      </div>

      <dl class="fact-grid numeric">
        <div class="fact-item">
          <dt>现存车辆</dt>
          <dd>{{ station.onHand }} / {{ station.capacity }}</dd>
        </div>
        <div class="fact-item">
          <dt>当前目标</dt>
          <dd>{{ station.target }} 辆</dd>
        </div>
        <div class="fact-item">
          <dt>净缺口</dt>
          <dd :class="{ 'text-err': station.gap > 0 }">{{ station.gap }} 辆</dd>
        </div>
        <div class="fact-item">
          <dt>可供余量</dt>
          <dd :class="{ 'text-ok': surplus > 0 }">{{ surplus }} 辆</dd>
        </div>
        <div class="fact-item">
          <dt>预留取车</dt>
          <dd>{{ station.reservedOut ?? 0 }} 辆</dd>
        </div>
        <div class="fact-item">
          <dt>预留送车</dt>
          <dd>{{ station.reservedIn ?? 0 }} 辆</dd>
        </div>
      </dl>

      <div class="threshold-box numeric">
        <span>基础目标：{{ station.baseTarget }} 辆</span>
        <span>阈值：{{ station.urgentPct }}% / {{ station.triggerPct }}% / {{ station.clearPct }}%</span>
      </div>

      <form class="report-form" @submit.prevent="submitReport">
        <h3>快捷人工上报缺口</h3>
        <div class="form-row">
          <label class="field">
            <span>需求数量（辆）</span>
            <input
              v-model.number="quantity"
              class="input numeric"
              type="number"
              min="1"
              max="100"
              required
            />
          </label>
          <label class="field">
            <span>紧急程度</span>
            <select v-model="urgency" class="select">
              <option value="HIGH">高紧急</option>
              <option value="NORMAL">普通</option>
              <option value="LOW">低紧急</option>
            </select>
          </label>
        </div>
        <label class="field">
          <span>备注说明</span>
          <input
            v-model="note"
            class="input"
            type="text"
            maxlength="120"
            placeholder="例如：早课突发缺车"
          />
        </label>
        <button type="submit" class="btn btn-primary w-full" :disabled="submitting">
          <Send class="icon-xs" />
          <span>{{ submitting ? "提交中…" : "提交缺口任务" }}</span>
        </button>
      </form>

      <p
        v-if="notice"
        class="alert"
        :class="notice.type === 'error' ? 'alert-error' : 'alert-success'"
      >
        {{ notice.text }}
      </p>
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

.icon-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: #f1f5f9;
  color: #0f172a;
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

.close-btn:hover {
  background: var(--color-surface);
}

.status-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.fact-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin: 0;
}

.fact-item {
  padding: 8px 10px;
  border: 1px solid #eef2f6;
  border-radius: 8px;
  background: var(--color-surface);
}

.fact-item dt {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.fact-item dd {
  margin: 2px 0 0;
  font-size: 14px;
  font-weight: 700;
}

.text-err {
  color: var(--color-shortage);
}

.text-ok {
  color: var(--color-normal);
}

.threshold-box {
  display: flex;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px;
  padding: 8px 10px;
  border-radius: 8px;
  background: #f1f5f9;
  font-size: 11.5px;
  color: #475569;
}

.report-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--color-divider);
}

.report-form h3 {
  font-size: 13px;
  font-weight: 600;
}

.form-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #475569;
}

.w-full {
  width: 100%;
}

.icon-sm {
  width: 16px;
  height: 16px;
}

.icon-xs {
  width: 13px;
  height: 13px;
}
</style>
