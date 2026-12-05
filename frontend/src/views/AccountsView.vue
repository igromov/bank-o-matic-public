<script setup lang="ts">
import { computed, onMounted, shallowRef } from 'vue'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import { fetchAccounts, setAccountClosed, type Account, type AccountType } from '../api/accounts'
import BalanceHistory from '../components/accounts/BalanceHistory.vue'
import { cardTail, deleteCard, fetchCards, type Card } from '../api/cards'
import HelpHint from '../components/HelpHint.vue'
import { formatAmount, formatAmountShort, formatDate, formatDateHuman, pluralizeRu } from '../utils/format'
import { errorMessage } from '../utils/errors'

/**
 * Счета: сколько денег где лежит. Остаток — от банка (выгрузка расширением перезаписывает его
 * каждый раз), у банков без остатков — сумма операций, если история загружена целиком.
 */
const accounts = shallowRef<Account[]>([])
const historyRevision = shallowRef(0)
const cardList = shallowRef<Card[]>([])
const loading = shallowRef(false)
const error = shallowRef<string | null>(null)
const showClosed = shallowRef(false)
/** Банки, у которых развёрнуты пустые валютные счета. */
const showEmpty = shallowRef<Set<string>>(new Set())

function toggleEmpty(bankId: string) {
  const next = new Set(showEmpty.value)
  if (!next.delete(bankId)) next.add(bankId)
  showEmpty.value = next
}

onMounted(async () => {
  loading.value = true
  try {
    ;[accounts.value, cardList.value] = await Promise.all([fetchAccounts(), fetchCards()])
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loading.value = false
  }
})

/** Закрыть руками — у банков без списка счетов (Озон, Яндекс) иначе никак; открыть — обратно. */
async function toggleClosed(a: Account) {
  try {
    const updated = await setAccountClosed(a.id, !a.closedOn)
    accounts.value = accounts.value.map(x => (x.id === updated.id ? updated : x))
    historyRevision.value++
  } catch (e) {
    error.value = errorMessage(e)
  }
}

/** Карту другого банка, отмеченную своей руками, — убрать: её переводы снова считаются по данным банка. */
async function removeCard(card: Card) {
  try {
    await deleteCard(card.id)
    cardList.value = cardList.value.filter(c => c.id !== card.id)
  } catch (e) {
    error.value = errorMessage(e)
  }
}

/** Остаток старше недели — повод выгрузить банк заново. */
const STALE_DAYS = 7

const TYPE_LABELS: Record<AccountType, string> = {
  CURRENT: 'счёт',
  DEPOSIT: 'вклад',
  SAVING: 'накопительный',
  CREDIT: 'кредитка',
  JOINT: 'совместный',
}

interface Row {
  account: Account
  title: string
  /** Остаток в валюте счёта: от банка или по операциям; null — оценить нельзя. */
  amount: number | null
  /** В рублях; null — валютный без курса. */
  rub: number | null
  /** Посчитан по операциям, а не взят у банка. */
  computed: boolean
}

const isEmptyForeign = (r: Row) => r.account.currency !== 'RUB' && r.amount === 0

/** «Т-Банк, Black Premium ··8104» → «Black Premium ··8104»: банк и так в заголовке. */
function shortName(name: string): string {
  const comma = name.indexOf(', ')
  const rest = comma >= 0 ? name.slice(comma + 2) : name
  return rest.charAt(0).toUpperCase() + rest.slice(1)
}

function toRow(a: Account): Row {
  const title = shortName(a.name)
  if (a.balance != null) return { account: a, title, amount: a.balance, rub: a.balanceRub, computed: false }
  // Отрицательная сумма операций — история загружена не с открытия счёта, оценки нет.
  if (a.computedBalance < 0) return { account: a, title, amount: null, rub: null, computed: true }
  const rub = a.currency === 'RUB' ? a.computedBalance : null
  return { account: a, title, amount: a.computedBalance, rub, computed: true }
}

