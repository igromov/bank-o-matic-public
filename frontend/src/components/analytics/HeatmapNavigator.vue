<script setup lang="ts">
import { computed, shallowRef, useTemplateRef } from 'vue'
import { addDays, daysBetween, endOfMonth, startOfMonth } from '../../utils/dates'
import { formatAmount } from '../../utils/format'
import type { RangePreset, OverviewBar } from '../../composables/useHeatmap'
import { RANGE_PRESETS } from '../../composables/useHeatmap'

/**
 * Навигатор периода: обзорная полоса со всей историей трат и окно с двумя ручками поверх неё
 * (overview + detail — карта показывает то, что попало в окно).
 *
 * Полоса нужна не как украшение: без неё не видно, где вообще есть данные, а выписки
 * импортируются с лагом — окно легко увести в пустоту. Столбики помесячные независимо от
 * гранулярности карты: обзор должен быть стабильным, пока переключают детализацию.
 *
 * Во время перетаскивания диапазон живёт локально ([dragged]) и наружу уходит только на
 * pointerup — иначе каждый пиксель протяжки перезапрашивал бы карту.
 */

const props = defineProps<{
  bars: OverviewBar[]
  /** Границы полосы (границы данных). */
  min: Date
  max: Date
  /** Текущее окно, включительно с обоих концов. */
  from: Date
  to: Date
  preset: RangePreset
  loading?: boolean
}>()

const emit = defineEmits<{
  'update:range': [payload: { from: Date; to: Date }]
  'update:preset': [value: RangePreset]
}>()

const trackEl = useTemplateRef<HTMLElement>('track')

const totalDays = computed(() => Math.max(1, daysBetween(props.min, props.max)))

/** Локальное окно во время протяжки; null — показываем то, что пришло сверху. */
const dragged = shallowRef<{ from: Date; to: Date } | null>(null)
const active = computed(() => dragged.value ?? { from: props.from, to: props.to })

/** Смещение даты от левого края полосы в днях. */
function offset(d: Date): number {
  return daysBetween(props.min, d) - 1
}

function pct(days: number): number {
  return (days / totalDays.value) * 100
}

const windowStyle = computed(() => {
  const left = pct(offset(active.value.from))
  const right = pct(offset(active.value.to) + 1)
  return { left: `${left}%`, width: `${Math.max(right - left, 0.5)}%` }
})

const barMax = computed(() => Math.max(0, ...props.bars.map(b => Math.abs(b.amount))))

const columns = computed(() =>
  props.bars.map(bar => {
    const end = endOfMonth(bar.start)
    const left = pct(offset(bar.start))
    const width = pct(offset(end) + 1) - left
    // Линейная высота от нуля: это столбчатая диаграмма, и сглаживание корнем здесь врало —
    // месяцы, отличающиеся в 18 раз, вставали почти вровень и полоса читалась сплошным блоком.
    const ratio = barMax.value > 0 ? Math.abs(bar.amount) / barMax.value : 0
    return {
      key: `${bar.start.getFullYear()}-${bar.start.getMonth()}`,
      start: bar.start,
      end,
      style: { left: `${left}%`, width: `${width}%` },
      barStyle: { height: `${bar.amount === 0 ? 0 : Math.max(ratio * 100, 4)}%` },
      inside: bar.start <= active.value.to && end >= active.value.from,
      title: `${monthLabel(bar.start)}\n${formatAmount(Math.abs(bar.amount))} ₽\nклик — показать этот месяц, протяжка — произвольный период`
    }
  })
)

/** Подписи лет: 1 января каждого года, если оно не липнет к левому краю. */
const ticks = computed(() => {
  const result: { year: number; left: number }[] = []
  for (let year = props.min.getFullYear(); year <= props.max.getFullYear(); year++) {
    const jan = new Date(year, 0, 1)
    if (jan < props.min || jan > props.max) continue
    if (offset(jan) < 20) continue
    result.push({ year, left: pct(offset(jan)) })
  }
  return result
})

function monthLabel(d: Date): string {
  return d.toLocaleDateString('ru-RU', { month: 'long', year: 'numeric' }).replace(' г.', '')
}

function dayLabel(d: Date): string {
  return d.toLocaleDateString('ru-RU', { day: 'numeric', month: 'short', year: 'numeric' }).replace(' г.', '')
}

const rangeLabel = computed(() => `${dayLabel(active.value.from)} — ${dayLabel(active.value.to)}`)

const lengthLabel = computed(() => {
  const days = daysBetween(active.value.from, active.value.to)
  if (days < 62) return `${days} дн`
  const months = Math.round(days / 30.44)
  if (months < 24) return `${months} мес`
  const years = (months / 12).toFixed(1).replace('.0', '').replace('.', ',')
  return `${years} г`
})

