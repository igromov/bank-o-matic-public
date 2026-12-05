<script setup lang="ts">
import { computed, onMounted, shallowRef } from 'vue'
import Button from 'primevue/button'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import { fetchDeposits, type Deposit, type DepositsResponse, type UnlinkedOperation } from '../api/deposits'
import { fetchTransaction } from '../api/transactions'
import DepositTermsDialog from '../components/deposits/DepositTermsDialog.vue'
import HelpHint from '../components/HelpHint.vue'
import { useTransactionDetails } from '../composables/useTransactionDetails'
import { formatAmount, formatAmountShort, formatDate, formatDateHuman, pluralizeRu } from '../utils/format'
import { errorMessage } from '../utils/errors'

/**
 * Вклады и накопительные: остаток, ставка и проценты — из операций (вклад заводится импортом сам),
 * условия — от банка (выгрузка расширением), поправки — руками. Инструмент считает, советов не даёт.
 */
const data = shallowRef<DepositsResponse | null>(null)
const loading = shallowRef(false)
const error = shallowRef<string | null>(null)
const editing = shallowRef<Deposit | null>(null)
const showClosed = shallowRef(false)
const showUnlinked = shallowRef(false)
const details = useTransactionDetails()

/**
 * Вклады вне данных итогом: «не потерял ли» — сколько ушло на вклады, сколько вернулось. Плюс —
 * это проценты и тело вкладов, открытых до начала данных.
 */
const unlinkedTotals = computed(() => {
  const ops = data.value?.unlinked ?? []
  const out = ops.filter(op => op.direction === 'DEBIT').reduce((s, op) => s + op.amount, 0)
  const back = ops.filter(op => op.direction === 'CREDIT').reduce((s, op) => s + op.amount, 0)
  const dates = ops.map(op => op.date).sort()
  return { out, back, diff: back - out, from: dates[0] ?? null, to: dates[dates.length - 1] ?? null }
})

/** Миллионы — с двумя знаками, меньше — рублями. */
function millions(n: number): string {
  const abs = Math.abs(n)
  return abs >= 1_000_000
    ? `${(abs / 1_000_000).toLocaleString('ru-RU', { minimumFractionDigits: 2, maximumFractionDigits: 2 })} млн`
    : `${formatAmountShort(abs)} ₽`
}

async function load() {
  loading.value = true
  try {
    data.value = await fetchDeposits()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loading.value = false
  }
}

onMounted(load)

function onSaved(response: DepositsResponse) {
  data.value = response
  editing.value = null
}

const open = computed(() => data.value?.deposits.filter(d => !d.closed) ?? [])
const openSavings = computed(() => data.value?.savings.filter(d => !d.closed) ?? [])
const closed = computed(() => [...(data.value?.deposits ?? []), ...(data.value?.savings ?? [])].filter(d => d.closed))
const rubDeposits = computed(() => open.value.filter(d => d.currency === 'RUB'))
const rubSavings = computed(() => openSavings.value.filter(d => d.currency === 'RUB'))
const rub = computed(() => [...rubDeposits.value, ...rubSavings.value])
const empty = computed(() => !!data.value && data.value.deposits.length === 0 && data.value.savings.length === 0)

const total = computed(() => rub.value.reduce((s, d) => s + d.balance, 0))
const thisYear = new Date().getFullYear()
const interestThisYear = computed(() => data.value?.interestByYear.find(y => y.year === thisYear)?.amount ?? 0)

/** Средняя ставка, взвешенная по остатку. */
const avgRate = computed(() => {
  const withRate = rub.value.filter(d => d.rate != null)
  const weight = withRate.reduce((s, d) => s + d.balance, 0)
  if (weight <= 0) return null
  return withRate.reduce((s, d) => s + d.balance * (d.rate ?? 0), 0) / weight
})

const nextPayout = computed(() => {
  const list = open.value.filter(d => d.forecast).map(d => d.forecast!)
  if (list.length === 0) return null
  const date = list.map(f => f.nextInterestDate).sort()[0]
  return { date, amount: list.filter(f => f.nextInterestDate === date).reduce((s, f) => s + f.nextInterest, 0) }
})

/** Календарь окончаний: только вклады с указанной датой. */
/** Банки, где вклады больше страховки АСВ, — главный риск на странице, поэтому наверху. */
const overLimit = computed(() =>
  data.value ? data.value.banks.filter(b => b.amount > data.value!.insuranceLimit) : []
)

