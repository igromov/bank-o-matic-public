<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import Button from 'primevue/button'
import DatePicker from 'primevue/datepicker'
import Message from 'primevue/message'
import SelectButton from 'primevue/selectbutton'
import Skeleton from 'primevue/skeleton'
import { fetchBalanceHistory, type BalanceHistoryPoint } from '../../api/accounts'
import { errorMessage } from '../../utils/errors'
import { isoDate } from '../../utils/dates'

const props = defineProps<{ revision: number }>()
const range = ref(12)
const customDates = shallowRef<(Date | null)[] | null>(null)
const customPeriod = shallowRef<{ from: string; to: string } | null>(null)
const period = computed(() => customPeriod.value ?? range.value)
const today = new Date()
const periods = [
  { label: '1 мес.', value: 1 },
  { label: '3 мес.', value: 3 },
  { label: '6 мес.', value: 6 },
  { label: '12 мес.', value: 12 },
  { label: '2 года', value: 24 },
  { label: '5 лет', value: 60 },
  { label: 'Всё время', value: 0 },
]
const visible = shallowRef<BalanceHistoryPoint[]>([])
const loading = ref(true)
const error = ref<string | null>(null)
const retry = ref(0)
const active = ref<number | null>(null)
const hoveredBank = ref<string | null>(null)
const tooltipPosition = shallowRef<{ left: string; top: string; transform: string } | null>(null)
const drag = shallowRef<{ pointerId: number; start: number; end: number } | null>(null)
const colors = ['#3469b2', '#d17b36', '#669b53', '#a05ab0', '#bb5c70', '#50a7a2', '#8a7957']

function selectPreset(months: number | null) {
  if (months == null) return
  range.value = months
  customDates.value = null
  customPeriod.value = null
}

function selectDates(value: Date | (Date | null)[] | null | undefined) {
  customDates.value = Array.isArray(value) ? value : null
  const [from, to] = customDates.value ?? []
  if (from && to) customPeriod.value = { from: isoDate(from), to: isoDate(to) }
  else if (!from) customPeriod.value = null
}

watch([period, () => props.revision, retry], async ([requestedPeriod], _, onCleanup) => {
  let current = true
  onCleanup(() => { current = false })
  loading.value = true
  error.value = null
  drag.value = null
  clearSelection()
  try {
    const points = await fetchBalanceHistory(requestedPeriod)
    if (current) visible.value = points
  } catch (e) {
    if (current) error.value = errorMessage(e)
  } finally {
    if (current) loading.value = false
  }
}, { immediate: true })

const bankNames = computed(() => [...new Map(visible.value.flatMap(p => p.banks.map(b => [b.bankId, b.label] as const))).entries()])
const selected = computed(() => active.value == null ? visible.value[visible.value.length - 1] : visible.value[active.value])
const width = 800
const height = 260
const pad = { left: 58, right: 16, top: 14, bottom: 30 }
const stacked = computed(() => {
  const positive = visible.value.map(() => 0)
  const negative = visible.value.map(() => 0)
  return bankNames.value.map(([id], index) => ({
    id,
    color: colors[index % colors.length],
    points: visible.value.map((point, i) => {
      const amount = point.banks.find(bank => bank.bankId === id)?.amountRub ?? 0
      const totals = amount >= 0 ? positive : negative
      const lower = totals[i]
      totals[i] += amount
      return { lower, upper: totals[i] }
    }),
  }))
})
const values = computed(() => [
  ...visible.value.map(p => p.totalRub),
  ...stacked.value.flatMap(series => series.points.flatMap(p => [p.lower, p.upper])),
])
const min = computed(() => values.value.reduce((min, value) => Math.min(min, value), 0))
const max = computed(() => values.value.reduce((max, value) => Math.max(max, value), 1))
const x = (i: number) => pad.left + i * (width - pad.left - pad.right) / Math.max(1, visible.value.length - 1)
const y = (value: number) => pad.top + (max.value - value) * (height - pad.top - pad.bottom) / (max.value - min.value)
const brush = computed(() => {
  if (!drag.value || drag.value.start === drag.value.end) return null
  const { start, end } = drag.value
  return { x: x(Math.min(start, end)), width: Math.abs(x(end) - x(start)) }
})
const totalPath = computed(() => visible.value.map((p, i) =>
  `${i ? 'L' : 'M'}${x(i).toFixed(1)},${y(p.totalRub).toFixed(1)}`).join(' '))
