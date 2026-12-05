<script setup lang="ts">
import { computed, shallowRef, watch, onMounted, onBeforeUnmount, useTemplateRef } from 'vue'
import type { PaceDay, DayRange } from '../../utils/spendingPace'
import { money, shortDate } from '../../utils/spendingPace'
import { formatAmountShort } from '../../utils/format'

const props = defineProps<{
  days: PaceDay[]
  income: number | null
  compact: boolean
  range: DayRange | null
  category: string | null | undefined
}>()
const emit = defineEmits<{ select: [range: DayRange]; hover: [date: string | null] }>()
const hover = shallowRef<number | null>(null)
const anchor = shallowRef<number | null>(null)
const W = shallowRef(1000)
const chart = useTemplateRef<SVGSVGElement>('chart')
let resizeObserver: ResizeObserver | null = null
onMounted(() => {
  if (!chart.value) return
  resizeObserver = new ResizeObserver(entries => { W.value = Math.max(360, entries[0].contentRect.width) })
  resizeObserver.observe(chart.value)
})
onBeforeUnmount(() => resizeObserver?.disconnect())
const left = 66, right = 24, top = 28, bottom = 232
const step = computed(() => (W.value - left - right) / props.days.length)
const x = (index: number) => left + step.value * (index + 0.5)
const limits = computed(() => {
  const values = props.days.flatMap(day => [day.observed ? day.cumulative : 0, day.projected ?? 0])
  const low = Math.min(0, ...values)
  const high = Math.max(1, props.income ?? 0, ...values)
  const rough = (high * 1.12 - low * 1.05) / 4
  const power = 10 ** Math.floor(Math.log10(rough))
  const unit = [1, 2, 5, 10].find(n => n * power >= rough)! * power
  return { low: Math.floor(low * 1.05 / unit) * unit, high: Math.ceil(high * 1.12 / unit) * unit, unit }
})
const y = (value: number) => bottom - (value - limits.value.low) / (limits.value.high - limits.value.low) * (bottom - top)
const ticks = computed(() => Array.from({ length: Math.round((limits.value.high - limits.value.low) / limits.value.unit) + 1 }, (_, i) => limits.value.low + limits.value.unit * i))
const actual = computed(() => props.days.map((day, i) => ({ day, i })).filter(p => p.day.observed))
const path = computed(() => actual.value.map(({ day, i }, j) => `${j ? 'L' : 'M'}${x(i)},${y(day.cumulative)}`).join(' '))
const area = computed(() => path.value && `${path.value} L${x(actual.value.length - 1)},${y(0)} L${x(0)},${y(0)} Z`)
const projected = computed(() => props.days.map((day, i) => ({ day, i })).filter(p => p.day.projected !== null)
  .map(({ day, i }, j) => `${j ? 'L' : 'M'}${x(i)},${y(day.projected!)}`).join(' '))
