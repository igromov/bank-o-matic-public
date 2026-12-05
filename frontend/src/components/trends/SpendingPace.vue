<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import InputNumber from 'primevue/inputnumber'
import Select from 'primevue/select'
import Button from 'primevue/button'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import { useSpendingPace } from '../../composables/useSpendingPace'
import { useExpectedIncome } from '../../composables/useExpectedIncome'
import { addMonths, isoDate, parseIsoDate } from '../../utils/dates'
import { buildSpendingPace, summarizeRange, shortDate, money, type DayRange } from '../../utils/spendingPace'
import SpendingPaceChart from './SpendingPaceChart.vue'
import HeatmapDrilldownPanel from '../analytics/HeatmapDrilldownPanel.vue'
import HelpHint from '../HelpHint.vue'

const props = withDefaults(defineProps<{ month?: string | null; compact?: boolean }>(), { month: null, compact: false })
const chosenMonth = shallowRef<string | null>(props.month)
watch(() => props.month, value => { chosenMonth.value = value })
const { data, loading, error, reload } = useSpendingPace(() => chosenMonth.value)
const income = useExpectedIncome()
void income.loadSettings()
const days = computed(() => data.value ? buildSpendingPace(data.value) : [])
const observed = computed(() => days.value.filter(day => day.observed))
const total = computed(() => observed.value[observed.value.length - 1]?.cumulative ?? 0)
const projection = computed(() => days.value[days.value.length - 1]?.projected ?? null)
const complete = computed(() => days.value.length > 0 && days.value.every(day => day.observed))
const budget = income.expectedIncome
const actualCross = computed(() => budget.value === null ? null : observed.value.find(day => day.cumulative > budget.value!)?.date ?? null)
const predictedCross = computed(() => budget.value === null || actualCross.value ? null : days.value.find(day => !day.observed && day.projected !== null && day.projected > budget.value!)?.date ?? null)
const pendingRegular = computed(() => data.value?.forecast?.payments.reduce((sum, p) => sum + p.amount, 0) ?? 0)
const remainingOrdinary = computed(() => data.value?.forecast ? data.value.forecast.dailyAmount * (days.value.length - observed.value.length) : 0)
const range = shallowRef<DayRange | null>(null)
const hover = shallowRef<string | null>(null)
const highlighted = shallowRef<string | null | undefined>(undefined)
const drill = shallowRef<{ category: string | null | undefined; range: DayRange } | null>(null)
watch(data, () => { range.value = null; hover.value = null; highlighted.value = undefined; drill.value = null })
const wholeRange = computed<DayRange>(() => ({ from: `${data.value?.month}-01`, to: data.value?.observedTo ?? '' }))
const displayRange = computed<DayRange>(() => range.value ?? (hover.value && hover.value <= (data.value?.observedTo ?? '') ? { from: hover.value, to: hover.value } : wholeRange.value))
const categories = computed(() => summarizeRange(days.value, displayRange.value))
const rangeTotal = computed(() => categories.value.reduce((sum, row) => sum + row.amount, 0))
const rangeTitle = computed(() => displayRange.value.from === displayRange.value.to ? shortDate(displayRange.value.from)
  : `${shortDate(displayRange.value.from)} — ${shortDate(displayRange.value.to)}`)
const monthTitle = (month: string) => parseIsoDate(`${month}-01`).toLocaleDateString('ru-RU', { month: 'long', year: 'numeric' }).replace(' г.', '')
const monthOptions = computed(() => {
  if (!data.value) return []
  const result: { label: string; value: string }[] = []
  for (let d = parseIsoDate(`${data.value.firstMonth}-01`); isoDate(d).slice(0, 7) <= data.value.lastMonth; d = addMonths(d, 1)) {
    const value = isoDate(d).slice(0, 7)
    result.push({ label: monthTitle(value), value })
  }
  return result.reverse()
})
function shift(delta: number) {
  if (data.value) chosenMonth.value = isoDate(addMonths(parseIsoDate(`${data.value.month}-01`), delta)).slice(0, 7)
}
function open(category: string | null | undefined) {
  drill.value = { category, range: { ...displayRange.value } }
}
</script>

