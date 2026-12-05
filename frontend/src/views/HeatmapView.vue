<script setup lang="ts">
import { shallowRef, computed, onMounted, watch, useTemplateRef } from 'vue'
import SelectButton from 'primevue/selectbutton'
import Select from 'primevue/select'
import MultiSelect from 'primevue/multiselect'
import Button from 'primevue/button'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import Popover from 'primevue/popover'
import { fetchBanks } from '../api/transactions'
import { useTransactionDetails } from '../composables/useTransactionDetails'
import { bankLabel } from '../utils/banks'
import { errorMessage } from '../utils/errors'
import { useHeatmap } from '../composables/useHeatmap'
import { addDays, nextBucket, isoDate } from '../utils/dates'
import { PALETTES } from '../utils/heatPalettes'
import HeatmapGrid from '../components/analytics/HeatmapGrid.vue'
import HeatmapNavigator from '../components/analytics/HeatmapNavigator.vue'
import HeatmapCalendar from '../components/analytics/HeatmapCalendar.vue'
import type { CalendarSelection } from '../components/analytics/HeatmapCalendar.vue'
import HeatmapDrilldownPanel from '../components/analytics/HeatmapDrilldownPanel.vue'
import HeatmapTiles from '../components/analytics/HeatmapTiles.vue'
import FlowSummary from '../components/analytics/FlowSummary.vue'
import HelpHint from '../components/HelpHint.vue'

const viewSettings = useTemplateRef<InstanceType<typeof Popover>>('viewSettings')

const heatmap = useHeatmap()

// Из карточки собран сплит — ячейки и плитки пересчитываются.
watch(useTransactionDetails().structureChanged, () => heatmap.load())

const isCalendar = computed(() => heatmap.view.value === 'CALENDAR')
const isTiles = computed(() => heatmap.view.value === 'TILES')

/** Выбранная для drill-down ячейка/период (правая панель). */
interface Drill {
  /** Подсветка в сетке «категория × период»; null — выбор сделан в календаре. */
  periodIndex: number | null
  /** Подсветка в календаре; null — выбор сделан в сетке. */
  calendar: CalendarSelection | null
  /** undefined — весь период (все категории); иначе категория ячейки (null — «Без категории»). */
  category: string | null | undefined
  /** Ключ получателя — выбор сделан на плитке; null/undefined — фильтра по получателю нет. */
  merchant?: string | null
  /** Ячейка группы: все её категории; category при этом не используется. */
  group?: string | null
  categories?: string[] | null
  label: string
  from: Date
  to: Date
}
const drill = shallowRef<Drill | null>(null)

/** Подсветка выбранной плитки; в других видах не используется. */
const tileSelection = computed(() =>
  drill.value && isTiles.value
    ? { category: drill.value.category ?? null, merchant: drill.value.merchant ?? null }
    : null
)

const gridSelection = computed(() =>
  drill.value && drill.value.periodIndex !== null
    ? { periodIndex: drill.value.periodIndex, category: drill.value.category, group: drill.value.group ?? null }
    : null
)

/** Границы бакета по индексу колонки: [начало, конец включительно]. */
function bucketRange(i: number): { from: Date; to: Date } {
  const from = heatmap.periods.value[i]
  return { from, to: addDays(nextBucket(from, heatmap.effectiveGranularity.value), -1) }
}

function onSelectCell(p: { category: string | null; periodIndex: number; periodLabel: string }) {
  const { from, to } = bucketRange(p.periodIndex)
  drill.value = {
    periodIndex: p.periodIndex,
    calendar: null,
    category: p.category,
    from,
    to,
    label: `${p.category ?? 'Без категории'} · ${p.periodLabel}`
  }
}

function onSelectGroupCell(p: { group: string; categories: string[]; periodIndex: number; periodLabel: string }) {
  const { from, to } = bucketRange(p.periodIndex)
  drill.value = {
    periodIndex: p.periodIndex,
    calendar: null,
    category: undefined,
    group: p.group,
    categories: p.categories,
    from,
    to,
    label: `${p.group} · ${p.periodLabel}`
  }
}

