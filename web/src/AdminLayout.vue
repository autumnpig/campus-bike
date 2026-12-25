<script setup lang="ts">
import { computed } from "vue";
import SimulationBar from "./components/SimulationBar.vue";
import { adminPages, resolveAdminPage } from "./router/registry";

const props = defineProps<{ username: string; path: string; busy: boolean }>();
defineEmits<{ logout: [] }>();

const activePage = computed(() => resolveAdminPage(adminPages, props.path));
</script>

<template>
  <header class="topbar">
    <div class="navigation-row">
      <strong>校骑潮汐</strong>
      <nav aria-label="管理导航">
        <a
          v-for="page in adminPages"
          :key="page.path"
          :href="page.path"
          :aria-current="activePage.path === page.path ? 'page' : undefined"
        >
          {{ page.name }}
        </a>
      </nav>
      <SimulationBar />
      <div class="account">
        <span>{{ username }}</span>
        <button type="button" :disabled="busy" @click="$emit('logout')">
          退出登录
        </button>
      </div>
    </div>
  </header>

  <main class="admin-page">
    <slot />
    <h1>{{ activePage.name }}</h1>
    <component :is="activePage.component" />
  </main>
</template>

<style scoped>
.topbar,
.admin-page {
  --gutter: 20px;
  --spacing: var(--space-4);
}

.topbar {
  position: sticky;
  top: 0;
  background: var(--color-bg);
  border-bottom: 1px solid var(--color-divider);
}

.navigation-row {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  height: 56px;
  padding: 0 var(--gutter);
}

.navigation-row strong {
  font-size: var(--font-size-section-title);
  white-space: nowrap;
}

nav,
.account {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.account {
  margin-left: auto;
}

nav a {
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-control);
  color: var(--color-text-muted);
  text-decoration: none;
  white-space: nowrap;
}

nav a:hover,
nav a[aria-current="page"] {
  color: var(--color-text);
  background: var(--color-surface);
}

.admin-page {
  display: grid;
  gap: var(--spacing);
  padding: var(--spacing) var(--gutter) var(--space-8);
}

@media (min-width: 1600px) {
  .topbar,
  .admin-page {
    --gutter: 32px;
    --spacing: var(--space-6);
  }

  .navigation-row {
    gap: var(--space-6);
    height: 64px;
  }
}

@media (max-width: 1024px) {
  .navigation-row {
    height: auto;
    min-height: 56px;
    flex-wrap: wrap;
    gap: var(--space-2);
    padding: var(--space-2) var(--gutter);
  }

  nav {
    order: 1;
    width: 100%;
    flex-wrap: wrap;
  }
}
</style>
