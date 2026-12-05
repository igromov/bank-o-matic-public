<script setup lang="ts">
/**
 * Карта плиток «категория → получатель» в духе WinDirStat.
 *
 * Ключевое отличие от обычного treemap: знаменатель площади — не сумма трат, а
 * **ожидаемый доход**, растянутый на окно. Поэтому холст читается как диск: траты —
 * файлы, незанятая площадь — свободное место (плитка «Осталось»). Если траты вышли за
 * доход, холст перерастает вьюпорт и уходит в скролл — «диск переполнен».
 *
 * Без заданного дохода вид деградирует в обычный treemap: площадь нормируется на траты.
 */
import { shallowRef, computed, onMounted, onBeforeUnmount, watch, useTemplateRef } from 'vue'
import InputNumber from 'primevue/inputnumber'
import Button from 'primevue/button'
import Popover from 'primevue/popover'
import type { TreemapCell } from '../../api/stats'
import type { Rect, Sized } from '../../utils/treemap'
import { squarify, foldTail } from '../../utils/treemap'
import type { RGB } from '../../utils/heatPalettes'
import { assignCategoryHues, shadeColor, NO_CATEGORY_HUE } from '../../utils/heatPalettes'
import { formatAmountShort, pluralizeRu } from '../../utils/format'

const props = defineProps<{
  cells: TreemapCell[]
  /** Знаменатель площади: доход × длина окна. null — доход не задан. */
  budget: number | null
  /** Длина окна в месяцах (дробная) — коэффициент экстраполяции месячного дохода. */
  budgetMonths: number
  expectedIncome: number | null
  incomeSaving: boolean
  direction: 'DEBIT' | 'CREDIT'
  /** Подсветка плитки, выбранной для правой панели. */
  selected: { category: string | null; merchant: string | null } | null
}>()

const emit = defineEmits<{
  'select-merchant': [{ category: string | null; merchant: string; name: string }]
  'select-category': [{ category: string | null }]
  'update:income': [number | null]
  suggest: []
}>()

/** Ниже этой площади плитка неразличима — такие сворачиваются в «+N мелких». */
const MIN_TILE_AREA = 150
/** Отступ детей от рамки группы и высота её заголовка. */
const GROUP_PAD = 3
const HEADER_H = 20
/** Предел роста холста при перерасходе: дальше скролл теряет смысл, а разметка — вес. */
const MAX_OVERFLOW = 4
/** Перерасход до +15 % вписывается в окно: скролл ради пары процентов только мешает. Дальше холст
 *  растёт от высоты окна плавно, без скачка на пороге. */
const FIT_OVERFLOW = 1.15

const incomePopover = useTemplateRef<InstanceType<typeof Popover>>('incomePopover')

// ─── Размер холста ───────────────────────────────────────────────────

const host = shallowRef<HTMLElement | null>(null)
const width = shallowRef(0)
const baseHeight = shallowRef(0)
let observer: ResizeObserver | null = null

onMounted(() => {
  observer = new ResizeObserver(entries => {
    const box = entries[0].contentRect
    // Целые пиксели и сравнение перед присваиванием: субпиксельное дрожание размера иначе
    // перекладывало бы сотни плиток на каждый кадр.
    const nextWidth = Math.floor(box.width)
    // Базовая высота = высота вьюпорта: при тратах ровно в доход карта занимает его целиком.
    const nextHeight = Math.max(Math.floor(box.height), 320)
    if (nextWidth !== width.value) width.value = nextWidth
    if (nextHeight !== baseHeight.value) baseHeight.value = nextHeight
  })
  if (host.value) observer.observe(host.value)
})

onBeforeUnmount(() => observer?.disconnect())

// ─── Модель ──────────────────────────────────────────────────────────

interface TileNode extends Sized {
  key: string
  category: string | null
  /** null — плитка не кликается: свёрнутый хвост или операции без имени. */
  merchant: string | null
  name: string
  count: number
}

interface GroupNode extends Sized {
  key: string
  category: string | null
  /** true — свёрнутый хвост мелких категорий, внутрь не проваливаемся. */
  folded: boolean
  /** true — псевдоплитка «Осталось» (недоиспользованный доход). */
  rest: boolean
  count: number
  children: TileNode[]
  /** В зуме верхний уровень — сами получатели: здесь лежит их лист. */
  leaf?: TileNode
}

