<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<{ class?: HTMLAttributes["class"] }>();
</script>

<template>
  <div
    :class="
      cn(
        'rounded-[10px] border border-[#DDDDDD] bg-white text-[#171717]',
        props.class,
      )
    "
  >
    <slot />
  </div>
</template>
