<script setup lang="ts">
import { computed, type HTMLAttributes } from "vue";
import { ProgressIndicator, ProgressRoot } from "reka-ui";
import { cn } from "@/lib/utils";

const props = withDefaults(
  defineProps<{
    modelValue?: number;
    max?: number;
    indicatorClass?: HTMLAttributes["class"];
    class?: HTMLAttributes["class"];
  }>(),
  {
    modelValue: 0,
    max: 100,
    indicatorClass: undefined,
    class: undefined,
  },
);

const percent = computed(() => {
  if (!Number.isFinite(props.max) || props.max <= 0) {
    return 0;
  }
  const raw = ((props.modelValue ?? 0) / props.max) * 100;
  return Math.min(100, Math.max(0, raw));
});
</script>

<template>
  <ProgressRoot
    :model-value="modelValue"
    :max="max"
    :class="
      cn(
        'relative h-2 w-full overflow-hidden rounded-full bg-[#EAECEF]',
        props.class,
      )
    "
  >
    <ProgressIndicator
      :class="
        cn(
          'h-full w-full flex-1 rounded-full bg-[#171717] transition-transform duration-300',
          props.indicatorClass,
        )
      "
      :style="{ transform: `translateX(-${100 - percent}%)` }"
    />
  </ProgressRoot>
</template>
