<script setup lang="ts">
import { computed } from 'vue'
import type { HeatmapRow, HeatmapDirection } from '../../api/stats'
import { formatAmount, pluralizeRu } from '../../utils/format'
import { isoDate } from '../../utils/dates'
import type { PaletteKey } from '../../utils/heatPalettes'
import { heatColor, legendStops } from '../../utils/heatPalettes'

/**
 * Календарная тепловая карта: месяц — блок, день — ячейка с суммой.
 *
 * В отличие от github-полоски здесь у ячейки есть подпись, поэтому она крупнее: сумма дня —
 * это то, ради чего карту и открывают, а «плотность точек» без цифр говорит только о ритме.
 * Данные те же, что у сетки «категория × период» (дневная гранулярность), просто категории
 * внутри дня складываются — заодно бесплатно получаем топ-категорию дня для подсказки.
 */

/** Выбранный день или месяц (ключ — yyyy-MM-dd / yyyy-MM). */
export type CalendarSelection = { kind: 'DAY' | 'MONTH'; key: string }

const props = defineProps<{
  rows: HeatmapRow[]
  /** Полная сетка дней диапазона (включая дни без операций). */
  days: Date[]
  direction: HeatmapDirection
  paletteKey: PaletteKey
  /** ROW — интенсивность в пределах своего месяца, GLOBAL — общая шкала за весь период. */
  normalization: 'ROW' | 'GLOBAL'
  selected: CalendarSelection | null
}>()

const emit = defineEmits<{
  selectDay: [payload: { date: Date; label: string }]
  selectMonth: [payload: { from: Date; to: Date; label: string }]
}>()

const WEEKDAYS = ['пн', 'вт', 'ср', 'чт', 'пт', 'сб', 'вс']

interface DayEntry {
  amount: number
  count: number
  topCategory: string | null
  topAmount: number
}

/** Свёртка категорий внутри дня: сумма, число операций и самая крупная категория. */
const byDay = computed<Map<string, DayEntry>>(() => {
  const map = new Map<string, DayEntry>()
  for (const row of props.rows) {
    for (const cell of row.cells) {
      const entry = map.get(cell.periodStart)
      if (!entry) {
        map.set(cell.periodStart, {
          amount: cell.amount,
          count: cell.count,
          topCategory: row.category,
          topAmount: cell.amount
        })
        continue
      }
      entry.amount += cell.amount
      entry.count += cell.count
      if (Math.abs(cell.amount) > Math.abs(entry.topAmount)) {
        entry.topCategory = row.category
        entry.topAmount = cell.amount
      }
    }
  }
  return map
})

interface CalDay {
  key: string
  date: Date
  day: number
  weekend: boolean
  entry: DayEntry | null
}

interface CalMonth {
  key: string
  label: string
  total: number
  count: number
  from: Date
  to: Date
  /** Пустые ячейки перед первым днём месяца (неделя начинается с понедельника). */
  leading: number
  days: CalDay[]
  max: number
}

const months = computed<CalMonth[]>(() => {
  const buckets = new Map<string, Date[]>()
  for (const d of props.days) {
    const key = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
    const list = buckets.get(key)
    if (list) list.push(d)
    else buckets.set(key, [d])
  }

  return [...buckets.entries()].map(([key, dates]) => {
    const days: CalDay[] = dates.map(date => {
      const dayKey = isoDate(date)
      const weekday = (date.getDay() + 6) % 7
      return {
        key: dayKey,
        date,
        day: date.getDate(),
        weekend: weekday >= 5,
        entry: byDay.value.get(dayKey) ?? null
      }
    })
    const first = dates[0]
    return {
      key,
      label: first.toLocaleDateString('ru-RU', { month: 'long', year: 'numeric' }).replace(' г.', ''),
      total: days.reduce((sum, d) => sum + (d.entry?.amount ?? 0), 0),
      count: days.reduce((sum, d) => sum + (d.entry?.count ?? 0), 0),
      from: first,
      to: dates[dates.length - 1],
      leading: (first.getDay() + 6) % 7,
      days,
      max: Math.max(0, ...days.map(d => Math.abs(d.entry?.amount ?? 0)))
    }
  })
})

const globalMax = computed(() => Math.max(0, ...months.value.map(m => m.max)))

function compact(n: number): string {
  const abs = Math.abs(n)
  if (abs >= 1_000_000) return `${(abs / 1_000_000).toFixed(1).replace('.', ',')}М`
  if (abs >= 10_000) return `${Math.round(abs / 1000)}К`
  if (abs >= 1_000) return `${(abs / 1000).toFixed(1).replace('.', ',')}К`
  return String(Math.round(abs))
}

function signed(n: number, format: (v: number) => string): string {
  if (props.direction !== 'ALL') return format(n)
  if (n === 0) return format(0)
  return `${n < 0 ? '−' : '+'}${format(n)}`
}

function dayStyle(month: CalMonth, day: CalDay) {
  if (!day.entry) return undefined
  const max = props.normalization === 'ROW' ? month.max : globalMax.value
  const magnitude = max > 0 ? Math.sqrt(Math.abs(day.entry.amount) / max) : 0
  const t = day.entry.amount < 0 ? -magnitude : magnitude
  const { bg, color } = heatColor(props.paletteKey, props.direction, t)
  return { background: bg, color }
}

