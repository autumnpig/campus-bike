<script setup lang="ts">
import { onMounted, ref } from "vue";
import ServiceStatus from "./ServiceStatus.vue";

const status = ref<"checking" | "ready" | "unavailable">("checking");

async function readReadiness(): Promise<boolean> {
  const response = await fetch("/api/v1/health", { cache: "no-store" });
  if (!response.ok) {
    return false;
  }

  const payload: unknown = await response.json();
  return (
    typeof payload === "object" &&
    payload !== null &&
    "code" in payload &&
    payload.code === 0 &&
    "data" in payload &&
    typeof payload.data === "object" &&
    payload.data !== null &&
    "ready" in payload.data &&
    payload.data.ready === true
  );
}

onMounted(() =>
  readReadiness().then(
    (ready) => {
      status.value = ready ? "ready" : "unavailable";
    },
    () => {
      status.value = "unavailable";
    },
  ),
);
</script>

<template>
  <main>
    <h1>校骑潮汐</h1>
    <ServiceStatus :state="status" />
  </main>
</template>

<style>
body {
  margin: 0;
  background: #fff;
  color: #171717;
  font:
    14px/22px "PingFang SC",
    "Microsoft YaHei",
    "Noto Sans CJK SC",
    system-ui,
    sans-serif;
}

main {
  padding: 32px;
}

h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 600;
  line-height: 32px;
}
</style>