// ─── Перетаскивание ──────────────────────────────────────────────────

type DragMode =
  | { kind: 'FROM' }
  | { kind: 'TO' }
  | { kind: 'PAN'; anchor: Date; grab: number; length: number }
  | { kind: 'NEW'; anchor: Date }

function clampDay(d: Date): Date {
  if (d < props.min) return props.min
  if (d > props.max) return props.max
  return d
}

function dateAt(clientX: number): Date {
  const rect = trackEl.value?.getBoundingClientRect()
  if (!rect || rect.width === 0) return props.min
  const ratio = (clientX - rect.left) / rect.width
  const day = Math.floor(ratio * totalDays.value)
  return addDays(props.min, Math.min(Math.max(day, 0), totalDays.value - 1))
}

function resolve(mode: DragMode, clientX: number): { from: Date; to: Date } {
  const d = dateAt(clientX)
  switch (mode.kind) {
    case 'FROM':
      return { from: d <= props.to ? d : props.to, to: props.to }
    case 'TO':
      return { from: props.from, to: d >= props.from ? d : props.from }
    case 'NEW':
      return mode.anchor <= d ? { from: mode.anchor, to: d } : { from: d, to: mode.anchor }
    case 'PAN': {
      const start = Math.min(Math.max(offset(d) - mode.grab, 0), totalDays.value - mode.length)
      const fromDate = addDays(props.min, start)
      return { from: fromDate, to: addDays(fromDate, mode.length - 1) }
    }
  }
}

/**
 * Оба жеста полосы живут в одном обработчике: [dragged] остаётся null, пока указатель не
 * сдвинулся, поэтому «протяжка = произвольный период» и «клик = целый месяц» различаются
 * по факту движения и не спорят за pointerdown.
 */
function beginDrag(e: PointerEvent, mode: DragMode) {
  e.preventDefault()
  e.stopPropagation()
  const onMove = (ev: PointerEvent) => { dragged.value = resolve(mode, ev.clientX) }
  const onUp = () => {
    window.removeEventListener('pointermove', onMove)
    window.removeEventListener('pointerup', onUp)
    document.body.style.userSelect = ''
    const next = dragged.value
    dragged.value = null
    if (next) {
      if (+next.from !== +props.from || +next.to !== +props.to) emit('update:range', next)
    } else if (mode.kind === 'NEW' || mode.kind === 'PAN') {
      selectMonthAt(mode.anchor)
    }
  }
  window.addEventListener('pointermove', onMove)
  window.addEventListener('pointerup', onUp)
  document.body.style.userSelect = 'none'
}

/**
 * Панорамирование окна. Когда окно уже растянуто на всю полосу (пресет «всё»), двигать его
 * некуда, а перехваченный pointerdown убил бы протяжку — в этом случае начинаем новое выделение.
 */
function startPan(e: PointerEvent) {
  const length = daysBetween(props.from, props.to)
  if (length >= totalDays.value) {
    startNew(e)
    return
  }
  beginDrag(e, {
    kind: 'PAN',
    anchor: dateAt(e.clientX),
    grab: offset(dateAt(e.clientX)) - offset(props.from),
    length
  })
}

function startNew(e: PointerEvent) {
  beginDrag(e, { kind: 'NEW', anchor: dateAt(e.clientX) })
}

/** Клик по полосе без протяжки — показать месяц целиком (самый частый сценарий). */
function selectMonthAt(d: Date) {
  const from = clampDay(startOfMonth(d))
  const to = clampDay(endOfMonth(d))
  if (+from !== +props.from || +to !== +props.to) emit('update:range', { from, to })
}

function onHandleKey(e: KeyboardEvent, which: 'FROM' | 'TO') {
  const step = e.key === 'ArrowLeft' ? -1 : e.key === 'ArrowRight' ? 1 : 0
  if (step === 0) return
  e.preventDefault()
  const delta = step * (e.shiftKey ? 30 : 1)
  if (which === 'FROM') {
    const next = clampDay(addDays(props.from, delta))
    emit('update:range', { from: next <= props.to ? next : props.to, to: props.to })
  } else {
    const next = clampDay(addDays(props.to, delta))
    emit('update:range', { from: props.from, to: next >= props.from ? next : props.from })
  }
}
</script>

