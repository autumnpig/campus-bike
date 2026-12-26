<script setup>
/**
 * 作息事件新增 / 编辑弹窗（严格对齐契约 EventItem 字段）
 * - 支持编辑事件名称、类型、时刻、提前分钟、适用星期、启停状态与多站点目标
 */
import { computed, reactive, ref, watch } from "vue";
import { Plus, Trash2, X } from "lucide-vue-next";
import { createEvent, updateEvent } from "../api";

const props = defineProps({
  open: { type: Boolean, default: false },
  event: { type: Object, default: null },
  stations: { type: Array, default: () => [] },
});

const emit = defineEmits(["close", "saved"]);

const EVENT_KINDS = [
  { value: "CLASS_START", label: "上课" },
  { value: "CLASS_END", label: "下课" },
  { value: "MEAL", label: "饭点" },
  { value: "LIBRARY_OPEN", label: "开馆" },
  { value: "LIBRARY_CLOSE", label: "闭馆" },
];

const WEEKDAYS = [
  { value: 1, label: "周一" },
  { value: 2, label: "周二" },
  { value: 3, label: "周三" },
  { value: 4, label: "周四" },
  { value: 5, label: "周五" },
  { value: 6, label: "周六" },
  { value: 7, label: "周日" },
];

const form = reactive({
  name: "",
  kind: "CLASS_START",
  localTime: "08:00:00",
  leadMinutes: 30,
  weekdays: [1, 2, 3, 4, 5],
  enabled: true,
  targets: [],
});

const submitting = ref(false);
const errorMsg = ref("");

const isEditing = computed(() => Boolean(props.event?.id));

function makeDefaultTarget() {
  const first = props.stations[0];
  return {
    stationCode: first?.code || "S01",
    stationName: first?.name || "",
    targetMode: "ABSOLUTE",
    targetValue: 35,
    direction: "DEMAND",
    rationale: "高峰备车",
  };
}

function initForm() {
  errorMsg.value = "";
  if (props.event) {
    form.name = props.event.name || "";
    form.kind = props.event.kind || "CLASS_START";
    form.localTime = props.event.localTime || "08:00:00";
    form.leadMinutes = props.event.leadMinutes ?? 30;
    form.weekdays = Array.isArray(props.event.weekdays)
      ? [...props.event.weekdays]
      : [1, 2, 3, 4, 5];
    form.enabled = props.event.enabled !== false;
    form.targets =
      Array.isArray(props.event.targets) && props.event.targets.length > 0
        ? props.event.targets.map((t) => ({
            stationCode: t.stationCode || "",
            stationName: t.stationName || "",
            targetMode: t.targetMode || "ABSOLUTE",
            targetValue: t.targetValue ?? 30,
            direction: t.direction || "DEMAND",
            rationale: t.rationale || "",
          }))
        : [makeDefaultTarget()];
  } else {
    form.name = "";
    form.kind = "CLASS_START";
    form.localTime = "08:00:00";
    form.leadMinutes = 30;
    form.weekdays = [1, 2, 3, 4, 5];
    form.enabled = true;
    form.targets = [makeDefaultTarget()];
  }
}

watch(
  () => [props.open, props.event],
  ([open]) => {
    if (open) initForm();
  },
  { immediate: true },
);

function toggleWeekday(day) {
  if (form.weekdays.includes(day)) {
    form.weekdays = form.weekdays.filter((d) => d !== day);
  } else {
    form.weekdays = [...form.weekdays, day].sort((a, b) => a - b);
  }
}

function addTarget() {
  form.targets.push(makeDefaultTarget());
}

function removeTarget(index) {
  if (form.targets.length <= 1) return;
  form.targets.splice(index, 1);
}

function onStationChange(target) {
  const found = props.stations.find((s) => s.code === target.stationCode);
  if (found) {
    target.stationName = found.name;
  }
}

function normalizeTime(val) {
  const m = /^(\d{2}):(\d{2})(?::(\d{2}))?$/.exec(String(val || "").trim());
  if (!m) return null;
  return `${m[1]}:${m[2]}:${m[3] || "00"}`;
}

