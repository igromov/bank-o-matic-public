<script setup lang="ts">
import { useTemplateRef, nextTick, shallowRef, computed } from 'vue'
import DataTable from 'primevue/datatable'
import type { DataTableSortEvent, DataTableRowClickEvent } from 'primevue/datatable'
import Column from 'primevue/column'
import InputText from 'primevue/inputtext'
import type { Transaction } from '../../api/transactions'
import { bankLabel } from '../../utils/banks'
import { cardTail } from '../../api/cards'
import { formatDateHuman, formatTime, formatAmount } from '../../utils/format'

/**
 * Презентационная таблица операций — один вид для ленты, drill-down карт и участников сплита.
 * Колонки: дата, получатель (рядом с ним — теги, под ним банк и описание), категория, сумма.
 *
 * Теги — заметка и «входит в план» (ДР, ЖКХ) — равноправные плашки рядом с названием: показываются
 * во всех таблицах, а править заметку на месте можно только там, где включён `notes`.
 * Изменяемые части — через слоты:
 *   #category="{ data }" — ячейка категории (инлайн-правка на ленте)
 *   #actions="{ data }"  — действия в конце строки (колонка только если слот задан)
 *
 * Выбор (`selectable`) — чекбокс слева, видимый при наведении или когда что-то уже выбрано;
 * Shift-клик выделяет диапазон. Клик по самой строке всегда открывает операцию: отдельного
 * «режима выбора» нет.
 *
 * Перемещения (переводы себе, вклады) приглушены: это не трата и не доход, глаз не должен
 * на них цепляться.
 */
const props = defineProps<{
  rows: Transaction[]
  loading?: boolean
  selectable?: boolean
  sortable?: boolean
  rowClass?: (data: Transaction) => string | undefined
  /** Ширина колонки действий (если задан слот #actions). */
  actionsWidth?: string
  /** Заметка правится на месте (лента); без него заметка — такая же плашка, но только для чтения. */
  notes?: boolean
  /** Клик по строке открывает операцию / сплит. */
  openable?: boolean
  /** Схлопывать повторяющуюся дату: день печатается только в первой строке этого дня. */
  groupDates?: boolean
  /** Виртуальный скролл с подгрузкой (лента). Без него — обычная таблица (popup сплита). */
  lazy?: boolean
}>()

const emit = defineEmits<{
  sort: [event: DataTableSortEvent]
  lazyLoad: [event: { first: number; last: number }]
  openGroup: [groupId: number]
  rowOpen: [row: Transaction]
  updateNote: [row: Transaction, note: string | null]
}>()

const selection = defineModel<Transaction[]>('selection', { default: () => [] })

const ROW_SIZE = 50

const scrollerOptions = computed(() => props.lazy
  ? {
      lazy: true,
      itemSize: ROW_SIZE,
      onLazyLoad: (e: { first: number; last: number }) => emit('lazyLoad', e)
    }
  : undefined)

function amountSign(t: Transaction): string {
  if (t.isAggregate && t.amountRub === 0) return '±'
  // пара — деньги не ушли, а переехали: без знака
  if (t.pairMerged) return ''
  return t.direction === 'CREDIT' ? '+' : '−'
}

function amountClass(t: Transaction): string {
  if (t.kind === 'TRANSFER' || (t.isAggregate && t.amountRub === 0)) return 'amount-zero'
  return t.direction === 'CREDIT' ? 'amount-credit' : 'amount-debit'
}

/** «Т-Банк, Black ··8104» → «Black ··8104»: у пары внутри банка банк повторялся бы дважды. */
function shortAccount(name: string | null): string {
  if (!name) return '—'
  const comma = name.indexOf(', ')
  return comma >= 0 ? name.slice(comma + 2) : name
}

const crossBank = (t: Transaction) => !!t.pairBankId && t.pairBankId !== t.bankId
const pairAccounts = (t: Transaction) => `${shortAccount(t.accountName)} → ${shortAccount(t.pairAccountName)}`