<template>
  <div class="navigator" :class="{ loading }">
    <div class="nav-head">
      <span class="nav-range">{{ rangeLabel }}</span>
      <span class="nav-length">{{ lengthLabel }}</span>
      <div class="nav-spacer" />
      <div class="nav-presets">
        <button
          v-for="option in RANGE_PRESETS"
          :key="String(option.value)"
          type="button"
          class="preset"
          :class="{ active: preset === option.value }"
          @click="emit('update:preset', option.value)"
        >
          {{ option.label }}
        </button>
      </div>
    </div>

    <div ref="track" class="nav-track" @pointerdown="startNew">
      <span
        v-for="tick in ticks"
        :key="tick.year"
        class="nav-tick"
        :style="{ left: `${tick.left}%` }"
      >
        <i class="nav-tick-label">{{ tick.year }}</i>
      </span>

      <div
        v-for="column in columns"
        :key="column.key"
        class="nav-col"
        :class="{ inside: column.inside }"
        :style="column.style"
        :title="column.title"
      >
        <span class="nav-bar" :style="column.barStyle" />
      </div>

      <div class="nav-window" :style="windowStyle" @pointerdown="startPan">
        <button
          type="button"
          class="nav-handle left"
          role="slider"
          :aria-label="`Начало периода: ${dayLabel(from)}`"
          @pointerdown="beginDrag($event, { kind: 'FROM' })"
          @keydown="onHandleKey($event, 'FROM')"
        />
        <button
          type="button"
          class="nav-handle right"
          role="slider"
          :aria-label="`Конец периода: ${dayLabel(to)}`"
          @pointerdown="beginDrag($event, { kind: 'TO' })"
          @keydown="onHandleKey($event, 'TO')"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.navigator {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 8px 12px 10px;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--bg-surface);
  transition: opacity 150ms ease;
}

.navigator.loading { opacity: 0.6; }

.nav-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.nav-range {
  font-size: var(--fs-sm);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.nav-length {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.nav-spacer { flex: 1; }

.nav-presets { display: flex; gap: 3px; }

.preset {
  font: inherit;
  font-size: var(--fs-xs);
  font-weight: 500;
  padding: 3px 10px;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: transparent;
  color: var(--text-muted);
  cursor: pointer;
  transition: color 120ms ease, border-color 120ms ease, background 120ms ease;
}

.preset:hover { color: var(--text); border-color: var(--text-muted); }

.preset.active {
  color: #fff;
  background: var(--accent);
  border-color: var(--accent);
}

.nav-track {
  position: relative;
  height: 46px;
  border-radius: 6px;
  background: color-mix(in srgb, var(--bg) 60%, var(--bg-surface));
  cursor: crosshair;
  touch-action: none;
  overflow: hidden;
}

/* Граница года — линия во всю высоту; подпись на подложке, иначе тонет в столбиках. */
.nav-tick {
  position: absolute;
  top: 0;
  bottom: 0;
  border-left: 1px dashed color-mix(in srgb, var(--text-muted) 40%, transparent);
  pointer-events: none;
  z-index: 1;
}

.nav-tick-label {
  position: absolute;
  top: 2px;
  left: 3px;
  padding: 0 3px;
  border-radius: 2px;
  font-size: 11px;
  font-style: normal;
  line-height: 1.4;
  color: var(--text-muted);
  background: color-mix(in srgb, var(--bg-surface) 82%, transparent);
}

.nav-col {
  position: absolute;
  bottom: 0;
  top: 0;
  display: flex;
  align-items: flex-end;
  padding: 0 1px;
  cursor: pointer;
}

.nav-bar {
  width: 100%;
  border-radius: 2px 2px 0 0;
  background: var(--border);
  transition: background 140ms ease;
}

/* Внутри окна столбики окрашены, снаружи приглушены — окно читается даже без рамки. */
.nav-col.inside .nav-bar { background: color-mix(in srgb, var(--accent) 55%, transparent); }
.nav-col:hover .nav-bar { background: var(--accent); }

.nav-window {
  position: absolute;
  top: 0;
  bottom: 0;
  border: 1px solid var(--accent);
  border-radius: 4px;
  background: color-mix(in srgb, var(--accent) 8%, transparent);
  cursor: grab;
  touch-action: none;
}

.nav-window:active { cursor: grabbing; }

.nav-handle {
  position: absolute;
  top: -1px;
  bottom: -1px;
  width: 11px;
  padding: 0;
  border: none;
  border-radius: 3px;
  background: var(--accent);
  cursor: col-resize;
  touch-action: none;
  opacity: 0.85;
  transition: opacity 120ms ease;
}

.nav-handle::after {
  content: '';
  position: absolute;
  left: 50%;
  top: 50%;
  transform: translate(-50%, -50%);
  width: 1px;
  height: 14px;
  background: rgb(255 255 255 / 0.75);
  box-shadow: 2px 0 0 rgb(255 255 255 / 0.75), -2px 0 0 rgb(255 255 255 / 0.75);
}

.nav-handle:hover,
.nav-handle:focus-visible { opacity: 1; }

/* Ручки внутри окна, а не поверх его краёв: иначе на границах полосы их срезает overflow. */
.nav-handle.left { left: 0; }
.nav-handle.right { right: 0; }
</style>