async function submit() {
  errorMsg.value = "";
  const name = form.name.trim();
  const localTime = normalizeTime(form.localTime);
  if (!name) {
    errorMsg.value = "请填写事件名称";
    return;
  }
  if (!localTime) {
    errorMsg.value = "请选择有效的时刻（HH:mm:ss）";
    return;
  }
  if (form.weekdays.length === 0) {
    errorMsg.value = "请至少选择一个适用星期";
    return;
  }
  if (form.targets.length === 0) {
    errorMsg.value = "请至少配置一个站点目标";
    return;
  }

  const targets = form.targets.map((t) => {
    const found = props.stations.find((s) => s.code === t.stationCode);
    return {
      stationCode: t.stationCode,
      stationName: found?.name || t.stationName || t.stationCode,
      targetMode: t.targetMode,
      targetValue: Number(t.targetValue),
      direction: t.direction,
      rationale: (t.rationale || "").trim() || "作息潮汐备车",
    };
  });

  const payload = {
    name,
    kind: form.kind,
    localTime,
    leadMinutes: Number(form.leadMinutes) || 30,
    weekdays: [...form.weekdays].sort((a, b) => a - b),
    enabled: form.enabled,
    targets,
  };

  submitting.value = true;
  try {
    const saved = isEditing.value
      ? await updateEvent(props.event.id, payload)
      : await createEvent(payload);
    emit("saved", saved);
  } catch (err) {
    errorMsg.value = err.message || "保存失败";
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="modal-backdrop" @click.self="emit('close')">
      <section class="modal-card" role="dialog" aria-modal="true" aria-label="作息事件编辑">
        <header class="modal-head">
          <h2>{{ isEditing ? "编辑作息事件" : "新增作息事件" }}</h2>
          <button type="button" class="close-btn" aria-label="关闭" @click="emit('close')">
            <X class="icon-sm" />
          </button>
        </header>

        <form class="event-form" @submit.prevent="submit">
          <div class="grid-2">
            <label class="field">
              <span>事件名称</span>
              <input v-model="form.name" class="input" type="text" maxlength="60" placeholder="例如：早八上课备车" required />
            </label>
            <label class="field">
              <span>作息类型</span>
              <select v-model="form.kind" class="select">
                <option v-for="k in EVENT_KINDS" :key="k.value" :value="k.value">
                  {{ k.label }}（{{ k.value }}）
                </option>
              </select>
            </label>
            <label class="field">
              <span>事件时刻（HH:mm:ss）</span>
              <input v-model="form.localTime" class="input numeric" type="time" step="1" required />
            </label>
            <label class="field">
              <span>提前触发（分钟）</span>
              <input v-model.number="form.leadMinutes" class="input numeric" type="number" min="5" max="120" required />
            </label>
          </div>

          <div class="weekday-row">
            <span class="field-label">适用星期</span>
            <div class="weekday-chips">
              <button
                v-for="day in WEEKDAYS"
                :key="day.value"
                type="button"
                class="chip-btn"
                :class="{ 'is-active': form.weekdays.includes(day.value) }"
                @click="toggleWeekday(day.value)"
              >
                {{ day.label }}
              </button>
            </div>
          </div>

          <label class="checkbox-line">
            <input v-model="form.enabled" type="checkbox" />
            <span>启用此作息事件</span>
          </label>

          <div class="targets-block">
            <div class="targets-head">
              <h3>目标站点清单</h3>
              <button type="button" class="btn btn-sm" @click="addTarget">
                <Plus class="icon-xs" />
                <span>添加站点</span>
              </button>
            </div>

            <div v-for="(t, idx) in form.targets" :key="idx" class="target-card">
              <div class="target-grid">
                <label class="field">
                  <span>站点</span>
                  <select v-model="t.stationCode" class="select" @change="onStationChange(t)">
                    <option v-for="st in stations" :key="st.code" :value="st.code">
                      {{ st.code }} · {{ st.name }}
                    </option>
                  </select>
                </label>
                <label class="field">
                  <span>目标模式</span>
                  <select v-model="t.targetMode" class="select">
                    <option value="ABSOLUTE">绝对值</option>
                    <option value="DELTA">相对调整量</option>
                  </select>
                </label>
                <label class="field">
                  <span>目标值（辆）</span>
                  <input v-model.number="t.targetValue" class="input numeric" type="number" required />
                </label>
                <label class="field">
                  <span>潮汐方向</span>
                  <select v-model="t.direction" class="select">
                    <option value="DEMAND">需求（补车）</option>
                    <option value="SUPPLY">供给（疏散）</option>
                  </select>
                </label>
              </div>
              <div class="target-foot">
                <input
                  v-model="t.rationale"
                  class="input rationale-input"
                  type="text"
                  maxlength="120"
                  placeholder="目标依据说明（如：早课宿舍出车高峰）"
                />
                <button
                  type="button"
                  class="btn btn-sm btn-danger"
                  :disabled="form.targets.length <= 1"
                  @click="removeTarget(idx)"
                >
                  <Trash2 class="icon-xs" />
                </button>
              </div>
            </div>
          </div>

          <p v-if="errorMsg" class="alert alert-error">{{ errorMsg }}</p>

          <footer class="modal-foot">
            <button type="button" class="btn" :disabled="submitting" @click="emit('close')">取消</button>
            <button type="submit" class="btn btn-primary" :disabled="submitting">
              {{ submitting ? "保存中…" : "保存事件" }}
            </button>
          </footer>
        </form>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.modal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 12px;
  margin-bottom: 16px;
  border-bottom: 1px solid var(--color-divider);
}

.modal-head h2 {
  font-size: 17px;
  font-weight: 700;
}

.close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: 1px solid var(--color-divider);
  border-radius: 8px;
  background: #ffffff;
  color: #475569;
  cursor: pointer;
}

.event-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12px;
  color: #475569;
}

.weekday-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-label {
  font-size: 12px;
  color: #475569;
}

.weekday-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip-btn {
  height: 30px;
  padding: 0 12px;
  border: 1px solid var(--color-border);
  border-radius: 9999px;
  background: #ffffff;
  color: #475569;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.chip-btn.is-active {
  background: #0f172a;
  border-color: #0f172a;
  color: #ffffff;
}

.checkbox-line {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  cursor: pointer;
}

.targets-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--color-divider);
}

.targets-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.targets-head h3 {
  font-size: 14px;
  font-weight: 600;
}

.target-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  border: 1px solid var(--color-divider);
  border-radius: 10px;
  background: var(--color-surface);
}

.target-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}

.target-foot {
  display: flex;
  gap: 8px;
  align-items: center;
}

.rationale-input {
  flex: 1;
}

.modal-foot {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding-top: 12px;
  border-top: 1px solid var(--color-divider);
}

.icon-sm {
  width: 16px;
  height: 16px;
}

.icon-xs {
  width: 14px;
  height: 14px;
}

@media (max-width: 680px) {
  .grid-2,
  .target-grid {
    grid-template-columns: 1fr;
  }
}
</style>