function areaPath(points: { lower: number; upper: number }[]): string {
  const top = points.map((p, i) => `${i ? 'L' : 'M'}${x(i)},${y(p.upper)}`)
  const bottom = points.map((p, i) => `L${x(i)},${y(p.lower)}`).reverse()
  return [...top, ...bottom, 'Z'].join(' ')
}
function clearSelection() {
  active.value = null
  hoveredBank.value = null
  tooltipPosition.value = null
}
const areas = computed(() => stacked.value.map(series => ({ ...series, path: areaPath(series.points) })))
const legend = computed(() => {
  if (active.value == null || !selected.value) return []
  const index = active.value
  return selected.value.banks.map(bank => {
    const seriesIndex = bankNames.value.findIndex(([id]) => id === bank.bankId)
    const series = stacked.value[seriesIndex]
    const bounds = series.points[index]
    return { ...bank, color: series.color, center: (bounds.lower + bounds.upper) / 2 }
  }).sort((a, b) => b.center - a.center)
})
const tickLabels = computed(() => {
  const last = visible.value.length - 1
  if (last < 0) return []
  const dailyLabels = last < 92
  const indices = new Set(Array.from({ length: 5 }, (_, i) => Math.round(last * i / 4)))
  const months = new Set<string>()
  const ticks = []
  for (const index of indices) {
    const date = visible.value[index].date
    const month = date.slice(0, 7)
    if (!dailyLabels && months.has(month)) continue
    months.add(month)
    ticks.push({ index, label: (dailyLabels ? shortDate : axisDate).format(localDate(date)) })
  }
  return ticks
})
function positionTooltip(svg: SVGSVGElement, clientX: number, clientY: number) {
  const box = svg.getBoundingClientRect()
  const left = clientX - box.left
  const above = clientY > window.innerHeight / 2
  const alignRight = left > box.width / 2
  tooltipPosition.value = {
    left: alignRight ? `min(${left - 12}px, 100%)` : `max(${left + 12}px, 0px)`,
    top: `${clientY - box.top + (above ? -12 : 12)}px`,
    transform: `translate(${alignRight ? '-100%' : '0'}, ${above ? '-100%' : '0'})`,
  }
}
function chartPoint(event: PointerEvent) {
  const matrix = (event.currentTarget as SVGSVGElement).getScreenCTM()
  return matrix ? new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse()) : null
}
function inPlot(point: DOMPoint) {
  return point.x >= pad.left && point.x <= width - pad.right && point.y >= pad.top && point.y <= height - pad.bottom
}
function dayAt(x: number) {
  const relative = (x - pad.left) / (width - pad.left - pad.right)
  const last = visible.value.length - 1
  return Math.max(0, Math.min(last, Math.round(relative * last)))
}
function showHover(event: PointerEvent, index: number) {
  active.value = index
  hoveredBank.value = (event.target as SVGElement).dataset.bankId ?? null
  positionTooltip(event.currentTarget as SVGSVGElement, event.clientX, event.clientY)
}
function movePointer(event: PointerEvent) {
  const point = chartPoint(event)
  if (!point) return
  if (drag.value) {
    if (drag.value.pointerId === event.pointerId) {
      drag.value = { ...drag.value, end: dayAt(point.x) }
      if (brush.value) clearSelection()
    }
    return
  }
  if (inPlot(point)) showHover(event, dayAt(point.x))
  else clearSelection()
}
function startDrag(event: PointerEvent) {
  if (event.button !== 0 || !event.isPrimary) return
  const point = chartPoint(event)
  if (!point || !inPlot(point)) return
  const index = dayAt(point.x)
  showHover(event, index)
  if (visible.value.length < 2) return
  drag.value = { pointerId: event.pointerId, start: index, end: index }
  ;(event.currentTarget as SVGSVGElement).setPointerCapture(event.pointerId)
}
function finishDrag(event: PointerEvent) {
  const selection = drag.value
  if (!selection || selection.pointerId !== event.pointerId) return
  drag.value = null
  const point = chartPoint(event)
  const end = point ? dayAt(point.x) : selection.end
  if (end === selection.start) {
    if (!point || !inPlot(point)) clearSelection()
    else if (active.value == null) showHover(event, end)
    return
  }
  const from = visible.value[Math.min(selection.start, end)].date
  const to = visible.value[Math.max(selection.start, end)].date
  selectDates([localDate(from), localDate(to)])
}
function cancelDrag() {
  if (drag.value) {
    drag.value = null
    clearSelection()
  }
}
function moveSelection(event: KeyboardEvent, offset: number) {
  const last = visible.value.length - 1
  active.value = Math.max(0, Math.min(last, (active.value ?? last) + offset))
  hoveredBank.value = null
  const svg = event.currentTarget as SVGSVGElement
  const matrix = svg.getScreenCTM()
  if (matrix && selected.value) {
    const point = new DOMPoint(x(active.value), y(selected.value.totalRub)).matrixTransform(matrix)
    positionTooltip(svg, point.x, point.y)
  }
}
const axisAmount = new Intl.NumberFormat('ru-RU', { notation: 'compact', maximumFractionDigits: 1 })
const detailAmount = new Intl.NumberFormat('ru-RU', { style: 'currency', currency: 'RUB' })
const axisDate = new Intl.DateTimeFormat('ru-RU', { month: 'short', year: '2-digit' })
const shortDate = new Intl.DateTimeFormat('ru-RU', { day: 'numeric', month: 'short' })
const detailDate = new Intl.DateTimeFormat('ru-RU', { day: 'numeric', month: 'long', year: 'numeric' })
const localDate = (date: string) => new Date(`${date}T12:00:00`)
</script>

