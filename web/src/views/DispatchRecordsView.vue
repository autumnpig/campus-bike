<script setup lang="ts">
/**
 * 调度记录页占位骨架。
 * T-32 将在此实现记录筛选、方案→任务→趟次→批次展开、效果归因与历史回放；
 * 页面标题由根壳 AdminLayout 统一渲染。
 */
</script>

<template>
  <section class="panel">
    <p>暂无调度记录。</p>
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
