<script setup lang="ts">
import { computed, ref } from "vue";
import { Bike, Clock, LogOut } from "lucide-vue-next";
import { updateDispatchMode } from "./api/dispatch";
import type { Mode } from "./api/types";
import SimulationBar from "./components/SimulationBar.vue";
import { Button } from "./components/ui/button";
import { adminPages, resolveAdminPage } from "./router/registry";
import {
  dashboardHudState,
  formatCampusClock,
  resolveTidalPeriod,
} from "./stores/dashboardHudState";

const props = defineProps<{ username: string; path: string; busy: boolean }>();
defineEmits<{ logout: [] }>();

const activePage = computed(() => resolveAdminPage(adminPages, props.path));
const isDashboard = computed(() => activePage.value.path === "/");

const modeSaving = ref(false);

const simClockText = computed(() => formatCampusClock(dashboardHudState.simAt));
const tidalPeriod = computed(() => resolveTidalPeriod(dashboardHudState.simAt));

const isConserved = computed(() => {
  if (
    dashboardHudState.atStation === null ||
    dashboardHudState.inTransit === null ||
    dashboardHudState.total === null
  ) {
    return true;
  }
  return (
    dashboardHudState.atStation + dashboardHudState.inTransit ===
    dashboardHudState.total
  );
});

const totalText = computed(() =>
  dashboardHudState.total !== null
    ? `${dashboardHudState.total}/720`
    : "720/720",
);

const isAutoMode = computed(() => dashboardHudState.mode !== "MANUAL");

async function onToggleModeSwitch(event: Event) {
  const checked = (event.target as HTMLInputElement).checked;
  if (modeSaving.value || dashboardHudState.configVersion === null) {
    return;
  }
  const nextMode: Mode = checked ? "AUTO" : "MANUAL";
  modeSaving.value = true;
  try {
    const updated = await updateDispatchMode(
      { mode: nextMode },
      { ifMatch: dashboardHudState.configVersion },
    );
    dashboardHudState.mode = updated.mode;
    dashboardHudState.configVersion = updated.configVersion;
    if (typeof window !== "undefined") {
      window.dispatchEvent(
        new CustomEvent("campus-bike:simulation-updated", { detail: updated }),
      );
    }
  } catch {
    // 切换失败时保持原状态，等待下次刷新同步。
  } finally {
    modeSaving.value = false;
  }
}
</script>

<template>
  <header class="topbar" :class="{ 'topbar--floating': isDashboard }">
    <div class="navigation-row">
      <!-- 左侧：极简 Logo + 标题 + 场景版本 + 轻量导航 -->
      <div class="left-group">
        <div class="brand-lockup">
          <span class="brand-badge" aria-hidden="true">
            <Bike class="size-4" />
          </span>
          <strong>校骑潮汐</strong>
          <span class="scenario-pill numeric">
            {{ dashboardHudState.scenarioVersion }}
          </span>
        </div>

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
      </div>

      <!-- 中间：首页展示 3 个高可读性 KPI 胶囊；子页展示常规 SimulationBar -->
      <div v-if="isDashboard" class="hud-kpis" aria-label="仿真运行状态">
        <div class="kpi-pill">
          <Clock class="size-3.5 text-slate-500 shrink-0" aria-hidden="true" />
          <span class="kpi-strong numeric">{{ simClockText }}</span>
          <span class="tidal-tag" :class="{ 'is-active': tidalPeriod.active }">
            {{ tidalPeriod.label }}
          </span>
        </div>

        <div class="kpi-pill">
          <span
            class="status-dot"
            :class="isConserved ? 'dot-ok' : 'dot-err'"
            aria-hidden="true"
          />
          <span class="kpi-strong numeric">{{ totalText }}</span>
          <span class="kpi-muted">
            {{ isConserved ? "守恒" : "异常" }}
          </span>
        </div>

        <div class="kpi-pill kpi-pill--stations numeric">
          <span class="st-chip">
            <span class="mini-dot mini-dot--ok" />
            正常 {{ dashboardHudState.normalStations }}
          </span>
          <span class="st-chip">
            <span class="mini-dot mini-dot--warn" />
            积压 {{ dashboardHudState.backlogStations }}
          </span>
          <span class="st-chip">
            <span class="mini-dot mini-dot--err" />
            缺车 {{ dashboardHudState.shortageStations }}
          </span>
        </div>
      </div>

      <div v-else class="sim-slot">
        <SimulationBar />
      </div>

      <!-- 右侧：自动/手动模式开关 + admin + 退出登录 -->
      <div class="account">
        <label
          v-if="isDashboard"
          class="mode-switch"
          :class="{
            'is-disabled':
              modeSaving || dashboardHudState.configVersion === null,
          }"
          title="切换自动派车与手动发起模式"
        >
          <input
            type="checkbox"
            role="switch"
            class="mode-switch-input"
            :checked="isAutoMode"
            :disabled="modeSaving || dashboardHudState.configVersion === null"
            aria-label="自动派车模式开关"
            @change="onToggleModeSwitch"
          />
          <span class="mode-switch-track" aria-hidden="true">
            <span class="mode-switch-thumb" />
          </span>
          <span class="mode-switch-label">
            {{ isAutoMode ? "自动派车" : "手动模式" }}
          </span>
        </label>

        <span class="account-name">{{ username }}</span>

        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="busy"
          @click="$emit('logout')"
        >
          <LogOut class="size-3.5" aria-hidden="true" />
          <span>退出登录</span>
        </Button>
      </div>
    </div>
  </header>

  <main class="admin-page" :class="{ 'admin-page--immersive': isDashboard }">
    <slot />
    <h1 :class="{ 'sr-only': isDashboard }">{{ activePage.name }}</h1>
    <component :is="activePage.component" />
  </main>
