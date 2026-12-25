<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<{
  modelValue?: string | number;
  class?: HTMLAttributes["class"];
}>();

const emit = defineEmits<{
  "update:modelValue": [value: string];
}>();

function onInput(event: Event) {
  emit("update:modelValue", (event.target as HTMLInputElement).value);
}
</script>

<template>
  <input
    :value="modelValue"
    :class="
      cn(
        'flex h-10 w-full rounded-[10px] border border-[#8A8A8A] bg-white px-3 text-sm text-[#171717] tabular-nums transition-colors placeholder:text-[#737373] hover:border-[#525252] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#1D4ED8] disabled:cursor-not-allowed disabled:bg-[#F5F5F5] disabled:text-[#525252] disabled:border-[#DDDDDD]',
        props.class,
      )
    "
    @input="onInput"
  />
</template>
