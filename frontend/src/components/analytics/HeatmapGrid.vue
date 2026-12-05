<script setup lang="ts">
import { computed, shallowRef } from 'vue'
import type { HeatmapRow, StatsGranularity, HeatmapDirection } from '../../api/stats'
import { formatAmount, pluralizeRu } from '../../utils/format'
import { isoDate } from '../../utils/dates'
import type { PaletteKey } from '../../utils/heatPalettes'
import { heatColor, legendStops } from '../../utils/heatPalettes'

/**
 * Выбранная ячейка/период: category === undefined → выбран весь период (колонка);
 * group — выбрана ячейка строки группы (все её категории).
 */
export type HeatmapSelection = { periodIndex: number; category: string | null | undefined; group?: string | null }

const props = defineProps<{
  rows: HeatmapRow[]
  /** Полная сетка колонок (включая пустые бакеты). */
  periods: Date[]
  granularity: StatsGranularity
  /** DEBIT/CREDIT — последовательная шкала, ALL — знаковое нетто на дивергентной. */
  direction: HeatmapDirection
  paletteKey: PaletteKey
  /** ROW — интенсивность в пределах категории, GLOBAL — общая шкала. */
  normalization: 'ROW' | 'GLOBAL'
  /** Текущий выбор (для подсветки); null — ничего не выбрано. */
  selected: HeatmapSelection | null
}>()

const emit = defineEmits<{
  /** Клик по ячейке: категория × период. */
  selectCell: [payload: { category: string | null; periodIndex: number; periodLabel: string }]
  /** Клик по ячейке группы: все категории группы × период. */
  selectGroupCell: [payload: { group: string; categories: string[]; periodIndex: number; periodLabel: string }]
  /** Клик по шапке/итогу колонки: весь период. */
  selectPeriod: [payload: { periodIndex: number; periodLabel: string }]
}>()

/**
 * Минимальная ширина колонки под подпись с суммой. На месяцах колонок мало и они и так
 * широкие; на неделях и днях без явного минимума «1,2К» не помещается — поэтому сетка
 * становится шире области и уезжает в горизонтальный скролл, но суммы остаются видны.
 */
const CELL_MIN_WIDTH: Record<StatsGranularity, number> = { MONTH: 44, WEEK: 46, DAY: 46 }

interface Cell {
  amount: number
  count: number
  bg: string
  color: string
  label: string
  title: string
}

interface Row {
  key: string
  /** Категория как в данных (null — «Без категории»); нужна для клика/подсветки. */
  category: string | null
  name: string
  total: number
  count: number
  cells: (Cell | null)[]
}

/**
 * Группа категорий (Еда, Транспорт, …) — строка по умолчанию: ~15 строк вместо 50, глаз не
 * теряется. Категории группы раскрываются по клику. Группа из одной категории (и «Без
 * категории») не раскрывается (single): кликается как сама категория.
 */
interface GroupRow extends Row {
  group: string
  /** У single-группы — её единственная категория, если называется иначе, чем группа. */
  subtitle: string | null
  categories: string[]
  children: Row[]
  single: boolean
}

function cellColor(t: number) {
  return heatColor(props.paletteKey, props.direction, t)
}

function compact(n: number): string {
  const abs = Math.abs(n)
  if (abs >= 1_000_000) return `${(abs / 1_000_000).toFixed(1).replace('.', ',')}М`
  if (abs >= 10_000) return `${Math.round(abs / 1000)}К`
  if (abs >= 1_000) return `${(abs / 1000).toFixed(1).replace('.', ',')}К`
  return String(Math.round(abs))
}

/** В режиме «Всё» суммы знаковые — без явного знака нетто читается неверно. */
function signed(n: number, format: (v: number) => string): string {
  if (props.direction !== 'ALL') return format(n)
  if (n === 0) return format(0)
  return `${n < 0 ? '−' : '+'}${format(n)}`
}

function periodTitle(d: Date): string {
  if (props.granularity === 'MONTH') {
    return d.toLocaleDateString('ru-RU', { month: 'long', year: 'numeric' }).replace(' г.', '')
  }
  const full = d.toLocaleDateString('ru-RU', { day: 'numeric', month: 'long', year: 'numeric' }).replace(' г.', '')
  return props.granularity === 'WEEK' ? `неделя с ${full}` : full
}

