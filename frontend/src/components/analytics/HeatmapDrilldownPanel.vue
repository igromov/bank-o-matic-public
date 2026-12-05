<script setup lang="ts">
import { shallowRef, computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import Button from 'primevue/button'
import Message from 'primevue/message'
import type { HeatmapDirection } from '../../api/stats'
import type { Transaction, TransactionFilters } from '../../api/transactions'
import { useTransactionFeed } from '../../composables/useTransactionFeed'
import { useTransactionGroups } from '../../composables/useTransactionGroups'
import { useTransactionDetails } from '../../composables/useTransactionDetails'
import { isoDate } from '../../utils/dates'
import TransactionTable from '../transactions/TransactionTable.vue'
import GroupPopup from '../transactions/GroupPopup.vue'
import PlanLinkMenu from '../plans/PlanLinkMenu.vue'
import type { PlanLinkResult } from '../../api/plans'

const props = defineProps<{
  /** Категория ячейки; null — «Без категории»; undefined — весь период (все категории). */
  category: string | null | undefined
  /** Режим карты: DEBIT — траты, CREDIT — доходы, ALL — оба (перемещения не входят никогда). */
  direction: HeatmapDirection
  from: Date
  to: Date
  bankIds: string[]
  label: string
  /** Ключ получателя — drill-down плитки; операции сужаются до тех, из которых она сложена. */
  merchant?: string | null
  /** Ячейка группы категорий: операции всех её категорий (category тогда не задаётся). */
  categories?: string[] | null
}>()

const emit = defineEmits<{ close: [] }>()

const error = shallowRef<string | null>(null)
const router = useRouter()

function buildFilters(): TransactionFilters {
  const filters: TransactionFilters = {
    dateFrom: isoDate(props.from),
    dateTo: isoDate(props.to)
  }
  // Ровно те виды операций, из которых сложена ячейка карты: перемещения туда не входят.
  filters.kinds = props.direction === 'DEBIT' ? ['EXPENSE'] : props.direction === 'CREDIT' ? ['INCOME'] : ['EXPENSE', 'INCOME']
  // undefined — весь период целиком, по всем категориям
  if (props.categories && props.categories.length > 0) {
    filters.categories = props.categories
  } else if (props.category === null) {
    filters.noCategory = true
  } else if (props.category !== undefined) {
    filters.categories = [props.category]
  }
  if (props.bankIds.length > 0) filters.bankIds = props.bankIds
  if (props.merchant) filters.merchant = props.merchant
  return filters
}

// Сплит в ленте — одна строка, как и на карте.
const feed = useTransactionFeed({
  buildRequest: () => ({ filters: buildFilters(), sortField: 'AMOUNT', sortOrder: 'DESC' }),
  onError: (message) => { error.value = message }
})

const groups = useTransactionGroups({
  onChanged: () => feed.reload(),
  onError: (message) => { error.value = message }
})

const subtitle = computed(() => {
  if (props.categories && props.categories.length > 0) return props.categories.join(', ')
  if (props.category === undefined) return 'все категории за период'
  return props.direction === 'CREDIT' ? 'доходы' : props.direction === 'DEBIT' ? 'траты' : 'траты и доходы'
})

const { open: openDetails, patched, structureChanged, notifyStructureChanged } = useTransactionDetails()

// ─── «Увидел плитку и вспомнил, что уже платил за ДР»: выбрать операции и привязать к плану ───
const selection = shallowRef<Transaction[]>([])
const selectedIds = computed(() => selection.value.map(t => t.id))
const selectedHavePlan = computed(() => selection.value.some(t => t.planId !== null))
const selectedMonth = computed(() => selection.value[0]?.dateTime.slice(0, 7))

function onPlanLinked(_planId: number | null, result: PlanLinkResult) {
  selection.value = []
  if (result.skipped > 0) error.value = `Строки-сплиты (${result.skipped}) к плану не привязываются — пропущены`
  // Перезагрузит и эту панель (watch ниже), и «Впереди».
  notifyStructureChanged()
}

watch(structureChanged, () => feed.reload())

// Правки категории/заметки из карточки операции: патчим строку на месте, иначе перезагрузка
// ленты сбросила бы позицию скролла в панели.
watch(patched, (patch) => {
  if (!patch) return
  const { id, ...fields } = patch
  feed.rows.value = feed.rows.value.map(row => (row.id === id ? { ...row, ...fields } : row))
})

/** Открывает страницу транзакций в новой вкладке и проматывает к этой транзакции. */
function openInFullList(tx: Transaction) {
  const href = router.resolve({ path: '/transactions', query: { focus: String(tx.id) } }).href
  window.open(href, '_blank', 'noopener')
}

// Перезагружаем ленту при любой смене выбора/фильтров.
watch(
  () => [
    props.category, props.categories?.join('|'), props.merchant, isoDate(props.from), isoDate(props.to),
    props.direction, props.bankIds
  ],
  () => { error.value = null; feed.reload() },
  { immediate: true, deep: true }
)
</script>

<template>
  <aside class="drill-panel">
    <header class="drill-head">
      <div class="drill-titles">
        <span class="drill-title" :title="label">{{ label }}</span>
        <span class="drill-subtitle">{{ subtitle }}</span>
      </div>
      <Button icon="pi pi-times" text rounded severity="secondary" aria-label="Закрыть" @click="emit('close')" />
    </header>

    <Message v-if="error" severity="error" class="drill-error" closable @close="error = null">{{ error }}</Message>

    <div class="drill-table">
      <!-- Тот же вид строки, что на странице транзакций. Заметки и сортировка не включены:
           панель узкая, а правки делаются в карточке операции по клику на строку. -->
      <TransactionTable
        v-model:selection="selection"
        selectable
        :rows="feed.rows.value"
        :loading="feed.loading.value"
        lazy
        openable
        actions-width="44px"
        @lazy-load="feed.onLazyLoad"
        @open-group="groups.openGroup"
        @row-open="openDetails"
      >
        <template #actions="{ data }">
          <button
            v-if="!data.isAggregate"
            class="drill-link-btn"
            title="Показать в общем списке (новая вкладка)"
            @click.stop="openInFullList(data)"
          ><i class="pi pi-external-link" /></button>
        </template>
      </TransactionTable>
    </div>

    <footer v-if="selection.length > 0" class="drill-foot drill-foot--sel">
      <span>Выбрано {{ selection.length }}</span>
      <PlanLinkMenu
        :ids="selectedIds"
        :suggest-month="selectedMonth"
        :has-planned="selectedHavePlan"
        @done="onPlanLinked"
        @error="msg => error = msg"
      />
      <button class="drill-link-btn" title="Снять выделение" @click="selection = []"><i class="pi pi-times" /></button>
    </footer>
    <footer v-else class="drill-foot">
      Загружено {{ feed.rows.value.length }} из {{ feed.total.value ?? '…' }}
    </footer>

    <GroupPopup
      v-model:visible="groups.showGroupPopup.value"
      :detail="groups.groupDetail.value"
      :loading="groups.loadingDetail.value"
    />
  </aside>
</template>

<style scoped>
.drill-panel {
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
  background: var(--bg-surface);
  border: 1px solid var(--border);
  border-radius: 10px;
  overflow: hidden;
}

.drill-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  padding: 12px 8px 12px 14px;
  border-bottom: 1px solid var(--border);
  flex-shrink: 0;
}

.drill-titles {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.drill-title {
  font-size: var(--fs-lg);
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.drill-subtitle {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.drill-error { margin: 10px 12px 0; flex-shrink: 0; }

.drill-table {
  flex: 1;
  min-height: 0;
  margin: 0;
  display: flex;
  flex-direction: column;
}

.drill-link-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border: none;
  border-radius: 4px;
  background: transparent;
  color: var(--text-muted);
  cursor: pointer;
  transition: background 140ms ease, color 140ms ease;
}
.drill-link-btn:hover { background: var(--accent-light); color: var(--accent); }
.drill-link-btn .pi { font-size: 12px; }

.drill-foot.drill-foot--sel {
  display: flex;
  align-items: center;
  gap: 8px;
  justify-content: flex-start;
  text-align: left;
  color: var(--text);
  background: var(--accent-light);
}
.drill-foot--sel > :last-child { margin-left: auto; }

.drill-foot {
  flex-shrink: 0;
  padding: 8px 14px;
  border-top: 1px solid var(--border);
  font-size: var(--fs-xs);
  color: var(--text-muted);
  text-align: right;
}
</style>