/** Строка-пара: между банками — «Т-Банк → Яндекс» и счета под ним; внутри банка — счета и банк. */
function pairTitle(t: Transaction): string {
  return crossBank(t) ? `${bankLabel(t.bankId)} → ${bankLabel(t.pairBankId)}` : pairAccounts(t)
}

function pairSubtitle(t: Transaction): string {
  return crossBank(t) ? pairAccounts(t) : bankLabel(t.bankId)
}

/** Описание под получателем — только если оно что-то добавляет. */
function secondary(t: Transaction): string | null {
  // «Яндекс · Яндекс»: у сервисов Яндекса описание — название банка, оно уже стоит рядом.
  if (!t.description || t.description === t.merchant || t.description === bankLabel(t.bankId)) return null
  return t.description
}

// ─── Схлопывание повторяющейся даты ───────────────────────────
// id первых строк каждого дня: множеством, а не по индексу, потому что PrimeVue отдаёт
// в row-class только саму строку.
const dayStartIds = computed(() => {
  const ids = new Set<number>()
  if (!props.groupDates) return ids
  let prevDay = ''
  for (const row of props.rows) {
    const day = row.dateTime.slice(0, 10)
    if (day !== prevDay) {
      ids.add(row.id)
      prevDay = day
    }
  }
  return ids
})

const selectedIds = computed(() => new Set(selection.value.map(t => t.id)))

function composedRowClass(data: Transaction): string {
  const own = props.rowClass?.(data)
  return [
    own,
    dayStartIds.value.has(data.id) ? 'day-start' : null,
    data.kind === 'TRANSFER' ? 'row-transfer' : null,
    selectedIds.value.has(data.id) ? 'row-selected' : null
  ].filter(Boolean).join(' ')
}

function showsDay(data: Transaction): boolean {
  return !props.groupDates || dayStartIds.value.has(data.id)
}

// ─── Выбор строк ──────────────────────────────────────────────
let anchorId: number | null = null

function toggleRow(row: Transaction, event: MouseEvent) {
  const selected = selectedIds.value.has(row.id)
  if (event.shiftKey && anchorId !== null) {
    // Shift-клик: весь диапазон от прошлого клика принимает состояние этой строки после клика.
    const from = props.rows.findIndex(r => r.id === anchorId)
    const to = props.rows.findIndex(r => r.id === row.id)
    if (from !== -1 && to !== -1) {
      const range = props.rows.slice(Math.min(from, to), Math.max(from, to) + 1)
      const rangeIds = new Set(range.map(r => r.id))
      const rest = selection.value.filter(t => !rangeIds.has(t.id))
      selection.value = selected ? rest : [...rest, ...range]
      anchorId = row.id
      return
    }
  }
  selection.value = selected
    ? selection.value.filter(t => t.id !== row.id)
    : [...selection.value, row]
  anchorId = row.id
}

// ─── Клик по строке ───────────────────────────────────────────
function onRowClick(event: DataTableRowClickEvent) {
  if (!props.openable) return
  const row = event.data as Transaction
  if (row.isAggregate) {
    if (row.groupId !== null) emit('openGroup', row.groupId)
  } else {
    emit('rowOpen', row)
  }
}

// ─── Инлайн-редактирование заметки ────────────────────────────
const editingNoteId = shallowRef<number | null>(null)
const noteDraft = shallowRef('')

function startEditNote(row: Transaction) {
  editingNoteId.value = row.id
  noteDraft.value = row.note ?? ''
}

/**
 * Автофокус на появившемся инпуте. Проверка activeElement обязательна: ref-колбэк
 * срабатывает на каждый перерендер (то есть на каждый введённый символ), а повторный
 * select() выделял бы весь текст — следующий символ затирал бы набранное.
 */
function focusNote(el: unknown) {
  const input = el as HTMLInputElement | null
  if (!input || document.activeElement === input) return
  nextTick(() => { input.focus(); input.select() })
}

function commitNote(row: Transaction) {
  if (editingNoteId.value !== row.id) return
  editingNoteId.value = null
  const next = noteDraft.value.trim()
  if (next === (row.note ?? '')) return
  emit('updateNote', row, next || null)
}

function cancelNote() {
  editingNoteId.value = null
}

