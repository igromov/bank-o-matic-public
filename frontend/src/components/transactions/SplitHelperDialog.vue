<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import Checkbox from 'primevue/checkbox'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import type { Transaction } from '../../api/transactions'
import { createGroup, fetchSplitSuggestion, type SplitSuggestion } from '../../api/groups'
import { formatAmount, formatDateTime } from '../../utils/format'
import { errorMessage } from '../../utils/errors'
import CategorySelect from '../CategorySelect.vue'

/**
 * Помощник сплита: вокруг траты — другие чеки того же места и переводы людей за следующие дни.
 * Склеить автоматом нельзя (переводы за разные счета одного вечера идут вперемешку), поэтому
 * сервер отмечает вероятные, а пользователь правит галочки и видит свою долю.
 */
const props = defineProps<{ bill: Transaction | null }>()
const emit = defineEmits<{ created: [] }>()
const visible = defineModel<boolean>('visible', { required: true })

const suggestion = shallowRef<SplitSuggestion | null>(null)
const checked = shallowRef<Set<number>>(new Set())
const category = shallowRef<string | null>(null)
const note = shallowRef('')
const loading = shallowRef(false)
const saving = shallowRef(false)
const error = shallowRef<string | null>(null)

watch(visible, async (isVisible) => {
  if (!isVisible || !props.bill) return
  suggestion.value = null
  error.value = null
  category.value = null
  note.value = ''
  loading.value = true
  try {
    const result = await fetchSplitSuggestion(props.bill.id)
    suggestion.value = result
    checked.value = new Set(result.preselected)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loading.value = false
  }
})

