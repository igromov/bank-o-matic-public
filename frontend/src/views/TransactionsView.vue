<script setup lang="ts">
import { shallowRef, computed, onMounted, onBeforeUnmount, watch, nextTick, useTemplateRef } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { DataTableSortEvent } from 'primevue/datatable'
import InputText from 'primevue/inputtext'
import MultiSelect from 'primevue/multiselect'
import SelectButton from 'primevue/selectbutton'
import IconField from 'primevue/iconfield'
import InputIcon from 'primevue/inputicon'
import Button from 'primevue/button'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import {
  bulkUpdateCategory, deleteTransactions, fetchBanks, resetTransactionCategory, updateTransactionCategory,
  updateTransactionNote
} from '../api/transactions'
import type { FeedSortField, FeedSortOrder, Kind, Transaction, TransactionFilters } from '../api/transactions'
import { bankLabel } from '../utils/banks'
import { isoDate } from '../utils/dates'
import { formatAmount, pluralizeRu } from '../utils/format'
import { errorMessage } from '../utils/errors'
import { useTransactionFeed } from '../composables/useTransactionFeed'
import { useTransactionGroups } from '../composables/useTransactionGroups'
import { useTransactionDetails } from '../composables/useTransactionDetails'
import CategorySelect from '../components/CategorySelect.vue'
import PlanLinkMenu from '../components/plans/PlanLinkMenu.vue'
import type { PlanLinkResult } from '../api/plans'
import PeriodPicker from '../components/PeriodPicker.vue'
import GroupDialog from '../components/transactions/GroupDialog.vue'
import GroupPopup from '../components/transactions/GroupPopup.vue'
import TransactionTable from '../components/transactions/TransactionTable.vue'

const banks = shallowRef<string[]>([])
const error = shallowRef<string | null>(null)
const notice = shallowRef<string | null>(null)

// ─── Фильтры ──────────────────────────────────────────────
type KindOption = 'ALL' | Kind

const searchText = shallowRef('')
const selectedBanks = shallowRef<string[]>([])
const kindOption = shallowRef<KindOption>('ALL')
const dateRange = shallowRef<Date[] | null>(null)
/** Только операции без категории — «входящие», которые стоит разобрать. */
const onlyUncategorized = shallowRef(false)

const kindOptions: { label: string; value: KindOption }[] = [
  { label: 'Все', value: 'ALL' },
  { label: 'Траты', value: 'EXPENSE' },
  { label: 'Доходы', value: 'INCOME' },
  { label: 'Перемещения', value: 'TRANSFER' }
]

const sortField = shallowRef<FeedSortField>('DATE_TIME')
const sortOrder = shallowRef<FeedSortOrder>('DESC')

function buildFilters(): TransactionFilters {
  const filters: TransactionFilters = {}
  if (searchText.value.trim()) filters.searchText = searchText.value.trim()
  if (selectedBanks.value.length > 0) filters.bankIds = selectedBanks.value
  if (kindOption.value !== 'ALL') filters.kinds = [kindOption.value]
  else if (onlyUncategorized.value) filters.kinds = ['EXPENSE', 'INCOME']
  if (onlyUncategorized.value) filters.noCategory = true
  if (dateRange.value?.[0]) filters.dateFrom = isoDate(dateRange.value[0])
  if (dateRange.value?.[1]) filters.dateTo = isoDate(dateRange.value[1])
  return filters
}

const feed = useTransactionFeed({
  buildRequest: () => ({ filters: buildFilters(), sortField: sortField.value, sortOrder: sortOrder.value }),
  onError: (message) => { error.value = message }
})

const tableRef = useTemplateRef<{ scrollToTop: () => void; scrollToIndex: (idx: number) => Promise<void> }>('table')

const hasActiveFilters = computed(() =>
  searchText.value.trim() !== '' ||
  selectedBanks.value.length > 0 ||
  kindOption.value !== 'ALL' ||
  dateRange.value !== null ||
  onlyUncategorized.value
)

function resetFilters() {
  searchText.value = ''
  selectedBanks.value = []
  kindOption.value = 'ALL'
  dateRange.value = null
  onlyUncategorized.value = false
}