const total = computed(() => props.cells.reduce((sum, cell) => sum + cell.amount, 0))

/** Показываемая площадь: при недоборе — весь доход, при перерасходе — сами траты. */
const shown = computed(() =>
  props.budget !== null && props.budget > total.value ? props.budget : total.value
)

const groups = computed<GroupNode[]>(() => {
  const byCategory = new Map<string | null, GroupNode>()
  for (const cell of props.cells) {
    let group = byCategory.get(cell.category)
    if (!group) {
      group = {
        key: `cat:${cell.category ?? '∅'}`,
        category: cell.category,
        folded: false,
        rest: false,
        value: 0,
        count: 0,
        children: []
      }
      byCategory.set(cell.category, group)
    }
    group.value += cell.amount
    group.count += cell.count
    group.children.push({
      key: `${group.key}/${cell.merchant ?? '∅'}`,
      category: cell.category,
      merchant: cell.merchant,
      name: cell.name ?? 'Без получателя',
      value: cell.amount,
      count: cell.count
    })
  }
  const list = [...byCategory.values()]
  list.forEach(group => group.children.sort((a, b) => b.value - a.value))
  return list.sort((a, b) => b.value - a.value)
})

/** Тон на категорию раздаётся по убыванию суммы — так соседние блоки не сливаются. */
const hues = computed(() => assignCategoryHues(groups.value.map(group => group.category)))

function hueOf(category: string | null): RGB {
  return hues.value.get(category) ?? NO_CATEGORY_HUE
}

// ─── Зум внутрь категории ────────────────────────────────────────────

/** undefined — общий вид; иначе развёрнутая категория (null — «Без категории»). */
const zoom = shallowRef<string | null | undefined>(undefined)

const zoomGroup = computed<GroupNode | null>(() =>
  zoom.value === undefined ? null : groups.value.find(g => g.category === zoom.value) ?? null
)

// Смена фильтров пересобирает набор категорий — раскрытой могло не остаться.
watch(groups, () => {
  if (zoom.value !== undefined && !zoomGroup.value) zoom.value = undefined
})

// ─── Раскладка ───────────────────────────────────────────────────────

interface Canvas {
  height: number
  /** Пикселей площади на рубль — из него же считается порог мелочи. */
  scale: number
}

const canvas = computed<Canvas>(() => {
  const w = width.value
  const base = baseHeight.value
  if (w <= 0 || base <= 0) return { height: 0, scale: 0 }

  // В зуме знаменатель — сама категория: она разворачивается на весь вьюпорт.
  const zoomed = zoomGroup.value
  if (zoomed) return { height: base, scale: zoomed.value > 0 ? (w * base) / zoomed.value : 0 }

  if (props.budget !== null && props.budget > 0) {
    const ratio = shown.value / props.budget
    const height = base * Math.min(Math.max(1, ratio / FIT_OVERFLOW), MAX_OVERFLOW)
    return { height, scale: (w * height) / shown.value }
  }
  return { height: base, scale: total.value > 0 ? (w * base) / total.value : 0 }
})

/** Сумма, ниже которой плитка не заслуживает отдельного места. */
const minValue = computed(() => (canvas.value.scale > 0 ? MIN_TILE_AREA / canvas.value.scale : 0))

/** Верхний уровень: категории (+ «Осталось»), либо получатели одной категории в зуме. */
const topGroups = computed<GroupNode[]>(() => {
  const zoomed = zoomGroup.value
  if (zoomed) {
    return foldMerchants(zoomed.children).map(child => ({
      key: child.key,
      category: child.category,
      folded: child.merchant === null,
      rest: false,
      value: child.value,
      count: child.count,
      children: [],
      leaf: child
    }))
  }

  const folded = foldTail(groups.value, minValue.value, (tail, value) => ({
    key: 'cat:__other__',
    category: null,
    folded: true,
    rest: false,
    value,
    count: tail.reduce((sum, g) => sum + g.count, 0),
    children: []
  }))

  const rest = props.budget !== null ? props.budget - total.value : 0
  if (rest <= 0) return folded
  // «Осталось» не участвует в сортировке — иначе крупный остаток встал бы первым блоком
  // и карта читалась бы как «главная статья расходов — сбережения».
  return [
    ...folded,
    { key: 'rest', category: null, folded: false, rest: true, value: rest, count: 0, children: [] }
  ]
})