<template>
  <section class="card history" aria-labelledby="balance-history-title" :aria-busy="loading">
    <header class="card-head">
      <div>
        <h2 id="balance-history-title" class="card-title">Динамика остатков</h2>
        <p class="card-hint">На конец дня · ≈ оценка по операциям</p>
      </div>
      <div class="history-controls">
        <SelectButton :model-value="customPeriod ? null : range" :options="periods" option-label="label" option-value="value"
          :allow-empty="false" size="small" aria-label="Период графика" @update:model-value="selectPreset" />
        <DatePicker :model-value="customDates" selection-mode="range" :max-date="today" :manual-input="false"
          date-format="dd.mm.yy" placeholder="Выбрать даты" show-icon show-clear hide-on-range-selection size="small"
          aria-label="Свой период графика" @update:model-value="selectDates" />
      </div>
    </header>
    <Skeleton v-if="loading" height="clamp(130px, 29vw, 280px)" aria-label="Загружаем историю остатков" />
    <div v-else-if="error" class="history-error">
      <Message severity="error">{{ error }}</Message>
      <Button label="Повторить" severity="secondary" size="small" @click="retry++" />
    </div>
    <p v-else-if="!selected" class="card-hint">За этот период нет данных об остатках.</p>
    <template v-else>
      <div class="history-summary">
        <strong class="mono">{{ selected.approximate ? '≈ ' : '' }}{{ detailAmount.format(selected.totalRub) }}</strong>
        <span>{{ detailDate.format(localDate(selected.date)) }}</span>
        <span v-if="selected.missing" class="missing">Без курса: {{ selected.missing }}</span>
      </div>
      <div class="history-chart">
        <svg :viewBox="`0 0 ${width} ${height}`" role="img" tabindex="0"
          aria-label="Остатки по дням и банкам. Протяните по графику, чтобы приблизить период. Стрелки меняют дату."
          @pointermove="movePointer" @pointerdown="startDrag" @pointerup="finishDrag"
          @pointercancel="cancelDrag" @lostpointercapture="cancelDrag"
          @pointerleave="!drag && $event.pointerType !== 'touch' && clearSelection()"
          @blur="clearSelection" @keydown.esc="cancelDrag(); clearSelection()"
          @keydown.left.prevent="moveSelection($event, -1)" @keydown.right.prevent="moveSelection($event, 1)">
          <line v-for="tick in 5" :key="tick" :x1="pad.left" :x2="width - pad.right" :y1="y(min + (max - min) * (tick - 1) / 4)" :y2="y(min + (max - min) * (tick - 1) / 4)" class="grid" />
          <text v-for="tick in 5" :key="`label-${tick}`" :x="pad.left - 8" :y="y(min + (max - min) * (tick - 1) / 4) + 4" text-anchor="end">{{ axisAmount.format(min + (max - min) * (tick - 1) / 4) }}</text>
          <path v-for="series in areas" :key="series.id" :d="series.path" :fill="series.color"
            :data-bank-id="series.id" class="bank-area" :class="{ highlighted: hoveredBank === series.id }" />
          <path :d="totalPath" class="total-line" />
          <rect v-if="brush" :x="brush.x" :y="pad.top" :width="brush.width" :height="height - pad.top - pad.bottom" class="brush" />
          <line v-if="active != null" :x1="x(active)" :x2="x(active)" :y1="pad.top" :y2="height - pad.bottom" class="cursor" />
          <circle :cx="x(active ?? visible.length - 1)" :cy="y(selected.totalRub)" r="4" class="marker" />
          <text v-for="tick in tickLabels" :key="tick.index" :x="x(tick.index)" :y="height - 7"
            :text-anchor="tick.index === 0 ? 'start' : tick.index === visible.length - 1 ? 'end' : 'middle'">
            {{ tick.label }}
          </text>
        </svg>
        <div v-if="tooltipPosition" class="history-tooltip" :style="tooltipPosition">
          <div class="tooltip-total">
            <span>{{ shortDate.format(localDate(selected.date)) }}</span>
            <strong class="mono">{{ selected.approximate ? '≈ ' : '' }}{{ detailAmount.format(selected.totalRub) }}</strong>
          </div>
          <ul v-if="legend.length">
            <li v-for="bank in legend" :key="bank.bankId" class="legend" :class="{ highlighted: hoveredBank === bank.bankId }">
              <i :style="{ background: bank.color }" />
              <span>{{ bank.label }}</span>
              <strong class="mono">{{ detailAmount.format(bank.amountRub) }}</strong>
            </li>
          </ul>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.history { display: grid; gap: 12px; min-width: 0; }
