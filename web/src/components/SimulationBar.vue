<script setup lang="ts">
/**
 * 顶部常驻仿真栏占位。
 * T-27 将在此实现轮次、仿真时刻、运行状态、倍速与自动/手动模式，
 * 以及仿真控制条和场景重建确认弹窗；根壳不再改动。
 */
const runtime = [
  { label: "轮次", value: "暂无轮次" },
  { label: "仿真时刻", value: "—" },
  { label: "运行状态", value: "尚未初始化" },
  { label: "倍速", value: "—" },
  { label: "调度模式", value: "—" },
] as const;
</script>

<template>
  <dl class="runtime" aria-label="仿真运行状态">
    <div v-for="item in runtime" :key="item.label">
      <dt>{{ item.label }}</dt>
      <dd class="numeric">{{ item.value }}</dd>
    </div>
  </dl>
</template>

<style scoped>
.runtime {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  margin: 0;
  padding: 0 var(--space-3);
  border-left: 1px solid var(--color-divider);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  white-space: nowrap;
}

.runtime div {
  display: flex;
  align-items: center;
  gap: var(--space-1);
}

dt {
  color: var(--color-text-muted);
}

dd {
  margin: 0;
}

@media (max-width: 1024px) {
  .runtime {
    order: 2;
    width: 100%;
    flex-wrap: wrap;
    border-left: 0;
    border-top: 1px solid var(--color-divider);
    padding: var(--space-2) 0 0;
  }
}
</style>