// ─── Управление скроллом (для «показать в общем списке») ──────
const tableRef = useTemplateRef<{ $el?: HTMLElement }>('table')

function scroller(): Element | null | undefined {
  return tableRef.value?.$el?.querySelector('.p-virtualscroller')
}
function scrollToTop() {
  scroller()?.scrollTo({ top: 0 })
}
async function scrollToIndex(idx: number) {
  await nextTick()
  scroller()?.scrollTo({ top: Math.max(0, idx * ROW_SIZE - 3 * ROW_SIZE) })
}

defineExpose({ scrollToTop, scrollToIndex })
</script>

<template>
  <DataTable
    ref="table"
    data-key="id"
    :value="props.rows"
    :loading="props.loading"
    scrollable
    scroll-height="flex"
    :virtual-scroller-options="scrollerOptions"
    :lazy="props.lazy"
    :removable-sort="props.sortable"
    size="small"
    class="transaction-table"
    :class="{ 'rows-clickable': props.openable, 'has-selection': selection.length > 0 }"
    :row-class="composedRowClass"
    @sort="emit('sort', $event)"
    @row-click="onRowClick"
  >
    <Column v-if="props.selectable" header-style="width: 40px" body-class="check-body">
      <template #body="{ data }">
        <button
          class="row-check"
          :class="{ checked: selectedIds.has(data.id) }"
          role="checkbox"
          :aria-checked="selectedIds.has(data.id)"
          title="Выбрать (Shift — диапазон)"
          @click.stop="toggleRow(data, $event)"
        >
          <i v-if="selectedIds.has(data.id)" class="pi pi-check" />
        </button>
      </template>
    </Column>

    <Column field="dateTime" header="Дата" :sortable="props.sortable" style="width: 104px">
      <template #body="{ data }">
        <div class="date-cell">
          <span v-if="showsDay(data)" class="date-day">{{ formatDateHuman(data.dateTime) }}</span>
          <span class="date-time">{{ formatTime(data.dateTime) }}</span>
        </div>
      </template>
    </Column>

    <Column field="merchant" header="Получатель" style="min-width: 240px">
      <template #body="{ data }">
        <div class="info-cell">
          <span class="info-primary">
            <span class="info-name text-ellipsis" :title="data.merchant || data.description || ''">
              <template v-if="data.kind === 'TRANSFER'">
                <i v-if="data.pairMissing" class="pi pi-exclamation-circle transfer-icon transfer-icon--missing" title="Перемещение без встречной операции, хотя банк той стороны загружен за это время" />
                <i v-else-if="data.pairId" class="pi pi-link transfer-icon" title="Перемещение — встречная операция найдена" />
                <i v-else class="pi pi-arrow-right-arrow-left transfer-icon" title="Перемещение своих денег" />
              </template>
              <i v-if="data.isAggregate" class="pi pi-users split-icon" title="Сплит" />
              <template v-if="data.pairMerged">{{ pairTitle(data) }}</template>
              <template v-else>{{ data.merchant || data.description || '—' }}</template>
            </span>

            <!-- Теги: заметка и план — один уровень, одна форма. -->
            <span v-if="(data.note && editingNoteId !== data.id) || data.planName" class="tags">
              <component
                :is="props.notes ? 'button' : 'span'"
                v-if="data.note && editingNoteId !== data.id"
                class="tag tag--note"
                :class="{ 'tag--editable': props.notes }"
                :title="props.notes ? `${data.note} — нажмите, чтобы изменить` : data.note"
                @click.stop="props.notes && startEditNote(data)"
              ><i class="pi pi-comment" /><span class="tag-text">{{ data.note }}</span></component>
              <span v-if="data.planName" class="tag tag--plan" :title="`Входит в запланированную трату «${data.planName}»`">
                <i class="pi pi-flag" /><span class="tag-text">{{ data.planName }}</span>
              </span>
            </span>
          </span>

          <!-- Вторая строка: банк · описание. Заметка редактируется на месте. -->
          <div v-if="props.notes && editingNoteId === data.id" class="note-edit" @click.stop>
            <InputText
              :ref="(el: any) => focusNote(el?.$el)"
              v-model="noteDraft"
              class="note-input"
              size="small"
              maxlength="500"
              placeholder="Заметка…"
              @keydown.enter.stop="commitNote(data)"
              @keydown.esc.stop="cancelNote"
              @blur="commitNote(data)"
            />
          </div>
          <span v-else class="info-secondary">
            <button
              v-if="data.isAggregate"
              class="meta-link"
              @click.stop="emit('openGroup', data.groupId)"
            >сплит · {{ data.memberCount }} операц.</button>
            <span
              v-else-if="data.pairMerged"
              class="meta-desc text-ellipsis"
              :title="`${data.accountName ?? ''} → ${data.pairAccountName ?? ''}`"
            >{{ pairSubtitle(data) }}</span>
            <span v-else class="meta-bank" :title="data.accountName ?? undefined">{{ bankLabel(data.bankId) }}<template v-if="data.card"> {{ cardTail(data.card) }}</template></span>
            <span v-if="!data.pairMerged && secondary(data)" class="meta-desc text-ellipsis" :title="secondary(data) ?? ''">
              {{ secondary(data) }}
            </span>
            <button
              v-if="props.notes && !data.note"
              class="meta-note-add"
              title="Добавить заметку"
              @click.stop="startEditNote(data)"
            ><i class="pi pi-plus" />заметка</button>
          </span>
        </div>
      </template>
    </Column>

    <Column field="category" header="Категория" style="width: 210px">
      <template #body="{ data }">
        <slot name="category" :data="data">
          <span v-if="data.category" class="category-cell">
            <span class="cat-full">{{ data.category }}</span>
            <i v-if="data.classSource === 'RULE'" class="pi pi-bookmark-fill source-icon" title="Запомнено для получателя" />
          </span>
          <span v-else class="no-category">—</span>
        </slot>
      </template>
    </Column>

    <Column field="amount" header="Сумма" :sortable="props.sortable" style="width: 140px" body-style="text-align: right" header-class="amount-header">
      <template #body="{ data }">
        <span :class="amountClass(data)">
          {{ amountSign(data) }}{{ formatAmount(data.amount) }}<span
            v-if="data.currency !== 'RUB'"
            class="amount-ccy"
          >{{ data.currency }}</span>
        </span>
        <span v-if="data.currency !== 'RUB'" class="amount-rub">{{ formatAmount(data.amountRub) }} ₽</span>
      </template>
    </Column>

    <Column v-if="$slots.actions" header="" :style="`width: ${props.actionsWidth ?? '110px'}`">
      <template #body="{ data }">
        <span class="actions-cell" @click.stop>
          <slot name="actions" :data="data" />
        </span>
      </template>
    </Column>
  </DataTable>
