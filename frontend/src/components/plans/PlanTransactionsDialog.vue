<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import ToggleSwitch from 'primevue/toggleswitch'
import Message from 'primevue/message'
import PeriodPicker from '../PeriodPicker.vue'
import TransactionTable from '../transactions/TransactionTable.vue'
import { useTransactionFeed } from '../../composables/useTransactionFeed'
import { fetchPlanTransactions, replacePlanTransactions, type AheadItem } from '../../api/plans'
import type { Transaction, TransactionFilters } from '../../api/transactions'
import { addMonths, endOfMonth, isoDate, parseIsoDate, startOfMonth } from '../../utils/dates'
import { errorMessage } from '../../utils/errors'
import { formatAmount, pluralizeRu } from '../../utils/format'

/**
 * Какие операции входят в план. Список — те же строки ленты (с тегами), вокруг месяца плана; отмечены
 * уже привязанные. Сохранение заменяет состав целиком: снятая галочка освобождает операцию.
 * Операция из другого плана при выборе переедет в этот — её тег виден прямо в строке.
 */
const props = defineProps<{ plan: AheadItem | null }>()

const visible = defineModel<boolean>('visible', { required: true })
const emit = defineEmits<{ saved: [] }>()

const searchText = shallowRef('')
const period = shallowRef<Date[] | null>(null)
const onlyFree = shallowRef(false)
const selection = shallowRef<Transaction[]>([])
const saving = shallowRef(false)
const error = shallowRef<string | null>(null)

function buildFilters(): TransactionFilters {
  const f: TransactionFilters = {}
  if (searchText.value.trim()) f.searchText = searchText.value.trim()
  if (period.value?.[0]) f.dateFrom = isoDate(period.value[0])
  if (period.value?.[1]) f.dateTo = isoDate(period.value[1])
  if (onlyFree.value) f.noPlan = true
  return f
}

const feed = useTransactionFeed({
  buildRequest: () => ({ filters: buildFilters(), sortField: 'DATE_TIME', sortOrder: 'DESC' }),
  onError: (message) => { error.value = message }
})

watch(visible, async (open) => {
  if (!open || !props.plan) return
  error.value = null
  searchText.value = ''
  onlyFree.value = false
  const center = parseIsoDate(`${props.plan.month}-01`)
  period.value = [startOfMonth(addMonths(center, -1)), endOfMonth(addMonths(center, 1))]
  selection.value = []
  try {
    selection.value = await fetchPlanTransactions(props.plan.planId)
  } catch (e) {
    error.value = errorMessage(e)
  }
  void feed.reload()
})

watch([period, onlyFree], () => { if (visible.value) void feed.reload() })
watch(searchText, () => { if (visible.value) feed.reloadDebounced() })

/** Нетто выбранного: траты минус возвраты — то, что план «съел». */
const net = computed(() =>
  selection.value.reduce((sum, t) => sum + (t.direction === 'CREDIT' ? -t.amountRub : t.amountRub), 0)
)

async function save() {
  if (!props.plan) return
  saving.value = true
  error.value = null
  try {
    const result = await replacePlanTransactions(props.plan.planId, selection.value.map(t => t.id))
    if (result.skipped > 0) {
      error.value = `Не привязано ${result.skipped}: строки-сплиты к плану не привязываются`
      emit('saved')
      return
    }
    visible.value = false
    emit('saved')
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <Dialog
    v-model:visible="visible"
    modal
    :header="props.plan ? `Операции плана «${props.plan.name}»` : 'Операции плана'"
    :style="{ width: 'min(980px, 94vw)' }"
    :content-style="{ paddingBottom: 0 }"
  >
    <div class="pt">
      <div class="pt-filters">
        <InputText v-model="searchText" placeholder="Поиск: получатель, описание, заметка" class="pt-search" size="small" />
        <PeriodPicker v-model="period" />
        <label class="pt-free">
          <ToggleSwitch v-model="onlyFree" />
          <span>только вне планов</span>
        </label>
      </div>

      <Message v-if="error" severity="warn" :closable="false" class="pt-msg">{{ error }}</Message>

      <div class="pt-table">
        <TransactionTable
          v-model:selection="selection"
          :rows="feed.rows.value"
          :loading="feed.loading.value"
          selectable
          lazy
          group-dates
          @lazy-load="feed.onLazyLoad"
        />
      </div>
    </div>

    <template #footer>
      <span class="pt-sum">
        Выбрано {{ selection.length }} {{ pluralizeRu(selection.length, ['операция', 'операции', 'операций']) }}
        · нетто {{ net < 0 ? '−' : '' }}{{ formatAmount(Math.abs(net)) }} ₽
        <template v-if="props.plan"> из {{ formatAmount(props.plan.amount) }} ₽</template>
      </span>
      <Button label="Отмена" severity="secondary" text @click="visible = false" />
      <Button label="Сохранить" :loading="saving" @click="save" />
    </template>
  </Dialog>
</template>

<style scoped>
.pt { display: flex; flex-direction: column; gap: var(--sp-3); }
.pt-filters { display: flex; align-items: center; gap: var(--sp-3); flex-wrap: wrap; }
.pt-search { flex: 1 1 240px; min-width: 200px; }
.pt-free { display: inline-flex; align-items: center; gap: var(--sp-2); font-size: var(--fs-sm); color: var(--text-muted); cursor: pointer; }
.pt-msg { margin: 0; }
.pt-table { display: flex; flex-direction: column; height: 460px; min-height: 0; }
.pt-sum { margin-right: auto; font-size: var(--fs-sm); color: var(--text-muted); }
</style>