// ─── «Показать в общем списке» ────────────────────────────
const jumping = shallowRef(false)
const highlightId = shallowRef<number | null>(null)

function rowClass(data: Transaction) {
  return data.id === highlightId.value ? 'row-highlight' : undefined
}

/** Сбрасывает фильтры и докручивает ленту до операции, подсвечивая её. */
async function showInFullList(txId: number) {
  jumping.value = true
  resetFilters()
  error.value = null
  try {
    await feed.reload()
    // встречная сторона пары своей строки не имеет — её показывает строка-пара
    const idx = await feed.loadUntil(r => r.id === txId || (r.pairMerged && r.pairId === txId))
    if (idx === -1) {
      error.value = 'Операция не найдена в общем списке'
      return
    }
    highlightId.value = feed.rows.value[idx].id
    await nextTick()
    await tableRef.value?.scrollToIndex(idx)
    setTimeout(() => { highlightId.value = null }, 5000)
  } finally {
    jumping.value = false
  }
}

watch(searchText, () => { if (jumping.value) return; error.value = null; feed.reloadDebounced() })
watch([selectedBanks, kindOption, dateRange, onlyUncategorized], () => {
  if (jumping.value) return
  error.value = null
  feed.reload().then(() => tableRef.value?.scrollToTop())
})

function onSort(event: DataTableSortEvent) {
  if (typeof event.sortField === 'string' && event.sortOrder) {
    sortField.value = event.sortField === 'amount' ? 'AMOUNT' : 'DATE_TIME'
    sortOrder.value = event.sortOrder === 1 ? 'ASC' : 'DESC'
  } else {
    // removable sort: третий клик возвращает порядок по умолчанию
    sortField.value = 'DATE_TIME'
    sortOrder.value = 'DESC'
  }
  feed.reload().then(() => tableRef.value?.scrollToTop())
}

const initialLoading = computed(() => feed.loading.value && feed.total.value === null)
/**
 * Пустые состояния — только по свежему ответу: при переключении вкладки `total` ещё от прошлой,
 * и «Операций пока нет» мелькало бы на миг.
 */
const settledEmpty = computed(() => !feed.loading.value && feed.total.value === 0)
const onlyTabFilter = computed(() =>
  onlyUncategorized.value && searchText.value.trim() === '' && selectedBanks.value.length === 0 &&
  kindOption.value === 'ALL' && dateRange.value === null
)

// ─── Точечные правки строк без перезагрузки ленты ─────────
// Перезагрузка сбросила бы позицию скролла, поэтому строки патчатся на месте.
function patchRows(match: (row: Transaction) => boolean, patch: Partial<Transaction>) {
  feed.rows.value = feed.rows.value.map(row => (match(row) ? { ...row, ...patch } : row))
}

const { open: openDetails, patched, structureChanged } = useTransactionDetails()

// Из карточки собран сплит — строки ушли в группу, патчем не обойтись.
watch(structureChanged, () => feed.reload())

// Правки из карточки операции: диалог смонтирован в App.vue и не знает, какая таблица его открыла.
watch(patched, (patch) => {
  if (!patch) return
  const { id, ...fields } = patch
  if (fields.classSource === 'RULE') {
    // «для всех операций получателя» — перерисуем всё, что могло поменяться
    feed.reload()
  } else {
    patchRows(row => row.id === id, fields)
  }
})

async function saveNote(tx: Transaction, note: string | null) {
  patchRows(row => row.id === tx.id, { note })
  try {
    await updateTransactionNote(tx.id, note)
  } catch (e) {
    patchRows(row => row.id === tx.id, { note: tx.note })
    error.value = errorMessage(e)
  }
}

// ─── Инлайн-правка категории ──────────────────────────────
const editingCategoryId = shallowRef<number | null>(null)

function startEditCategory(tx: Transaction) {
  editingCategoryId.value = tx.id
}

