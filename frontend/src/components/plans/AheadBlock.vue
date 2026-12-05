<script setup lang="ts">
import { computed, onMounted, shallowRef, watch } from 'vue'
import Button from 'primevue/button'
import Message from 'primevue/message'
import PlanEditDialog from './PlanEditDialog.vue'
import PlanTransactionsDialog from './PlanTransactionsDialog.vue'
import { useAhead } from '../../composables/useAhead'
import { useTransactionDetails } from '../../composables/useTransactionDetails'
import {
  closePlan, createPlan, deletePlan, movePlan, reopenPlan, setPlanPaid, updatePlan,
  type AheadItem, type PlanRequest
} from '../../api/plans'
import { formatAmountShort, formatDateHuman } from '../../utils/format'

/**
 * «Впереди»: что предстоит заплатить в этом месяце и паре следующих. Планы никак не влияют на
 * статистику, плитку и «где подужаться» — это список напоминаний с суммой. Закрывается всё руками;
 * единственное выводимое — «хватит до» у предоплаты.
 */
const { data, error, load, mutate } = useAhead()
const { structureChanged, notifyStructureChanged } = useTransactionDetails()

onMounted(() => void load())
// Привязали операции (из ленты, панели, карточки) — остатки поменялись.
watch(structureChanged, () => void load())

const money = (n: number) => `${formatAmountShort(n)} ₽`

function monthTitle(ym: string, short = false): string {
  const [y, m] = ym.split('-').map(Number)
  const name = new Date(y, m - 1, 1).toLocaleString('ru', { month: short ? 'short' : 'long' }).replace('.', '')
  return short ? name : name[0].toUpperCase() + name.slice(1)
}

function shift(ym: string, delta: number): string {
  const [y, m] = ym.split('-').map(Number)
  const d = new Date(y, m - 1 + delta, 1)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
}

const isEmpty = computed(() => {
  const d = data.value
  return !d || (d.overdue.length === 0 && d.later.length === 0 && d.months.every(m => m.items.length === 0))
})

const showLater = shallowRef(false)

/** Месяцы без записей не показываем — «пока ничего» только занимает место. */
const visibleMonths = computed(() => (data.value?.months ?? []).filter(m => m.items.length > 0))

// ─── Описание строки ──────────────────────────────────────────────

const KIND_TAG: Record<AheadItem['kind'], string> = { ONCE: 'разово', MONTHLY: 'каждый месяц', PREPAID: 'предоплата' }

function daysLeft(item: AheadItem): number | null {
  if (!item.coveredUntil || !data.value) return null
  const ms = new Date(`${item.coveredUntil}T00:00:00`).getTime() - new Date(`${data.value.today}T00:00:00`).getTime()
  return Math.round(ms / 86_400_000)
}

function coverage(item: AheadItem): string {
  const days = daysLeft(item)
  if (days === null) return 'пополнений не видно — укажите «покрыто до»'
  if (days < 0) return `кончилось ${formatDateHuman(item.coveredUntil!)}`
  const span = days >= 45 ? `≈ ${Math.round(days / 30.4)} мес.` : `${days} дн.`
  return `хватит до ${formatDateHuman(item.coveredUntil!)} (${span})${item.coveredManual ? ' · дата задана руками' : ''}`
}

function subline(item: AheadItem): string {
  if (item.kind === 'PREPAID') return coverage(item)
  const parts: string[] = []
  if (item.overdue && item.kind === 'MONTHLY') parts.push(`за ${monthTitle(item.month).toLowerCase()}`)
  if (item.kind === 'ONCE' && item.overdue) parts.push(`планировалось на ${monthTitle(item.month).toLowerCase()}`)
  if (item.linkedCount > 0) {
    parts.push(`${item.linkedCount} операц., нетто ${item.spent < 0 ? '−' : ''}${money(Math.abs(item.spent))}`)
  }
  if (item.spent > item.amount && !item.done) parts.push(`сверх плана ${money(item.spent - item.amount)}`)
  if (item.kind === 'MONTHLY' && item.seen && item.seen > 0 && item.linkedCount === 0) {
    parts.push(`по получателю уже прошло ${money(item.seen)}`)
  }
  return parts.join(' · ')
}

