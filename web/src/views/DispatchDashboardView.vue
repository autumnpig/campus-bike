<script setup lang="ts">
/**
 * 调度首页占位骨架。
 * T-29 将在此实现 KPI、统一任务池、地图联动、站点侧栏与操作入口；
 * 页面标题由根壳 AdminLayout 统一渲染，本视图只承载业务内容。
 */
const metrics = ["站内", "在途", "合计", "总缺口"] as const;
</script>

<template>
  <div class="dashboard-view">
    <dl class="counts" aria-label="车辆统计">
      <div v-for="metric in metrics" :key="metric">
        <dt>{{ metric }}（辆）</dt>
        <dd class="numeric">—</dd>
      </div>
    </dl>
    <div class="dashboard">
      <section class="panel map">
        <h2>校园地图</h2>
        <p>校园场景尚未初始化。</p>
      </section>
      <section class="panel">
        <h2>任务池</h2>
        <p>暂无任务。</p>
      </section>
    </div>
  </div>
</template>

<style scoped>
.dashboard-view {
  display: grid;
  gap: var(--space-4);
}

.counts,
.dashboard {
  display: grid;
  gap: var(--space-4);
}

.counts {
  grid-template-columns: repeat(4, 1fr);
}

.counts div,
.panel {
  padding: var(--space-4);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-control);
}

.counts dt {
  color: var(--color-text-muted);
}

.counts dd {
  margin: 0;
  font-size: var(--font-size-metric);
  line-height: var(--line-height-metric);
}

.dashboard {
  grid-template-columns: minmax(0, 1fr) 340px;
}

.map {
  min-height: 440px;
  background: var(--color-surface);
}

.panel p {
  margin: 0;
  color: var(--color-text-muted);
}

.panel h2 + p {
  margin-top: var(--space-2);
}

@media (min-width: 1600px) {
  .dashboard-view,
  .counts,
  .dashboard {
    gap: var(--space-6);
  }

  .dashboard {
    grid-template-columns: minmax(0, 1fr) 420px;
  }

  .map {
    min-height: 620px;
  }
}

@media (max-width: 900px) {
  .dashboard {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .counts {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>