function onSelectPeriod(p: { periodIndex: number; periodLabel: string }) {
  const { from, to } = bucketRange(p.periodIndex)
  drill.value = { periodIndex: p.periodIndex, calendar: null, category: undefined, from, to, label: p.periodLabel }
}

function onSelectDay(p: { date: Date; label: string }) {
  drill.value = {
    periodIndex: null,
    calendar: { kind: 'DAY', key: isoDate(p.date) },
    category: undefined,
    from: p.date,
    to: p.date,
    label: p.label
  }
}

function onSelectMonth(p: { from: Date; to: Date; label: string }) {
  const key = `${p.from.getFullYear()}-${String(p.from.getMonth() + 1).padStart(2, '0')}`
  drill.value = {
    periodIndex: null,
    calendar: { kind: 'MONTH', key },
    category: undefined,
    from: p.from,
    to: p.to,
    label: p.label
  }
}

function onSelectTile(p: { category: string | null; merchant: string; name: string }) {
  drill.value = {
    periodIndex: null,
    calendar: null,
    category: p.category,
    merchant: p.merchant,
    from: heatmap.effectiveFrom.value,
    to: heatmap.effectiveTo.value,
    label: p.name
  }
}

function onSelectTileCategory(p: { category: string | null }) {
  drill.value = {
    periodIndex: null,
    calendar: null,
    category: p.category,
    merchant: null,
    from: heatmap.effectiveFrom.value,
    to: heatmap.effectiveTo.value,
    label: p.category ?? 'Без категории'
  }
}

async function onSuggestIncome() {
  try {
    const suggested = await heatmap.suggestIncome()
    if (suggested !== null) heatmap.setExpectedIncome(Math.round(suggested))
  } catch (e) {
    referenceError.value = errorMessage(e)
  }
}

// ─── Ширина правой панели (перетаскиваемый разделитель) ───────────────
const PANEL_MIN = 360
function loadPanelWidth(): number {
  const v = Number(localStorage.getItem('heatmap.panelWidth'))
  return Number.isFinite(v) && v >= PANEL_MIN ? v : 820
}
const panelWidth = shallowRef<number>(loadPanelWidth())
const resizing = shallowRef(false)

watch(panelWidth, w => localStorage.setItem('heatmap.panelWidth', String(Math.round(w))))

/** Верхняя граница ширины: не даём панели съесть карту (оставляем ≥ 420px под неё). */
function panelMax(): number {
  return Math.max(PANEL_MIN, window.innerWidth - 420)
}

function startResize(e: PointerEvent) {
  resizing.value = true
  const startX = e.clientX
  const startW = panelWidth.value
  // Панель справа: тянем влево → шире (delta отрицательный уменьшает clientX).
  const onMove = (ev: PointerEvent) => {
    panelWidth.value = Math.min(Math.max(startW - (ev.clientX - startX), PANEL_MIN), panelMax())
  }
  const onUp = () => {
    resizing.value = false
    window.removeEventListener('pointermove', onMove)
    window.removeEventListener('pointerup', onUp)
    document.body.style.userSelect = ''
  }
  window.addEventListener('pointermove', onMove)
  window.addEventListener('pointerup', onUp)
  document.body.style.userSelect = 'none'
  e.preventDefault()
}

// Смена фильтров/вида пересобирает карту — старый выбор становится невалидным.
watch(() => [heatmap.data.value, heatmap.tiles.value], () => { drill.value = null })

const viewOptions: { label: string; value: 'CATEGORIES' | 'CALENDAR' | 'TILES' }[] = [
  { label: 'Категории', value: 'CATEGORIES' },
  { label: 'Календарь', value: 'CALENDAR' },
  { label: 'Плитка', value: 'TILES' }
]

const granularityOptions = [
  { label: 'Месяц', value: 'MONTH' },
  { label: 'Неделя', value: 'WEEK' },
  { label: 'День', value: 'DAY' }
]