function toggle(id: number) {
  const next = new Set(checked.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  checked.value = next
}

const members = computed<Transaction[]>(() => {
  const s = suggestion.value
  if (!s) return []
  return [s.bill, ...[...s.sameMerchant, ...s.transfers].filter(t => checked.value.has(t.id))]
})

const paid = computed(() => members.value.filter(t => t.direction === 'DEBIT').reduce((sum, t) => sum + t.amountRub, 0))
const returned = computed(() => members.value.filter(t => t.direction === 'CREDIT').reduce((sum, t) => sum + t.amountRub, 0))
const share = computed(() => paid.value - returned.value)

async function create() {
  if (members.value.length < 2) return
  saving.value = true
  error.value = null
  try {
    await createGroup(members.value.map(t => t.id), category.value, note.value.trim() || null)
    visible.value = false
    emit('created')
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    saving.value = false
  }
}

const sign = (t: Transaction) => (t.direction === 'CREDIT' ? '+' : '−')
</script>

<template>
  <Dialog v-model:visible="visible" header="Собрать сплит" modal :style="{ width: '560px', maxWidth: '95vw' }">
    <div v-if="loading" class="sh-center"><ProgressSpinner style="width: 32px; height: 32px" /></div>
    <Message v-if="error" severity="error" class="sh-error">{{ error }}</Message>

    <div v-if="suggestion" class="sh-body">
      <p class="sh-hint">
        Счёт и то, что за него скинули друзья, станут одной тратой на вашу долю. Отмечены чеки того же
        места и переводы первых суток — поправьте галочки.
      </p>

      <div class="sh-list">
        <div class="sh-row sh-row--bill">
          <Checkbox :model-value="true" binary disabled />
          <span class="sh-date">{{ formatDateTime(suggestion.bill.dateTime) }}</span>
          <span class="sh-name">{{ suggestion.bill.merchant ?? '—' }}</span>
          <span class="sh-amount amount-debit">−{{ formatAmount(suggestion.bill.amountRub) }}</span>
        </div>

        <template v-if="suggestion.sameMerchant.length">
          <div class="sh-section">Ещё чеки этого места</div>
          <label v-for="t in suggestion.sameMerchant" :key="t.id" class="sh-row">
            <Checkbox :model-value="checked.has(t.id)" binary @update:model-value="toggle(t.id)" />
            <span class="sh-date">{{ formatDateTime(t.dateTime) }}</span>
            <span class="sh-name">{{ t.merchant ?? '—' }}</span>
            <span class="sh-amount amount-debit">{{ sign(t) }}{{ formatAmount(t.amountRub) }}</span>
          </label>
        </template>

        <div class="sh-section">Переводы людей за 3 дня</div>
        <p v-if="suggestion.transfers.length === 0" class="sh-empty">Входящих переводов людей рядом нет.</p>
        <label v-for="t in suggestion.transfers" :key="t.id" class="sh-row">
          <Checkbox :model-value="checked.has(t.id)" binary @update:model-value="toggle(t.id)" />
          <span class="sh-date">{{ formatDateTime(t.dateTime) }}</span>
          <span class="sh-name">{{ t.merchant ?? '—' }}
            <span v-if="t.note" class="tag tag--note sh-tag"><i class="pi pi-comment" /><span class="tag-text">{{ t.note }}</span></span>
            <span v-if="t.planName" class="tag tag--plan sh-tag"><i class="pi pi-flag" /><span class="tag-text">{{ t.planName }}</span></span>
          </span>
          <span class="sh-amount" :class="t.direction === 'CREDIT' ? 'amount-credit' : 'amount-debit'">
            {{ sign(t) }}{{ formatAmount(t.amountRub) }}
          </span>
        </label>
      </div>

      <div class="sh-total">
        <span>Заплатили {{ formatAmount(paid) }} − вернули {{ formatAmount(returned) }}</span>
        <span class="sh-share" :class="share < 0 ? 'amount-credit' : ''">
          ваша доля {{ share < 0 ? '+' : '' }}{{ formatAmount(Math.abs(share)) }} ₽
        </span>
      </div>

      <div class="sh-fields">
        <CategorySelect
          :model-value="category"
          :kinds="['EXPENSE']"
          :placeholder="suggestion.bill.category ? `${suggestion.bill.category} (как у счёта)` : 'Категория'"
          @select="(c: string) => { category = c }"
        />
        <InputText v-model="note" placeholder="Заметка: например, день рождения Димы" class="sh-note-input" />
      </div>
    </div>

    <template #footer>
      <Button label="Отмена" severity="secondary" outlined @click="visible = false" />
      <Button label="Создать сплит" :loading="saving" :disabled="members.length < 2" @click="create" />
    </template>
  </Dialog>
</template>

<style scoped>
.sh-center { display: flex; justify-content: center; padding: 24px 0; }
.sh-error { margin-bottom: 10px; }
.sh-body { display: flex; flex-direction: column; gap: 12px; }
.sh-hint { font-size: var(--fs-sm); color: var(--text-muted); }

.sh-list {
  max-height: 46vh;
  overflow-y: auto;
  border: 1px solid var(--border);
  border-radius: 6px;
}

.sh-section {
  padding: 6px 12px 4px;
  font-family: var(--font-ui);
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--text-muted);
  background: var(--bg);
  border-top: 1px solid var(--border);
}

.sh-row {
  display: grid;
  grid-template-columns: 20px 118px minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  padding: 6px 12px;
  font-size: 13px;
  cursor: pointer;
}
.sh-row:hover { background: var(--accent-light); }
.sh-row--bill { cursor: default; font-weight: 500; }
.sh-row--bill:hover { background: none; }

.sh-date { font-size: 12px; color: var(--text-muted); }
.sh-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-tag { margin-left: 6px; vertical-align: middle; }
.sh-amount { font-family: var(--font-ui); font-variant-numeric: tabular-nums; font-size: 12px; white-space: nowrap; }
.sh-empty { padding: 8px 12px; font-size: var(--fs-sm); color: var(--text-muted); }

.amount-credit { color: var(--credit); }
.amount-debit { color: var(--debit); }

.sh-total {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}
.sh-share { font-size: 15px; font-weight: 600; color: var(--text); }

.sh-fields { display: flex; flex-direction: column; gap: 8px; }
.sh-note-input { width: 100%; }
</style>
