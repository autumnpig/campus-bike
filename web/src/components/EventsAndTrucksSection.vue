<script setup lang="ts">
/**
 * 作息事件与调度车队配置占位区块。
 * T-31 将在此独立实现事件列表、方向/目标/理由编辑与车队区域容量设置，
 * 因此站点管理主视图只负责挂载，无需在 T-31 再次改动。
 */
defineProps<{ stationId?: string | null }>();
</script>

<template>
  <section class="panel" aria-label="作息事件与调度车队">
    <h2>作息事件与调度车队</h2>
    <p>作息事件与调度车队配置将在后续任务接入。</p>
  </section>
</template>

<style scoped>
.panel {
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

h2 {
  margin: 0;
  font-size: var(--font-size-section-title);
  line-height: var(--line-height-section-title);
  font-weight: var(--font-weight-strong);
}

p {
  margin: var(--space-2) 0 0;
  color: var(--color-text-muted);
}
</style>