function foldMerchants(children: TileNode[]): TileNode[] {
  return foldTail(children, minValue.value, (tail, value) => ({
    key: `${tail[0].key}/__tail__`,
    category: tail[0].category,
    merchant: null,
    name: `+${tail.length} ${pluralizeRu(tail.length, ['получатель', 'получателя', 'получателей'])}`,
    value,
    count: tail.reduce((sum, node) => sum + node.count, 0)
  }))
}

interface RenderGroup {
  key: string
  rect: Rect
  headerHeight: number
  group: GroupNode
  border: string
  tint: string
  ink: string
  title: string
  selected: boolean
}

interface RenderTile {
  key: string
  rect: Rect
  node: TileNode
  bg: string
  color: string
  title: string
  selected: boolean
}

interface Layout {
  groups: RenderGroup[]
  tiles: RenderTile[]
}

const layout = computed<Layout>(() => {
  const w = width.value
  const { height } = canvas.value
  const result: Layout = { groups: [], tiles: [] }
  if (w <= 0 || height <= 0) return result

  const placedGroups = squarify(topGroups.value, { x: 0, y: 0, w, h: height })
  const zoomed = zoomGroup.value !== null

  placedGroups.forEach(({ node: group, ...rect }, index) => {
    const hue: RGB = group.rest ? [176, 172, 164] : hueOf(group.category)
    // Заголовок печатаем только там, где он поместится, иначе он съест саму плитку.
    const headerHeight = !zoomed && !group.rest && rect.h >= 46 && rect.w >= 80 ? HEADER_H : 0

    if (zoomed && group.leaf) {
      // В зуме верхний уровень — уже получатели: рисуем их как обычные плитки.
      const leaf = group.leaf
      const shade = placedGroups.length > 1 ? index / (placedGroups.length - 1) : 0
      const color = shadeColor(hue, shade)
      result.tiles.push({
        key: leaf.key,
        rect,
        node: leaf,
        bg: color.bg,
        color: color.color,
        title: tileTitle(leaf.name, leaf.category, leaf.value, leaf.count),
        selected: leaf.merchant !== null && props.selected?.merchant === leaf.merchant
      })
      return
    }

    result.groups.push({
      key: group.key,
      rect,
      headerHeight,
      group,
      border: `rgba(${hue[0]}, ${hue[1]}, ${hue[2]}, 0.55)`,
      tint: `rgba(${hue[0]}, ${hue[1]}, ${hue[2]}, ${group.rest ? 0.08 : 0.16})`,
      ink: `rgb(${Math.round(hue[0] * 0.62)}, ${Math.round(hue[1] * 0.62)}, ${Math.round(hue[2] * 0.62)})`,
      title: group.rest
        ? `Осталось от дохода: ${formatAmountShort(group.value)} ₽`
        : groupTitle(group),
      selected:
        props.selected !== null &&
        props.selected.merchant === null &&
        props.selected.category === group.category
    })

    if (group.rest || group.folded) return

    const inner: Rect = {
      x: rect.x + GROUP_PAD,
      y: rect.y + Math.max(headerHeight, GROUP_PAD),
      w: rect.w - GROUP_PAD * 2,
      h: rect.h - Math.max(headerHeight, GROUP_PAD) - GROUP_PAD
    }
    if (inner.w < 6 || inner.h < 6) return

    const children = foldMerchants(group.children)
    const placed = squarify(children, inner)
    placed.forEach(({ node, ...childRect }, childIndex) => {
      const shade = placed.length > 1 ? childIndex / (placed.length - 1) : 0
      const color = shadeColor(hue, shade)
      result.tiles.push({
        key: node.key,
        rect: childRect,
        node,
        bg: color.bg,
        color: color.color,
        title: tileTitle(node.name, node.category, node.value, node.count),
        selected: node.merchant !== null && props.selected?.merchant === node.merchant
      })
    })
  })

  return result
})

function share(value: number): string {
  const base = props.budget ?? total.value
  if (base <= 0) return ''
  return ` · ${(value / base * 100).toFixed(1).replace('.', ',')}% ${props.budget !== null ? 'дохода' : 'трат'}`
}