const endings = computed(() => open.value.filter(d => d.endsOn).sort((a, b) => a.endsOn!.localeCompare(b.endsOn!)))

/** Откуда ставка: ручное > банк > по начислениям. */
function rateSource(d: Deposit): string {
  if (d.manual.rate != null) return 'вручную'
  if (d.bank?.rate != null) return 'от банка'
  return d.rateAuto != null ? 'по начислениям' : ''
}

function capitalizationText(d: Deposit): string {
  const payout = d.bank?.payout === 'END' ? 'проценты в конце срока'
    : d.bank?.payoutAccount ? `проценты на ${d.bank.payoutAccount}`
    : d.bank?.payout === 'MONTHLY' ? 'проценты ежемесячно' : null
  if (d.capitalization == null) return payout ?? 'не видно'
  return [d.capitalization ? 'да' : 'нет', payout].filter(Boolean).join(', ')
}

/**
 * Проценты по данным банка, если они расходятся с операциями больше чем на рубль: часть истории
 * вклада не загружена.
 */
function bankInterestDiff(d: Deposit): number | null {
  const bank = d.bank?.interest
  return bank != null && Math.abs(bank - d.interestTotal) >= 1 ? bank : null
}

function pct(rate: number | null): string {
  return rate == null ? '—' : `${rate.toLocaleString('ru-RU', { minimumFractionDigits: 2, maximumFractionDigits: 3 })} %`
}

function money(amount: number, currency = 'RUB'): string {
  return `${formatAmount(amount)} ${currency === 'RUB' ? '₽' : currency}`
}

function daysLabel(days: number): string {
  if (days < 0) return `прошло ${-days} ${pluralizeRu(-days, ['день', 'дня', 'дней'])}`
  if (days === 0) return 'сегодня'
  return `через ${days} ${pluralizeRu(days, ['день', 'дня', 'дней'])}`
}

function bankWidth(amount: number): number {
  const limit = data.value?.insuranceLimit ?? 1
  const max = Math.max(limit, ...(data.value?.banks.map(b => b.amount) ?? []))
  return (amount / max) * 100
}

const limitPosition = computed(() => {
  const limit = data.value?.insuranceLimit ?? 1
  const max = Math.max(limit, ...(data.value?.banks.map(b => b.amount) ?? []))
  return (limit / max) * 100
})

async function openOperation(op: UnlinkedOperation) {
  try {
    details.open(await fetchTransaction(op.transactionId))
  } catch (e) {
    error.value = errorMessage(e)
  }
}
</script>