const actualCross = computed(() => props.income === null ? -1 : props.days.findIndex(day => day.observed && day.cumulative > props.income!))
const forecastCross = computed(() => props.income === null || actualCross.value >= 0 ? -1 : props.days.findIndex(day => !day.observed && day.projected !== null && day.projected > props.income!))
const barScale = computed(() => Math.max(1, ...props.days.map(day => {
  const cells = day.categories.filter(c => props.category === undefined || c.category === props.category)
  return Math.max(cells.reduce((s, c) => s + Math.max(c.amount, 0), 0), -cells.reduce((s, c) => s + Math.min(c.amount, 0), 0))
})))
const bars = computed(() => props.days.flatMap((day, i) => {
  let positive = 0, negative = 0
  return day.categories.filter(c => props.category === undefined || c.category === props.category).map(cell => {
    const height = Math.abs(cell.amount) / barScale.value * 56
    const barY = cell.amount >= 0 ? 342 - positive - height : 342 + negative
    if (cell.amount >= 0) positive += height
    else negative += height
    return { ...cell, i, height, y: barY }
  })
}))
const focus = computed(() => hover.value === null ? null : props.days[hover.value])
const selected = (date: string) => {
  if (anchor.value !== null && hover.value !== null) {
    const end = Math.min(hover.value, actual.value.length - 1)
    return date >= props.days[Math.min(anchor.value, end)].date && date <= props.days[Math.max(anchor.value, end)].date
  }
  return !!props.range && date >= props.range.from && date <= props.range.to
}
function indexAt(event: PointerEvent) {
  const box = (event.currentTarget as SVGSVGElement).getBoundingClientRect()
  const value = (event.clientX - box.left) / box.width * W.value
  return Math.max(0, Math.min(props.days.length - 1, Math.floor((value - left) / step.value)))
}
function move(event: PointerEvent) {
  hover.value = indexAt(event)
  emit('hover', props.days[hover.value]?.date ?? null)
}
function down(event: PointerEvent) {
  if (props.compact || event.button !== 0) return
  const index = indexAt(event)
  if (!props.days[index]?.observed) return
  anchor.value = index
  ;(event.currentTarget as SVGSVGElement).setPointerCapture(event.pointerId)
  move(event)
}
function finish(event: PointerEvent) {
  if (anchor.value === null) return
  const end = Math.min(indexAt(event), actual.value.length - 1)
  const start = anchor.value
  anchor.value = null
  emit('select', { from: props.days[Math.min(start, end)].date, to: props.days[Math.max(start, end)].date })
}
function keyboard(event: KeyboardEvent) {
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault()
    hover.value = Math.max(0, Math.min(actual.value.length - 1, (hover.value ?? actual.value.length - 1) + (event.key === 'ArrowLeft' ? -1 : 1)))
    emit('hover', props.days[hover.value].date)
  } else if ((event.key === 'Enter' || event.key === ' ') && !props.compact && focus.value?.observed) {
    event.preventDefault()
    emit('select', { from: focus.value.date, to: focus.value.date })
  } else if (event.key === 'Escape') { hover.value = null; emit('hover', null) }
}
watch(() => props.days, () => { hover.value = null; anchor.value = null })
</script>

