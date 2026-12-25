<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "@/lib/utils";
import { type AlertVariants, alertVariants } from ".";

const props = withDefaults(
  defineProps<{
    variant?: AlertVariants["variant"];
    class?: HTMLAttributes["class"];
  }>(),
  {
    variant: "default",
    class: undefined,
  },
);
</script>

<template>
  <div :class="cn(alertVariants({ variant }), props.class)">
    <slot />
  </div>
</template>