<template>
  <div class="page page-enter">
   <div class="page-inner">
    <header class="page-head">
      <h1 class="page-title">Вклады</h1>
      <HelpHint>
        <p>Вклады появляются сами при импорте. Остаток, ставка и проценты считаются из операций: ставка — из начислений, смена ставки видна как новый срок.</p>
        <p>Ставку, срок и выплату процентов отдаёт банк в выгрузке расширением (Т-Банк, БСПБ). Чего не отдаёт — в «Условиях» вклада; ручное главнее банка.</p>
      </HelpHint>
      <ProgressSpinner v-if="loading" class="dep-spinner" stroke-width="6" />
    </header>

    <Message v-if="error" severity="error" closable @close="error = null">{{ error }}</Message>

    <template v-if="data">
      <p v-if="empty" class="empty">
        Вкладов пока нет. Они узнаются по списку счетов банка или по пополнению вклада в загруженной выписке.
      </p>

      <section v-if="rub.length" class="dep-stats">
        <div class="stat card">
          <span class="label">Отложено</span>
          <span class="stat-value">{{ formatAmountShort(total) }} ₽</span>
          <span class="stat-sub">
            {{ rubDeposits.length }} {{ pluralizeRu(rubDeposits.length, ['вклад', 'вклада', 'вкладов']) }}<template v-if="rubSavings.length">,
            {{ rubSavings.length }} {{ pluralizeRu(rubSavings.length, ['накопительный', 'накопительных', 'накопительных']) }}</template>
          </span>
        </div>
        <div class="stat card">
          <span class="label">Средняя ставка</span>
          <span class="stat-value">{{ pct(avgRate == null ? null : Math.round(avgRate * 100) / 100) }}</span>
          <span class="stat-sub">взвешена по остатку</span>
        </div>
        <div class="stat card">
          <span class="label">Проценты за {{ thisYear }}</span>
          <span class="stat-value">{{ formatAmountShort(interestThisYear) }} ₽</span>
          <span class="stat-sub">все начисления, и на остаток</span>
        </div>
        <div v-if="nextPayout" class="stat card">
          <span class="label">Следующее начисление</span>
          <span class="stat-value">≈ {{ formatAmountShort(nextPayout.amount) }} ₽</span>
          <span class="stat-sub">{{ formatDateHuman(nextPayout.date) }}</span>
        </div>
      </section>

      <div v-for="b in overLimit" :key="b.bankId" class="limit-alert">
        <i class="pi pi-exclamation-triangle" />
        <span>
          <b>{{ b.label }}: {{ formatAmountShort(b.amount - data.insuranceLimit) }} ₽ сверх лимита АСВ.</b>
          Застраховано {{ formatAmountShort(data.insuranceLimit) }} ₽ на банк, {{ b.fromBalances ? 'на всех счетах' : 'на вкладах' }} {{ formatAmountShort(b.amount) }} ₽.
        </span>
      </div>

      <section class="dep-cards">
        <article v-for="d in open" :key="d.accountId" class="card dep-card">
          <header class="dc-head">
            <div class="dc-name">
              <span class="dc-title">{{ d.name }}</span>
              <span class="dc-bank">{{ d.bankLabel }}<template v-if="d.note"> · {{ d.note }}</template></span>
            </div>
            <Button label="Условия" icon="pi pi-pencil" text size="small" severity="secondary" @click="editing = d" />
          </header>

          <div class="dc-main">
            <span class="dc-balance mono">{{ money(d.balance, d.currency) }}</span>
            <span class="dc-rate">
              {{ pct(d.rate) }}
              <span class="dc-tag" :class="{ manual: d.manual.rate != null }">{{ rateSource(d) }}</span>
            </span>
          </div>

          <dl class="dc-facts">
            <dt>Срок</dt>
            <dd>
              с {{ formatDate(d.termStart) }}
              <template v-if="d.endsOn"> по {{ formatDate(d.endsOn) }} · <b>{{ daysLabel(d.daysLeft!) }}</b></template>
              <template v-else> · <span class="muted">окончание не указано</span></template>
            </dd>
            <dt>Капитализация</dt>
            <dd>{{ capitalizationText(d) }}</dd>
            <dt>Проценты</dt>
            <dd>
              <span class="mono">{{ money(d.interestThisYear, d.currency) }}</span> за {{ thisYear }}
              <template v-if="d.interestTotal !== d.interestThisYear">
                · <span class="mono">{{ money(d.interestTotal, d.currency) }}</span> всего
              </template>
              <span
                v-if="bankInterestDiff(d) != null"
                class="dc-diff"
                title="Банк насчитал другую сумму — похоже, часть истории вклада не загружена"
              >· банк: <span class="mono">{{ money(bankInterestDiff(d)!, d.currency) }}</span></span>
            </dd>
            <template v-if="d.forecast">
              <dt>Дальше</dt>
              <dd>
                ≈ <span class="mono">{{ money(d.forecast.nextInterest, d.currency) }}</span>
                {{ formatDateHuman(d.forecast.nextInterestDate) }}
                <template v-if="d.forecast.interestToEnd != null">
                  · к окончанию ≈ <span class="mono">{{ money(d.forecast.balanceAtEnd!, d.currency) }}</span>
                  (+{{ formatAmountShort(d.forecast.interestToEnd) }})
                </template>
              </dd>
            </template>
          </dl>

          <div v-if="d.ratePeriods.length > 1" class="dc-periods">
            <span class="dc-periods-title">Ставка по срокам</span>
            <span v-for="p in d.ratePeriods" :key="p.from" class="dc-period">
              <span class="mono">{{ pct(p.rate) }}</span>
              <span class="muted">{{ formatDate(p.from) }} — {{ formatDate(p.to) }}</span>
              <span class="mono muted">+{{ formatAmountShort(p.interest) }}</span>
            </span>
          </div>
        </article>
      </section>

      <section v-if="openSavings.length" class="card sav-card">
        <div class="card-head">
          <h2 class="card-title">Накопительные</h2>
          <span class="card-hint">ставка — от банка: по начислениям у накопительных не вычислить</span>
        </div>
        <div v-for="d in openSavings" :key="d.accountId" class="sav-row">
          <div class="dc-name">
            <span class="sav-title">{{ d.name }}</span>
            <span class="dc-bank">
              <template v-if="d.lastInterestDate">последние проценты {{ formatDateHuman(d.lastInterestDate) }}</template>
              <template v-else>начислений не видно</template>
              <template v-if="d.note"> · {{ d.note }}</template>
            </span>
          </div>
          <span class="mono sav-balance">{{ money(d.balance, d.currency) }}</span>
          <span class="dc-rate sav-rate">
            {{ pct(d.rate) }}
            <span class="dc-tag" :class="{ manual: d.manual.rate != null }">{{ rateSource(d) }}</span>
          </span>
          <span class="sav-interest">
            <span class="mono">+{{ money(d.interestThisYear, d.currency) }}</span> за {{ thisYear }}
            <span v-if="d.interestTotal !== d.interestThisYear" class="muted">· {{ money(d.interestTotal, d.currency) }} всего</span>
            <span
              v-if="bankInterestDiff(d) != null"
              class="dc-diff"
              title="Банк насчитал другую сумму — похоже, часть истории счёта не загружена"
            >· банк: {{ money(bankInterestDiff(d)!, d.currency) }}</span>
          </span>
          <Button icon="pi pi-pencil" text size="small" severity="secondary" aria-label="Условия" @click="editing = d" />
        </div>
      </section>

      <div v-if="!empty" class="dep-grid">
       <div class="dep-col">
        <section class="card">
          <div class="card-head"><h2 class="card-title">Окончания</h2></div>
          <p v-if="endings.length === 0" class="empty">
            Даты окончания не указаны — задайте их в «Условиях» вклада.
          </p>
          <div v-for="d in endings" :key="d.accountId" class="end-row" :class="{ soon: d.daysLeft! <= 30 }">
            <span class="end-date">{{ formatDate(d.endsOn) }}</span>
            <span class="end-name">{{ d.name }}</span>
            <span class="end-days">{{ daysLabel(d.daysLeft!) }}</span>
            <span class="mono end-amount">{{ formatAmountShort(d.forecast?.balanceAtEnd ?? d.balance) }} ₽</span>
          </div>
        </section>

        <section class="card">
          <div class="card-head">
            <h2 class="card-title">По банкам</h2>
            <span class="card-hint">лимит АСВ {{ formatAmountShort(data.insuranceLimit) }} ₽ на банк</span>
          </div>
          <div v-for="b in data.banks" :key="b.bankId" class="bank-row">
            <div class="bank-line">
              <span class="bank-name">{{ b.label }}</span>
              <span class="mono">{{ formatAmountShort(b.amount) }} ₽</span>
            </div>
            <span class="bank-sub">
              <template v-if="b.fromBalances">
                все счета<template v-if="b.deposits > 0">, из них на вкладах {{ formatAmountShort(b.deposits) }} ₽</template>
              </template>
              <template v-else>вклады по операциям — остатков банк не отдаёт</template>
            </span>
            <div class="bank-bar">
              <div class="bank-fill" :class="{ over: b.amount > data.insuranceLimit }" :style="{ width: bankWidth(b.amount) + '%' }" />
              <div class="bank-limit" :style="{ left: limitPosition + '%' }" />
            </div>
            <span v-if="b.amount > data.insuranceLimit" class="bank-over">
              сверх лимита {{ formatAmountShort(b.amount - data.insuranceLimit) }} ₽
            </span>
          </div>
          <p class="note">
            Остатки всех открытых счетов банка из последней выгрузки: карты, накопительные, вклады; валютные — по курсу ЦБ.
            Долг по кредитке не вычитается. У банков без остатков — только рублёвые вклады по операциям.
          </p>
        </section>
       </div>
       <div class="dep-col">

        <section class="card">
          <div class="card-head"><h2 class="card-title">Проценты по годам</h2></div>
          <div v-for="y in data.interestByYear" :key="y.year" class="year-row">
            <span>{{ y.year }}</span>
            <span class="mono">{{ formatAmount(y.amount) }} ₽</span>
          </div>
          <p class="note">
            Все начисления категории «Проценты», и на остаток счетов. Проценты закрытых вкладов, у которых
            в данных только сумма закрытия, сюда не попадают.
          </p>
        </section>

        <section v-if="data.unlinked.length" class="card">
          <div class="card-head">
            <h2 class="card-title">Вклады вне данных</h2>
            <span class="card-hint">{{ formatDate(unlinkedTotals.from) }} — {{ formatDate(unlinkedTotals.to) }}</span>
          </div>
          <div class="unl-totals">
            <span class="unl-stat"><span class="label">внесено</span><span class="mono">{{ millions(unlinkedTotals.out) }}</span></span>
            <span class="unl-stat"><span class="label">вернулось</span><span class="mono">{{ millions(unlinkedTotals.back) }}</span></span>
            <span class="unl-stat">
              <span class="label">разница</span>
              <span class="mono" :class="unlinkedTotals.diff < 0 ? 'debit' : 'credit'">{{ unlinkedTotals.diff < 0 ? '−' : '+' }}{{ millions(unlinkedTotals.diff) }}</span>
            </span>
          </div>
          <p class="note">
            Пополнения и закрытия вкладов, чьих счетов в данных нет. Плюс — проценты и тело вкладов, открытых до
            начала данных; минус — вклады, которые ещё не вернулись. Т-Банк не отдаёт операции закрытых вкладов, так
            что историю самих вкладов не выгрузить.
          </p>
          <button class="more-link" @click="showUnlinked = !showUnlinked">
            {{ showUnlinked ? 'Скрыть' : 'Показать' }} операции ({{ data.unlinked.length }})
          </button>
          <button v-for="op in showUnlinked ? data.unlinked : []" :key="op.transactionId" class="unl-row" @click="openOperation(op)">
            <span class="muted">{{ formatDate(op.date) }}</span>
            <span class="unl-desc">{{ op.description ?? (op.direction === 'CREDIT' ? 'С вклада' : 'На вклад') }}</span>
            <span class="mono" :class="op.direction === 'CREDIT' ? 'credit' : 'debit'">
              {{ op.direction === 'CREDIT' ? '+' : '−' }}{{ formatAmountShort(op.amount) }} ₽
            </span>
          </button>
        </section>
       </div>
      </div>

      <section v-if="closed.length" class="dep-closed">
        <button class="more-link" @click="showClosed = !showClosed">
          {{ showClosed ? 'Скрыть' : 'Показать' }} закрытые ({{ closed.length }})
        </button>
        <div v-if="showClosed" class="card">
          <div v-for="d in closed" :key="d.accountId" class="closed-row">
            <span class="end-name">{{ d.name }}</span>
            <span class="muted">{{ formatDate(d.firstDate) }} — {{ formatDate(d.closedOn ?? d.lastDate) }}</span>
            <span class="mono">{{ pct(d.rate) }}</span>
            <span class="mono">+{{ formatAmountShort(d.interestTotal) }} ₽</span>
          </div>
        </div>
      </section>
    </template>

   </div>
    <DepositTermsDialog :deposit="editing" @close="editing = null" @saved="onSaved" />
  </div>
