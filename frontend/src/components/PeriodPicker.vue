<script setup lang="ts">
import { computed, shallowRef, useTemplateRef } from 'vue'
import Popover from 'primevue/popover'
import DatePicker from 'primevue/datepicker'
import { addMonths, endOfMonth, isoDate, startOfMonth } from '../utils/dates'

/**
 * Период фильтра: пресеты одним кликом («этот месяц», «3 месяца»…) и свой диапазон
 * календарём. Значение — `[from, to]` или `null` (всё время), как у DatePicker range.
 */
const model = defineModel<Date[] | null>({ default: null })

const popover = useTemplateRef<InstanceType<typeof Popover>>('popover')

interface Preset { label: string; range: () => [Date, Date] | null }

function monthsBack(n: number): [Date, Date] {
  const now = new Date()
  return [startOfMonth(addMonths(now, -(n - 1))), endOfMonth(now)]
}

const PRESETS: Preset[] = [
  { label: 'Этот месяц', range: () => monthsBack(1) },
  {
    label: 'Прошлый месяц',
    range: () => {
      const prev = addMonths(new Date(), -1)
      return [startOfMonth(prev), endOfMonth(prev)]
    }
  },
  { label: '3 месяца', range: () => monthsBack(3) },
  { label: '12 месяцев', range: () => monthsBack(12) },
  { label: 'Этот год', range: () => [new Date(new Date().getFullYear(), 0, 1), new Date(new Date().getFullYear(), 11, 31)] },
  { label: 'Прошлый год', range: () => [new Date(new Date().getFullYear() - 1, 0, 1), new Date(new Date().getFullYear() - 1, 11, 31)] },
  { label: 'Всё время', range: () => null }
]

function sameRange(a: [Date, Date] | null, b: Date[] | null): boolean {
  if (!a || !b) return a === null && (b === null || b.length === 0)
  return b.length === 2 && !!b[1] && isoDate(a[0]) === isoDate(b[0]) && isoDate(a[1]) === isoDate(b[1])
}

const activePreset = computed(() => PRESETS.find(p => sameRange(p.range(), model.value)) ?? null)

const shortDate = new Intl.DateTimeFormat('ru-RU', { day: 'numeric', month: 'short', year: '2-digit' })
const monthName = new Intl.DateTimeFormat('ru-RU', { month: 'long', year: 'numeric' })

const label = computed(() => {
  if (activePreset.value) return activePreset.value.label
  const [from, to] = model.value ?? []
  if (!from) return 'Всё время'
  if (!to) return `с ${shortDate.format(from)}`
  // Целый месяц — названием месяца.
  if (from.getDate() === 1 && isoDate(to) === isoDate(endOfMonth(from))) {
    const name = monthName.format(from).replace(' г.', '')
    return name.charAt(0).toUpperCase() + name.slice(1)
  }
  return `${shortDate.format(from)} — ${shortDate.format(to)}`
})

function pick(preset: Preset) {
  model.value = preset.range()
  popover.value?.hide()
}

/** Свой диапазон: наружу уходит, только когда выбраны оба конца. */
const draft = shallowRef<Date[] | null>(null)

function onShow() {
  draft.value = model.value
}

function onCalendar(value: Date | Date[] | (Date | null)[] | null | undefined) {
  const range = (Array.isArray(value) ? value : []) as (Date | null)[]
  draft.value = range.filter((d): d is Date => d !== null)
  if (range[0] && range[1]) {
    model.value = [range[0], range[1]]
    popover.value?.hide()
  }
}
</script>

<template>
  <button
    class="period-btn"
    :class="{ set: model !== null }"
    type="button"
    @click="popover?.toggle($event)"
  >
    <i class="pi pi-calendar" />
    <span>{{ label }}</span>
    <i class="pi pi-chevron-down chevron" />
  </button>
  <Popover ref="popover" @show="onShow">
    <div class="period-panel">
      <ul class="presets">
        <li v-for="p in PRESETS" :key="p.label">
          <button
            type="button"
            class="preset"
            :class="{ active: activePreset === p }"
            @click="pick(p)"
          >{{ p.label }}</button>
        </li>
      </ul>
      <DatePicker
        :model-value="draft"
        selection-mode="range"
        inline
        :manual-input="false"
        class="period-calendar"
        @update:model-value="onCalendar"
      />
    </div>
  </Popover>
</template>

<style scoped>
.period-btn {
  display: inline-flex;
  align-items: center;
  gap: var(--sp-2);
  height: 36px;
  padding: 0 var(--sp-3);
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--text);
  background: var(--bg-surface);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  cursor: pointer;
  white-space: nowrap;
  transition: border-color 120ms ease;
}
.period-btn:hover { border-color: var(--text-muted); }
.period-btn .pi { font-size: 13px; color: var(--text-muted); }
.period-btn .chevron { font-size: 10px; }
.period-btn.set { border-color: var(--accent); }
.period-btn.set .pi-calendar { color: var(--accent); }

.period-panel {
  display: flex;
  gap: var(--sp-3);
}

.presets {
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 140px;
  padding-right: var(--sp-3);
  border-right: 1px solid var(--border-soft);
}

.preset {
  width: 100%;
  text-align: left;
  font: inherit;
  font-size: var(--fs-sm);
  padding: 6px 10px;
  border: none;
  border-radius: var(--radius-sm);
  background: none;
  color: var(--text);
  cursor: pointer;
}
.preset:hover { background: var(--bg-subtle); }
.preset.active { background: var(--accent-light); color: var(--accent); font-weight: 500; }

.period-calendar :deep(.p-datepicker-panel) { border: none; padding: 0; }
</style>