// «Всё» — нетто со знаком; у плиток площадь беззнаковая, поэтому режима там нет.
const directionOptions = computed(() => [
  { label: 'Расходы', value: 'DEBIT' },
  { label: 'Доходы', value: 'CREDIT' },
  ...(isTiles.value ? [] : [{ label: 'Всё', value: 'ALL' }])
])

const normalization = shallowRef<'ROW' | 'GLOBAL'>('ROW')
const normalizationOptions = computed(() => [
  { label: isCalendar.value ? 'По месяцу' : 'По категории', value: 'ROW' },
  { label: 'Общая шкала', value: 'GLOBAL' }
])

/**
 * Окно теперь произвольное, поэтому «День» на диапазоне в годы даёт сотни колонок — сетка
 * становится нечитаемой задолго до того, как станет медленной. Предлагаем укрупнить бакет.
 */
const DENSE_LIMIT = 200
const tooDense = computed(() => !isCalendar.value && heatmap.periods.value.length > DENSE_LIMIT)
const coarser = computed<'MONTH' | 'WEEK'>(() => (heatmap.granularity.value === 'DAY' ? 'WEEK' : 'MONTH'))
const coarserLabel = computed(() => (coarser.value === 'WEEK' ? 'неделям' : 'месяцам'))

const pageHint = computed<string[]>(() => {
  if (isTiles.value) {
    return [
      'Площадь — сумма за окно: блок — категория, плитка внутри — получатель.',
      'Знаменатель площади — ожидаемый доход, растянутый на окно, поэтому незанятое место — это сбережения.',
      'Клик по плитке — операции получателя, по шапке блока — вся категория, лупа — развернуть категорию.'
    ]
  }
  if (isCalendar.value) {
    return [
      'Ячейка — день, цвет и подпись — сумма за этот день.',
      'Клик по дню — его операции, по заголовку месяца — операции всего месяца.'
    ]
  }
  return [
    'Строки — группы категорий по убыванию суммы за период, ▸ раскрывает категории группы. Колонки — время.',
    'Клик по ячейке — операции этой группы или категории за период, по шапке или «Итого» колонки — всё за период.',
    'Цвет: «по категории» — каждая строка в своей шкале (видно, когда категория была выше обычного), «общая шкала» — одна на всю карту.'
  ]
})

const banks = shallowRef<string[]>([])
const referenceError = shallowRef<string | null>(null)
const bankOptions = computed(() => banks.value.map(b => ({ label: bankLabel(b), value: b })))

onMounted(async () => {
  try {
    banks.value = await fetchBanks()
  } catch (e) {
    referenceError.value = errorMessage(e)
  }
})

/** Данные текущего вида: у плиток свой ответ, форма с тепловой картой не совпадает. */
const hasData = computed(() => (isTiles.value ? heatmap.tiles.value !== null : heatmap.data.value !== null))
const initialLoading = computed(() => heatmap.loading.value && !hasData.value)
const pageError = computed(() => heatmap.error.value ?? referenceError.value)
</script>