</template>

<style scoped>
.dep-spinner { width: 18px; height: 18px; margin: 0; }

.empty { font-size: var(--fs-sm); color: var(--text-muted); }
.note { margin-top: var(--sp-3); font-size: var(--fs-xs); color: var(--text-muted); line-height: 1.5; }
.mono { font-variant-numeric: tabular-nums; }
.muted { color: var(--text-muted); }
.credit { color: var(--credit); }
.debit { color: var(--debit); }

.dep-stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
  gap: var(--sp-4);
}
.stat { display: flex; flex-direction: column; gap: 2px; }
.stat-value {
  font-size: var(--fs-2xl);
  font-weight: 600;
  letter-spacing: -0.01em;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.stat-sub { font-size: var(--fs-xs); color: var(--text-muted); }

.limit-alert {
  display: flex;
  align-items: flex-start;
  gap: var(--sp-3);
  padding: var(--sp-3) var(--sp-4);
  font-size: var(--fs-sm);
  line-height: 1.5;
  color: var(--debit);
  background: var(--palette-red100);
  border: 1px solid color-mix(in srgb, var(--debit) 25%, transparent);
  border-radius: var(--radius);
}
.limit-alert .pi { margin-top: 3px; }
.limit-alert b { font-weight: 600; }

.dep-cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(440px, 1fr));
  gap: var(--sp-4);
}

