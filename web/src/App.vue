<script setup>
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { Bike, Clock, LogOut } from "lucide-vue-next";
import { controlSimulation, logout } from "./api";
import {
  appState,
  formatCampusClock,
  resolveTidalPeriod,
} from "./stores/appState";

const route = useRoute();
const router = useRouter();

const isLoginPage = computed(() => route.path === "/login");
const isDashboard = computed(() => route.path === "/");

const simClockText = computed(() => formatCampusClock(appState.simAt));
const tidalPeriod = computed(() => resolveTidalPeriod(appState.simAt));
const isAutoMode = computed(() => appState.mode !== "MANUAL");

const modeSaving = ref(false);
const loggingOut = ref(false);

const navItems = [
  { path: "/", label: "调度首页" },
  { path: "/stations", label: "站点管理" },
  { path: "/records", label: "调度记录" },
];

async function onToggleMode(event) {
  const checked = event.target.checked;
  if (modeSaving.value) return;
  const nextMode = checked ? "AUTO" : "MANUAL";
  modeSaving.value = true;
  try {
    await controlSimulation({ action: "CONFIG", mode: nextMode });
    appState.mode = nextMode;
    window.dispatchEvent(new CustomEvent("campus-bike:refresh"));
  } catch {
    // 切换失败时由下次轮询自动纠正状态
  } finally {
    modeSaving.value = false;
  }
}

async function handleLogout() {
  if (loggingOut.value) return;
  loggingOut.value = true;
  try {
    await logout();
  } catch {
    // 即使后端会话已过期，也清理本地登录态
  } finally {
    appState.user = null;
    appState.authChecked = true;
    loggingOut.value = false;
    router.replace("/login");
  }
}
</script>

<template>
  <router-view v-if="isLoginPage" />

  <div v-else class="app-shell">
    <header class="topbar" :class="{ 'topbar--floating': isDashboard }">
      <div class="topbar-inner">
        <!-- 左侧：品牌与主导航 -->
        <div class="left-group">
          <RouterLink to="/" class="brand-lockup">
            <span class="brand-badge" aria-hidden="true">
              <Bike class="icon-sm" />
            </span>
            <strong>校骑潮汐</strong>
          </RouterLink>

          <nav class="main-nav" aria-label="主导航">
            <RouterLink
              v-for="item in navItems"
              :key="item.path"
              :to="item.path"
              class="nav-link"
              :class="{ 'is-active': route.path === item.path }"
            >
              {{ item.label }}
            </RouterLink>
          </nav>
        </div>

        <!-- 中间：调度首页悬浮 KPI 胶囊 -->
        <div v-if="isDashboard" class="hud-kpis" aria-label="仿真运行状态">
          <div class="kpi-pill">
            <Clock class="icon-xs muted-icon" />
            <span class="kpi-strong numeric">{{ simClockText }}</span>
            <span class="tidal-tag" :class="{ 'is-active': tidalPeriod.active }">
              {{ tidalPeriod.label }}
            </span>
          </div>

          <div class="kpi-pill" title="站内库存 + 调度车在途载货 = 720 守恒校验">
            <span
              class="status-dot"
              :class="appState.conserved ? 'dot-ok' : 'dot-err'"
            />
            <span class="kpi-strong numeric">
              {{ appState.total }}/{{ appState.expectedTotal }}
            </span>
            <span class="kpi-muted">{{ appState.conserved ? "守恒" : "异常" }}</span>
          </div>

          <div class="kpi-pill kpi-pill--stations numeric">
            <span class="st-chip">
              <span class="mini-dot mini-dot--ok" />正常 {{ appState.normalStations }}
            </span>
            <span class="st-chip">
              <span class="mini-dot mini-dot--warn" />积压 {{ appState.backlogStations }}
            </span>
            <span class="st-chip">
              <span class="mini-dot mini-dot--err" />缺车 {{ appState.shortageStations }}
            </span>
          </div>
        </div>

        <!-- 右侧：自动/手动开关 + 管理员退出 -->
        <div class="right-group">
          <label
            v-if="isDashboard"
            class="mode-switch"
            :class="{ 'is-disabled': modeSaving }"
            title="切换自动调度与手动调度模式"
          >
            <input
              type="checkbox"
              role="switch"
              class="mode-switch-input"
              :checked="isAutoMode"
              :disabled="modeSaving"
              @change="onToggleMode"
            />
            <span class="mode-switch-track">
              <span class="mode-switch-thumb" />
            </span>
            <span class="mode-switch-label">
              {{ isAutoMode ? "自动调度" : "手动模式" }}
            </span>
          </label>

          <span class="account-name">{{ appState.user?.username || "admin" }}</span>

          <button
            type="button"
            class="btn btn-sm"
            :disabled="loggingOut"
            @click="handleLogout"
          >
            <LogOut class="icon-xs" />
            <span>退出</span>
          </button>
        </div>
      </div>
    </header>

    <main class="app-main" :class="{ 'app-main--immersive': isDashboard }">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.app-shell {
  min-height: 100dvh;
  display: flex;
  flex-direction: column;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 40;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(12px);
  border-bottom: 1px solid var(--color-divider);
}

