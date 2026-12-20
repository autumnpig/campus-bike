<script setup lang="ts">
const messages = {
  checking: "正在检查服务状态",
  ready: "服务已就绪",
  unavailable: "服务暂不可用",
};

defineProps<{ state: keyof typeof messages }>();
</script>

<template>
  <p role="status">{{ messages[state] }}</p>
</template>

<style scoped>
p {
  color: #525252;
  margin: 8px 0 0;
}
</style>