</template>

<style scoped>
.topbar,
.admin-page {
  --gutter: 20px;
  --page-spacing: var(--space-4);
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 40;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(12px);
  border-bottom: 1px solid rgb(226 232 240 / 85%);
}

.topbar--floating {
  position: fixed;
  top: 12px;
  left: 16px;
  right: 16px;
  border: 1px solid rgb(226 232 240 / 85%);
  border-radius: 12px;
  background: rgb(255 255 255 / 90%);
  backdrop-filter: blur(12px);
  box-shadow: 0 2px 12px rgb(15 23 42 / 6%);
}

.navigation-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  height: 52px;
  padding: 0 14px;
}

.left-group {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  flex-shrink: 0;
}

.brand-lockup {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.brand-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: #0f172a;
  color: #ffffff;
}

.brand-lockup strong {
  font-size: 14px;
  font-weight: 700;
  color: #0f172a;
  white-space: nowrap;
}

.scenario-pill {
  padding: 2px 7px;
  border-radius: 9999px;
  background: #f1f5f9;
  color: #64748b;
  font-size: 11px;
  font-weight: 500;
  white-space: nowrap;
}

nav {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding-left: 10px;
  border-left: 1px solid #e2e8f0;
}

nav a {
  padding: 5px 10px;
  border-radius: 8px;
  color: #64748b;
  font-size: 12.5px;
  font-weight: 500;
  text-decoration: none;
  white-space: nowrap;
  transition:
    background-color 140ms ease,
    color 140ms ease;
}

nav a:hover {
  background: #f1f5f9;
  color: #0f172a;
}

nav a[aria-current="page"] {
  background: #0f172a;
  color: #ffffff;
  font-weight: 600;
}

/* 中间 3 个 KPI 胶囊 */
.hud-kpis {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 0 1 auto;
  overflow: hidden;
}

.kpi-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 10px;
  border: 1px solid #e2e8f0;
  border-radius: 9999px;
  background: rgb(248 250 252 / 90%);
  font-size: 12px;
  white-space: nowrap;
}

.kpi-strong {
  font-weight: 700;
  color: #0f172a;
}

.kpi-muted {
  font-size: 11px;
  color: #64748b;
}

.tidal-tag {
  padding: 1px 6px;
  border-radius: 9999px;
  background: #e2e8f0;
  color: #475569;
  font-size: 10.5px;
  font-weight: 600;
}

.tidal-tag.is-active {
  background: #fef3c7;
  color: #92400e;
}

.status-dot {
  width: 7px;
  height: 7px;
  border-radius: 9999px;
}

.dot-ok {
  background: #10b981;
  box-shadow: 0 0 0 3px rgb(16 185 129 / 18%);
}

.dot-err {
  background: #ef4444;
  box-shadow: 0 0 0 3px rgb(239 68 68 / 18%);
}

.kpi-pill--stations {
  gap: 10px;
}

.st-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  font-weight: 500;
  color: #334155;
}

.mini-dot {
  width: 6px;
  height: 6px;
  border-radius: 9999px;
}

.mini-dot--ok {
  background: #10b981;
}

.mini-dot--warn {
  background: #f59e0b;
}

.mini-dot--err {
  background: #ef4444;
}

.sim-slot {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 1 1 auto;
  min-width: 0;
}

/* 右侧开关 + 账号 */
.account {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.mode-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 9px;
  border: 1px solid #e2e8f0;
  border-radius: 9999px;
  background: #f8fafc;
  cursor: pointer;
  user-select: none;
}

.mode-switch.is-disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.mode-switch-input {
  position: absolute;
  opacity: 0;
  width: 1px;
  height: 1px;
  pointer-events: none;
}

.mode-switch-track {
  position: relative;
  width: 28px;
  height: 16px;
  border-radius: 9999px;
  background: #cbd5e1;
  transition: background-color 150ms ease;
}

.mode-switch-thumb {
  position: absolute;
  top: 2px;
  left: 2px;
  width: 12px;
  height: 12px;
  border-radius: 9999px;
  background: #ffffff;
  box-shadow: 0 1px 2px rgb(15 23 42 / 25%);
  transition: transform 150ms ease;
}

.mode-switch-input:checked + .mode-switch-track {
  background: #10b981;
}

.mode-switch-input:checked + .mode-switch-track .mode-switch-thumb {
  transform: translateX(12px);
}

.mode-switch-label {
  font-size: 11.5px;
  font-weight: 600;
  color: #334155;
  white-space: nowrap;
}

.account-name {
  font-size: 12px;
  font-weight: 600;
  color: #475569;
  white-space: nowrap;
}

.admin-page {
  display: grid;
  align-content: start;
  gap: var(--page-spacing);
  padding: var(--page-spacing) var(--gutter) var(--space-8);
}

.admin-page--immersive {
  display: block;
  width: 100%;
  height: 100dvh;
  padding: 0;
  overflow: hidden;
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}

@media (min-width: 1600px) {
  .topbar,
  .admin-page {
    --gutter: 32px;
    --page-spacing: var(--space-6);
  }
}

@media (max-width: 1520px) {
  .scenario-pill {
    display: none;
  }

  .kpi-pill--stations {
    display: none;
  }
}

@media (max-width: 1024px) {
  .topbar--floating {
    position: sticky;
    top: 0;
    left: 0;
    right: 0;
    border-radius: 0;
  }

  .navigation-row {
    height: auto;
    min-height: 52px;
    flex-wrap: wrap;
    padding: 8px 12px;
  }

  .admin-page--immersive {
    height: auto;
    overflow: visible;
  }
}
</style>
