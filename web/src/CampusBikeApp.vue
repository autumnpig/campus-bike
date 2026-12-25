<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import { Bike, Lock, RefreshCw, User } from "lucide-vue-next";
import {
  ApiError,
  type Administrator,
  login,
  logout,
  readAdministrator,
  readHealth,
  setSessionExpiredHandler,
} from "./api";
import AdminLayout from "./AdminLayout.vue";
import ServiceStatus from "./ServiceStatus.vue";
import { Alert } from "./components/ui/alert";
import { Button } from "./components/ui/button";
import { Card } from "./components/ui/card";

const administrator = ref<Administrator | null>(null);
const path = ref(window.location.pathname);
const status = ref<"checking" | "ready" | "unavailable">("checking");
const sessionChecked = ref(false);
const syncing = ref(false);
const busy = ref(false);
const username = ref("");
const password = ref("");
const issue = ref<{ message: string; requestId?: string } | null>(null);
let sessionChannel: BroadcastChannel | null = null;
let sessionRevision = 0;

function report(error: unknown, message: string) {
  issue.value =
    error instanceof ApiError
      ? { message: error.message, requestId: error.requestId }
      : { message };
}

async function checkHealth() {
  status.value = "checking";
  try {
    const result = await readHealth();
    status.value = result.ready ? "ready" : "unavailable";
  } catch {
    status.value = "unavailable";
  }
}

async function checkSession() {
  if (syncing.value || busy.value) {
    return;
  }
  syncing.value = true;
  const revision = sessionRevision;
  try {
    const currentAdministrator = await readAdministrator();
    if (revision === sessionRevision) {
      administrator.value = currentAdministrator;
      sessionChecked.value = true;
    }
  } catch (error) {
    if (revision === sessionRevision) {
      if (error instanceof ApiError && error.status === 401) {
        administrator.value = null;
        sessionChecked.value = true;
      } else {
        report(error, "无法检查登录状态，请重试");
      }
    }
  } finally {
    syncing.value = false;
  }
}

function checkVisibleSession() {
  if (document.visibilityState === "visible") {
    void checkSession();
  }
}

async function checkAvailability() {
  issue.value = null;
  await Promise.all([checkHealth(), checkSession()]);
}

function showHome() {
  window.history.replaceState(null, "", "/");
  path.value = "/";
}

function clearSession() {
  sessionRevision += 1;
  administrator.value = null;
  sessionChecked.value = true;
}

function onSessionMessage(event: MessageEvent) {
  if (event.data === "logout") {
    clearSession();
  }
}

function handleSessionExpired() {
  if (!administrator.value) {
    return;
  }
  clearSession();
  showHome();
  sessionChannel?.postMessage("logout");
}

async function submitLogin() {
  if (
    busy.value ||
    syncing.value ||
    !sessionChecked.value ||
    status.value !== "ready"
  ) {
    return;
  }
  if (!username.value.trim() || !password.value.trim()) {
    issue.value = { message: "请输入账号和密码" };
    return;
  }
  issue.value = null;
  busy.value = true;
  const revision = sessionRevision;
  try {
    const currentAdministrator = await login(username.value, password.value);
    showHome();
    if (revision === sessionRevision) {
      administrator.value = currentAdministrator;
    }
  } catch (error) {
    report(error, "无法确认登录结果，请重新检查");
  } finally {
    password.value = "";
    busy.value = false;
    if (revision !== sessionRevision) {
      await checkSession();
    }
  }
}

async function submitLogout() {
  if (busy.value || syncing.value) {
    return;
  }
  issue.value = null;
  busy.value = true;
  try {
    await logout();
    clearSession();
    showHome();
    sessionChannel?.postMessage("logout");
  } catch (error) {
    busy.value = false;
    report(error, "无法确认退出结果，请重试");
    await checkSession();
    if (!administrator.value) {
      showHome();
      sessionChannel?.postMessage("logout");
      issue.value =
        error instanceof ApiError && error.status === 503
          ? {
              message: "会话已退出，退出审计未能写入数据库",
              requestId: error.requestId,
            }
          : null;
    }
  } finally {
    busy.value = false;
  }
}

onMounted(() => {
  sessionChannel = new BroadcastChannel("campus-bike-session");
  sessionChannel.addEventListener("message", onSessionMessage);
  setSessionExpiredHandler(handleSessionExpired);
  document.addEventListener("visibilitychange", checkVisibleSession);
  window.addEventListener("focus", checkVisibleSession);
  window.addEventListener("pageshow", checkVisibleSession);
  void checkAvailability();
});