function amountText(item: AheadItem): string {
  if (item.kind === 'PREPAID') return `${money(item.amount)}/мес`
  if (item.done) return money(item.amount)
  return `≈ ${money(item.remaining)}`
}

function amountHint(item: AheadItem): string {
  if (item.kind === 'PREPAID') return 'Цена в месяц — столько нужно пополнить, чтобы покрыть месяц'
  if (item.linkedCount > 0) return `Начальная сумма ${money(item.amount)}, привязано ${money(item.spent)}`
  return `Начальная сумма ${money(item.amount)}`
}

// ─── Действия ─────────────────────────────────────────────────────

const busy = shallowRef(false)

async function run(action: () => Promise<import('../../api/plans').AheadResponse>) {
  busy.value = true
  try {
    await mutate(action)
  } finally {
    busy.value = false
  }
}

function toggleDone(item: AheadItem) {
  if (item.kind === 'MONTHLY') return run(() => setPlanPaid(item.planId, item.month, !item.done))
  if (item.kind === 'ONCE') return run(() => (item.done ? reopenPlan(item.planId) : closePlan(item.planId)))
}

function moveNext(item: AheadItem) {
  const base = data.value?.month ?? item.month
  return run(() => movePlan(item.planId, shift(item.month < base ? base : item.month, item.month < base ? 0 : 1)))
}

function remove(item: AheadItem) {
  if (!window.confirm(`Удалить «${item.name}»? Привязанные операции останутся, тег снимется.`)) return
  return run(async () => {
    const response = await deletePlan(item.planId)
    notifyStructureChanged()
    return response
  })
}

// ─── Диалоги ──────────────────────────────────────────────────────

const editVisible = shallowRef(false)
const editing = shallowRef<AheadItem | null>(null)
const saving = shallowRef(false)

function openCreate() {
  editing.value = null
  editVisible.value = true
}

function openEdit(item: AheadItem) {
  editing.value = item
  editVisible.value = true
}

async function save(request: PlanRequest) {
  saving.value = true
  try {
    const target = editing.value
    const ok = await mutate(async () => {
      if (target) return updatePlan(target.planId, request)
      return (await createPlan(request)).ahead
    })
    if (ok) editVisible.value = false
  } finally {
    saving.value = false
  }
}

const pickVisible = shallowRef(false)
const picking = shallowRef<AheadItem | null>(null)

function openTransactions(item: AheadItem) {
  picking.value = item
  pickVisible.value = true
}

async function onPicked() {
  await load()
  notifyStructureChanged()
}

const canLink = (item: AheadItem) => item.kind !== 'PREPAID'
</script>

