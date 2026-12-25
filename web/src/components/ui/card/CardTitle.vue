<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<{ class?: HTMLAttributes["class"] }>();
</script>

<template>
  <h2
    :class="
      cn(
        'text-[18px] leading-[26px] font-semibold tracking-tight text-[#171717]',
        props.class,
      )
    "
  >
    <slot />
  </h2>
</template>
