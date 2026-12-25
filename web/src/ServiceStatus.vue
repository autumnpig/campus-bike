<script setup lang="ts">
const messages = {
  checking: "正在检查服务状态",
  ready: "服务已就绪",
  unavailable: "服务暂不可用",
};

defineProps<{ state: keyof typeof messages }>();
</script>

<template>
  <p class="service-status" :class="`service-status--${state}`" role="status">
    {{ messages[state] }}
  </p>
</template>

<style scoped>
.service-status {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  padding: 4px 10px;
  border-radius: var(--radius-tag);
  border: 1px solid var(--color-divider);
  background: var(--color-surface);
  color: var(--color-text-muted);
  font-size: var(--font-size-caption);
  line-height: var(--line-height-caption);
  font-weight: 500;
}

.service-status::before {
  content: "";
  width: 7px;
  height: 7px;
  border-radius: 9999px;
  background: #737373;
  flex-shrink: 0;
}

.service-status--ready {
  border-color: #bbf7d0;
  background: #f0fdf4;
  color: var(--color-normal);
}

.service-status--ready::before {
  background: var(--color-normal);
}

.service-status--unavailable {
  border-color: #f5c2be;
  background: #fef2f2;
  color: var(--color-shortage);
}

.service-status--unavailable::before {
  background: var(--color-shortage);
}
</style>