function dayTitle(day: CalDay): string {
  const date = day.date.toLocaleDateString('ru-RU', { day: 'numeric', month: 'long', year: 'numeric' }).replace(' г.', '')
  if (!day.entry) return `${date}\nопераций нет`
  const ops = `${day.entry.count} ${pluralizeRu(day.entry.count, ['операция', 'операции', 'операций'])}`
  const top = day.entry.topCategory ?? 'Без категории'
  return `${date}\n${signed(day.entry.amount, formatAmount)} ₽ · ${ops}\nкрупнейшая категория: ${top}`
}

function dayLabel(day: CalDay): string {
  return day.date.toLocaleDateString('ru-RU', { day: 'numeric', month: 'long', year: 'numeric' }).replace(' г.', '')
}

function isDaySelected(day: CalDay): boolean {
  return props.selected?.kind === 'DAY' && props.selected.key === day.key
}

function isMonthSelected(month: CalMonth): boolean {
  return props.selected?.kind === 'MONTH' && props.selected.key === month.key
}

const legend = computed(() => legendStops(props.paletteKey, props.direction))

const legendHint = computed(() =>
  props.normalization === 'ROW' ? 'интенсивность — в пределах своего месяца' : 'единая шкала за весь период'
)
</script>

<template>
  <div class="calendar">
    <section
      v-for="month in months"
      :key="month.key"
      class="cal-month"
      :class="{ 'month-selected': isMonthSelected(month) }"
    >
      <header
        class="cal-head"
        :title="`${month.label}\n${signed(month.total, formatAmount)} ₽\nклик — все операции месяца`"
        @click="emit('selectMonth', { from: month.from, to: month.to, label: month.label })"
      >
        <span class="cal-title">{{ month.label }}</span>
        <span class="cal-total">{{ signed(month.total, formatAmount) }} ₽</span>
      </header>

      <div class="cal-grid">
        <span v-for="w in WEEKDAYS" :key="w" class="cal-weekday">{{ w }}</span>
        <span v-for="n in month.leading" :key="`pad-${n}`" class="cal-pad" />
        <button
          v-for="day in month.days"
          :key="day.key"
          type="button"
          class="cal-day"
          :class="{ weekend: day.weekend, blank: !day.entry, 'day-selected': isDaySelected(day) }"
          :style="dayStyle(month, day)"
          :title="dayTitle(day)"
          @click="emit('selectDay', { date: day.date, label: dayLabel(day) })"
        >
          <span class="cal-num">{{ day.day }}</span>
          <span v-if="day.entry" class="cal-amount">{{ signed(day.entry.amount, compact) }}</span>
        </button>
      </div>
    </section>
  </div>

  <div class="legend">
    <template v-if="direction === 'ALL'">
      <span class="legend-label">расход</span>
      <span v-for="(bg, i) in legend" :key="i" class="legend-swatch" :style="{ background: bg }" />
      <span class="legend-label">доход</span>
    </template>
    <template v-else>
      <span class="legend-label">меньше</span>
      <span v-for="(bg, i) in legend" :key="i" class="legend-swatch" :style="{ background: bg }" />
      <span class="legend-label">больше</span>
    </template>
    <span class="legend-hint">{{ legendHint }}</span>
  </div>
</template>

<style scoped>
.calendar {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(316px, 1fr));
  gap: 16px;
}

.cal-month {
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--bg-surface);
  padding: 10px 12px 12px;
  transition: box-shadow 140ms ease;
}

.cal-month.month-selected { box-shadow: inset 0 0 0 2px var(--accent); }

.cal-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 8px;
  margin-bottom: 6px;
  border-bottom: 1px solid var(--border);
  cursor: pointer;
}

.cal-head:hover .cal-title { color: var(--accent); }

.cal-title {
  font-size: var(--fs-base);
  font-weight: 600;
  transition: color 120ms ease;
}

.cal-total {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.cal-grid {
  display: grid;
  grid-template-columns: repeat(7, 1fr);
  gap: 3px;
}

.cal-weekday {
  font-size: 11px;
  font-weight: 500;
  color: var(--text-muted);
  text-align: center;
  padding-bottom: 2px;
}

.cal-pad { aspect-ratio: 1; }

.cal-day {
  aspect-ratio: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 1px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: var(--bg);
  color: var(--text-muted);
  font: inherit;
  cursor: pointer;
  padding: 0;
  overflow: hidden;
  transition: outline-color 100ms ease;
  outline: 2px solid transparent;
  outline-offset: -2px;
}

/* Дни без операций — только сетка, чтобы не спорить за внимание с окрашенными. */
.cal-day.blank { background: color-mix(in srgb, var(--bg) 55%, var(--bg-surface)); }
.cal-day.blank.weekend { background: color-mix(in srgb, var(--bg) 85%, var(--bg-surface)); }

.cal-day:hover { outline-color: var(--text-muted); }
.cal-day.day-selected { outline-color: var(--accent); }

.cal-num {
  font-size: 10px;
  line-height: 1;
  opacity: 0.7;
  font-variant-numeric: tabular-nums;
}

.cal-amount {
  font-size: 11px;
  font-weight: 600;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
  white-space: nowrap;
}

.legend {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 14px;
}

.legend-swatch {
  width: 22px;
  height: 10px;
  border-radius: 2px;
}

.legend-label {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  margin: 0 4px;
}

.legend-hint {
  margin-left: 12px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}
</style>