<template>
  <section class="spending-pace" :class="{ compact }">
    <div class="card pace-card">
      <header class="pace-head">
        <h2 class="card-title">{{ compact ? 'Темп трат' : 'Траты в течение месяца' }}</h2>
        <div v-if="!compact" class="month-picker">
          <Button icon="pi pi-chevron-left" text rounded severity="secondary" size="small" title="Предыдущий месяц" aria-label="Предыдущий месяц" :disabled="loading || !data || data.month <= data.firstMonth" @click="shift(-1)" />
          <Select :model-value="data?.month ?? chosenMonth" :options="monthOptions" option-label="label" option-value="value" aria-label="Месяц трат" :disabled="loading" @update:model-value="chosenMonth = $event" />
          <Button icon="pi pi-chevron-right" text rounded severity="secondary" size="small" title="Следующий месяц" aria-label="Следующий месяц" :disabled="loading || !data || data.month >= data.lastMonth" @click="shift(1)" />
        </div>
        <RouterLink v-if="compact && data" class="details-link" :to="{ path: '/trends', query: { month: data.month } }">Разобрать по дням <i class="pi pi-arrow-up-right" /></RouterLink>
        <HelpHint>
          <p>Линия — траты с начала месяца, возвраты её уменьшают. Переводы себе и на вклады не входят. Горизонтальная черта — ожидаемый месячный доход, общий с Плиткой.</p>
          <p>Пунктир — приблизительный прогноз: уже потраченное + обычные траты оставшихся дней + ожидаемые регулярные платежи. Обычный день — медиана среднедневных трат за {{ data?.forecast?.historyMonths ?? 6 }} прошлых полных месяцев без получателей регулярных платежей. Нужно хотя бы два месяца истории.</p>
          <p>Прогноз не знает будущих разовых покупок и незагруженных операций. «Факт по» — дата последней операции в доступных данных, у отдельных банков история может отставать.</p>
          <p v-if="!compact">Нажмите день или протяните мышью по нескольким дням. Справа — состав выбранного отрезка; нажмите категорию, чтобы открыть операции. Возвраты на столбиках расположены ниже нуля.</p>
        </HelpHint>
      </header>

      <div v-if="loading" class="loading-state"><ProgressSpinner style="width: 28px; height: 28px" /><span>Считаем темп трат…</span></div>
      <Message v-else-if="error" severity="error" :closable="false">{{ error }} <Button label="Повторить" text size="small" @click="reload" /></Message>
      <template v-else-if="data">
        <div class="pace-toolbar">
          <span class="card-hint">{{ complete ? 'Месяц завершён' : `Факт по ${shortDate(data.observedTo)}` }}</span>
          <label class="income-editor">
            <span>Ожидаемый доход</span>
            <InputNumber input-id="pace-income" :model-value="budget" :min="1" :max-fraction-digits="0" :use-grouping="true" suffix=" ₽" locale="ru-RU" placeholder="Задать" aria-label="Ожидаемый месячный доход" size="small" @update:model-value="income.setExpectedIncome($event)" />
          </label>
        </div>
        <Message v-if="income.saveError.value" severity="error" :closable="false">{{ income.saveError.value }}</Message>
        <div class="pace-metrics">
          <div><span class="label">Потрачено{{ complete ? ' за месяц' : '' }}</span><strong>{{ money(total) }}</strong></div>
          <div><span class="label">{{ budget !== null && total > budget ? 'Сверх ожидаемого дохода' : 'До ожидаемого дохода осталось' }}</span><strong :class="{ danger: budget !== null && total > budget }">{{ budget !== null ? money(Math.abs(budget - total)) : 'Доход не задан' }}</strong></div>
          <div><span class="label">{{ complete ? 'Из ожидаемого дохода потрачено' : 'Прогноз на конец месяца' }}</span><strong>{{ complete ? budget !== null ? `${Math.round(total / budget * 100)} %` : 'Доход не задан' : projection !== null ? `≈ ${money(projection)}` : 'Мало истории' }}</strong><span v-if="!complete && projection !== null && budget !== null" class="metric-note" :class="{ danger: projection > budget }">{{ projection > budget ? 'превышение' : 'запас' }} ≈ {{ money(Math.abs(projection - budget)) }}</span></div>
        </div>
        <p v-if="actualCross" class="crossing"><span class="crossing-dot" />Доход превышен {{ shortDate(actualCross) }}<span v-if="budget !== null && total <= budget"> · после возвратов траты снова в пределах дохода</span></p>
        <p v-else-if="predictedCross" class="crossing forecast-crossing"><span class="crossing-dot" />По прогнозу выйдем за доход около {{ shortDate(predictedCross) }}</p>
        <p v-else class="crossing muted">{{ budget === null ? 'Задайте доход, чтобы видеть запас и дату превышения' : complete ? 'Траты за месяц в пределах ожидаемого дохода' : projection !== null ? 'По прогнозу ожидаемого дохода хватит до конца месяца' : 'Для прогноза нужны хотя бы два полных месяца истории' }}</p>

        <div class="pace-layout" :class="{ detailed: !compact }">
          <SpendingPaceChart :days="days" :income="budget" :compact="compact" :range="range" :category="highlighted" @select="range = $event; drill = null" @hover="hover = $event" />
          <aside v-if="!compact" class="day-breakdown">
            <div class="breakdown-head"><span class="card-title">{{ rangeTitle }}</span><button v-if="range" class="text-button" @click="range = null; drill = null">Весь месяц</button></div>
            <div class="breakdown-total">{{ money(rangeTotal) }}</div>
            <p v-if="categories.length === 0" class="card-hint">Трат и возвратов за эти дни нет</p>
            <button v-for="row in categories" :key="row.category ?? '∅'" class="category-row" @pointerenter="highlighted = row.category" @pointerleave="highlighted = undefined" @focus="highlighted = row.category" @blur="highlighted = undefined" @click="open(row.category)">
              <span class="swatch" :style="{ background: row.color }" /><span class="category-name">{{ row.category ?? 'Без категории' }}</span><span :class="{ refund: row.amount < 0 }">{{ money(row.amount) }}</span><i class="pi pi-angle-right" />
            </button>
            <button class="text-button all-operations" @click="open(undefined)">Все операции за эти дни →</button>
          </aside>
        </div>
        <div class="pace-footer">
          <span><i class="legend-solid" />Накопленные траты</span><span v-if="data.forecast"><i class="legend-dashed" />Прогноз</span>
          <span v-if="!complete && data.forecast" class="forecast-note">Ещё ≈ {{ money(remainingOrdinary) }} обычных трат и {{ money(pendingRegular) }} регулярных</span>
        </div>
        <details v-if="!compact && data.forecast" class="forecast-details">
          <summary>Из чего состоит прогноз</summary>
          <p class="card-hint">Уже потрачено {{ money(total) }} + обычные траты ≈ {{ money(data.forecast.dailyAmount) }}/день × {{ days.length - observed.length }} дн. + регулярные ≈ {{ money(pendingRegular) }}. Расчёт по {{ data.forecast.historyMonths }} полным месяцам истории. Разовые покупки впереди не учтены.</p>
          <div v-for="(payment, i) in data.forecast.payments" :key="i" class="forecast-payment"><span>{{ shortDate(payment.date) }} · {{ payment.name }}</span><span>≈ {{ money(payment.amount) }}</span></div>
          <p v-if="!data.forecast.payments.length" class="card-hint">Ожидаемых регулярных списаний до конца месяца не найдено.</p>
        </details>
      </template>
    </div>
    <HeatmapDrilldownPanel v-if="drill" class="pace-drill" :category="drill.category" direction="DEBIT" :from="parseIsoDate(drill.range.from)" :to="parseIsoDate(drill.range.to)" :bank-ids="[]" :label="`${shortDate(drill.range.from)} — ${shortDate(drill.range.to)}`" @close="drill = null" />
  </section>