async function saveCategory(tx: Transaction, category: string, rememberMerchant: boolean) {
  editingCategoryId.value = null
  try {
    const result = await updateTransactionCategory(tx.id, category, rememberMerchant)
    const row = result.row
    if (!row) return
    const fields = { kind: row.kind, category: row.category, categoryGroup: row.categoryGroup, classSource: row.classSource }
    if (rememberMerchant && tx.merchantKey) {
      // запомненный получатель меняет все его операции, кроме правленных вручную
      patchRows(r => r.id === tx.id || (r.merchantKey === tx.merchantKey && r.classSource !== 'MANUAL' && !r.isAggregate), fields)
      notice.value = `«${tx.merchant}» → ${category}: ${result.updated} ${pluralizeRu(result.updated, ['операция', 'операции', 'операций'])}, и будущие тоже`
    } else {
      patchRows(r => r.id === tx.id, fields)
      // «Для всех операций получателя» не отменяем: правило могло существовать и до правки.
      offerUndo(`«${tx.merchant ?? tx.description ?? 'Операция'}» → ${category}`, [tx])
    }
  } catch (e) {
    error.value = errorMessage(e)
  }
}

// ─── Выбор строк: сплит, категория пачкой, удаление ───────
// Чекбокс у строки виден при наведении; выбрано хоть что-то — снизу всплывает панель действий.
const deleting = shallowRef(false)

const groups = useTransactionGroups({
  onChanged: () => feed.reload(),
  onError: (message) => { error.value = message }
})

const selectedCount = computed(() => groups.selectedTransactions.value.length)
/** Нетто выбранного в рублях: поступления со знаком плюс; пара перевода себе — ноль. */
const selectedSum = computed(() => groups.selectedTransactions.value
  .reduce((sum, t) => t.pairMerged ? sum : sum + (t.direction === 'CREDIT' ? t.amountRub : -t.amountRub), 0))

// ─── Теги плана для выбранных ─────────────────────────────
const selectedIds = computed(() => groups.selectedTransactions.value.map(t => t.id))
const selectedHavePlan = computed(() => groups.selectedTransactions.value.some(t => t.planId !== null))
/** Новый план по умолчанию — на месяц выбранных операций. */
const selectedMonth = computed(() => groups.selectedTransactions.value[0]?.dateTime.slice(0, 7))

function onPlanLinked(planId: number | null, result: PlanLinkResult) {
  groups.selectedTransactions.value = []
  const skipped = result.skipped > 0 ? `, строки-сплиты (${result.skipped}) пропущены` : ''
  notice.value = planId === null
    ? `Тег плана снят: ${result.linked} ${pluralizeRu(result.linked, ['операция', 'операции', 'операций'])}`
    : `В план: ${result.linked} ${pluralizeRu(result.linked, ['операция', 'операции', 'операций'])}${skipped}`
  void feed.reload()
}

function clearSelection() {
  groups.selectedTransactions.value = []
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && selectedCount.value > 0 && !groups.showGroupDialog.value) clearSelection()
  // Ctrl+Z — та же отмена, пока висит плашка; в полях ввода не перехватываем.
  const target = e.target as HTMLElement | null
  const typing = target?.closest('input, textarea, [contenteditable="true"]')
  if (e.key.toLowerCase() === 'z' && (e.ctrlKey || e.metaKey) && !typing && undo.value) {
    e.preventDefault()
    void undoLast()
  }
}

// ─── Отмена последней смены категории ─────────────────────
// Без журнала на сервере: перед правкой запоминаем строки как были, отмена возвращает их.
// Живёт 10 секунд — дальше правка считается осознанной.
const UNDO_MS = 10_000

interface UndoState { message: string; rows: Transaction[]; key: number }
const undo = shallowRef<UndoState | null>(null)
const undoing = shallowRef(false)
let undoTimer: ReturnType<typeof setTimeout> | undefined

function offerUndo(message: string, rows: Transaction[]) {
  clearTimeout(undoTimer)
  undo.value = { message, rows, key: Date.now() }
  undoTimer = setTimeout(() => { undo.value = null }, UNDO_MS)
}

function dismissUndo() {
  clearTimeout(undoTimer)
  undo.value = null
}

/**
 * Возвращает строкам категорию до правки. Ручная правка — снова ручной правкой той же
 * категории; категория банка или запомненного получателя — сбросом ручной правки
 * (классификатор детерминирован и даст то же самое).
 */