const columnLabels = computed(() =>
  props.periods.map((d, i) => {
    if (props.granularity === 'MONTH') {
      const month = d.toLocaleDateString('ru-RU', { month: 'short' }).replace('.', '')
      return i === 0 || d.getMonth() === 0 ? `${month} ${String(d.getFullYear() % 100).padStart(2, '0')}` : month
    }
    if (props.granularity === 'WEEK') {
      return d.toLocaleDateString('ru-RU', { day: '2-digit', month: '2-digit' })
    }
    return i === 0 || d.getDate() === 1
      ? d.toLocaleDateString('ru-RU', { day: 'numeric', month: '2-digit' })
      : String(d.getDate())
  })
)

const UNCATEGORIZED = 'Без категории'

interface SourceRow {
  key: string
  category: string | null
  name: string
  total: number
  count: number
  byPeriod: Map<string, { amount: number; count: number }>
}

/** Категории, сложенные в группы; группы и категории внутри — по |итогу| по убыванию. */
const grouped = computed(() => {
  const groups = new Map<string, { group: string; single: boolean; rows: SourceRow[] }>()
  for (const row of props.rows) {
    const group = row.category === null ? UNCATEGORIZED : row.group ?? row.category
    const entry = groups.get(group) ?? { group, single: false, rows: [] }
    entry.rows.push({
      key: row.category ?? '∅',
      category: row.category,
      name: row.category ?? UNCATEGORIZED,
      total: row.total,
      count: row.count,
      byPeriod: new Map(row.cells.map(c => [c.periodStart, { amount: c.amount, count: c.count }]))
    })
    groups.set(group, entry)
  }
  return [...groups.values()].map(g => {
    const byPeriod = new Map<string, { amount: number; count: number }>()
    for (const r of g.rows) {
      for (const [key, c] of r.byPeriod) {
        const acc = byPeriod.get(key) ?? { amount: 0, count: 0 }
        byPeriod.set(key, { amount: acc.amount + c.amount, count: acc.count + c.count })
      }
    }
    const rows = [...g.rows].sort((a, b) => Math.abs(b.total) - Math.abs(a.total))
    const single = rows.length === 1
    const head: SourceRow = {
      key: `g:${g.group}`,
      category: single ? rows[0].category : null,
      name: g.group,
      total: rows.reduce((sum, r) => sum + r.total, 0),
      count: rows.reduce((sum, r) => sum + r.count, 0),
      byPeriod
    }
    return { group: g.group, single, head, rows }
  }).sort((a, b) => Math.abs(b.head.total) - Math.abs(a.head.total))
})

const expanded = shallowRef<Set<string>>(new Set())

function toggleGroup(group: string) {
  const next = new Set(expanded.value)
  if (next.has(group)) next.delete(group)
  else next.add(group)
  expanded.value = next
}

const allExpanded = computed(() =>
  grouped.value.filter(g => !g.single).every(g => expanded.value.has(g.group))
)

function toggleAll() {
  expanded.value = allExpanded.value ? new Set() : new Set(grouped.value.filter(g => !g.single).map(g => g.group))
}

function maxOf(rows: SourceRow[]): number {
  return Math.max(0, ...rows.flatMap(r => [...r.byPeriod.values()].map(c => Math.abs(c.amount))))
}

/**
 * Общая шкала — своя у групп и у категорий: группа всегда крупнее своих категорий, и на одной
 * шкале раскрытые категории выцвели бы.
 */
const groupMax = computed(() => maxOf(grouped.value.map(g => g.head)))
const categoryMax = computed(() => maxOf(grouped.value.flatMap(g => g.rows)))

function toRow(source: SourceRow, globalMax: number): Row {
  const keys = props.periods.map(isoDate)
  const max = props.normalization === 'ROW' ? maxOf([source]) : globalMax
  return {
    key: source.key,
    category: source.category,
    name: source.name,
    total: source.total,
    count: source.count,
    cells: keys.map((key, i) => {
      const cell = source.byPeriod.get(key)
      if (!cell || cell.amount === 0) return null
      // корень сжимает выбросы: разница между «мало» и «средне» остаётся видимой
      const magnitude = max > 0 ? Math.sqrt(Math.abs(cell.amount) / max) : 0
      // знак выбирает ветвь дивергентной шкалы (в остальных режимах суммы неотрицательны)
      const t = cell.amount < 0 ? -magnitude : magnitude
      const ops = `${cell.count} ${pluralizeRu(cell.count, ['операция', 'операции', 'операций'])}`
      return {
        amount: cell.amount,
        count: cell.count,
        ...cellColor(t),
        label: signed(cell.amount, compact),
        title: `${source.name} — ${periodTitle(props.periods[i])}\n${signed(cell.amount, formatAmount)} ₽ · ${ops}`
      }
    })
  }
}