.history .card-head { justify-content: space-between; align-items: center; flex-wrap: wrap; margin-bottom: 0; }
.history-controls { display: flex; align-items: center; flex-wrap: wrap; gap: var(--sp-2); }
.history-controls :deep(.p-selectbutton) { flex-wrap: wrap; }
.history-controls :deep(.p-datepicker) { width: min(100%, 16rem); }
.history-summary { display: flex; flex-wrap: wrap; gap: 4px 12px; align-items: baseline; color: var(--text-muted); font-size: var(--fs-sm); }
.history-summary strong { color: var(--text); font-size: var(--fs-xl); }
.history-error { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.history-chart { position: relative; min-width: 0; }
svg { display: block; width: 100%; max-height: 330px; cursor: crosshair; outline: none; touch-action: pan-y; user-select: none; }
svg:focus-visible { outline: 2px solid var(--accent); border-radius: var(--radius-sm); }
svg :is(text, line, .total-line, .marker) { pointer-events: none; }
svg text { fill: var(--text-muted); font-size: 14px; }
.grid { stroke: var(--border); stroke-width: 1; }
.total-line { fill: none; stroke-linejoin: round; stroke-linecap: round; }
.bank-area { fill-opacity: .32; }
.bank-area.highlighted { fill-opacity: .62; }
.total-line { stroke: var(--accent); stroke-width: 2.5; }
.marker { fill: var(--accent); }
.cursor { stroke: var(--text-muted); stroke-dasharray: 3 3; }
.brush { fill: var(--accent); fill-opacity: .16; stroke: var(--accent); pointer-events: none; }
.history-tooltip {
  position: absolute;
  z-index: 2;
  pointer-events: none;
  width: max-content;
  max-width: min(17rem, calc(100% - 12px));
  padding: var(--sp-2);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--bg-surface);
  box-shadow: 0 4px 16px rgb(0 0 0 / .12);
  font-size: var(--fs-xs);
}
.tooltip-total { display: flex; justify-content: space-between; gap: var(--sp-3); padding: 2px 6px; }
.history-tooltip ul { list-style: none; margin: 4px 0 0; padding: 0; }
.legend { display: grid; grid-template-columns: 8px 1fr auto; align-items: center; gap: 6px; padding: 3px 6px; color: var(--text-muted); }
.legend strong, .legend.highlighted { color: var(--text); }
.legend.highlighted { background: var(--accent-light); border-radius: var(--radius-sm); }
.legend i { width: 8px; height: 8px; border-radius: 50%; }
.missing { color: var(--warn); }
@media (max-width: 600px) {
  svg text { font-size: 20px; }
}
</style>