async function restoreCategories(rows: Transaction[]) {
  const manualByCategory = new Map<string, number[]>()
  const resets: number[] = []
  for (const row of rows) {
    if ((row.isAggregate || row.classSource === 'MANUAL') && row.category) {
      manualByCategory.set(row.category, [...(manualByCategory.get(row.category) ?? []), row.id])
    } else if (!row.isAggregate) {
      resets.push(row.id)
    }
  }
  for (const [category, ids] of manualByCategory) await bulkUpdateCategory(ids, category)
  for (const id of resets) await resetTransactionCategory(id)
}

async function undoLast() {
  const state = undo.value
  if (!state || undoing.value) return
  clearTimeout(undoTimer)
  undoing.value = true
  try {
    await restoreCategories(state.rows)
    undo.value = null
    await feed.reload()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    undoing.value = false
  }
}

/** Выбор новой категории в панели выбранных: кнопка превращается в список. */
const bulkPicking = shallowRef(false)

async function bulkCategory(category: string) {
  bulkPicking.value = false
  const before = groups.selectedTransactions.value
  const ids = before.map(t => t.id)
  try {
    const updated = await bulkUpdateCategory(ids, category)
    groups.selectedTransactions.value = []
    offerUndo(`${updated} ${pluralizeRu(updated, ['операция', 'операции', 'операций'])} → ${category}`, before)
    await feed.reload()
  } catch (e) {
    error.value = errorMessage(e)
  }
}

async function deleteSelected() {
  const singles = groups.selectedTransactions.value.filter(t => !t.isAggregate)
  if (singles.length === 0) return
  // строка-пара — это две операции: удаляются обе стороны
  const ids = singles.flatMap(t => (t.pairMerged && t.pairId !== null ? [t.id, t.pairId] : [t.id]))
  if (!window.confirm(`Удалить ${ids.length} ${pluralizeRu(ids.length, ['операцию', 'операции', 'операций'])}? Повторный импорт вернёт их.`)) return
  deleting.value = true
  try {
    await deleteTransactions(ids)
    groups.selectedTransactions.value = []
    await feed.reload()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    deleting.value = false
  }
}

const bankOptions = computed(() => banks.value.map(b => ({ label: bankLabel(b), value: b })))

// ─── Deep-link `/transactions?focus=<id>` (из панели карты трат) ──
const route = useRoute()
const router = useRouter()

async function focusFromQuery() {
  const focus = route.query.focus
  if (typeof focus !== 'string') return
  // Убираем параметр из URL, чтобы обновление страницы не дёргало скролл снова.
  router.replace({ query: {} })
  const id = Number(focus)
  if (!Number.isNaN(id)) await showInFullList(id)
}