.dep-card { display: flex; flex-direction: column; gap: var(--sp-3); }
.dc-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px; }
.dc-name { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.dc-title { font-weight: 600; font-size: var(--fs-lg); }
.dc-bank { font-size: var(--fs-xs); color: var(--text-muted); }

.dc-main { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
.dc-balance { font-size: var(--fs-2xl); font-weight: 600; letter-spacing: -0.01em; }
.dc-rate { font-variant-numeric: tabular-nums; font-size: var(--fs-lg); font-weight: 600; white-space: nowrap; }
.dc-tag {
  margin-left: 4px;
  font-size: var(--fs-xs);
  font-weight: 400;
  color: var(--text-muted);
}
.dc-tag.manual { color: var(--accent); }
.dc-diff { color: var(--warn); cursor: help; }

.sav-card { display: flex; flex-direction: column; }
.sav-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto 150px 240px auto;
  align-items: center;
  gap: var(--sp-4);
  padding: var(--sp-2) 0;
  border-bottom: 1px solid var(--border-soft);
  font-size: var(--fs-sm);
}
.sav-row:last-child { border-bottom: none; }
.sav-title { font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sav-balance { font-weight: 600; text-align: right; white-space: nowrap; }
.sav-rate { font-size: var(--fs-sm); }
.sav-interest { font-size: var(--fs-xs); }
@media (max-width: 900px) {
  .sav-row { grid-template-columns: minmax(0, 1fr) auto auto; }
  .sav-rate, .sav-interest { grid-column: 1 / 3; }
}

.dc-facts {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  gap: 6px 12px;
  font-size: var(--fs-sm);
}
.dc-facts dt { color: var(--text-muted); }
.dc-facts b { font-weight: 600; }

.dc-periods {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-top: var(--sp-3);
  border-top: 1px dashed var(--border);
  font-size: var(--fs-sm);
}
.dc-periods-title { font-size: var(--fs-xs); color: var(--text-muted); margin-bottom: 2px; }
.dc-period { display: grid; grid-template-columns: 80px minmax(0, 1fr) 90px; gap: 8px; }
.dc-period > :last-child { text-align: right; }

.dep-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--sp-4);
  align-items: start;
}
.dep-col { display: flex; flex-direction: column; gap: var(--sp-4); }

