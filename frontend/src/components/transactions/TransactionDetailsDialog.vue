<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import Dialog from 'primevue/dialog'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import InputText from 'primevue/inputtext'
import Button from 'primevue/button'
import Select from 'primevue/select'
import { useTransactionDetails } from '../../composables/useTransactionDetails'
import {
  fetchTransaction, resetTransactionCategory, updateTransactionCategory, updateTransactionNote, type Transaction
} from '../../api/transactions'
import { KIND_LABELS } from '../../api/categories'
import { cardTail, fetchCardBanks, markCardMine, type BankOption } from '../../api/cards'
import { bankLabel } from '../../utils/banks'
import { formatDateTime, formatAmount, pluralizeRu } from '../../utils/format'
import { errorMessage } from '../../utils/errors'
import CategorySelect from '../CategorySelect.vue'
import SplitHelperDialog from './SplitHelperDialog.vue'
import PlanLinkMenu from '../plans/PlanLinkMenu.vue'
import { useAhead } from '../../composables/useAhead'

/**
 * Карточка операции: открывается обычным кликом по строке. Правит наши аннотации — категорию
 * (в том числе «для всех операций получателя») и заметку; правка публикуется через
 * `applyPatch`, таблица патчит свою строку без перезагрузки ленты. Ниже — операция ровно в том
 * виде, в каком её отдал банк.
 *
 * Всё сохраняется сразу: категория — выбором, заметка — Enter (он же закрывает карточку) или уходом
 * из поля; Esc в заметке — закрыть без изменений. Рядом с полем — «сохранено ✓».
 */
const { visible, summary, raw, loading, error, open, close, applyPatch, notifyStructureChanged } = useTransactionDetails()

const noteDraft = ref('')
const saving = shallowRef(false)
const saveError = shallowRef<string | null>(null)
/** Что сохранилось — подпись стоит у той строки, которую правили. */
type FlashField = 'category' | 'note' | 'card'
const savedFlash = shallowRef<{ field: FlashField; text: string } | null>(null)

const sourceLabel = computed(() => {
  switch (summary.value?.classSource) {
    case 'BANK': return summary.value.bankCategory ? `из банка: ${summary.value.bankCategory}` : 'банк не дал категорию'
    case 'RULE': return 'запомнено для получателя'
    case 'MANUAL': return 'вручную'
    default: return null
  }
})

// Черновик заметки сбрасывается на смене операции, а не на любой правке summary:
// иначе сохранение категории затёрло бы недописанную заметку.
watch(() => summary.value?.id, () => {
  noteDraft.value = summary.value?.note ?? ''
  saveError.value = null
  savedFlash.value = null
}, { immediate: true })

// ─── Помощник сплита: счёт + то, что скинули друзья ───────────────
const splitHelper = shallowRef(false)

const canSplit = computed(() => {
  const tx = summary.value
  return !!tx && !tx.isAggregate && tx.groupId === null && tx.kind === 'EXPENSE' && tx.direction === 'DEBIT'
})

async function openSplitHelper() {
  await saveNote()
  splitHelper.value = true
}

function onSplitCreated() {
  notifyStructureChanged()
  close()
}

/** Встречная сторона перемещения: «Себе → Яндекс» ↔ входящий в Яндексе. */
const pair = shallowRef<Transaction | null>(null)
let pairToken = 0

watch(() => summary.value?.pairId, async (pairId) => {
  pair.value = null
  if (!pairId) return
  const my = ++pairToken
  try {
    const row = await fetchTransaction(pairId)
    if (my === pairToken) pair.value = row
  } catch {
    // пара — подсказка; не загрузилась — просто не покажем
  }
}, { immediate: true })

async function openPair() {
  if (!pair.value) return
  await saveNote()
  open(pair.value)
}

function flash(field: FlashField, text: string) {
  const value = { field, text }
  savedFlash.value = value
  setTimeout(() => { if (savedFlash.value === value) savedFlash.value = null }, 2400)
}

function patchFrom(row: Transaction | null) {
  if (!row) return
  applyPatch({ kind: row.kind, category: row.category, categoryGroup: row.categoryGroup, classSource: row.classSource })
}