onMounted(async () => {
  window.addEventListener('keydown', onKeydown)
  try {
    const [banksData] = await Promise.all([fetchBanks(), feed.reload()])
    banks.value = banksData
    await focusFromQuery()
  } catch (e) {
    error.value = errorMessage(e)
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  clearTimeout(undoTimer)
})
</script>

<template>
  <div class="transactions-view page-enter">
    <div class="tx-main">
      <div class="tx-content">
        <div class="feed-head">
          <div class="view-tabs" role="tablist">
            <button
              class="view-tab"
              :class="{ active: !onlyUncategorized }"
              role="tab"
              @click="onlyUncategorized = false"
            >Все операции</button>
            <button
              class="view-tab"
              :class="{ active: onlyUncategorized }"
              role="tab"
              title="Траты и доходы без категории — стоит разобрать"
              @click="onlyUncategorized = true"
            >
              Без категории
              <span v-if="feed.totalUncategorized.value" class="tab-count">{{ feed.totalUncategorized.value }}</span>
            </button>
            <span class="view-tabs-end feed-total">
              <template v-if="feed.total.value !== null">
                {{ feed.total.value.toLocaleString('ru-RU') }} {{ pluralizeRu(feed.total.value, ['операция', 'операции', 'операций']) }}
              </template>
              <span v-if="feed.loadingMore.value"> · загрузка…</span>
            </span>
          </div>

          <div class="filter-bar">
            <IconField class="filter-search">
              <InputIcon class="pi pi-search" />
              <InputText v-model="searchText" placeholder="Получатель, описание, заметка" fluid />
            </IconField>
            <SelectButton
              v-model="kindOption"
              :options="kindOptions"
              option-label="label"
              option-value="value"
              :allow-empty="false"
            />
            <PeriodPicker v-model="dateRange" />
            <MultiSelect
              v-model="selectedBanks"
              :options="bankOptions"
              option-label="label"
              option-value="value"
              placeholder="Все банки"
              class="filter-bank"
              :show-toggle-all="false"
              :max-selected-labels="2"
              selected-items-label="{0} банка"
            />
            <Button
              v-if="hasActiveFilters"
              label="Сбросить"
              severity="secondary"
              text
              size="small"
              @click="resetFilters"
            />
          </div>
        </div>

        <Message v-if="notice" severity="success" class="feed-message" closable @close="notice = null">
          {{ notice }}
        </Message>
        <Message v-if="error" severity="error" class="feed-message" closable @close="error = null">
          {{ error }}
        </Message>

        <div v-if="initialLoading" class="center-state">
          <ProgressSpinner />
        </div>
        <div v-else-if="settledEmpty && !hasActiveFilters" class="center-state empty-state">
          <i class="pi pi-download" />
          <p>Операций пока нет.</p>
          <RouterLink to="/upload" class="empty-link">Загрузить выписку банка →</RouterLink>
        </div>
        <div v-else-if="settledEmpty && onlyTabFilter" class="center-state empty-state">
          <i class="pi pi-check-circle" />
          <p>Всё разобрано: трат и доходов без категории нет.</p>
        </div>
        <div v-else-if="settledEmpty" class="center-state empty-state">
          <i class="pi pi-filter-slash" />
          <p>Под фильтры ничего не подошло.</p>
          <button class="empty-link empty-button" @click="resetFilters">Сбросить фильтры</button>
        </div>
        <template v-else>
          <div class="table-wrapper">
            <TransactionTable
              ref="table"
              v-model:selection="groups.selectedTransactions.value"
              :rows="feed.rows.value"
              :loading="feed.loading.value"
              selectable
              lazy
              sortable
              notes
              openable
              :group-dates="sortField === 'DATE_TIME'"
              :row-class="rowClass"
              actions-width="76px"
              @sort="onSort"
              @lazy-load="feed.onLazyLoad"
              @open-group="groups.openGroup"
              @row-open="openDetails"
              @update-note="saveNote"
            >
              <template #category="{ data }">
                <div @click.stop>
                  <CategorySelect
                    v-if="editingCategoryId === data.id"
                    :model-value="data.category"
                    :merchant="data.isAggregate ? null : data.merchant"
                    :kinds="data.isAggregate ? ['EXPENSE'] : undefined"
                    auto-open
                    size="small"
                    @select="(c: string, remember: boolean) => saveCategory(data, c, remember)"
                    @hide="editingCategoryId = null"
                  />
                  <button
                    v-else
                    class="category-cell category-editable"
                    :title="data.classSource === 'RULE' ? 'Запомнено для получателя — нажмите, чтобы изменить' : 'Нажмите, чтобы изменить категорию'"
                    @click="startEditCategory(data)"
                  >
                    <span v-if="data.category" class="cat-full">{{ data.category }}</span>
                    <span v-else class="no-category">без категории</span>
                    <i v-if="data.classSource === 'RULE'" class="pi pi-bookmark-fill source-icon" />
                    <i class="pi pi-pencil cat-edit-icon" />
                  </button>
                </div>
              </template>

              <template #actions="{ data }">
                <Button
                  v-if="data.isAggregate"
                  icon="pi pi-link-slash"
                  severity="secondary"
                  text
                  size="small"
                  title="Разгруппировать сплит"
                  @click.stop="groups.ungroup(data.groupId)"
                />
                <Button
                  v-else-if="hasActiveFilters"
                  icon="pi pi-arrows-v"
                  severity="secondary"
                  text
                  size="small"
                  :loading="jumping"
                  title="Показать в общем списке (сбросит фильтры)"
                  @click.stop="showInFullList(data.id)"
                />
              </template>
            </TransactionTable>
          </div>
        </template>

        <!-- ── Действия над выбранными: всплывают снизу, таблицу не двигают ── -->
        <Transition name="sel-bar">
          <div v-if="selectedCount > 0" class="sel-bar">
            <span class="sel-count">
              {{ selectedCount }} {{ pluralizeRu(selectedCount, ['выбрана', 'выбрано', 'выбрано']) }}
            </span>
            <span class="sel-sum" title="Нетто выбранного: поступления со знаком плюс">
              {{ selectedSum > 0 ? '+' : selectedSum < 0 ? '−' : '' }}{{ formatAmount(selectedSum) }} ₽
            </span>
            <span class="sel-sep" />
            <Button
              v-if="groups.canGroup.value"
              icon="pi pi-users"
              label="Сплит"
              severity="secondary"
              text
              size="small"
              title="Общий счёт и возвраты от друзей — одной тратой"
              @click="groups.openGroupDialog"
            />
            <div v-if="bulkPicking" class="sel-category">
              <CategorySelect
                placeholder="Новая категория…"
                size="small"
                auto-open
                @select="bulkCategory"
                @hide="bulkPicking = false"
              />
            </div>
            <Button
              v-else
              icon="pi pi-tag"
              label="Сменить категорию"
              severity="secondary"
              text
              size="small"
              :title="`Задать одну категорию всем ${selectedCount} выбранным`"
              @click="bulkPicking = true"
            />
            <PlanLinkMenu
              :ids="selectedIds"
              :suggest-month="selectedMonth"
              :has-planned="selectedHavePlan"
              @done="onPlanLinked"
              @error="msg => error = msg"
            />
            <Button
              icon="pi pi-trash"
              label="Удалить"
              severity="danger"
              text
              size="small"
              :loading="deleting"
              @click="deleteSelected"
            />
            <span class="sel-sep" />
            <button class="sel-clear" title="Снять выделение (Esc)" @click="clearSelection">
              <i class="pi pi-times" />
            </button>
          </div>
        </Transition>

        <!-- ── Отмена последней смены категории ── -->
        <Transition name="sel-bar">
          <div v-if="undo && selectedCount === 0" :key="undo.key" class="sel-bar undo-bar">
            <i class="pi pi-check-circle undo-icon" />
            <span class="undo-text">{{ undo.message }}</span>
            <span class="sel-sep" />
            <Button
              icon="pi pi-undo"
              label="Отменить"
              severity="secondary"
              text
              size="small"
              title="Вернуть как было (Ctrl+Z)"
              :loading="undoing"
              @click="undoLast"
            />
            <button class="sel-clear" title="Закрыть" @click="dismissUndo">
              <i class="pi pi-times" />
            </button>
            <span class="undo-timer" />
          </div>
        </Transition>
      </div>
    </div>

    <GroupDialog
      v-model:visible="groups.showGroupDialog.value"
      :transactions="groups.selectedTransactions.value"
      :loading="groups.grouping.value"
      @confirm="groups.confirmGroup"
    />

    <GroupPopup
      v-model:visible="groups.showGroupPopup.value"
      :detail="groups.groupDetail.value"
      :loading="groups.loadingDetail.value"
      can-ungroup
      @ungroup="groups.ungroup"
    />
  </div>
</template>

<style scoped>
.transactions-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.tx-main {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--bg);
}