@media (max-width: 1000px) {
  .dep-grid { grid-template-columns: 1fr; }
}

.end-row, .closed-row {
  display: grid;
  grid-template-columns: 90px minmax(60px, 1fr) auto auto;
  gap: var(--sp-3);
  padding: 8px 0;
  font-size: var(--fs-sm);
  border-bottom: 1px solid var(--border-soft);
}
.end-row:last-child, .closed-row:last-child { border-bottom: none; }
.end-row.soon .end-days { color: var(--accent); font-weight: 600; }
.end-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.end-days { font-size: var(--fs-xs); color: var(--text-muted); white-space: nowrap; }
.end-amount { text-align: right; }
.closed-row { grid-template-columns: minmax(0, 1fr) auto 80px 100px; }
.closed-row > .mono { text-align: right; }

.bank-row { display: flex; flex-direction: column; gap: 6px; margin-bottom: var(--sp-3); }
.bank-line { display: flex; justify-content: space-between; font-size: var(--fs-sm); }
.bank-name { font-weight: 500; }
.bank-bar { position: relative; height: 8px; border-radius: 4px; background: var(--bg); }
.bank-fill {
  position: absolute;
  inset: 0 auto 0 0;
  border-radius: 4px;
  background: color-mix(in srgb, var(--credit) 55%, transparent);
}
.bank-fill.over { background: color-mix(in srgb, var(--debit) 55%, transparent); }
.bank-limit {
  position: absolute;
  top: -3px;
  bottom: -3px;
  width: 2px;
  margin-left: -1px;
  background: var(--text);
  opacity: 0.55;
}
.bank-over { font-size: var(--fs-xs); font-weight: 500; color: var(--debit); }
.bank-sub { font-size: var(--fs-xs); color: var(--text-muted); margin-top: -4px; }

.year-row {
  display: flex;
  justify-content: space-between;
  padding: 8px 0;
  font-size: var(--fs-sm);
  border-bottom: 1px solid var(--border-soft);
}
.year-row:last-of-type { border-bottom: none; }

.unl-totals { display: flex; flex-wrap: wrap; gap: var(--sp-2) var(--sp-6); margin-bottom: var(--sp-2); }
.unl-stat { display: flex; flex-direction: column; gap: 2px; }
.unl-stat .mono { font-size: var(--fs-lg); font-weight: 600; }

.unl-row {
  width: calc(100% + 16px);
  margin: 0 -8px;
  display: grid;
  grid-template-columns: 90px minmax(0, 1fr) auto;
  gap: var(--sp-3);
  padding: 7px 8px;
  border: none;
  border-radius: var(--radius-sm);
  background: none;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--text);
  text-align: left;
  cursor: pointer;
}
.unl-row:hover { background: var(--bg-subtle); }
.unl-desc { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.more-link {
  margin-bottom: var(--sp-2);
  border: none;
  background: none;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--accent);
  cursor: pointer;
}
</style>
