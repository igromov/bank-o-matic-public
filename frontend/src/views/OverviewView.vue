<script setup lang="ts">
import { computed, onMounted, shallowRef, watch } from 'vue'
import Button from 'primevue/button'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import { fetchOverview, type CategoryNorm, type OverviewResponse, type RecurringStatus } from '../api/overview'
import { fetchTreemap, type TreemapResponse } from '../api/stats'
import { useExpectedIncome } from '../composables/useExpectedIncome'
import { useTransactionDetails } from '../composables/useTransactionDetails'
import FlowSummary from '../components/analytics/FlowSummary.vue'
import SpendingPace from '../components/trends/SpendingPace.vue'
import AheadBlock from '../components/plans/AheadBlock.vue'
import HeatmapTiles from '../components/analytics/HeatmapTiles.vue'
import HeatmapDrilldownPanel from '../components/analytics/HeatmapDrilldownPanel.vue'
import { formatAmountShort, formatDateHuman, pluralizeRu } from '../utils/format'
import { monthsBetween, parseIsoDate } from '../utils/dates'
import { errorMessage } from '../utils/errors'

/**
 * Обзор месяца — главная: куда ушли деньги в этом месяце, что вышло за норму и что ещё предстоит
 * заплатить («Впереди»). Цифры — из тех же «атомов», что и карта трат.
 */

const month = shallowRef<string | null>(null)
const data = shallowRef<OverviewResponse | null>(null)
const tiles = shallowRef<TreemapResponse | null>(null)
const loading = shallowRef(false)
const error = shallowRef<string | null>(null)

const income = useExpectedIncome()

let seq = 0
async function load() {
  const my = ++seq
  loading.value = true
  error.value = null
  try {
    const overview = await fetchOverview({ month: month.value })
    if (my !== seq) return
    data.value = overview
    month.value = overview.month
    const treemap = await fetchTreemap({ dateFrom: overview.dateFrom, dateTo: overview.dateTo, direction: 'DEBIT' })
    if (my === seq) tiles.value = treemap
  } catch (e) {
    if (my === seq) error.value = errorMessage(e)
  } finally {
    if (my === seq) loading.value = false
  }
}

// Собран сплит — суммы категорий и плитка поменялись.
watch(useTransactionDetails().structureChanged, () => void load())

onMounted(() => {
  void income.loadSettings()
  void load()
})

watch(month, (next, prev) => { if (prev !== null && next !== data.value?.month) void load() })

// ─── Навигация по месяцам ─────────────────────────────────────────

function shift(ym: string, delta: number): string {
  const [y, m] = ym.split('-').map(Number)
  const d = new Date(y, m - 1 + delta, 1)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
}

function monthTitle(ym: string): string {
  const [y, m] = ym.split('-').map(Number)
  const name = new Date(y, m - 1, 1).toLocaleString('ru', { month: 'long' })
  return `${name[0].toUpperCase()}${name.slice(1)} ${y}`
}

const canPrev = computed(() => !!data.value && data.value.month > data.value.firstMonth)
const canNext = computed(() => !!data.value && data.value.month < data.value.lastMonth)

function go(delta: number) {
  if (!data.value) return
  drill.value = null
  month.value = shift(data.value.month, delta)
}

// ─── Плитка ───────────────────────────────────────────────────────

const budgetMonths = computed(() =>
  data.value ? monthsBetween(parseIsoDate(data.value.dateFrom), parseIsoDate(data.value.dateTo)) : 1
)
const budget = computed(() =>
  income.expectedIncome.value === null ? null : income.expectedIncome.value * budgetMonths.value
)

async function onSuggestIncome() {
  try {
    const suggested = await income.suggestIncome()
    if (suggested !== null) income.setExpectedIncome(Math.round(suggested))
  } catch (e) {
    error.value = errorMessage(e)
  }
}

// ─── Категории против нормы ──────────────────────────────────────

const CATEGORY_LIMIT = 12
const showAllCategories = shallowRef(false)

const categoryRows = computed(() => {
  const rows = data.value?.categories ?? []
  return showAllCategories.value ? rows : rows.slice(0, CATEGORY_LIMIT)
})

/** Подпись нормы в шапке: медиана N мес., у редких категорий — среднее за год. */
const normHint = computed(() => {
  const rows = data.value?.categories ?? []
  const months = rows.find(c => !c.normMean)?.normMonths ?? rows[0]?.normMonths ?? 0
  const mean = rows.find(c => c.normMean)
  return `норма — медиана ${months} мес.${mean ? `, у редких — среднее за ${mean.normMonths}` : ''}`
})

function normTitle(c: CategoryNorm): string {
  if (c.norm === null) return 'Истории нет'
  return `Норма ${money(c.norm)} — ${c.normMean ? `среднее за ${c.normMonths} мес.: платят не каждый месяц` : `медиана ${c.normMonths} мес.`}`
}

/** Из чего сложена трата (подсказка у отклонения): «2 операции, крупнейшая 42 915 ₽». */
function composition(c: CategoryNorm): string | null {
  if (c.count === 0) return null
  const ops = `${c.count} ${pluralizeRu(c.count, ['операция', 'операции', 'операций'])}`
  return c.count === 1 || c.largest === null ? ops : `${ops}, крупнейшая ${money(c.largest)}`
}