const open = computed(() => accounts.value.filter(a => !a.closedOn).map(toRow))
const closed = computed(() =>
  accounts.value.filter(a => a.closedOn).sort((x, y) => y.closedOn!.localeCompare(x.closedOn!))
)

const sum = (rows: Row[]) => rows.reduce((s, r) => s + (r.rub ?? 0), 0)
const isSavings = (r: Row) => r.account.type === 'DEPOSIT' || r.account.type === 'SAVING'
/** Совместный счёт — деньги там общие: перевод туда уже посчитан тратой, в «мои» не входит. */
const isJoint = (r: Row) => r.account.type === 'JOINT'

const own = computed(() => open.value.filter(r => !isJoint(r)))
const total = computed(() => sum(own.value))
const savings = computed(() => sum(own.value.filter(isSavings)))
const cards = computed(() => sum(own.value.filter(r => !isSavings(r) && r.account.type !== 'CREDIT')))
const creditDebt = computed(() => sum(own.value.filter(r => r.account.type === 'CREDIT')))
const joint = computed(() => open.value.filter(isJoint))
/** Сколько счетов не попало в итог: валютный без курса или остаток не оценить. */
const uncounted = computed(() => own.value.filter(r => r.rub == null).length)

/** Карты счёта: действующие и старые (перевыпущенные — видны только по операциям). */
const cardsByAccount = computed(() => {
  const map = new Map<number, { current: Card[]; old: Card[] }>()
  for (const c of cardList.value) {
    if (c.accountId == null) continue
    const entry = map.get(c.accountId) ?? { current: [], old: [] }
    ;(c.listed ? entry.current : entry.old).push(c)
    map.set(c.accountId, entry)
  }
  return map
})
/** Свои карты в банках, которые не загружены: привязанные в другом банке или отмеченные руками. */
const foreignCards = computed(() => cardList.value.filter(c => c.accountId == null))

function cardTitle(c: Card): string {
  return [
    c.paymentSystem,
    c.expiresOn ? `до ${formatDate(c.expiresOn)}` : null,
    c.lastOperation ? `последняя операция ${formatDate(c.lastOperation)}` : null,
  ].filter(Boolean).join(' · ')
}

interface BankBlock {
  bankId: string
  label: string
  rows: Row[]
  /** Пустые валютные счета (EUR/GBP/TRY у Т-Банка) — свёрнуты в «ещё N пустых». */
  empty: Row[]
  total: number
  balanceAt: string | null
}

const ORDER: Record<AccountType, number> = { CURRENT: 0, JOINT: 1, CREDIT: 2, SAVING: 3, DEPOSIT: 4 }

const banks = computed<BankBlock[]>(() => {
  const byBank = new Map<string, Row[]>()
  for (const r of open.value) byBank.set(r.account.bankId, [...(byBank.get(r.account.bankId) ?? []), r])
  return [...byBank.entries()]
    .map(([bankId, rows]) => ({
      bankId,
      label: rows[0].account.bankLabel,
      rows: rows
        .filter(r => !isEmptyForeign(r))
        .sort((a, b) => ORDER[a.account.type] - ORDER[b.account.type] || (b.rub ?? 0) - (a.rub ?? 0)),
      empty: rows.filter(isEmptyForeign),
      total: sum(rows.filter(r => !isJoint(r))),
      balanceAt: rows.map(r => r.account.balanceAt).filter((d): d is string => !!d).sort().pop() ?? null,
    }))
    .sort((a, b) => b.total - a.total)
})

function daysSince(iso: string): number {
  return Math.floor((Date.now() - new Date(iso).getTime()) / 86_400_000)
}

function freshness(b: BankBlock): { text: string; stale: boolean } {
  if (!b.balanceAt) return { text: 'остатки по операциям', stale: false }
  const days = daysSince(b.balanceAt)
  const when = days <= 0 ? 'сегодня' : days === 1 ? 'вчера' : `${days} ${pluralizeRu(days, ['день', 'дня', 'дней'])} назад`
  return { text: `остатки ${when}`, stale: days > STALE_DAYS }
}

