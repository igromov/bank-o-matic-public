<script setup lang="ts">
import { computed } from 'vue'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import ProgressSpinner from 'primevue/progressspinner'
import type { GroupDetail } from '../../api/groups'
import { formatAmount } from '../../utils/format'
import TransactionTable from './TransactionTable.vue'

const props = defineProps<{
  detail: GroupDetail | null
  loading: boolean
  /** false — только просмотр, без кнопки разгруппировки (drill-down карт). */
  canUngroup?: boolean
}>()

const emit = defineEmits<{
  ungroup: [groupId: number]
}>()

const visible = defineModel<boolean>('visible', { required: true })

const net = computed(() => {
  const members = props.detail?.members ?? []
  return members.reduce((s, t) => t.direction === 'CREDIT' ? s + t.amountRub : s - t.amountRub, 0)
})

const header = computed(() => {
  const g = props.detail?.group
  return g ? `Сплит${g.note ? ' · ' + g.note : ''}` : 'Сплит'
})
</script>

<template>
  <Dialog
    v-model:visible="visible"
    modal
    :header="header"
    :style="{ width: '980px', maxWidth: '95vw' }"
    dismissable-mask
  >
    <div v-if="loading || !detail" class="group-popup-loading">
      <ProgressSpinner style="width: 36px; height: 36px" />
    </div>
    <div v-else class="group-popup">
      <div class="group-popup-meta">
        <span
          class="meta-net"
          :class="net < -0.005 ? 'amount-debit' : net > 0.005 ? 'amount-credit' : 'amount-zero'"
        >
          {{ net < -0.005 ? '−' : net > 0.005 ? '+' : '±' }}{{ formatAmount(net) }} ₽
        </span>
        <span v-if="detail.group.category" class="meta-category">{{ detail.group.category }}</span>
        <span class="meta-count">{{ detail.members.length }} операц.</span>
      </div>

      <div class="group-popup-table">
        <TransactionTable :rows="detail.members" />
      </div>
    </div>

    <template #footer>
      <Button
        v-if="detail && canUngroup"
        icon="pi pi-link-slash"
        label="Разгруппировать"
        severity="secondary"
        @click="emit('ungroup', detail.group.id)"
      />
      <Button label="Закрыть" severity="secondary" outlined @click="visible = false" />
    </template>
  </Dialog>
</template>

<style scoped>
.group-popup {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.group-popup-loading {
  display: flex;
  justify-content: center;
  padding: 40px 0;
}

.group-popup-meta {
  display: flex;
  align-items: center;
  gap: 16px;
}

.meta-net {
  font-size: 18px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.meta-category {
  font-size: 13px;
  color: var(--text);
}

.meta-count {
  font-size: 12px;
  color: var(--text-muted);
}


.group-popup-table {
  height: 360px;
  border: 1px solid var(--border);
  border-radius: 6px;
  overflow: hidden;
}
</style>