const categoryScale = computed(() =>
  Math.max(1, ...(data.value?.categories ?? []).map(c => Math.max(c.amount, c.norm ?? 0)))
)

/**
 * Отклонение заметно, если и в процентах, и в рублях: +100% к 300 ₽ — не повод смотреть,
 * +5% к 60 000 — тоже.
 */
function deviation(c: CategoryNorm): { label: string; tone: 'up' | 'down' } | null {
  if (c.norm === null || c.normMonths === 0) return null
  const diff = c.amount - c.norm
  if (Math.abs(diff) < 1500) return null
  if (c.norm === 0) return { label: 'новое', tone: 'up' }
  const pct = Math.round((diff / c.norm) * 100)
  if (Math.abs(pct) < 20) return null
  return { label: `${pct > 0 ? '+' : ''}${pct}%`, tone: pct > 0 ? 'up' : 'down' }
}

// ─── Регулярные и «где подужаться» ────────────────────────────────

const STATUS: Record<RecurringStatus, { icon: string; title: string }> = {
  PAID: { icon: 'pi-check-circle', title: 'Списано' },
  EXPECTED: { icon: 'pi-clock', title: 'Ожидается' },
  MISSING: { icon: 'pi-exclamation-circle', title: 'Ожидалось раньше, списания не видно' }
}

// ─── Детализация справа ──────────────────────────────────────────

interface Drill {
  category: string | null | undefined
  merchant: string | null
  from: Date
  to: Date
  label: string
}
const drill = shallowRef<Drill | null>(null)

function monthWindow(): { from: Date; to: Date } {
  return { from: parseIsoDate(data.value!.dateFrom), to: parseIsoDate(data.value!.dateTo) }
}

function openCategory(category: string | null) {
  drill.value = { category, merchant: null, ...monthWindow(), label: category ?? 'Без категории' }
}

function openMerchant(merchant: string, name: string, window = monthWindow()) {
  drill.value = { category: undefined, merchant, ...window, label: name }
}

function openRecurring(merchant: string, name: string) {
  const to = parseIsoDate(data.value!.dateTo)
  openMerchant(merchant, name, { from: new Date(to.getFullYear() - 1, to.getMonth(), to.getDate()), to })
}

const money = (n: number) => `${formatAmountShort(n)} ₽`
</script>

<template>
  <div class="overview page-enter">
    <div class="overview-scroll">
     <div class="page-inner">
      <header class="page-head">
        <div class="month-nav">
          <Button icon="pi pi-chevron-left" text rounded severity="secondary" size="small" title="Предыдущий месяц" :disabled="!canPrev || loading" @click="go(-1)" />
          <h1 class="page-title ov-month">{{ data ? monthTitle(data.month) : 'Обзор месяца' }}</h1>
          <Button icon="pi pi-chevron-right" text rounded severity="secondary" size="small" title="Следующий месяц" :disabled="!canNext || loading" @click="go(1)" />
        </div>
        <span v-if="data?.partial" class="page-sub">
          по {{ formatDateHuman(data.dateTo) }} — сравнение с теми же днями прошлых месяцев
        </span>
        <ProgressSpinner v-if="loading" class="ov-spinner" stroke-width="6" />
      </header>

      <Message v-if="error" severity="error" class="ov-error" closable @close="error = null">{{ error }}</Message>

      <template v-if="data">
        <FlowSummary :summary="data.summary" />

        <section class="ov-tiles card">
          <HeatmapTiles
            v-if="tiles"
            class="ov-tiles-inner"
            :cells="tiles.cells"
            :budget="budget"
            :budget-months="budgetMonths"
            :expected-income="income.expectedIncome.value"
            :income-saving="income.incomeSaving.value"
            direction="DEBIT"
            :selected="drill && drill.merchant ? { category: drill.category ?? null, merchant: drill.merchant } : null"
            @select-merchant="e => openMerchant(e.merchant, e.name)"
            @select-category="e => openCategory(e.category)"
            @update:income="income.setExpectedIncome"
            @suggest="onSuggestIncome"
          />
        </section>

        <SpendingPace :month="data.month" compact />

        <div class="ov-grid" :class="{ narrow: drill }">
          <section class="card">
            <div class="card-head">
              <h2 class="card-title">Категории против нормы</h2>
              <span class="card-hint">{{ normHint }}</span>
            </div>
            <p v-if="data.categories.length === 0" class="empty">Трат в этом месяце нет.</p>
            <button
              v-for="c in categoryRows"
              :key="c.category ?? '∅'"
              type="button"
              class="cat-row"
              @click="openCategory(c.category)"
            >
              <span class="cat-name text-ellipsis">{{ c.category ?? 'Без категории' }}</span>
              <span class="cat-bar">
                <span class="cat-fill" :style="{ width: (c.amount / categoryScale) * 100 + '%' }" />
                <span
                  v-if="c.norm !== null && c.norm > 0"
                  class="cat-norm"
                  :style="{ left: (c.norm / categoryScale) * 100 + '%' }"
                  :title="normTitle(c)"
                />
              </span>
              <span class="cat-amount">{{ money(c.amount) }}</span>
              <span
                class="cat-dev"
                :class="deviation(c)?.tone"
                :title="[normTitle(c), composition(c)].filter(Boolean).join(' · ')"
              >{{ deviation(c)?.label ?? '' }}</span>
            </button>
            <button
              v-if="data.categories.length > CATEGORY_LIMIT"
              type="button"
              class="more-link"
              @click="showAllCategories = !showAllCategories"
            >{{ showAllCategories ? 'свернуть' : `ещё ${data.categories.length - CATEGORY_LIMIT}` }}</button>
          </section>

          <div class="ov-side">
            <section class="card">
              <div class="card-head"><h2 class="card-title">Регулярные в этом месяце</h2></div>
              <p v-if="data.recurring.length === 0" class="empty">Регулярных платежей в этом месяце не нашлось.</p>
              <button
                v-for="r in data.recurring"
                :key="r.merchantKey"
                type="button"
                class="rec-row"
                :class="r.status.toLowerCase()"
                @click="openRecurring(r.merchantKey, r.name)"
              >
                <i class="pi" :class="STATUS[r.status].icon" :title="STATUS[r.status].title" />
                <span class="rec-date">{{ formatDateHuman(r.date) }}</span>
                <span class="rec-name text-ellipsis">{{ r.name }}</span>
                <span class="rec-amount">{{ r.status === 'PAID' ? '' : '≈ ' }}{{ money(r.amount) }}</span>
              </button>
            </section>

            <AheadBlock />
          </div>
        </div>
      </template>
     </div>
    </div>

    <HeatmapDrilldownPanel
      v-if="drill"
      class="ov-drill"
      :category="drill.category"
      direction="DEBIT"
      :from="drill.from"
      :to="drill.to"
      :bank-ids="[]"
      :label="drill.label"
      :merchant="drill.merchant"
      @close="drill = null"
    />
  </div>
