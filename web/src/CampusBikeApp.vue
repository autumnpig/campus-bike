<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import {
  ApiError,
  type Administrator,
  login,
  logout,
  readAdministrator,
  readHealth,
} from "./api";
import AdminLayout from "./AdminLayout.vue";
import ServiceStatus from "./ServiceStatus.vue";

const administrator = ref<Administrator | null>(null);
const path = ref(window.location.pathname);
const status = ref<"checking" | "ready" | "unavailable">("checking");
const sessionChecked = ref(false);
const syncing = ref(false);
const busy = ref(false);
const username = ref("");
const password = ref("");
const issue = ref<{ message: string; requestId?: string } | null>(null);
let sessionChannel: BroadcastChannel;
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
    sessionChannel.postMessage("logout");
  } catch (error) {
    busy.value = false;
    report(error, "无法确认退出结果，请重试");
    await checkSession();
    if (!administrator.value) {
      showHome();
      sessionChannel.postMessage("logout");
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
  document.addEventListener("visibilitychange", checkVisibleSession);
  window.addEventListener("focus", checkVisibleSession);
  window.addEventListener("pageshow", checkVisibleSession);
  void checkAvailability();
});

onUnmounted(() => {
  sessionChannel.close();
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
    <p v-if="issue" class="issue" role="alert">
      {{ issue.message }}
      <span v-if="issue.requestId">（请求编号 {{ issue.requestId }}）</span>
    </p>
  </AdminLayout>
  <main v-else class="login-page">
    <section class="login-panel" aria-labelledby="login-title">
      <h1 id="login-title">校骑潮汐</h1>
      <ServiceStatus :state="status" />
      <form class="login-form" @submit.prevent="submitLogin">
        <label for="username">账号</label>
        <input
          id="username"
          v-model="username"
          autocomplete="username"
          :disabled="busy"
          aria-required="true"
        />
        <label for="password">密码</label>
        <input
          id="password"
          v-model="password"
          type="password"
          autocomplete="current-password"
          :disabled="busy"
          aria-required="true"
        />
        <p v-if="issue" class="issue" role="alert">
          {{ issue.message }}
          <span v-if="issue.requestId">（请求编号 {{ issue.requestId }}）</span>
        </p>
        <button
          class="primary"
          :disabled="busy || syncing || !sessionChecked || status !== 'ready'"
          type="submit"
        >
          {{ busy ? "正在登录" : "登录" }}
        </button>
        <button
          v-if="issue || status === 'unavailable'"
          type="button"
          :disabled="busy || syncing || status === 'checking'"
          @click="checkAvailability"
        >
          重新检查
        </button>
      </form>
    </section>
  </main>
</template>

<style>
:root {
  color-scheme: light;
  background: #fff;
  color: #171717;
  font:
    14px/22px "PingFang SC",
    "Microsoft YaHei",
    "Noto Sans CJK SC",
    system-ui,
    sans-serif;
  font-variant-numeric: tabular-nums;
  --surface: #f5f5f5;
  --muted: #525252;
  --line: #ddd;
}

* {
  box-sizing: border-box;
}

body {
  margin: 0;
}

h1,
h2 {
  margin: 0;
  font-weight: 600;
}

h1 {
  font-size: 24px;
  line-height: 32px;
}

h2 {
  font-size: 18px;
  line-height: 26px;
}

button,
input {
  height: 40px;
  border: 1px solid #8a8a8a;
  border-radius: 10px;
  padding: 0 12px;
  color: inherit;
  background: #fff;
  font: inherit;
}

button {
  cursor: pointer;
  white-space: nowrap;
}

button:disabled {
  opacity: 0.55;
  cursor: default;
}

:focus-visible {
  outline: 2px solid #1d4ed8;
  outline-offset: 2px;
}

.primary {
  color: #fff;
  background: #171717;
  border-color: #171717;
}

.login-page {
  display: grid;
  min-height: 100dvh;
  place-items: center;
  padding: 24px;
  background: var(--surface);
}

.login-panel {
  width: min(100%, 400px);
  padding: 32px;
  background: #fff;
  border: 1px solid var(--line);
  border-radius: 10px;
}

.login-form {
  display: grid;
  gap: 8px;
  margin-top: 24px;
}

.login-form input {
  width: 100%;
  margin-bottom: 8px;
}

.issue {
  margin: 0;
  color: #b42318;
  overflow-wrap: anywhere;
}
</style>