<template>
  <div class="heatmap-view page-enter">
    <div class="hm-head">
      <div class="view-tabs" role="tablist">
        <button
          v-for="v in viewOptions"
          :key="v.value"
          class="view-tab"
          :class="{ active: heatmap.view.value === v.value }"
          role="tab"
          @click="heatmap.view.value = v.value"
        >{{ v.label }}</button>
        <div class="view-tabs-end">
          <SelectButton
            v-model="heatmap.direction.value"
            :options="directionOptions"
            option-label="label"
            option-value="value"
            :allow-empty="false"
            title="«Всё» — нетто (доход минус расход) на дивергентной шкале"
          />
          <MultiSelect
            v-model="heatmap.bankIds.value"
            :options="bankOptions"
            option-label="label"
            option-value="value"
            placeholder="Все банки"
            class="filter-bank"
            :show-toggle-all="false"
            :max-selected-labels="2"
            selected-items-label="{0} банка"
          />
        </div>
      </div>
    </div>

    <div class="hm-top">
    <HeatmapNavigator
      class="period-navigator"
      :bars="heatmap.overview.value"
      :min="heatmap.bounds.value.min"
      :max="heatmap.bounds.value.max"
      :from="heatmap.effectiveFrom.value"
      :to="heatmap.effectiveTo.value"
      :preset="heatmap.preset.value"
      :loading="heatmap.overviewLoading.value"
      @update:range="heatmap.setRange"
      @update:preset="heatmap.setPreset"
    />

    <FlowSummary v-if="heatmap.summary.value" compact :summary="heatmap.summary.value" />
    </div>

    <Message v-if="pageError" severity="error" class="page-error" closable @close="heatmap.error.value = null; referenceError = null">
      {{ pageError }}
    </Message>

    <div v-if="initialLoading" class="center-state">
      <ProgressSpinner />
    </div>

    <div v-else-if="hasData" class="heatmap-body">
      <div class="heatmap-main" :class="{ refreshing: heatmap.loading.value, 'main-tiles': isTiles }">
        <!-- Управление самой картой: гранулярность, цвет и «как читать» — рядом с ней, а не в шапке. -->
        <div v-if="!isTiles" class="map-toolbar">
          <SelectButton
            v-if="!isCalendar && !isTiles"
            v-model="heatmap.granularity.value"
            :options="granularityOptions"
            option-label="label"
            option-value="value"
            :allow-empty="false"
          />
          <div class="map-toolbar-end">
            <template v-if="!isTiles">
              <Button
                icon="pi pi-palette"
                label="Цвет"
                text
                size="small"
                severity="secondary"
                @click="viewSettings?.toggle($event)"
              />
              <Popover ref="viewSettings">
                <div class="view-settings">
                  <div class="vs-field">
                    <span class="label">Шкала</span>
                    <SelectButton
                      v-model="normalization"
                      :options="normalizationOptions"
                      option-label="label"
                      option-value="value"
                      :allow-empty="false"
                    />
                  </div>
                  <div class="vs-field">
                    <span class="label">Гамма</span>
                    <Select
                      v-model="heatmap.paletteKey.value"
                      :options="PALETTES"
                      option-label="label"
                      option-value="key"
                      class="filter-palette"
                    >
                      <template #option="{ option }">
                        <div class="palette-option">
                          <span class="palette-label">{{ option.label }}</span>
                          <span class="palette-hint">{{ option.hint }}</span>
                        </div>
                      </template>
                    </Select>
                  </div>
                </div>
              </Popover>
            </template>
            <HelpHint>
              <p v-for="line in pageHint" :key="line">{{ line }}</p>
            </HelpHint>
          </div>
        </div>

        <HeatmapTiles
          v-if="isTiles && heatmap.tiles.value"
          class="tiles-slot"
          :cells="heatmap.tiles.value.cells"
          :budget="heatmap.budget.value"
          :budget-months="heatmap.budgetMonths.value"
          :expected-income="heatmap.expectedIncome.value"
          :income-saving="heatmap.incomeSaving.value"
          :direction="heatmap.direction.value === 'CREDIT' ? 'CREDIT' : 'DEBIT'"
          :selected="tileSelection"
          @select-merchant="onSelectTile"
          @select-category="onSelectTileCategory"
          @update:income="heatmap.setExpectedIncome"
          @suggest="onSuggestIncome"
        >
          <template #aside>
            <HelpHint>
              <p v-for="line in pageHint" :key="line">{{ line }}</p>
            </HelpHint>
          </template>
        </HeatmapTiles>

        <div v-else-if="tooDense" class="center-state dense-state">
          <span class="empty-hint">
            {{ heatmap.periods.value.length }} колонок — слишком мелко, чтобы что-то разглядеть.
          </span>
          <Button
            :label="`Показать по ${coarserLabel}`"
            severity="secondary"
            outlined
            size="small"
            @click="heatmap.granularity.value = coarser"
          />
        </div>

        <template v-else-if="heatmap.data.value && heatmap.data.value.rows.length > 0">
          <HeatmapCalendar
            v-if="isCalendar"
            :rows="heatmap.data.value.rows"
            :days="heatmap.periods.value"
            :direction="heatmap.direction.value"
            :palette-key="heatmap.paletteKey.value"
            :normalization="normalization"
            :selected="drill?.calendar ?? null"
            @select-day="onSelectDay"
            @select-month="onSelectMonth"
          />
          <HeatmapGrid
            v-else
            :rows="heatmap.data.value.rows"
            :periods="heatmap.periods.value"
            :granularity="heatmap.granularity.value"
            :direction="heatmap.direction.value"
            :palette-key="heatmap.paletteKey.value"
            :normalization="normalization"
            :selected="gridSelection"
            @select-cell="onSelectCell"
            @select-group-cell="onSelectGroupCell"
            @select-period="onSelectPeriod"
          />
        </template>
        <div v-else class="center-state">
          <span class="empty-hint">Нет операций за выбранный период</span>
        </div>
      </div>

      <div
        v-if="drill"
        class="drill-resizer"
        :class="{ active: resizing }"
        title="Потянуть, чтобы изменить ширину панели"
        @pointerdown="startResize"
      />

      <HeatmapDrilldownPanel
        v-if="drill"
        class="drill-slot"
        :style="{ width: panelWidth + 'px' }"
        :category="drill.category"
        :direction="heatmap.direction.value"
        :from="drill.from"
        :to="drill.to"
        :bank-ids="heatmap.bankIds.value"
        :label="drill.label"
        :merchant="drill.merchant"
        :categories="drill.categories"
        @close="drill = null"
      />
    </div>
  </div>
