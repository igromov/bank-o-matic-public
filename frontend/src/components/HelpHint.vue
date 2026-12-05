<script setup lang="ts">
import { useTemplateRef } from 'vue'
import Popover from 'primevue/popover'

/**
 * «Как это читать» — пояснение по клику на «?». Раньше такие абзацы висели на странице
 * постоянно: нужны один раз, дальше — шум.
 */
const popover = useTemplateRef<InstanceType<typeof Popover>>('popover')
</script>

<template>
  <button class="help-hint" type="button" title="Как это читать" @click="popover?.toggle($event)">
    <i class="pi pi-question-circle" />
  </button>
  <Popover ref="popover">
    <div class="help-body"><slot /></div>
  </Popover>
</template>

<style scoped>
.help-hint {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: var(--text-muted);
  cursor: pointer;
  transition: color 120ms ease, background 120ms ease;
}
.help-hint:hover { color: var(--text); background: color-mix(in srgb, var(--border) 50%, transparent); }
.help-hint .pi { font-size: 15px; }

.help-body {
  max-width: 380px;
  font-size: var(--fs-sm);
  line-height: 1.55;
  color: var(--text);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
</style>