<template>
  <section class="ahead card">
    <div class="card-head">
      <h2 class="card-title">Впереди</h2>
      <span v-if="data && !isEmpty && data.currentTotal > 0" class="ahead-total" :title="`Осталось заплатить в ${monthTitle(data.month).toLowerCase()} и просроченное`">
        ещё ≈ <b>{{ money(data.currentTotal) }}</b>
        <span v-if="data.overdueTotal > 0" class="ahead-overdue-note">в т.ч. просрочено {{ money(data.overdueTotal) }}</span>
      </span>
      <Button class="ahead-add" icon="pi pi-plus" label="Добавить" severity="secondary" text size="small" @click="openCreate" />
    </div>

    <Message v-if="error" severity="error" class="ahead-error" closable @close="error = null">{{ error }}</Message>

    <p v-if="isEmpty" class="ahead-empty">
      Запланируйте то, что предстоит оплатить: день рождения, ЖКХ, путешествие, продление хостинга.
      Привязывайте к записям операции — остаток будет уменьшаться, а в ленте появится тег.
    </p>

    <template v-else-if="data">
      <div v-if="data.overdue.length" class="ahead-group ahead-group--overdue">
        <div class="ahead-month">
          <span><i class="pi pi-exclamation-circle" /> Просрочено</span>
          <span class="ahead-month-total">{{ money(data.overdueTotal) }}</span>
        </div>
        <div v-for="item in data.overdue" :key="`${item.planId}-${item.month}`" class="ahead-row ahead-row--overdue">
          <button
            v-if="item.kind !== 'PREPAID'"
            type="button"
            class="ahead-check"
            :class="{ on: item.done }"
            :disabled="busy"
            :title="item.kind === 'MONTHLY' ? 'Отметить оплаченным' : 'Состоялось — закрыть'"
            @click="toggleDone(item)"
          ><i v-if="item.done" class="pi pi-check" /></button>
          <i v-else class="pi pi-clock ahead-ico" title="Предоплата кончилась" />
          <div class="ahead-main">
            <span class="ahead-name">{{ item.name }}<span class="ahead-kind">{{ KIND_TAG[item.kind] }}</span></span>
            <span v-if="subline(item)" class="ahead-sub">{{ subline(item) }}</span>
          </div>
          <span class="ahead-amount" :title="amountHint(item)">{{ amountText(item) }}</span>
          <span class="ahead-actions">
            <Button v-if="canLink(item)" icon="pi pi-list-check" text rounded severity="secondary" size="small" title="Выбрать операции" @click="openTransactions(item)" />
            <Button v-if="item.kind === 'ONCE'" icon="pi pi-arrow-right" text rounded severity="secondary" size="small" title="Перенести на текущий месяц" @click="moveNext(item)" />
            <Button icon="pi pi-pencil" text rounded severity="secondary" size="small" title="Изменить" @click="openEdit(item)" />
            <Button icon="pi pi-trash" text rounded severity="secondary" size="small" title="Удалить" @click="remove(item)" />
          </span>
        </div>
      </div>

      <div v-for="m in visibleMonths" :key="m.month" class="ahead-group" :class="{ current: m.month === data.month }">
        <div class="ahead-month">
          <span>{{ monthTitle(m.month) }}</span>
          <span class="ahead-month-total">{{ money(m.total) }}</span>
        </div>
        <div
          v-for="item in m.items"
          :key="`${item.planId}-${item.month}`"
          class="ahead-row"
          :class="{ done: item.done }"
        >
          <button
            v-if="item.kind !== 'PREPAID'"
            type="button"
            class="ahead-check"
            :class="{ on: item.done }"
            :disabled="busy"
            :title="item.kind === 'MONTHLY' ? (item.done ? 'Месяц оплачен — снять отметку' : 'Отметить оплаченным') : (item.done ? 'Закрыто — открыть снова' : 'Состоялось — закрыть')"
            @click="toggleDone(item)"
          ><i v-if="item.done" class="pi pi-check" /></button>
          <i v-else class="pi pi-clock ahead-ico" title="Предоплаченный сервис" />
          <div class="ahead-main">
            <span class="ahead-name">{{ item.name }}<span class="ahead-kind">{{ KIND_TAG[item.kind] }}</span></span>
            <span v-if="subline(item)" class="ahead-sub">{{ subline(item) }}</span>
          </div>
          <span class="ahead-amount" :title="amountHint(item)">{{ amountText(item) }}</span>
          <span class="ahead-actions">
            <Button v-if="canLink(item)" icon="pi pi-list-check" text rounded severity="secondary" size="small" title="Выбрать операции" @click="openTransactions(item)" />
            <Button v-if="item.kind === 'ONCE' && !item.done" icon="pi pi-arrow-right" text rounded severity="secondary" size="small" title="Перенести на следующий месяц" @click="moveNext(item)" />
            <Button icon="pi pi-pencil" text rounded severity="secondary" size="small" title="Изменить" @click="openEdit(item)" />
            <Button icon="pi pi-trash" text rounded severity="secondary" size="small" title="Удалить" @click="remove(item)" />
          </span>
        </div>
      </div>

      <div v-if="data.later.length" class="ahead-later">
        <button type="button" class="more-link" @click="showLater = !showLater">
          {{ showLater ? 'свернуть' : `Дальше горизонта и справка — ${data.later.length}` }}
        </button>
        <template v-if="showLater">
          <div v-for="item in data.later" :key="`${item.planId}-${item.month}`" class="ahead-row ahead-row--later">
            <i class="pi ahead-ico" :class="item.kind === 'PREPAID' ? 'pi-clock' : 'pi-calendar'" />
            <div class="ahead-main">
              <span class="ahead-name">{{ item.name }}<span class="ahead-kind">{{ item.kind === 'ONCE' ? `${monthTitle(item.month, true)} ${item.month.slice(0, 4)}` : KIND_TAG[item.kind] }}</span></span>
              <span v-if="subline(item)" class="ahead-sub">{{ subline(item) }}</span>
            </div>
            <span class="ahead-amount" :title="amountHint(item)">{{ amountText(item) }}</span>
            <span class="ahead-actions">
              <Button v-if="canLink(item)" icon="pi pi-list-check" text rounded severity="secondary" size="small" title="Выбрать операции" @click="openTransactions(item)" />
              <Button icon="pi pi-pencil" text rounded severity="secondary" size="small" title="Изменить" @click="openEdit(item)" />
              <Button icon="pi pi-trash" text rounded severity="secondary" size="small" title="Удалить" @click="remove(item)" />
            </span>
          </div>
        </template>
      </div>
    </template>

    <PlanEditDialog
      v-model:visible="editVisible"
      :plan="editing"
      :default-month="data?.month ?? new Date().toISOString().slice(0, 7)"
      :saving="saving"
      @save="save"
    />
    <PlanTransactionsDialog v-model:visible="pickVisible" :plan="picking" @saved="onPicked" />
  </section>