function groupTitle(group: GroupNode): string {
  if (group.folded) return `Мелкие категории: ${formatAmountShort(group.value)} ₽${share(group.value)}`
  const operations = pluralizeRu(group.count, ['операция', 'операции', 'операций'])
  return `${group.category ?? 'Без категории'}\n${formatAmountShort(group.value)} ₽${share(group.value)}\n${group.count} ${operations}`
}

function tileTitle(name: string, category: string | null, value: number, count: number): string {
  const operations = pluralizeRu(count, ['операция', 'операции', 'операций'])
  return `${name}\n${category ?? 'Без категории'}\n${formatAmountShort(value)} ₽${share(value)}\n${count} ${operations}`
}

// ─── Полоса бюджета ──────────────────────────────────────────────────

const overspent = computed(() => props.budget !== null && total.value > props.budget)

/** Доля дохода, занятая тратами (при перерасходе > 1). */
const usedShare = computed(() =>
  props.budget !== null && props.budget > 0 ? total.value / props.budget : 1
)

/**
 * Полоса всегда показывает целиком то, что больше — доход или траты. Иначе при перерасходе
 * сегменты не уместились бы в дорожку и сжались, переврав пропорцию.
 */
const meterFill = computed(() => `${(Math.min(usedShare.value, 1) / Math.max(usedShare.value, 1)) * 100}%`)
const meterOver = computed(() => `${(Math.max(usedShare.value - 1, 0) / Math.max(usedShare.value, 1)) * 100}%`)

const restAmount = computed(() =>
  props.budget === null ? 0 : Math.abs(props.budget - total.value)
)

/** «12,0 мес» — видимый коэффициент экстраполяции месячного дохода на окно. */
const monthsLabel = computed(() => props.budgetMonths.toFixed(1).replace('.', ','))

const capped = computed(() => baseHeight.value > 0 && canvas.value.height >= baseHeight.value * MAX_OVERFLOW - 1)

function onTileClick(tile: RenderTile) {
  if (tile.node.merchant === null) return
  emit('select-merchant', {
    category: tile.node.category,
    merchant: tile.node.merchant,
    name: tile.node.name
  })
}

/** «Осталось» и свёрнутый хвост категорий не сводятся к фильтру — по ним не проваливаемся. */
function onGroupClick(group: GroupNode) {
  if (group.rest || group.folded) return
  emit('select-category', { category: group.category })
}
</script>