function money(amount: number, currency: string): string {
  const sign = amount < 0 ? '−' : ''
  return `${sign}${formatAmount(amount)} ${currency === 'RUB' ? '₽' : currency}`
}
</script>

<template>
  <div class="page page-enter">
   <div class="page-inner">
    <header class="page-head">
      <h1 class="page-title">Счета</h1>
      <HelpHint>
        <p>Остатки приходят из выгрузки расширением — каждая выгрузка их обновляет. Валютные — в рублях по курсу ЦБ на день выгрузки.</p>
        <p>У банков, которые остатков не отдают (Яндекс, Озон), остаток — сумма всех операций: верен, если загружена вся история счёта.</p>
        <p>Счёт закрывается сам, когда пропадает из списка счетов банка. У банков без списка (Озон, Яндекс) закрыть можно руками — крестиком у счёта.</p>
      </HelpHint>
      <ProgressSpinner v-if="loading" class="acc-spinner" stroke-width="6" />
    </header>

    <Message v-if="error" severity="error" closable @close="error = null">{{ error }}</Message>

    <p v-if="!loading && accounts.length === 0 && !error" class="empty">Счетов пока нет — они заводятся при загрузке.</p>

    <section v-if="open.length" class="acc-stats">
      <div class="stat card">
        <span class="label">Всего</span>
        <span class="stat-value">{{ formatAmountShort(total) }} ₽</span>
        <span class="stat-sub">
          {{ own.length }} {{ pluralizeRu(own.length, ['счёт', 'счёта', 'счетов']) }}
          <template v-if="uncounted"> · {{ uncounted }} без оценки в рублях</template>
        </span>
      </div>
      <div class="stat card">
        <span class="label">На картах и счетах</span>
        <span class="stat-value">{{ formatAmountShort(cards) }} ₽</span>
        <span class="stat-sub">свободные деньги</span>
      </div>
      <div class="stat card">
        <span class="label">Отложено</span>
        <span class="stat-value">{{ formatAmountShort(savings) }} ₽</span>
        <span class="stat-sub">вклады и накопительные</span>
      </div>
      <div v-if="creditDebt < 0" class="stat card">
        <span class="label">Долг по кредиткам</span>
        <span class="stat-value debit">{{ formatAmountShort(creditDebt) }} ₽</span>
        <span class="stat-sub">уже вычтен из «Всего»</span>
      </div>
      <div v-if="joint.length" class="stat card">
        <span class="label">На общем счёте</span>
        <span class="stat-value">{{ formatAmountShort(sum(joint)) }} ₽</span>
        <span class="stat-sub">не входит во «Всего»: переводы туда — траты</span>
      </div>
    </section>

    <BalanceHistory v-if="accounts.length" :revision="historyRevision" />

    <section class="acc-banks">
      <article v-for="b in banks" :key="b.bankId" class="card bank-card">
        <header class="bank-head">
          <div class="bank-name">
            <span class="bank-title">{{ b.label }}</span>
            <span class="bank-fresh" :class="{ stale: freshness(b).stale }">{{ freshness(b).text }}</span>
          </div>
          <span class="bank-total mono">{{ formatAmountShort(b.total) }} ₽</span>
        </header>

        <div v-for="r in showEmpty.has(b.bankId) ? [...b.rows, ...b.empty] : b.rows" :key="r.account.id" class="acc-row">
          <div class="acc-name">
            <span class="acc-title">{{ r.title }}</span>
            <span class="acc-sub">
              {{ TYPE_LABELS[r.account.type] }}
              <template v-if="r.account.openedOn"> · с {{ formatDate(r.account.openedOn) }}</template>
              <template v-if="r.account.creditLimit != null"> · лимит {{ formatAmountShort(r.account.creditLimit) }}</template>
              <template v-if="isJoint(r)"> · не в итоге</template>
            </span>
            <span v-if="cardsByAccount.get(r.account.id)" class="acc-cards">
              <span
                v-for="c in cardsByAccount.get(r.account.id)!.current"
                :key="c.id"
                class="card-chip"
                :class="{ other: !c.mine }"
                :title="cardTitle(c)"
              >{{ c.holder ? `${cardTail(c.mask)} ${c.holder}` : cardTail(c.mask) }}</span>
              <span
                v-if="cardsByAccount.get(r.account.id)!.old.length"
                class="card-chip old"
                :title="'Перевыпущенные: ' + cardsByAccount.get(r.account.id)!.old.map(c => cardTail(c.mask)).join(', ')"
              >+{{ cardsByAccount.get(r.account.id)!.old.length }} {{ pluralizeRu(cardsByAccount.get(r.account.id)!.old.length, ['старая', 'старые', 'старых']) }}</span>
            </span>
          </div>
          <div class="acc-amount">
            <span
              v-if="r.amount != null"
              class="mono"
              :class="{ debit: r.amount < 0, approx: r.computed, zero: r.amount === 0 }"
              :title="r.computed ? 'Посчитано по операциям' : undefined"
            >{{ r.computed ? '≈ ' : '' }}{{ money(r.amount, r.account.currency) }}</span>
            <span v-else class="muted" title="История счёта загружена не с открытия — остаток по операциям не оценить">—</span>
            <span v-if="r.account.currency !== 'RUB' && r.rub != null" class="acc-rub mono">{{ formatAmountShort(r.rub) }} ₽</span>
          </div>
          <button
            class="acc-close"
            :title="r.account.balanceAt ? 'Закрыть счёт (следующая выгрузка банка поставит, как скажет банк)' : 'Закрыть счёт'"
            @click="toggleClosed(r.account)"
          ><i class="pi pi-times" /></button>
        </div>
        <button v-if="b.empty.length" class="more-link empty-toggle" @click="toggleEmpty(b.bankId)">
          <template v-if="showEmpty.has(b.bankId)">скрыть пустые</template>
          <template v-else>
            ещё {{ b.empty.length }} {{ pluralizeRu(b.empty.length, ['пустой', 'пустых', 'пустых']) }}:
            {{ b.empty.map(r => r.account.currency).join(', ') }}
          </template>
        </button>
      </article>
    </section>

    <section v-if="foreignCards.length" class="acc-foreign">
      <h2 class="section-title">
        Свои карты других банков
        <HelpHint>
          <p>Карты банков, которые не загружены: привязанные в загруженном банке (Т-Банк знает карту Райффайзена) или отмеченные своими в карточке операции.</p>
          <p>Переводы с них и на них — переводы себе, а не доход и не трата.</p>
        </HelpHint>
      </h2>
      <div class="card">
        <div v-for="c in foreignCards" :key="c.id" class="foreign-row">
          <span>{{ c.bankLabel }}</span>
          <span class="mono">{{ c.mask }}</span>
          <span class="muted">{{ c.source === 'MANUAL' ? 'отмечена вручную' : 'привязана в банке' }}</span>
          <button v-if="c.source === 'MANUAL'" class="more-link" @click="removeCard(c)">убрать</button>
          <span v-else />
        </div>
      </div>
    </section>

    <section v-if="closed.length" class="acc-closed">
      <button class="more-link" @click="showClosed = !showClosed">
        {{ showClosed ? 'Скрыть' : 'Показать' }} закрытые ({{ closed.length }})
      </button>
      <div v-if="showClosed" class="card">
        <div v-for="a in closed" :key="a.id" class="closed-row">
          <span>{{ a.name }}</span>
          <span class="muted">{{ TYPE_LABELS[a.type] }}</span>
          <span class="muted">
            <template v-if="a.openedOn">{{ formatDate(a.openedOn) }} — </template>закрыт {{ formatDateHuman(a.closedOn!) }}
          </span>
          <button class="more-link" @click="toggleClosed(a)">открыть</button>
        </div>
      </div>
    </section>
   </div>
  </div>