</template>

<style scoped>
.spending-pace { display: flex; flex-direction: column; gap: var(--sp-4); }
.pace-head { display: flex; align-items: center; gap: var(--sp-3); margin-bottom: var(--sp-3); }
.month-picker { display: flex; align-items: center; gap: 2px; margin-left: auto; }
.details-link { margin-left: auto; color: var(--accent); text-decoration: none; font-size: var(--fs-sm); }
.details-link i { margin-left: 4px; font-size: 12px; }
.pace-toolbar { display: flex; justify-content: space-between; align-items: center; gap: var(--sp-3); margin-bottom: var(--sp-4); }
.income-editor { display: flex; align-items: center; gap: var(--sp-2); font-size: var(--fs-xs); color: var(--text-muted); }
.income-editor :deep(input) { width: 150px; text-align: right; }
.pace-metrics { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: var(--sp-5); padding: var(--sp-3) 0; }
.pace-metrics > div { display: flex; flex-direction: column; gap: 6px; }
.pace-metrics strong { font-size: var(--fs-xl); font-weight: 600; font-variant-numeric: tabular-nums; }
.metric-note { font-size: var(--fs-xs); color: var(--text-muted); }
.danger { color: var(--debit); }
.crossing { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; font-size: var(--fs-sm); min-height: 24px; margin: var(--sp-2) 0 var(--sp-4); }
.crossing-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--debit); }
.forecast-crossing .crossing-dot { background: transparent; border: 1.5px solid var(--debit); }
.muted { color: var(--text-muted); }
.pace-layout.detailed { display: grid; grid-template-columns: minmax(0, 1fr) 300px; gap: var(--sp-5); align-items: start; }
.day-breakdown { border-left: 1px solid var(--border); padding-left: var(--sp-4); }
.breakdown-head { display: flex; justify-content: space-between; gap: var(--sp-2); align-items: center; }
.breakdown-total { font-size: var(--fs-xl); font-weight: 600; margin: var(--sp-3) 0; font-variant-numeric: tabular-nums; }
.category-row { display: flex; align-items: center; gap: 8px; width: 100%; border: none; background: none; color: var(--text); font: inherit; font-size: var(--fs-xs); padding: 8px 4px; text-align: left; cursor: pointer; border-radius: 4px; font-variant-numeric: tabular-nums; }
.category-row:hover { background: var(--bg-subtle); }
.category-name { flex: 1; min-width: 0; }
.category-row > span:nth-last-child(2) { white-space: nowrap; }
.swatch { flex: 0 0 8px; height: 8px; border-radius: 2px; }
.category-row i { font-size: 12px; color: var(--text-muted); }
.refund { color: var(--credit); }
.text-button { background: none; border: none; padding: 0; cursor: pointer; color: var(--accent); font: inherit; font-size: var(--fs-xs); }
.all-operations { margin-top: var(--sp-3); }
.pace-footer { display: flex; align-items: center; flex-wrap: wrap; gap: var(--sp-4); color: var(--text-muted); font-size: var(--fs-xs); margin-top: var(--sp-3); }
.pace-footer > span { display: inline-flex; gap: 6px; align-items: center; }
.legend-solid, .legend-dashed { width: 18px; border-top: 2px solid var(--accent); }
.legend-dashed { border-top-style: dashed; }
.forecast-note { margin-left: auto; }
.forecast-details { margin-top: var(--sp-4); border-top: 1px solid var(--border); padding-top: var(--sp-3); }
.forecast-details summary { cursor: pointer; font-size: var(--fs-xs); color: var(--text-muted); }
.forecast-details p { margin: var(--sp-3) 0; line-height: 1.6; }
.forecast-payment { display: flex; justify-content: space-between; font-size: var(--fs-xs); padding: 5px 0; }
.pace-drill { height: 520px; flex-shrink: 0; border: 1px solid var(--border); border-radius: var(--radius); }
.loading-state { display: flex; align-items: center; justify-content: center; gap: var(--sp-3); min-height: 260px; color: var(--text-muted); font-size: var(--fs-sm); }
@media (max-width: 1100px) { .pace-layout.detailed { grid-template-columns: minmax(0, 1fr); } .day-breakdown { border-left: none; border-top: 1px solid var(--border); padding: var(--sp-4) 0 0; } }
</style>
