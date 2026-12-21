<script setup lang="ts">
/**
 * 站点管理页占位骨架。
 * T-30 将在此实现站点筛选、只读库存、编辑与当天借还曲线；
 * T-31 在其内挂载作息事件与调度车队区块。
 * 页面标题由根壳 AdminLayout 统一渲染。
 */
</script>

<template>
  <section class="panel">
    <p>暂无站点。</p>
  </section>
</template>

<style scoped>
.panel {
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

.panel p {
  margin: 0;
  color: var(--color-text-muted);
}
</style>
