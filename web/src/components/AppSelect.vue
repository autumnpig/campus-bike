<script setup>
import { computed } from "vue";
import { Check, ChevronDown } from "lucide-vue-next";
import {
  SelectContent,
  SelectItem,
  SelectItemIndicator,
  SelectItemText,
  SelectPortal,
  SelectRoot,
  SelectTrigger,
  SelectValue,
  SelectViewport,
} from "reka-ui";

defineOptions({ inheritAttrs: false });
const props = defineProps({
  options: { type: Array, required: true },
  compact: Boolean,
});
const model = defineModel({ required: true });
const emit = defineEmits(["change"]);
const selected = computed(() => props.options.find((option) => option.value === model.value));

function select(value) {
  if (model.value === value) return;
  model.value = value;
  emit("change", value);
}
</script>

<template>
  <SelectRoot :model-value="model" @update:model-value="select">
    <SelectTrigger v-bind="$attrs" class="select" :class="{ compact }">
      <SelectValue class="select-value">{{ selected?.label }}</SelectValue>
      <ChevronDown class="select-chevron" :size="16" aria-hidden="true" />
    </SelectTrigger>
    <SelectPortal>
      <SelectContent
        class="select-menu"
        position="popper"
        side="bottom"
        align="start"
        :side-offset="5"
        :collision-padding="8"
      >
        <SelectViewport class="select-options">
          <SelectItem
            v-for="option in options"
            :key="option.value"
            :value="option.value"
            class="select-option"
          >
            <SelectItemText>{{ option.label }}</SelectItemText>
            <SelectItemIndicator class="select-check">
              <Check :size="15" :stroke-width="2.5" aria-hidden="true" />
            </SelectItemIndicator>
          </SelectItem>
        </SelectViewport>
      </SelectContent>
    </SelectPortal>
  </SelectRoot>
</template>

<style>
.select {
  display: inline-flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-width: 112px;
  padding-right: 9px;
  text-align: left;
  cursor: pointer;
}

.select.compact {
  height: 30px;
  min-width: 90px;
}

.select-value {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.select-chevron {
  flex: none;
  color: var(--color-text-muted);
  transition: transform 150ms ease;
}

.select[data-state="open"] {
  border-color: var(--color-transit);
  box-shadow: 0 0 0 3px rgb(37 99 235 / 12%);
}

.select[data-state="open"] .select-chevron {
  color: var(--color-transit);
  transform: rotate(180deg);
}

.select-menu {
  z-index: 70;
  min-width: var(--reka-select-trigger-width);
  max-width: var(--reka-select-content-available-width);
  max-height: min(300px, var(--reka-select-content-available-height));
  overflow: hidden;
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-md);
  background: var(--color-bg);
  box-shadow: 0 6px 20px rgb(15 23 42 / 10%), 0 2px 4px rgb(15 23 42 / 4%);
}

.select-menu .select-options {
  padding: 4px;
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: var(--color-border) transparent;
}

.select-menu .select-options::-webkit-scrollbar {
  display: block;
  width: 6px;
}

.select-menu .select-options::-webkit-scrollbar-thumb {
  border-radius: var(--radius-sm);
  background: var(--color-border);
}

.select-option {
  position: relative;
  display: flex;
  align-items: center;
  min-height: 34px;
  padding: 6px 32px 6px 8px;
  border-radius: var(--radius-sm);
  font-size: 13px;
  color: var(--color-text);
  cursor: pointer;
  user-select: none;
}

.select-option[data-highlighted] {
  background: #f1f5f9;
  outline: none;
}

.select-option[data-state="checked"] {
  background: var(--color-transit-bg);
  color: #1d4ed8;
  font-weight: 600;
}

.select-option:focus-visible {
  outline: 2px solid var(--color-transit);
  outline-offset: -2px;
}

.select-check {
  position: absolute;
  right: 8px;
  display: flex;
  color: var(--color-transit);
}

@media (prefers-reduced-motion: reduce) {
  .select,
  .select-chevron {
    transition: none;
  }
}
</style>