.topbar--floating {
  position: fixed;
  top: 12px;
  left: 16px;
  right: 16px;
  border: 1px solid rgb(226 232 240 / 90%);
  border-radius: 12px;
  background: rgb(255 255 255 / 92%);
  box-shadow: 0 2px 14px rgb(15 23 42 / 7%);
}

.topbar-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 52px;
  padding: 0 14px;
}

.left-group,
.right-group {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.brand-lockup {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 700;
  color: #0f172a;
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

.main-nav {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding-left: 10px;
  border-left: 1px solid var(--color-divider);
}

.nav-link {
  padding: 5px 10px;
  border-radius: 8px;
  color: var(--color-text-muted);
  font-size: 13px;
  font-weight: 500;
  transition: background-color 140ms ease, color 140ms ease;
}

.nav-link:hover {
  background: #f1f5f9;
  color: var(--color-text);
}

.nav-link.is-active {
  background: #0f172a;
  color: #ffffff;
  font-weight: 600;
}

.hud-kpis {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  overflow: hidden;
}

.kpi-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 10px;
  border: 1px solid var(--color-divider);
  border-radius: 9999px;
  background: rgb(248 250 252 / 92%);
  font-size: 12px;
  white-space: nowrap;
}

.kpi-strong {
  font-weight: 700;
  color: #0f172a;
}

.kpi-muted {
  font-size: 11px;
  color: var(--color-text-muted);
}

.muted-icon {
  color: var(--color-text-muted);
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
  box-shadow: 0 0 0 3px rgb(16 185 129 / 20%);
}

.dot-err {
  background: #ef4444;
  box-shadow: 0 0 0 3px rgb(239 68 68 / 20%);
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

.mode-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 9px;
  border: 1px solid var(--color-divider);
  border-radius: 9999px;
  background: var(--color-surface);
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
}

.account-name {
  font-size: 12.5px;
  font-weight: 600;
  color: #475569;
}

.app-main {
  flex: 1 1 auto;
}

.app-main--immersive {
  height: 100dvh;
  overflow: hidden;
}

.icon-sm {
  width: 16px;
  height: 16px;
}

.icon-xs {
  width: 14px;
  height: 14px;
}

@media (max-width: 1280px) {
  .kpi-pill--stations {
    display: none;
  }
}

@media (max-width: 960px) {
  .topbar--floating {
    position: sticky;
    top: 0;
    left: 0;
    right: 0;
    border-radius: 0;
  }
  .topbar-inner {
    flex-wrap: wrap;
    padding: 8px 12px;
  }
  .app-main--immersive {
    height: auto;
    overflow: visible;
  }
}
</style>
