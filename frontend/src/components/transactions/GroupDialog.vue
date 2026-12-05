<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import type { Transaction } from '../../api/transactions'
import { formatAmount } from '../../utils/format'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import Button from 'primevue/button'
import CategorySelect from '../CategorySelect.vue'

/**
 * Сплит: общий счёт и возвраты от друзей складываются в одну трату с нетто-суммой.
 * Переводы себе сюда не относятся — они перемещения и группировки не требуют.
 */
const props = defineProps<{
  transactions: Transaction[]
  loading: boolean
}>()

const emit = defineEmits<{
  confirm: [note: string, category: string | null]
}>()

const visible = defineModel<boolean>('visible', { required: true })

const note = shallowRef('')
const category = shallowRef<string | null>(null)

const net = computed(() =>
  props.transactions.reduce((s, t) => t.direction === 'CREDIT' ? s + t.amountRub : s - t.amountRub, 0)
)

/** Самая крупная трата — её категория станет категорией сплита, если не выбрать другую. */
const main = computed(() =>
  [...props.transactions].filter(t => t.direction === 'DEBIT').sort((a, b) => b.amountRub - a.amountRub)[0]
)

watch(visible, (isVisible) => {
  if (!isVisible) return
  category.value = null
  note.value = ''
})

function confirm() {
  emit('confirm', note.value, category.value)
}
</script>

<template>
  <Dialog
    v-model:visible="visible"
    header="Сплит"
    :style="{ width: '440px' }"
    modal
  >
    <div class="group-dialog-body">
      <p class="group-dialog-hint">
        Общий счёт и то, что вернули друзья, — одной тратой на разницу.
      </p>
      <div class="group-dialog-field">
        <label>Категория</label>
        <CategorySelect
          :model-value="category"
          :kinds="['EXPENSE']"
          :placeholder="main?.category ? `${main.category} (как у ${main.merchant ?? 'главной траты'})` : 'Категория'"
          @select="(c: string) => { category = c }"
        />
      </div>
      <div class="group-dialog-field">
        <label>Заметка (необязательно)</label>
        <InputText
          v-model="note"
          placeholder="Например: квиз с друзьями"
          style="width: 100%"
        />
      </div>
      <div class="group-dialog-txns">
        <div
          v-for="t in transactions"
          :key="t.id"
          class="group-dialog-txn"
        >
          <span class="group-dialog-txn-label">{{ t.merchant || t.description || '—' }}</span>
          <span :class="t.direction === 'CREDIT' ? 'amount-credit' : 'amount-debit'" class="group-dialog-txn-amount">
            {{ t.direction === 'CREDIT' ? '+' : '−' }}{{ formatAmount(t.amountRub) }}
          </span>
        </div>
        <div class="group-dialog-net">
          <span class="preview-label">Итого</span>
          <span
            class="group-dialog-net-amount"
            :class="net < -0.005 ? 'amount-debit' : net > 0.005 ? 'amount-credit' : 'amount-zero'"
          >
            {{ net < -0.005 ? '−' : net > 0.005 ? '+' : '±' }}{{ formatAmount(net) }}
          </span>
        </div>
      </div>
    </div>
    <template #footer>
      <Button label="Отмена" severity="secondary" outlined @click="visible = false" />
      <Button label="Создать сплит" :loading="loading" @click="confirm" />
    </template>
  </Dialog>
</template>

<style scoped>
.group-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 8px 0;
}

.group-dialog-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.group-dialog-field label {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-muted);
}

.preview-label { color: var(--text-muted); }

.group-dialog-hint { margin: 0; font-size: var(--fs-sm); color: var(--text-muted); }

.group-dialog-txns {
  border: 1px solid var(--border);
  border-radius: 6px;
  overflow: hidden;
}

.group-dialog-txn {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 7px 12px;
  font-size: 13px;
  border-bottom: 1px solid var(--border);
}

.group-dialog-txn-label {
  color: var(--text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 260px;
}

.group-dialog-txn-amount {
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
  margin-left: 12px;
}

.group-dialog-net {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 7px 12px;
  background: var(--bg);
  font-size: 13px;
}

.group-dialog-net-amount {
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
</style>
