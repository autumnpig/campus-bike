<script setup lang="ts">
import { computed } from "vue";

const props = defineProps<{ username: string; path: string; busy: boolean }>();
defineEmits<{ logout: [] }>();

const home = { name: "调度首页", path: "/" };
const pages = [
  home,
  { name: "站点管理", path: "/stations" },
  { name: "调度记录", path: "/dispatch-records" },
];
const activePage = computed(
  () => pages.find((page) => page.path === props.path) ?? home,
);
</script>

<template>
  <header class="topbar">
    <div class="navigation-row">
      <strong>校骑潮汐</strong>
      <nav aria-label="管理导航">
        <a
          v-for="page in pages"
          :key="page.path"
          :href="page.path"
          :aria-current="activePage.path === page.path ? 'page' : undefined"
        >
          {{ page.name }}
        </a>
      </nav>
      <div class="account">
        <span>{{ username }}</span>
        <button type="button" :disabled="busy" @click="$emit('logout')">
          退出登录
        </button>
      </div>
    </div>
    <dl class="runtime" aria-label="仿真运行状态">
      <div>
        <dt>轮次</dt>
        <dd>暂无轮次</dd>
      </div>
      <div>
        <dt>仿真时刻</dt>
        <dd>—</dd>
      </div>
      <div>
        <dt>运行状态</dt>
        <dd>尚未初始化</dd>
      </div>
      <div>
        <dt>倍速</dt>
        <dd>—</dd>
      </div>
      <div>
        <dt>调度模式</dt>
        <dd>—</dd>
      </div>
    </dl>
  </header>

  <main class="admin-page">
    <slot />
    <h1>{{ activePage.name }}</h1>
    <template v-if="activePage.path === '/'">
      <dl class="counts" aria-label="车辆统计">
        <div v-for="metric in ['站内', '在途', '合计', '总缺口']" :key="metric">
          <dt>{{ metric }}（辆）</dt>
          <dd>—</dd>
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
    </template>
    <section v-else class="panel">
      <p v-if="activePage.path === '/stations'">暂无站点。</p>
      <p v-else>暂无调度记录。</p>
    </section>
  </main>
</template>

<style scoped>
.topbar,
.admin-page {
  --gutter: 20px;
  --spacing: 16px;
}

.topbar {
  position: sticky;
  top: 0;
  background: #fff;
  border-bottom: 1px solid var(--line);
}

.navigation-row {
  display: flex;
  align-items: center;
  gap: 24px;
  min-height: 56px;
  padding: 0 var(--gutter);
}

.navigation-row strong {
  font-size: 18px;
  white-space: nowrap;
}

nav,
.account {
  display: flex;
  align-items: center;
  gap: 8px;
}

.account {
  margin-left: auto;
}

nav a {
  padding: 8px 12px;
  border-radius: 10px;
  color: var(--muted);
  text-decoration: none;
  white-space: nowrap;
}

nav a:hover,
nav a[aria-current="page"] {
  color: #171717;
  background: var(--surface);
}

dl {
  margin: 0;
}

.runtime {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 24px;
  padding: 8px var(--gutter);
  border-top: 1px solid var(--line);
  background: var(--surface);
}

.runtime div {
  display: flex;
  gap: 8px;
}

dt {
  color: var(--muted);
}

dd {
  margin: 0;
}

.admin-page {
  display: grid;
  gap: var(--spacing);
  padding: var(--spacing) var(--gutter) 32px;
}

.counts,
.dashboard {
  display: grid;
  gap: var(--spacing);
}

.counts {
  grid-template-columns: repeat(4, 1fr);
}

.counts div,
.panel {
  padding: 16px;
  border: 1px solid var(--line);
  border-radius: 10px;
}

.counts dd {
  font-size: 28px;
  line-height: 34px;
}

.dashboard {
  grid-template-columns: minmax(0, 1fr) 340px;
}

.map {
  min-height: 440px;
  background: var(--surface);
}

.panel p {
  margin: 0;
  color: var(--muted);
}

.panel h2 + p {
  margin-top: 8px;
}

@media (min-width: 1600px) {
  .topbar,
  .admin-page {
    --gutter: 32px;
    --spacing: 24px;
  }

  .navigation-row {
    min-height: 64px;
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
  .navigation-row {
    flex-wrap: wrap;
    gap: 8px;
    padding: 8px var(--gutter);
  }

  nav {
    order: 1;
    width: 100%;
    flex-wrap: wrap;
  }

  .counts {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>