/*
 * Читаемая колонка: на широком мониторе строка в 2000px заставляет глаз ехать через
 * полэкрана пустоты от описания к сумме. Ограничиваем контент и обозначаем его края
 * рамкой — таблица читается как лист, а не как растянутая полоса.
 */
.tx-content {
  width: 100%;
  max-width: 1280px;
  position: relative;
  margin: 0 auto;
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-surface);
  border-inline: 1px solid var(--border);
}

/* ─── Шапка: вкладки + фильтры ───────────────────────────── */
.feed-head {
  flex-shrink: 0;
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border);
}

.feed-total {
  font-size: var(--fs-sm);
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.filter-bar {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: var(--sp-3) var(--sp-5);
  flex-wrap: wrap;
}

.filter-search { flex: 1 1 260px; max-width: 400px; }
.filter-bank   { width: 170px; }

/* ─── Плавающая панель выбранных ──────────────────────────── */
.sel-bar {
  position: absolute;
  left: 50%;
  bottom: var(--sp-6);
  transform: translateX(-50%);
  z-index: 5;
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: 6px 8px 6px var(--sp-4);
  background: var(--palette-coffee900);
  color: var(--header-text);
  border-radius: var(--radius);
  box-shadow: 0 8px 24px rgba(28, 24, 20, 0.25);
  white-space: nowrap;
}

.sel-count { font-size: var(--fs-sm); font-weight: 600; font-variant-numeric: tabular-nums; }
.sel-sum { font-size: var(--fs-sm); font-variant-numeric: tabular-nums; color: color-mix(in srgb, var(--header-text) 75%, transparent); }
.sel-sep { width: 1px; height: 20px; background: color-mix(in srgb, var(--header-text) 20%, transparent); }
.sel-category { width: 220px; }

.sel-bar :deep(.p-button-text.p-button-secondary) { color: var(--header-text); }
.sel-bar :deep(.p-button-text.p-button-secondary:hover) { background: color-mix(in srgb, var(--header-text) 12%, transparent); }
.sel-bar :deep(.p-button-text.p-button-danger) { color: var(--palette-red300); }
.sel-bar :deep(.p-button-text.p-button-danger:hover) { background: color-mix(in srgb, var(--palette-red300) 15%, transparent); }

.sel-clear {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: color-mix(in srgb, var(--header-text) 70%, transparent);
  cursor: pointer;
}
.sel-clear:hover { color: var(--header-text); background: color-mix(in srgb, var(--header-text) 12%, transparent); }

.undo-bar { overflow: hidden; }
.undo-icon { font-size: 14px; color: color-mix(in srgb, var(--credit) 40%, var(--header-text)); }
.undo-text { font-size: var(--fs-sm); max-width: 420px; overflow: hidden; text-overflow: ellipsis; }

/* Полоска убывает за те же 10 секунд, что живёт отмена. */
.undo-timer {
  position: absolute;
  left: 0;
  bottom: 0;
  height: 2px;
  width: 100%;
  background: var(--accent);
  transform-origin: left;
  animation: undoTimer 10s linear forwards;
}
@keyframes undoTimer { from { transform: scaleX(1); } to { transform: scaleX(0); } }

.sel-bar-enter-active, .sel-bar-leave-active { transition: opacity 150ms ease, transform 150ms ease; }
.sel-bar-enter-from, .sel-bar-leave-to { opacity: 0; transform: translate(-50%, 8px); }

/* ─── Таблица ─────────────────────────────────────────────── */
.table-wrapper {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* ─── Состояния ───────────────────────────────────────────── */
.center-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
}

.empty-state { color: var(--text-muted); }
.empty-state .pi { font-size: 28px; opacity: 0.5; }
.empty-state p { margin: 0; }
.empty-link { color: var(--accent); text-decoration: none; font-weight: 500; }
.empty-button { border: none; background: none; font: inherit; cursor: pointer; padding: 0; }

.feed-message { flex-shrink: 0; margin: 10px 16px 0; }

/* ─── Ячейка категории ────────────────────────────────────── */
.category-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  padding: 0;
  border: none;
  background: none;
  font: inherit;
  text-align: left;
  color: inherit;
}

.category-editable { cursor: pointer; }
.cat-full { font-size: var(--fs-sm); }
.no-category { font-size: var(--fs-sm); color: var(--accent); }
.source-icon { font-size: 9px; color: var(--text-muted); opacity: 0.7; }

.cat-edit-icon {
  font-size: 10px;
  color: var(--text-muted);
  opacity: 0;
  margin-left: auto;
  flex-shrink: 0;
  transition: opacity 120ms ease;
}

.category-editable:hover .cat-edit-icon { opacity: 0.6; }
</style>