const grid = computed<GroupRow[]>(() =>
  grouped.value.map(g => ({
    ...toRow(g.head, g.single ? categoryMax.value : groupMax.value),
    group: g.group,
    subtitle: g.single && g.rows[0].name !== g.group ? g.rows[0].name : null,
    categories: g.rows.flatMap(r => (r.category === null ? [] : [r.category])),
    single: g.single,
    children: g.single ? [] : g.rows.map(r => toRow(r, categoryMax.value))
  }))
)

function onGroupCell(row: GroupRow, i: number) {
  const periodLabel = periodTitle(props.periods[i])
  if (row.single) emit('selectCell', { category: row.category, periodIndex: i, periodLabel })
  else emit('selectGroupCell', { group: row.group, categories: row.categories, periodIndex: i, periodLabel })
}

const columnTotals = computed<number[]>(() => {
  const keys = props.periods.map(isoDate)
  const totals = new Map<string, number>(keys.map(k => [k, 0]))
  for (const row of props.rows) {
    for (const cell of row.cells) {
      totals.set(cell.periodStart, (totals.get(cell.periodStart) ?? 0) + cell.amount)
    }
  }
  return keys.map(k => totals.get(k) ?? 0)
})

const legend = computed(() => legendStops(props.paletteKey, props.direction))

const legendHint = computed(() =>
  props.normalization === 'ROW'
    ? 'интенсивность — в пределах своей категории'
    : 'единая шкала для всех категорий'
)

/** Ячейка выбрана: выбор — по конкретной категории и совпадает с этой строкой/колонкой. */
function isCellSelected(rowCategory: string | null, i: number): boolean {
  const s = props.selected
  return !!s && !s.group && s.category !== undefined && s.periodIndex === i && s.category === rowCategory
}

function isGroupCellSelected(row: GroupRow, i: number): boolean {
  if (row.single) return isCellSelected(row.category, i)
  const s = props.selected
  return !!s && s.group === row.group && s.periodIndex === i
}

/** Выбран весь период (колонка) — подсвечиваем всю колонку. */
function isColSelected(i: number): boolean {
  const s = props.selected
  return !!s && s.category === undefined && s.periodIndex === i
}
</script>

<template>
  <div class="heatmap-scroll">
    <div
      class="heatmap"
      :class="`g-${granularity.toLowerCase()}`"
      :style="{ gridTemplateColumns: `240px repeat(${periods.length}, minmax(${CELL_MIN_WIDTH[granularity]}px, 1fr))` }"
    >
      <!-- шапка -->
      <div class="corner sticky-col">
        Категория
        <button type="button" class="expand-all" @click="toggleAll">{{ allExpanded ? 'свернуть' : 'раскрыть все' }}</button>
      </div>
      <div
        v-for="(label, i) in columnLabels"
        :key="`h-${i}`"
        class="col-header clickable"
        :class="{ 'col-selected': isColSelected(i) }"
        :title="`${periodTitle(periods[i])}\nклик — все категории за период`"
        @click="emit('selectPeriod', { periodIndex: i, periodLabel: periodTitle(periods[i]) })"
      >{{ label }}</div>

      <!-- строки: группа, под ней (если раскрыта) её категории -->
      <template v-for="row in grid" :key="row.key">
        <div
          class="row-header sticky-col group-header"
          :class="{ clickable: !row.single }"
          :title="row.single ? row.name : 'Показать категории группы'"
          @click="!row.single && toggleGroup(row.group)"
        >
          <span class="row-name">
            <i v-if="!row.single" class="pi chevron" :class="expanded.has(row.group) ? 'pi-chevron-down' : 'pi-chevron-right'" />
            <span v-else class="chevron-space" />{{ row.name }}
            <span v-if="row.subtitle" class="row-subtitle">· {{ row.subtitle }}</span>
          </span>
          <span class="row-total">{{ signed(row.total, formatAmount) }} ₽</span>
        </div>
        <div
          v-for="(cell, i) in row.cells"
          :key="`${row.key}-${i}`"
          class="cell"
          :class="{ empty: !cell, clickable: !!cell, 'cell-selected': isGroupCellSelected(row, i), 'col-selected': isColSelected(i) }"
          :style="cell ? { background: cell.bg, color: cell.color } : undefined"
          :title="cell?.title"
          @click="cell && onGroupCell(row, i)"
        >
          <span v-if="cell" class="cell-label">{{ cell.label }}</span>
        </div>

        <template v-if="expanded.has(row.group)">
          <template v-for="child in row.children" :key="child.key">
            <div class="row-header sticky-col child-header">
              <span class="row-name" :title="child.name">{{ child.name }}</span>
              <span class="row-total">{{ signed(child.total, formatAmount) }} ₽</span>
            </div>
            <div
              v-for="(cell, i) in child.cells"
              :key="`${child.key}-${i}`"
              class="cell child-cell"
              :class="{ empty: !cell, clickable: !!cell, 'cell-selected': isCellSelected(child.category, i), 'col-selected': isColSelected(i) }"
              :style="cell ? { background: cell.bg, color: cell.color } : undefined"
              :title="cell?.title"
              @click="cell && emit('selectCell', { category: child.category, periodIndex: i, periodLabel: periodTitle(periods[i]) })"
            >
              <span v-if="cell" class="cell-label">{{ cell.label }}</span>
            </div>
          </template>
        </template>
      </template>

      <!-- итоги по колонкам -->
      <div class="footer-header sticky-col">Итого</div>
      <div
        v-for="(total, i) in columnTotals"
        :key="`t-${i}`"
        class="footer-cell clickable"
        :class="{ 'col-selected': isColSelected(i) }"
        :title="`${periodTitle(periods[i])}\n${signed(total, formatAmount)} ₽\nклик — все категории за период`"
        @click="emit('selectPeriod', { periodIndex: i, periodLabel: periodTitle(periods[i]) })"
      >
        <span v-if="total !== 0">{{ signed(total, compact) }}</span>
      </div>
    </div>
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
.heatmap-scroll {
  overflow-x: auto;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--bg-surface);
}

