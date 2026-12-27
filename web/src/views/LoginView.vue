<script setup>
import { ref } from "vue";
import { useRouter } from "vue-router";
import { Bike, Lock, User } from "lucide-vue-next";
import { login } from "../api";
import { appState } from "../stores/appState";

const router = useRouter();

const username = ref("admin");
const password = ref("");
const submitting = ref(false);
const errorMsg = ref("");

function fillDemo() {
  username.value = "admin";
  password.value = "123456";
  errorMsg.value = "";
}

async function handleSubmit() {
  errorMsg.value = "";
  const u = username.value.trim();
  const p = password.value.trim();
  if (!u || !p) {
    errorMsg.value = "请输入管理员账号和密码";
    return;
  }
  submitting.value = true;
  try {
    const user = await login(u, p);
    appState.user = user;
    appState.authChecked = true;
    router.replace("/");
  } catch (err) {
    errorMsg.value = err.message || "账号或密码错误，请重试";
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <main class="login-page">
    <section class="login-card" aria-labelledby="login-title">
      <div class="login-brand">
        <span class="brand-mark" aria-hidden="true">
          <Bike class="icon-md" />
        </span>
        <div>
          <h1 id="login-title">校骑潮汐</h1>
          <p class="brand-sub">南京信息工程大学 · 校园共享单车智能调度系统</p>
        </div>
      </div>

      <div class="demo-tip">
        <span>默认管理员账号：<strong class="numeric">admin / 123456</strong></span>
        <button type="button" class="link-btn" @click="fillDemo">一键填入</button>
      </div>

      <form class="login-form" @submit.prevent="handleSubmit">
        <label class="field">
          <span class="field-label">
            <User class="icon-xs" />
            <span>管理员账号</span>
          </span>
          <input
            v-model="username"
            class="input"
            type="text"
            autocomplete="username"
            placeholder="请输入账号"
            :disabled="submitting"
            required
          />
        </label>

        <label class="field">
          <span class="field-label">
            <Lock class="icon-xs" />
            <span>登录密码</span>
          </span>
          <input
            v-model="password"
            class="input"
            type="password"
            autocomplete="current-password"
            placeholder="请输入密码"
            :disabled="submitting"
            required
          />
        </label>

        <p v-if="errorMsg" class="alert alert-error" role="alert">
          {{ errorMsg }}
        </p>

        <button type="submit" class="btn btn-primary submit-btn" :disabled="submitting">
          {{ submitting ? "登录中…" : "登录系统" }}
        </button>
      </form>
    </section>
  </main>
</template>

<style scoped>
.login-page {
  min-height: 100dvh;
  display: grid;
  place-items: center;
  padding: 24px;
  background: radial-gradient(circle at top left, #eef2ff 0%, #f4f6f8 52%, #ecfdf5 100%);
}

.login-card {
  width: min(100%, 420px);
  padding: 32px;
  background: #ffffff;
  border: 1px solid var(--color-divider);
  border-radius: 16px;
  box-shadow: 0 12px 36px rgb(15 23 42 / 8%);
  display: flex;
  flex-direction: column;
  gap: 20px;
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
  width: 44px;
  height: 44px;
  border-radius: 12px;
  background: #0f172a;
  color: #ffffff;
  flex-shrink: 0;
}

.login-brand h1 {
  font-size: 20px;
  font-weight: 700;
}

.brand-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.demo-tip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--color-surface);
  border: 1px dashed var(--color-border);
  font-size: 12.5px;
  color: #475569;
}

.link-btn {
  border: 0;
  background: transparent;
  color: var(--color-transit);
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 2px 6px;
}

.link-btn:hover {
  text-decoration: underline;
}

.login-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 500;
  color: #334155;
}

.submit-btn {
  width: 100%;
  height: 40px;
  margin-top: 4px;
  font-size: 14px;
  font-weight: 600;
}

.icon-md {
  width: 22px;
  height: 22px;
}

.icon-xs {
  width: 14px;
  height: 14px;
}
</style>