<template>
  <div class="pace-chart">
    <svg ref="chart" :viewBox="`0 0 ${W} ${compact ? 264 : 426}`" class="chart" tabindex="0" role="group"
      aria-label="Накопленные траты по дням. Стрелки выбирают день, Enter открывает его разбор. Протяните мышью для выбора нескольких дней."
      @pointermove="move" @pointerdown="down" @pointerup="finish" @pointercancel="anchor = null"
      @pointerleave="hover = null; emit('hover', null)" @keydown="keyboard">
      <g v-for="(tick, i) in ticks" :key="i">
        <line :x1="left" :x2="W - right" :y1="y(tick)" :y2="y(tick)" class="grid" />
        <text :x="left - 12" :y="y(tick) + 4" text-anchor="end" class="axis">{{ tick < 0 ? '−' : '' }}{{ formatAmountShort(tick) }}</text>
      </g>
      <template v-for="(day, i) in days" :key="day.date">
        <rect v-if="selected(day.date)" :x="x(i) - step / 2" :y="top" :width="step" :height="(compact ? 232 : 400) - top" class="selection" />
        <text v-if="i === 0 || (i + 1) % 5 === 0 || i === days.length - 1" :x="x(i)" y="255" text-anchor="middle" class="axis">{{ i + 1 }}</text>
      </template>
      <path v-if="area" :d="area" class="area" />
      <line v-if="income !== null" :x1="left" :x2="W - right" :y1="y(income)" :y2="y(income)" class="income" />
      <text v-if="income !== null" :x="W - right" :y="y(income) - 9" text-anchor="end" class="income-label">Ожидаемый доход · {{ formatAmountShort(income) }} ₽</text>
      <path :d="path" class="actual" />
      <path v-if="projected" :d="projected" class="forecast" />
      <template v-for="(cross, i) in [actualCross, forecastCross]" :key="i">
        <g v-if="cross >= 0 && income !== null">
          <line :x1="x(cross)" :x2="x(cross)" :y1="y(income)" :y2="bottom" class="cross-line" />
          <circle :cx="x(cross)" :cy="y(i === 0 ? days[cross].cumulative : days[cross].projected!)" r="5" :class="i === 0 ? 'cross-dot' : 'forecast-dot'" />
        </g>
      </template>
      <g v-if="!compact">
        <text :x="left" y="281" class="axis">Траты за день · возвраты ниже нуля</text>
        <line :x1="left" :x2="W - right" y1="342" y2="342" class="grid" />
        <rect v-for="(bar, i) in bars" :key="i" :x="x(bar.i) - step * 0.34" :y="bar.y" :width="step * 0.68" :height="bar.height" :fill="bar.color" rx="1">
          <title>{{ shortDate(days[bar.i].date) }} · {{ bar.category ?? 'Без категории' }} · {{ money(bar.amount) }}</title>
        </rect>
        <text v-for="(day, i) in days" :key="day.date" :x="x(i)" y="418" text-anchor="middle" class="axis">{{ i === 0 || (i + 1) % 5 === 0 || i === days.length - 1 ? i + 1 : '' }}</text>
      </g>
      <g v-if="hover !== null">
        <line :x1="x(hover)" :x2="x(hover)" :y1="top" :y2="compact ? bottom : 400" class="cursor" />
        <circle v-if="focus?.observed" :cx="x(hover)" :cy="y(focus.cumulative)" r="4" class="point" />
      </g>
    </svg>
    <div class="chart-readout" aria-live="polite">
      <template v-if="focus">
        <b>{{ shortDate(focus.date) }}</b>
        <template v-if="focus.observed">за день {{ money(focus.amount) }} · с начала месяца {{ money(focus.cumulative) }}<span v-if="income !== null"> · {{ focus.cumulative > income ? 'превышение' : 'до дохода' }} {{ money(Math.abs(income - focus.cumulative)) }}</span></template>
        <span v-else-if="focus.projected !== null">прогноз накопленных трат ≈ {{ money(focus.projected) }}</span>
        <span v-else>Данных за этот день пока нет</span>
      </template>
      <span v-else>{{ compact ? 'Наведите на график, чтобы посмотреть день' : 'Нажмите на день или протяните по графику, чтобы разобрать скачок трат' }}</span>
    </div>
  </div>
</template>

<style scoped>
.chart { display: block; width: 100%; touch-action: none; user-select: none; overflow: visible; }
.chart:focus-visible { outline: 2px solid var(--accent); border-radius: 4px; }
.axis { fill: var(--text-muted); font-size: 12px; font-variant-numeric: tabular-nums; }
.grid { stroke: var(--border); stroke-width: 1; }
.area { fill: var(--accent); opacity: 0.07; }
.actual, .forecast { fill: none; stroke: var(--accent); stroke-width: 2.5; stroke-linejoin: round; }
.forecast { stroke-dasharray: 6 5; opacity: 0.75; }
.income { stroke: var(--text-muted); stroke-width: 1.5; stroke-dasharray: 3 4; }
.income-label { fill: var(--text-muted); font-size: 12px; }
.selection { fill: var(--accent); opacity: 0.09; }
.cursor { stroke: var(--text-muted); stroke-dasharray: 3 4; opacity: 0.65; }
.point { fill: var(--accent); stroke: var(--bg-surface); stroke-width: 2; }
.cross-line { stroke: var(--debit); opacity: 0.3; stroke-dasharray: 3 4; }
.cross-dot { fill: var(--debit); }
.forecast-dot { fill: var(--bg-surface); stroke: var(--debit); stroke-width: 2; }
.chart-readout { display: flex; flex-wrap: wrap; gap: 6px; min-height: 24px; font-size: var(--fs-xs); color: var(--text-muted); margin-top: var(--sp-2); }
.chart-readout b { color: var(--text); }
</style>