</template>

<style scoped>
.acc-spinner { width: 18px; height: 18px; margin: 0; }
.empty { font-size: var(--fs-sm); color: var(--text-muted); }
.mono { font-variant-numeric: tabular-nums; }
.muted { color: var(--text-muted); }
.debit { color: var(--debit); }

.acc-stats {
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

.acc-banks {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(420px, 1fr));
  gap: var(--sp-4);
  align-items: start;
}

.bank-card { display: flex; flex-direction: column; }
.bank-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--sp-3);
  padding-bottom: var(--sp-3);
  border-bottom: 1px solid var(--border);
}
.bank-name { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.bank-title { font-weight: 600; font-size: var(--fs-lg); }
.bank-fresh { font-size: var(--fs-xs); color: var(--text-muted); }
.bank-fresh.stale { color: var(--warn); }
.bank-total { font-size: var(--fs-xl); font-weight: 600; white-space: nowrap; }

.acc-row {
  position: relative;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--sp-3);
  padding: var(--sp-2) 0;
  border-bottom: 1px dashed var(--border);
}
.acc-row:last-child { border-bottom: none; padding-bottom: 0; }
.acc-name { flex: 1; display: flex; flex-direction: column; gap: 1px; min-width: 0; }
.acc-title { font-size: var(--fs-sm); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.acc-sub { font-size: var(--fs-xs); color: var(--text-muted); }
.acc-amount { display: flex; flex-direction: column; align-items: flex-end; gap: 1px; white-space: nowrap; }
.acc-amount .approx { color: var(--text-muted); }
.acc-amount .zero { color: var(--text-muted); }
.acc-rub { font-size: var(--fs-xs); color: var(--text-muted); }
.acc-close {
  align-self: center;
  width: 22px;
  height: 22px;
  margin-right: -4px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: none;
  color: var(--text-muted);
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.12s;
}
.acc-close .pi { font-size: 11px; }
.acc-row:hover .acc-close, .acc-close:focus-visible { opacity: 1; }
.acc-close:hover { background: var(--bg-subtle); color: var(--text); }

.acc-cards { display: flex; flex-wrap: wrap; gap: 4px; margin-top: 3px; }
.card-chip {
  padding: 0 6px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  font-variant-numeric: tabular-nums;
  color: var(--text-muted);
  white-space: nowrap;
}
.card-chip.other { border-style: dashed; }
.card-chip.old { border: none; padding: 0; }

.more-link.empty-toggle { align-self: flex-start; margin-top: var(--sp-2); font-size: var(--fs-xs); }

.acc-foreign { display: flex; flex-direction: column; gap: var(--sp-3); }
.section-title { display: flex; align-items: center; gap: var(--sp-2); margin: 0; font-size: var(--fs-lg); font-weight: 600; }
.foreign-row {
  display: grid;
  grid-template-columns: 160px 170px minmax(0, 1fr) auto;
  gap: var(--sp-3);
  padding: 6px 0;
  font-size: var(--fs-sm);
}

.acc-closed { display: flex; flex-direction: column; gap: var(--sp-3); align-items: flex-start; }
.acc-closed .card { align-self: stretch; }
.more-link {
  padding: 0;
  border: none;
  background: none;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--accent);
  cursor: pointer;
}
.closed-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 120px 220px auto;
  gap: var(--sp-3);
  padding: 6px 0;
  font-size: var(--fs-sm);
}
.closed-row > :last-child { text-align: right; }

@media (max-width: 700px) {
  .acc-banks { grid-template-columns: 1fr; }
  .closed-row { grid-template-columns: minmax(0, 1fr) auto auto; }
  .closed-row > :nth-child(2) { display: none; }
  .foreign-row { grid-template-columns: minmax(0, 1fr) auto auto; }
  .foreign-row > :nth-child(3) { display: none; }
}
</style>