</template>

<style scoped>
.overview {
  display: flex;
  height: 100%;
  min-height: 0;
}

.overview-scroll {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
}

.ov-drill { flex: 0 0 min(720px, 55vw); min-width: 0; border-left: 1px solid var(--border); }

.month-nav {
  display: flex;
  align-items: center;
  gap: 2px;
  margin-left: -8px;
}

.ov-month { min-width: 170px; text-align: center; }

.ov-spinner { width: 18px; height: 18px; }

.ov-tiles { height: 480px; display: flex; padding: var(--sp-3); }
.ov-tiles-inner { flex: 1; min-height: 0; }

.ov-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.2fr) minmax(0, 1fr);
  gap: var(--sp-4);
  align-items: start;
}
.ov-side { display: flex; flex-direction: column; gap: var(--sp-4); }

.empty { font-size: var(--fs-sm); color: var(--text-muted); }

.cat-row, .rec-row {
  width: 100%;
  display: grid;
  align-items: center;
  gap: var(--sp-3);
  min-height: 34px;
  padding: 4px 8px;
  margin: 0 -8px;
  width: calc(100% + 16px);
  border: none;
  border-radius: var(--radius-sm);
  background: none;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--text);
  text-align: left;
  cursor: pointer;
}
.cat-row:hover, .rec-row:hover { background: var(--bg-subtle); }

.cat-row { grid-template-columns: 150px minmax(0, 1fr) 84px 52px; }
.cat-bar { position: relative; height: 8px; border-radius: 4px; background: var(--bg); }
.cat-fill {
  position: absolute;
  inset: 0 auto 0 0;
  border-radius: 4px;
  background: color-mix(in srgb, var(--accent) 55%, transparent);
}
.cat-norm {
  position: absolute;
  top: -3px;
  bottom: -3px;
  width: 2px;
  margin-left: -1px;
  background: var(--text);
  opacity: 0.55;
}
.cat-amount, .rec-amount {
  font-variant-numeric: tabular-nums;
  font-size: var(--fs-sm);
  text-align: right;
  white-space: nowrap;
}
.cat-dev { font-size: var(--fs-xs); font-weight: 600; text-align: right; font-variant-numeric: tabular-nums; }
.cat-dev.up { color: var(--debit); }
.cat-dev.down { color: var(--credit); }

.more-link {
  margin-top: var(--sp-2);
  border: none;
  background: none;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--accent);
  cursor: pointer;
}

.rec-row { grid-template-columns: 16px 76px minmax(0, 1fr) auto; }
.rec-row .pi { font-size: 14px; color: var(--text-muted); }
.rec-row.paid .pi { color: var(--credit); }
.rec-row.missing .pi { color: var(--warn); }
.rec-row.expected { color: var(--text-muted); }
.rec-date { font-size: var(--fs-xs); color: var(--text-muted); }


.text-ellipsis { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* С открытой панелью колонке тесно — карточки друг под другом. */
.ov-grid.narrow { grid-template-columns: 1fr; }

@media (max-width: 1100px) {
  .ov-grid { grid-template-columns: 1fr; }
}
</style>