</template>

<style scoped>
.transaction-table {
  flex: 1;
  min-height: 0;
}

:deep(.p-datatable) {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

:deep(.p-datatable-table-container) {
  flex: 1;
  min-height: 0;
}

:deep(.p-datatable-thead > tr > th) {
  padding: 8px 12px !important;
}
:deep(.p-datatable-tbody > tr > td) {
  padding: 6px 12px !important;
  height: 50px;
}

.rows-clickable :deep(.p-datatable-tbody > tr) { cursor: pointer; }

:deep(.p-datatable-tbody > tr:not(.row-selected):hover > td) {
  background: var(--bg-subtle) !important;
}

/* Начало нового дня — разделитель чуть заметнее обычной линии строки. */
:deep(.p-datatable-tbody > tr.day-start > td) {
  border-top: 1px solid var(--border);
}

:deep(.p-datatable-tbody > tr.row-selected > td) {
  background: var(--accent-light) !important;
}

/* ─── Чекбокс выбора ─────────────────────────────────────── */
:deep(td.check-body) { padding-right: 0 !important; }

.row-check {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border: 1.5px solid color-mix(in srgb, var(--text-muted) 60%, transparent);
  border-radius: 4px;
  background: var(--bg-surface);
  color: #fff;
  cursor: pointer;
  opacity: 0;
  transition: opacity 100ms ease, border-color 100ms ease;
}
.row-check .pi { font-size: 11px; font-weight: 700; }
.row-check:hover { border-color: var(--accent); }
.row-check.checked {
  background: var(--accent);
  border-color: var(--accent);
}
/* Видим при наведении на строку; когда выбор начат — у всех строк, чтобы добирать дальше. */
:deep(tr:hover) .row-check,
.has-selection .row-check,
.row-check:focus-visible { opacity: 1; }

/* ─── Колонка «Дата» — день + приглушённое время ─────────── */
.date-cell {
  display: flex;
  flex-direction: column;
  justify-content: center;
  line-height: 1.3;
}
.date-day { font-size: var(--fs-sm); font-weight: 600; white-space: nowrap; }
.date-time {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

/* ─── Колонка «Получатель» — две строки ─────────────────── */
.info-cell {
  display: flex;
  flex-direction: column;
  gap: 1px;
  line-height: 1.3;
  min-width: 0;
}
.info-primary {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  font-size: var(--fs-base);
  font-weight: 500;
}
.info-name { flex: 0 1 auto; min-width: 0; }

.info-secondary {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  white-space: nowrap;
}
.info-secondary > * + *::before {
  content: '·';
  margin-right: 6px;
  color: color-mix(in srgb, var(--text-muted) 60%, transparent);
}
.meta-bank { flex-shrink: 0; }
.meta-desc { min-width: 0; }

.meta-link,
.meta-note-add {
  font: inherit;
  background: none;
  border: none;
  padding: 0;
  cursor: pointer;
  color: inherit;
}
.meta-link { text-decoration: underline dotted; text-underline-offset: 2px; flex-shrink: 0; }
.meta-link:hover { color: var(--accent); }

.tags {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
  flex: 0 1 auto;
}

.meta-note-add {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  flex-shrink: 0;
  opacity: 0;
  transition: opacity 120ms ease;
}
.meta-note-add .pi { font-size: 9px; }
.meta-note-add:hover { color: var(--accent); }
:deep(tr:hover) .meta-note-add { opacity: 0.85; }

.note-edit { min-width: 0; }
.note-input {
  width: 100%;
  max-width: 420px;
  font-size: var(--fs-xs) !important;
  font-style: italic;
  padding: 1px 6px !important;
}

.text-ellipsis { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; display: block; }

/* ─── Колонка «Сумма» ─────────────────────────────────────── */
.amount-credit,
.amount-debit {
  font-size: var(--fs-base);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.amount-credit { color: var(--credit); }
.amount-debit { color: var(--text); }
.amount-ccy {
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-muted);
  margin-left: 3px;
}
.amount-zero {
  display: block;
  color: var(--text-muted);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

:deep(th.amount-header .p-datatable-column-header-content) { justify-content: flex-end; }

/* ─── Ячейка категории (fallback read-only) ──────────────── */
.category-cell { display: flex; align-items: center; gap: 6px; }
.cat-full { font-size: var(--fs-sm); }
.no-category { color: var(--border); }

/* Действия появляются на ховере — в покое строка остаётся чистой. */
.actions-cell {
  display: inline-flex;
  align-items: center;
  opacity: 0;
  transition: opacity 120ms ease;
}
:deep(tr:hover) .actions-cell,
.actions-cell:focus-within { opacity: 1; }

/* ─── Подсветка строк ────────────────────────────────────── */
/* Вспышка после «показать в общем списке». */
:deep(.row-highlight > td) {
  animation: rowFlash 5s ease-out;
}
@keyframes rowFlash {
  0%, 80% { background: var(--accent-light); }
  100% { background: transparent; }
}

/* ─── Перемещения и источник категории ───────────────────── */
:deep(.p-datatable-tbody > tr.row-transfer) .info-primary { color: var(--text-muted); font-weight: 400; }
.transfer-icon { font-size: 11px; color: var(--accent); margin-right: 4px; }
.transfer-icon--missing { color: var(--warn); }
.split-icon { font-size: 12px; color: var(--accent); margin-right: 4px; }
.source-icon { font-size: 10px; color: var(--text-muted); opacity: 0.7; }
.amount-rub {
  display: block;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}
</style>