<template>
  <div class="tiles">
    <!-- Полоса дохода: то, что на карте выражено площадью, тут сказано числами. -->
    <div class="budget-bar">
      <!-- Доход — настройка, а не главное на экране: кнопка, правка — во всплывающей панели. -->
      <button
        class="income-chip"
        :class="{ unset: expectedIncome === null }"
        type="button"
        title="Ожидаемый месячный доход — знаменатель площади карты"
        @click="incomePopover?.toggle($event)"
      >
        <template v-if="expectedIncome !== null">
          Доход {{ formatAmountShort(expectedIncome) }} ₽/мес
        </template>
        <template v-else>Задать доход</template>
        <i class="pi" :class="incomeSaving ? 'pi-spin pi-spinner' : 'pi-pencil'" />
      </button>
      <Popover ref="incomePopover">
        <div class="income-panel">
          <label class="income-label" for="expected-income">Ожидаемый доход в месяц</label>
          <InputNumber
            input-id="expected-income"
            :model-value="expectedIncome"
            :min="0"
            :max-fraction-digits="0"
            suffix=" ₽"
            placeholder="не задан"
            :step="5000"
            class="income-input"
            @update:model-value="emit('update:income', typeof $event === 'number' ? $event : null)"
          />
          <Button
            icon="pi pi-sparkles"
            label="Взять из данных"
            text
            size="small"
            severity="secondary"
            title="Медиана месячных доходов за последние 6 месяцев"
            @click="emit('suggest')"
          />
          <p class="income-note">
            Площадь карты — этот доход за выбранный период: незанятое — плитка «Осталось»,
            перерасход больше 15 % растит карту вниз.
          </p>
        </div>
      </Popover>

      <div v-if="budget !== null" class="budget-meter" :class="{ over: overspent }">
        <div class="meter-track">
          <div class="meter-fill" :style="{ width: meterFill }" />
          <div v-if="overspent" class="meter-over" :style="{ width: meterOver }" />
        </div>
        <div class="meter-text">
          <b>{{ formatAmountShort(total) }} ₽</b>
          <span>{{ (usedShare * 100).toFixed(0) }}% от {{ formatAmountShort(budget) }} ₽ ({{ monthsLabel }} мес)</span>
          <span :class="overspent ? 'meter-bad' : 'meter-good'">
            {{ overspent ? 'перерасход' : 'осталось' }} {{ formatAmountShort(restAmount) }} ₽
          </span>
        </div>
      </div>
      <span v-else class="budget-hint">
        Доход не задан — плитки нормированы на сами {{ direction === 'CREDIT' ? 'поступления' : 'траты' }}.
      </span>
      <!-- Справа в полосе — то, что страница хочет поставить рядом с картой («как читать»). -->
      <div v-if="$slots.aside" class="budget-aside"><slot name="aside" /></div>
    </div>

    <div v-if="zoomGroup" class="breadcrumb">
      <Button
        icon="pi pi-arrow-left"
        label="Все категории"
        text
        size="small"
        severity="secondary"
        @click="zoom = undefined"
      />
      <span class="crumb-current">
        {{ zoomGroup.category ?? 'Без категории' }} · {{ formatAmountShort(zoomGroup.value) }} ₽
      </span>
    </div>

    <div ref="host" class="canvas-host">
      <div v-if="cells.length === 0 && budget === null" class="tiles-empty">
        Нет операций за выбранный период
      </div>

      <div v-else class="canvas" :style="{ height: canvas.height + 'px' }">
        <div
          v-for="g in layout.groups"
          :key="g.key"
          class="group"
          :class="{ rest: g.group.rest, selected: g.selected }"
          :style="{
            left: g.rect.x + 'px', top: g.rect.y + 'px',
            width: g.rect.w + 'px', height: g.rect.h + 'px',
            borderColor: g.border, background: g.tint
          }"
          :title="g.title"
          @click="onGroupClick(g.group)"
        >
          <div
            v-if="g.headerHeight > 0"
            class="group-head"
            :style="{ height: g.headerHeight + 'px', color: g.ink }"
          >
            <span class="group-name">{{ g.group.folded ? 'Мелкие категории' : (g.group.category ?? 'Без категории') }}</span>
            <span class="group-sum">{{ formatAmountShort(g.group.value) }} ₽</span>
            <button
              v-if="!g.group.folded && g.group.children.length > 1"
              class="group-zoom"
              title="Развернуть категорию"
              @click.stop="zoom = g.group.category"
            ><i class="pi pi-search-plus" /></button>
          </div>
          <span v-else-if="g.group.rest && g.rect.h > 26 && g.rect.w > 90" class="rest-label">
            Осталось {{ formatAmountShort(g.group.value) }} ₽
          </span>
        </div>

        <div
          v-for="t in layout.tiles"
          :key="t.key"
          class="tile"
          :class="{ selected: t.selected, mute: t.node.merchant === null }"
          :style="{
            left: t.rect.x + 'px', top: t.rect.y + 'px',
            width: t.rect.w + 'px', height: t.rect.h + 'px',
            background: t.bg, color: t.color
          }"
          :title="t.title"
          @click="onTileClick(t)"
        >
          <template v-if="t.rect.w >= 48 && t.rect.h >= 18">
            <span class="tile-name">{{ t.node.name }}</span>
            <span v-if="t.rect.h >= 34 && t.rect.w >= 60" class="tile-sum">
              {{ formatAmountShort(t.node.value) }} ₽
            </span>
          </template>
        </div>
      </div>

      <p v-if="capped" class="canvas-note">
        Траты в разы больше дохода — карта обрезана по высоте, пропорции плиток сохранены.
      </p>
    </div>
  </div>
</template>

<style scoped>
.tiles {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  gap: 10px;
}

/* ── Полоса дохода ─────────────────────────────────────────── */

.budget-bar {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
  flex-shrink: 0;
}

.income-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 10px;
  font: inherit;
  font-size: var(--fs-sm);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  color: var(--text);
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  cursor: pointer;
  white-space: nowrap;
}
.income-chip:hover { border-color: var(--text-muted); }
.income-chip .pi { font-size: 11px; color: var(--text-muted); }
.income-chip.unset { color: var(--accent); border-style: dashed; }