</template>

<style scoped>
.heatmap-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.hm-head {
  flex-shrink: 0;
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border);
}
.hm-head .view-tabs { border-bottom: none; padding-top: var(--sp-2); }
.hm-head .view-tabs-end { padding-bottom: 6px; }

.filter-bank { width: 170px; }
.filter-palette { width: 100%; }

.palette-option { display: flex; flex-direction: column; gap: 1px; }
.palette-label { font-size: var(--fs-sm); }
.palette-hint { font-size: var(--fs-xs); color: var(--text-muted); }

.hm-top {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
  padding: var(--sp-4) var(--sp-6) 0;
}

.page-error { flex-shrink: 0; margin: var(--sp-3) var(--sp-6) 0; }

.heatmap-body {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 0;
  padding: var(--sp-4) var(--sp-6) var(--sp-6);
}

.map-toolbar {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  min-height: 34px;
  margin-bottom: var(--sp-3);
  flex-shrink: 0;
}
.map-toolbar-end {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--sp-1);
}

.view-settings {
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
  width: 280px;
}
.vs-field { display: flex; flex-direction: column; gap: 6px; }

.heatmap-main {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  transition: opacity 150ms ease;
}

.heatmap-main.refreshing { opacity: 0.55; pointer-events: none; }

/* Плитки скроллят холст сами (высота = «объём диска»), внешний скролл им мешает. */
.heatmap-main.main-tiles {
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.tiles-slot { flex: 1; min-height: 0; }

.drill-resizer {
  flex: 0 0 14px;
  align-self: stretch;
  cursor: col-resize;
  position: relative;
  touch-action: none;
}

.drill-resizer::before {
  content: '';
  position: absolute;
  left: 50%;
  top: 50%;
  transform: translate(-50%, -50%);
  width: 3px;
  height: 44px;
  border-radius: 3px;
  background: var(--border);
  transition: background 120ms ease;
}

.drill-resizer:hover::before,
.drill-resizer.active::before {
  background: var(--accent);
  height: 64px;
}

.drill-slot {
  flex: 0 0 auto;
  min-width: 0;
}

.center-state {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 200px;
}

.empty-hint { color: var(--text-muted); font-size: var(--fs-sm); }

.dense-state {
  flex-direction: column;
  gap: 12px;
}
</style>