.heatmap {
  display: grid;
  min-width: fit-content;
}

.sticky-col {
  position: sticky;
  left: 0;
  z-index: 1;
  background: var(--bg-surface);
  border-right: 1px solid var(--border);
}

.corner,
.col-header {
  padding: 8px 6px;
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-muted);
  border-bottom: 1px solid var(--border);
  white-space: nowrap;
}

.corner { padding-left: 12px; }
.col-header { text-align: center; overflow: hidden; text-overflow: clip; }

.row-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 0 10px 0 12px;
  min-height: 32px;
  font-size: var(--fs-base);
}

.row-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.group-header .row-name { font-weight: 600; }
.chevron { font-size: 10px; margin-right: 6px; color: var(--text-muted); }
.chevron-space { display: inline-block; width: 15px; }
.row-subtitle { font-weight: 400; font-size: var(--fs-xs); color: var(--text-muted); }

/* Категории под раскрытой группой — с отступом и чуть ниже. */
.child-header {
  padding-left: 33px;
  min-height: 28px;
  background: color-mix(in srgb, var(--bg) 60%, var(--bg-surface));
}
.child-header .row-name { font-size: var(--fs-sm); }
.child-cell { min-height: 28px; }

.expand-all {
  margin-left: 8px;
  border: none;
  background: none;
  padding: 0;
  font: inherit;
  font-weight: 500;
  color: var(--accent);
  cursor: pointer;
}

.row-total {
  flex-shrink: 0;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.cell {
  min-height: 32px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--bg-surface);
  border-radius: 4px;
  cursor: default;
  position: relative;
}

.cell.empty { background: var(--bg-surface); }

.clickable { cursor: pointer; }
.cell.clickable:hover { outline: 2px solid var(--text-muted); outline-offset: -2px; }
.col-header.clickable:hover,
.footer-cell.clickable:hover { color: var(--text); }

/* Выбранная ячейка (категория × период). */
.cell-selected { outline: 2px solid var(--accent); outline-offset: -2px; z-index: 2; }

/* Выбран весь период: рамка на каждой ячейке колонки + акцент на шапке/итоге. */
.cell.col-selected { box-shadow: inset 0 0 0 1px var(--accent); }
.col-header.col-selected,
.footer-cell.col-selected {
  color: var(--accent);
  box-shadow: inset 0 -2px 0 var(--accent);
}

.cell-label {
  font-size: var(--fs-xs);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  overflow: hidden;
}

/* На узких колонках подпись мельче — иначе «1,2К» не помещается по ширине. */
.g-week .cell-label,
.g-day .cell-label { font-size: 11px; letter-spacing: -0.02em; }

.footer-header,
.footer-cell {
  border-top: 1px solid var(--border);
  padding: 8px 6px;
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.footer-header {
  padding-left: 12px;
}

.footer-cell { text-align: center; white-space: nowrap; overflow: hidden; }
.g-week .footer-cell,
.g-day .footer-cell { font-size: 11px; padding: 8px 2px; letter-spacing: -0.02em; }

.legend {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 10px;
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