.income-panel {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--sp-2);
  width: 260px;
}
.income-label { font-size: var(--fs-sm); font-weight: 500; }
.income-input { width: 100%; }
.income-input :deep(input) { width: 100%; font-variant-numeric: tabular-nums; }
.income-note { font-size: var(--fs-xs); color: var(--text-muted); line-height: 1.5; }

.budget-meter {
  flex: 1;
  min-width: 260px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.meter-track {
  display: flex;
  height: 8px;
  border-radius: 4px;
  background: rgba(0, 0, 0, 0.07);
  overflow: hidden;
}


.meter-fill {
  background: var(--accent);
  transition: width 200ms ease;
}

.budget-meter.over .meter-fill { background: #b8563f; }

.meter-over {
  background: repeating-linear-gradient(45deg, #b8563f, #b8563f 4px, #d98a76 4px, #d98a76 8px);
}

.meter-text {
  display: flex;
  gap: 10px;
  align-items: baseline;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  flex-wrap: wrap;
}

.meter-text b { font-size: var(--fs-sm); color: var(--text); font-variant-numeric: tabular-nums; }
.meter-good { color: var(--accent); }
.meter-bad { color: #b8563f; font-weight: 600; }

.budget-hint { font-size: var(--fs-xs); color: var(--text-muted); }
.budget-aside { margin-left: auto; display: flex; align-items: center; }

/* ── Хлебные крошки зума ───────────────────────────────────── */

.breadcrumb {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.crumb-current { font-size: var(--fs-sm); font-weight: 600; }

/* ── Холст ─────────────────────────────────────────────────── */

.canvas-host {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  /* Место под полосу прокрутки резервируется всегда. Иначе её появление сужает контент,
     ResizeObserver перекладывает карту, полоса исчезает — и вид дрожит в бесконечном цикле.
     По горизонтали полосы нет вовсе: плитки всегда ровно по ширине холста. */
  scrollbar-gutter: stable;
  overflow-x: hidden;
}

.canvas {
  position: relative;
  width: 100%;
}

.group {
  position: absolute;
  border: 1px solid;
  border-radius: 3px;
  box-sizing: border-box;
  cursor: pointer;
  overflow: hidden;
}

.group.rest {
  cursor: default;
  border-style: dashed;
  background-image: repeating-linear-gradient(
    45deg, transparent, transparent 6px,
    rgba(0, 0, 0, 0.035) 6px, rgba(0, 0, 0, 0.035) 12px
  );
  display: flex;
  align-items: center;
  justify-content: center;
}

.group.selected { outline: 2px solid var(--accent); outline-offset: -2px; }

.group-head {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 6px;
  font-size: var(--fs-xs);
  white-space: nowrap;
  overflow: hidden;
}

.group-name {
  overflow: hidden;
  text-overflow: ellipsis;
  font-weight: 600;
}

.group-sum { margin-left: auto; opacity: 0.75; }

/* Видна всегда: плитки получателей перекрывают тело блока, и :hover по нему не срабатывает —
   появляйся лупа по наведению, добраться до неё можно было бы только через шапку. */
.group-zoom {
  border: none;
  background: transparent;
  color: inherit;
  cursor: pointer;
  padding: 0 1px;
  opacity: 0.45;
  transition: opacity 120ms ease;
}

.group-zoom:hover { opacity: 1; }
.group-zoom .pi { font-size: 11px; }

.rest-label {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.tile {
  position: absolute;
  box-sizing: border-box;
  border: 1px solid rgba(255, 255, 255, 0.55);
  border-radius: 2px;
  padding: 2px 4px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  justify-content: center;
  line-height: 1.25;
  cursor: pointer;
  transition: filter 120ms ease;
}

.tile:hover { filter: brightness(1.08); }
.tile.mute { cursor: default; }
.tile.selected { outline: 2px solid var(--text); outline-offset: -2px; z-index: 1; }

.tile-name {
  font-size: var(--fs-xs);
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.tile-sum {
  font-family: var(--font-ui); font-variant-numeric: tabular-nums;
  font-size: var(--fs-xs);
  opacity: 0.85;
  white-space: nowrap;
}

.tiles-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  min-height: 200px;
  color: var(--text-muted);
  font-size: 13px;
}

.canvas-note {
  font-size: 12px;
  color: var(--text-muted);
  padding: 10px 2px 0;
}
</style>