async function saveCategory(category: string, rememberMerchant: boolean) {
  const tx = summary.value
  if (!tx) return
  saving.value = true
  saveError.value = null
  try {
    const result = await updateTransactionCategory(tx.id, category, rememberMerchant)
    patchFrom(result.row)
    flash('category', result.updated > 1
      ? `применено к ${result.updated} ${pluralizeRu(result.updated, ['операции', 'операциям', 'операциям'])}`
      : 'сохранено')
  } catch (e) {
    saveError.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

async function resetCategory() {
  const tx = summary.value
  if (!tx) return
  saving.value = true
  saveError.value = null
  try {
    patchFrom((await resetTransactionCategory(tx.id)).row)
    flash('category', 'категория из банка')
  } catch (e) {
    saveError.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

// ─── Тег плана: запланированная трата, в которую входит операция ──────
const ahead = useAhead()

/** Привязку делает меню; здесь — освежить тег в карточке и таблицах и остаток во «Впереди». */
async function onPlanLinked() {
  const tx = summary.value
  if (!tx) return
  try {
    const row = await fetchTransaction(tx.id)
    applyPatch({ planId: row.planId, planName: row.planName })
    void ahead.load()
  } catch (e) {
    saveError.value = errorMessage(e)
  }
}

async function saveNote() {
  const tx = summary.value
  if (!tx) return
  const next = noteDraft.value.trim()
  if (next === (tx.note ?? '')) return
  saving.value = true
  saveError.value = null
  try {
    await updateTransactionNote(tx.id, next || null)
    applyPatch({ note: next || null })
    flash('note', 'сохранено')
  } catch (e) {
    saveError.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

// ─── Карта на той стороне перевода: своя ли она ───────────────────
const cardBanks = shallowRef<BankOption[]>([])
const markingCard = shallowRef(false)
const cardBank = shallowRef<string | null>(null)

/** «Это моя карта» — только для полной маски: по одним последним цифрам карту не завести. */
const canMarkCard = computed(() => {
  const tx = summary.value
  return !!tx?.counterpartyCard && !tx.counterpartyCardBank && !tx.counterpartyCard.startsWith('*')
})

watch(() => summary.value?.id, () => {
  markingCard.value = false
  cardBank.value = null
})

async function startMarkCard() {
  markingCard.value = true
  if (!cardBanks.value.length) {
    try {
      cardBanks.value = await fetchCardBanks()
    } catch (e) {
      saveError.value = errorMessage(e)
    }
  }
}

/** Карта своя — её переводы (и этот) становятся переводами себе: ленты перезагружаются. */
async function saveMarkCard() {
  const tx = summary.value
  if (!tx?.counterpartyCard || !cardBank.value) return
  saving.value = true
  saveError.value = null
  try {
    await markCardMine(tx.counterpartyCard, cardBank.value)
    const row = await fetchTransaction(tx.id)
    applyPatch({
      kind: row.kind, category: row.category, categoryGroup: row.categoryGroup, classSource: row.classSource,
      counterpartyCardBank: row.counterpartyCardBank, pairId: row.pairId, pairMissing: row.pairMissing
    })
    notifyStructureChanged()
    markingCard.value = false
    flash('card', 'карта отмечена своей')
  } catch (e) {
    saveError.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

/** Служебное оформление банка (логотипы, цвета) в карточке только шумит. */
const NOISE = /logo|fileLink|baseColor|baseTextColor|icon|roundedLogo|language/i

interface OrderItem { name: string | null; seller: string | null; price: number | null; quantity: number; link: string | null }
interface OrderInfo { number: string; title: string | null; shipments: { status: string | null; items: OrderItem[] }[] }

/** Состав заказа маркетплейса — его кладёт рядом с операцией адаптер Озона (`raw.order`). */
const order = computed<OrderInfo | null>(() => {
  const data = raw.value?.raw as { order?: OrderInfo } | null | undefined
  return data?.order?.shipments?.length ? data.order : null
})

const orderItems = computed(() =>
  (order.value?.shipments ?? []).flatMap(s => s.items.map(item => ({ ...item, status: s.status })))
)

/** Вложенный JSON банка — плоским списком «путь → значение». */
const entries = computed<[string, string][]>(() => {
  const data = raw.value?.raw
  if (data === null || data === undefined) return []
  const out: [string, string][] = []
  const walk = (value: unknown, path: string) => {
    if (value === null || value === undefined || value === '') return
    if (Array.isArray(value)) {
      value.forEach((v, i) => walk(v, `${path}[${i}]`))
    } else if (typeof value === 'object') {
      for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
        // Состав заказа — не данные банка, он показан своим блоком.
        if (!NOISE.test(k) && !(path === '' && k === 'order')) walk(v, path ? `${path}.${k}` : k)
      }
    } else {
      out.push([path, String(value)])
    }
  }
  walk(data, '')
  return out
})

/** Заметку сохраняем и при закрытии крестиком или кликом мимо — иначе набранный текст потерялся бы. */
async function onClose() {
  await saveNote()
  close()
}

async function onNoteEnter() {
  await saveNote()
  if (!saveError.value) close()
}

/** Esc в заметке — закрыть без изменений: черновик откатывается раньше, чем диалог закроется. */
function onNoteEscape() {
  noteDraft.value = summary.value?.note ?? ''
}
</script>

<template>
  <Dialog
    :visible="visible"
    @update:visible="(v: boolean) => { if (!v) onClose() }"
    modal
    header="Операция"
    :style="{ width: '600px', maxWidth: '95vw' }"
    dismissable-mask
  >
    <!-- Шапка: кто и сколько — крупно в одну строку, остальное — подписью под ней. -->
    <div v-if="summary" class="td-summary">
      <div class="td-headline">
        <span class="td-party">{{ summary.merchant || summary.description || '—' }}</span>
        <span
          class="td-amount"
          :class="summary.kind === 'TRANSFER' ? 'amount-zero' : summary.direction === 'CREDIT' ? 'amount-credit' : 'amount-debit'"
        >
          {{ summary.direction === 'CREDIT' ? '+' : '−' }}{{ formatAmount(summary.amount) }}
          <span class="td-currency">{{ summary.currency === 'RUB' ? '₽' : summary.currency }}</span>
        </span>
      </div>
      <span v-if="!order && summary.merchant && summary.description && summary.description !== summary.merchant" class="td-desc">{{ summary.description }}</span>
      <span class="td-meta">
        {{ formatDateTime(summary.dateTime) }} · {{ summary.accountName ?? bankLabel(summary.bankId) }}<template v-if="summary.card">, карта {{ cardTail(summary.card) }}</template>
        · {{ KIND_LABELS[summary.kind].toLowerCase() }}<template v-if="summary.mcc"> · MCC {{ summary.mcc }}</template>
        <template v-if="summary.currency !== 'RUB'"> · {{ formatAmount(summary.amountRub) }} ₽</template>
      </span>
    </div>

    <Message v-if="saveError" severity="error" class="td-save-error" closable @close="saveError = null">
      {{ saveError }}
    </Message>

    <!-- Строки «подпись — значение» на одном фоне: наши аннотации и связи с другими операциями. -->
    <div v-if="summary" class="td-rows">
      <div class="td-row">
        <span class="td-label">Категория</span>
        <div class="td-cell">
          <CategorySelect
            :key="summary.id"
            :model-value="summary.category"
            :merchant="summary.merchant"
            :disabled="saving"
            placeholder="Без категории"
            @select="saveCategory"
          />
          <span class="td-hint">
            <template v-if="sourceLabel">{{ sourceLabel }}</template>
            <button
              v-if="summary.classSource === 'MANUAL'"
              class="td-reset"
              :disabled="saving"
              title="Вернуть категорию из данных банка"
              @click="resetCategory"
            >сбросить</button>
            <span v-if="savedFlash?.field === 'category'" class="td-saved"><i class="pi pi-check" /> {{ savedFlash.text }}</span>
          </span>
        </div>
      </div>

      <div class="td-row">
        <span class="td-label">Заметка</span>
        <div class="td-cell">
          <InputText
            v-model="noteDraft"
            class="td-note"
            maxlength="500"
            :disabled="saving"
            placeholder="Зачем была эта трата, с кем, за что…"
            @blur="saveNote"
            @keydown.enter.prevent="onNoteEnter"
            @keydown.esc="onNoteEscape"
          />
          <span class="td-hint">
            Enter — сохранить и закрыть, Esc — закрыть без изменений
            <span v-if="savedFlash?.field === 'note'" class="td-saved"><i class="pi pi-check" /> {{ savedFlash.text }}</span>
          </span>
        </div>
      </div>

      <div v-if="!summary.isAggregate" class="td-row">
        <span class="td-label">План</span>
        <div class="td-cell td-inline">
          <span v-if="summary.planName" class="tag tag--plan"><i class="pi pi-flag" /><span class="tag-text">{{ summary.planName }}</span></span>
          <span v-else class="td-muted">не входит ни в один план</span>
          <PlanLinkMenu
            :ids="[summary.id]"
            :suggest-month="summary.dateTime.slice(0, 7)"
            :has-planned="summary.planId !== null"
            @done="onPlanLinked"
            @error="msg => saveError = msg"
          />
        </div>
      </div>

      <div v-if="summary.kind === 'TRANSFER' && !summary.isAggregate" class="td-row">
        <span class="td-label">Встречная</span>
        <div class="td-cell td-inline">
          <button v-if="pair" class="td-pair-link" type="button" @click="openPair">
            <i class="pi pi-link" />
            {{ pair.direction === 'CREDIT' ? '+' : '−' }}{{ formatAmount(pair.amount) }} {{ pair.currency }}
            · {{ pair.accountName ?? bankLabel(pair.bankId) }} · {{ formatDateTime(pair.dateTime) }}
          </button>
          <span v-else-if="summary.pairMissing" class="td-missing">
            не найдена, хотя банк той стороны загружен за это время — не выгружен счёт или период?
          </span>
          <span v-else-if="!summary.pairId" class="td-muted">не найдена — банк той стороны не загружен за этот период</span>
        </div>
      </div>

      <div v-if="summary.counterpartyCard" class="td-row">
        <span class="td-label">Карта той стороны</span>
        <div class="td-cell td-inline">
          <span v-if="summary.counterpartyCardBank" class="td-muted">
            <i class="pi pi-credit-card" /> своя карта {{ bankLabel(summary.counterpartyCardBank) }} {{ cardTail(summary.counterpartyCard) }} — перевод себе
          </span>
          <template v-else>
            <span class="td-muted">{{ summary.counterpartyCard.startsWith('*') ? cardTail(summary.counterpartyCard) : summary.counterpartyCard }}</span>
            <button v-if="canMarkCard && !markingCard" class="td-action" type="button" title="Переводы с этой карты и на неё станут переводами себе" @click="startMarkCard">
              <i class="pi pi-credit-card" /> Это моя карта
            </button>
            <span v-if="markingCard" class="td-card-mark">
              <Select
                v-model="cardBank"
                :options="cardBanks"
                option-label="label"
                option-value="id"
                placeholder="Банк карты"
                size="small"
                filter
                :disabled="saving"
              />
              <Button label="Моя" size="small" :disabled="!cardBank || saving" @click="saveMarkCard" />
              <button class="td-reset" type="button" @click="markingCard = false">отмена</button>
            </span>
          </template>
          <span v-if="savedFlash?.field === 'card'" class="td-saved"><i class="pi pi-check" /> {{ savedFlash.text }}</span>
        </div>
      </div>

      <div v-if="canSplit" class="td-row">
        <span class="td-label">Сплит</span>
        <div class="td-cell td-inline">
          <button class="td-action" type="button" title="Счёт и переводы друзей за него — одной тратой на вашу долю" @click="openSplitHelper">
            <i class="pi pi-users" /> Собрать сплит
          </button>
        </div>
      </div>
    </div>

    <div v-if="order" class="td-order">
      <div class="td-section-title">
        Заказ № {{ order.number }}<template v-if="order.title"> · {{ order.title.replace(/^Заказ /, '') }}</template>
      </div>
      <ul class="td-order-items">
        <li v-for="(item, i) in orderItems" :key="i" class="td-order-item">
          <span class="td-order-name">
            <a v-if="item.link" :href="'https://www.ozon.ru' + item.link" target="_blank" rel="noopener noreferrer">{{ item.name ?? '—' }}</a>
            <template v-else>{{ item.name ?? '—' }}</template>
            <span class="td-order-meta">{{ [item.seller, item.status].filter(Boolean).join(' · ') }}</span>
          </span>
          <span class="td-order-price">
            <template v-if="item.quantity > 1">{{ item.quantity }} шт · </template>{{ item.price != null ? formatAmount(item.price) + ' ₽' : '' }}
          </span>
        </li>
      </ul>
    </div>

    <details class="td-raw-block">
      <summary class="td-section-title">Как операцию отдал банк</summary>
      <div v-if="loading" class="td-center">
        <ProgressSpinner style="width: 32px; height: 32px" />
      </div>
      <Message v-else-if="error" severity="error">{{ error }}</Message>
      <p v-else-if="entries.length === 0" class="td-empty">Исходных данных нет.</p>
      <table v-else class="td-raw">
        <tbody>
          <tr v-for="[key, value] in entries" :key="key">
            <td class="td-key">{{ key }}</td>
            <td class="td-value">{{ value }}</td>
          </tr>
        </tbody>
      </table>
    </details>

    <SplitHelperDialog v-model:visible="splitHelper" :bill="summary" @created="onSplitCreated" />

  </Dialog>
</template>

<style scoped>
.td-card-mark { display: inline-flex; align-items: center; gap: var(--sp-2); }

.td-summary {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-bottom: var(--sp-4);
  border-bottom: 1px solid var(--border);
  margin-bottom: var(--sp-4);
}

.td-headline {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--sp-4);
}

.td-party {
  font-size: var(--fs-xl);
  font-weight: 600;
  letter-spacing: -0.01em;
  color: var(--text);
  min-width: 0;
  overflow-wrap: anywhere;
}

.td-amount {
  font-size: var(--fs-xl);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.amount-credit { color: var(--credit); }
.amount-debit  { color: var(--text); }
.amount-zero   { color: var(--text-muted); }

.td-currency {
  font-size: var(--fs-base);
  font-weight: 500;
  color: var(--text-muted);
}

.td-meta {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.td-desc {
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.td-save-error { margin-bottom: 10px; }

/* ─── Строки «подпись — значение» ────────────────────────── */
.td-rows { display: flex; flex-direction: column; margin-bottom: var(--sp-4); }

.td-row {
  display: grid;
  grid-template-columns: 128px minmax(0, 1fr);
  gap: var(--sp-3);
  align-items: start;
  padding: var(--sp-2) 0;
  border-bottom: 1px solid var(--border);
}
.td-row:last-child { border-bottom: none; }
.td-row > .td-label { padding-top: 8px; }

.td-label {
  font-family: var(--font-ui);
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--text-muted);
}

.td-cell { display: flex; flex-direction: column; gap: 3px; min-width: 0; font-size: var(--fs-sm); }
.td-inline { flex-direction: row; flex-wrap: wrap; align-items: center; gap: 4px var(--sp-3); min-height: 32px; }
.td-hint { display: flex; align-items: center; gap: 6px; min-height: 16px; font-size: var(--fs-xs); color: var(--text-muted); }
.td-muted { color: var(--text-muted); }
.td-missing { color: color-mix(in srgb, var(--palette-amber500) 75%, var(--text)); }

.td-saved {
  margin-left: auto;
  font-size: var(--fs-xs);
  color: var(--credit);
  animation: fadeIn 160ms ease-out;
}
.td-saved .pi { font-size: 10px; }

@keyframes fadeIn { from { opacity: 0 } to { opacity: 1 } }

.td-note { width: 100%; font-size: var(--fs-sm); }



.td-section-title {
  font-family: var(--font-ui);
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--text-muted);
  margin-bottom: 8px;
}

.td-center {
  display: flex;
  justify-content: center;
  padding: 24px 0;
}

.td-empty {
  font-size: 13px;
  color: var(--text-muted);
  padding: 8px 0;
}

.td-raw {
  width: 100%;
  border-collapse: collapse;
}

.td-raw td {
  padding: 7px 10px;
  border-bottom: 1px solid var(--border);
  vertical-align: top;
  font-size: 13px;
}

.td-raw tr:last-child td {
  border-bottom: none;
}

.td-key {
  width: 42%;
  color: var(--text-muted);
}

.td-value {
  color: var(--text);
  word-break: break-word;
}

.td-reset {
  border: none;
  background: none;
  padding: 0;
  font: inherit;
  text-transform: none;
  letter-spacing: 0.02em;
  color: var(--accent);
  cursor: pointer;
  text-decoration: underline dotted;
  text-underline-offset: 2px;
}
.td-reset:disabled { opacity: 0.5; cursor: default; }

.td-raw-block > summary { cursor: pointer; list-style: revert; }

.td-order { margin-top: var(--sp-4); }
.td-order-items { list-style: none; margin: 8px 0 0; padding: 0; }
.td-order-item {
  display: flex;
  justify-content: space-between;
  gap: var(--sp-3);
  padding: 6px 0;
  border-bottom: 1px solid var(--border);
  font-size: var(--fs-sm);
}
.td-order-item:last-child { border-bottom: none; }
.td-order-name { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.td-order-name a { color: var(--text); text-decoration: none; }
.td-order-name a:hover { color: var(--accent); text-decoration: underline; }
.td-order-meta { font-size: var(--fs-xs); color: var(--text-muted); }
.td-order-price { flex-shrink: 0; font-variant-numeric: tabular-nums; white-space: nowrap; }
.td-raw-block[open] > summary { margin-bottom: 8px; }
.amount-zero { color: var(--text-muted); }

.td-action {
  border: none;
  background: none;
  padding: 0;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--accent);
  cursor: pointer;
}
.td-action .pi { font-size: 11px; margin-right: 3px; }
.td-action:hover { text-decoration: underline; }

.td-pair-link {
  border: none;
  background: none;
  padding: 0;
  font: inherit;
  color: var(--accent);
  cursor: pointer;
  text-decoration: underline dotted;
  text-underline-offset: 2px;
  text-align: left;
}
.td-pair-link .pi { font-size: 10px; margin-right: 2px; }
</style>