</template>

<style scoped>
.ahead-total { margin-left: auto; font-size: var(--fs-sm); color: var(--text-muted); }
.ahead-sub { line-height: 1.25; }
.ahead-total b { color: var(--text); font-weight: 600; font-variant-numeric: tabular-nums; }
.ahead-overdue-note { margin-left: 8px; color: var(--debit); }
.ahead-add { margin-left: var(--sp-2); }
.card-head:not(:has(.ahead-total)) .ahead-add { margin-left: auto; }
.ahead-error { margin-bottom: var(--sp-3); }

.ahead-empty { margin: 0; font-size: var(--fs-sm); color: var(--text-muted); max-width: 70ch; }

.ahead-group + .ahead-group { margin-top: var(--sp-3); }
.ahead-month {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding-bottom: 4px;
  border-bottom: 1px solid var(--border-soft);
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-muted);
}
.ahead-group.current .ahead-month { color: var(--text); }
.ahead-group--overdue .ahead-month { color: var(--debit); }
.ahead-month-total { font-variant-numeric: tabular-nums; }

.ahead-row {
  display: grid;
  grid-template-columns: 20px minmax(0, 1fr) auto auto;
  align-items: center;
  gap: var(--sp-2);
  min-height: 34px;
  padding: 2px 8px;
  margin: 0 -8px;
  border-radius: var(--radius-sm);
}
.ahead-row:hover { background: var(--bg-subtle); }
.ahead-row.done .ahead-name, .ahead-row.done .ahead-amount { color: var(--text-muted); text-decoration: line-through; }
.ahead-row--later { opacity: 0.85; }

.ahead-check {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border: 1.5px solid color-mix(in srgb, var(--text-muted) 60%, transparent);
  border-radius: 5px;
  background: var(--bg-surface);
  color: #fff;
  cursor: pointer;
}
.ahead-check:hover { border-color: var(--accent); }
.ahead-check.on { background: var(--credit); border-color: var(--credit); }
.ahead-check .pi { font-size: 11px; font-weight: 700; }
.ahead-ico { font-size: 16px; color: var(--text-muted); text-align: center; }
.ahead-row--overdue .ahead-ico { color: var(--warn); }

.ahead-main { display: flex; flex-direction: column; min-width: 0; line-height: 1.3; }
.ahead-name { font-size: var(--fs-sm); font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ahead-kind { margin-left: 8px; font-size: var(--fs-xs); font-weight: 400; color: var(--text-muted); }
.ahead-sub { font-size: var(--fs-xs); color: var(--text-muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ahead-row--overdue .ahead-sub { color: color-mix(in srgb, var(--debit) 80%, var(--text-muted)); }

.ahead-amount { font-size: var(--fs-sm); font-variant-numeric: tabular-nums; white-space: nowrap; text-align: right; }

.ahead-actions { display: inline-flex; opacity: 0; transition: opacity 120ms ease; }
.ahead-row:hover .ahead-actions, .ahead-actions:focus-within { opacity: 1; }

.ahead-later { margin-top: var(--sp-3); }
.more-link {
  border: none;
  background: none;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--accent);
  cursor: pointer;
  padding: 0;
}
</style>