onUnmounted(() => {
  setSessionExpiredHandler(null);
  sessionChannel?.close();
  document.removeEventListener("visibilitychange", checkVisibleSession);
  window.removeEventListener("focus", checkVisibleSession);
  window.removeEventListener("pageshow", checkVisibleSession);
});
</script>

<template>
  <AdminLayout
    v-if="administrator"
    :username="administrator.username"
    :path="path"
    :busy="busy || syncing"
    @logout="submitLogout"
  >
    <Alert v-if="issue" variant="destructive" role="alert">
      {{ issue.message }}
      <span v-if="issue.requestId">（请求编号 {{ issue.requestId }}）</span>
    </Alert>
  </AdminLayout>
  <main v-else class="login-page">
    <Card class="login-panel" aria-labelledby="login-title">
      <div class="login-brand">
        <span class="brand-mark" aria-hidden="true">
          <Bike class="size-5" />
        </span>
        <div>
          <h1 id="login-title">校骑潮汐</h1>
          <p class="login-subtitle">校园共享单车潮汐调度管理端</p>
        </div>
      </div>
      <div class="mt-4">
        <ServiceStatus :state="status" />
      </div>
      <form class="login-form" @submit.prevent="submitLogin">
        <div class="field-group">
          <label for="username" class="field-label">
            <User class="size-3.5 text-[#525252]" aria-hidden="true" />
            <span>账号</span>
          </label>
          <input
            id="username"
            v-model="username"
            autocomplete="username"
            placeholder="请输入管理员账号"
            :disabled="busy"
            aria-required="true"
          />
        </div>
        <div class="field-group">
          <label for="password" class="field-label">
            <Lock class="size-3.5 text-[#525252]" aria-hidden="true" />
            <span>密码</span>
          </label>
          <input
            id="password"
            v-model="password"
            type="password"
            autocomplete="current-password"
            placeholder="请输入管理员密码"
            :disabled="busy"
            aria-required="true"
          />
        </div>
        <Alert v-if="issue" variant="destructive" role="alert">
          {{ issue.message }}
          <span v-if="issue.requestId">（请求编号 {{ issue.requestId }}）</span>
        </Alert>
        <Button
          variant="default"
          class="primary mt-1 w-full"
          :disabled="busy || syncing || !sessionChecked || status !== 'ready'"
          type="submit"
        >
          {{ busy ? "正在登录" : "登录" }}
        </Button>
        <Button
          v-if="issue || status === 'unavailable'"
          variant="outline"
          class="w-full"
          type="button"
          :disabled="busy || syncing || status === 'checking'"
          @click="checkAvailability"
        >
          <RefreshCw class="size-3.5" aria-hidden="true" />
          <span>重新检查</span>
        </Button>
      </form>
    </Card>
  </main>
</template>

<style>
@layer base {
  input,
  select {
    height: var(--control-height);
    border: 1px solid var(--control-border-color);
    border-radius: var(--radius-control);
    padding: 0 var(--space-3);
    color: inherit;
    background: var(--color-bg);
    font: inherit;
  }

  button {
    min-height: var(--control-height);
    border: 1px solid var(--control-border-color);
    border-radius: var(--radius-control);
    padding: 0 var(--space-3);
    color: inherit;
    background: var(--color-bg);
    font: inherit;
    cursor: pointer;
    white-space: nowrap;
  }

  button:disabled {
    opacity: 0.55;
    cursor: default;
  }
}

.primary {
  color: var(--color-bg);
  background: var(--color-text);
  border-color: var(--color-text);
}

.login-page {
  display: grid;
  min-height: 100dvh;
  place-items: center;
  padding: var(--space-6);
  background: #f5f5f5;
}

.login-panel {
  width: min(100%, 420px);
  padding: var(--space-8);
  box-shadow: 0 8px 28px rgb(23 23 23 / 6%);
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border-radius: 10px;
  background: #171717;
  color: #ffffff;
  flex-shrink: 0;
}

.login-subtitle {
  margin: 2px 0 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--color-text-muted);
}

.login-form {
  display: grid;
  gap: 14px;
  margin-top: 20px;
}

.field-group {
  display: grid;
  gap: 6px;
}

.field-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 500;
  color: var(--color-text);
}

.login-form input {
  width: 100%;
  transition: border-color 150ms ease;
}

.login-form input:hover:not(:disabled) {
  border-color: #525252;
}

.issue {
  margin: 0;
  color: var(--color-shortage);
  overflow-wrap: anywhere;
}
</style>
