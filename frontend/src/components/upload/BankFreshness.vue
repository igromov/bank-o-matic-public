<script setup lang="ts">
import { computed, onMounted, shallowRef } from 'vue'
import { fetchImportStatus, type BankSync } from '../../api/import'
import { bankLabel } from '../../utils/banks'
import { formatDate } from '../../utils/format'
import { STALE_DAYS, daysAgoLabel, daysSince, syncedAt } from '../../utils/freshness'

/**
 * Докуда загружен каждый банк: последняя операция и когда выгружали (по снимку остатков).
 * Перезагружается снаружи после записи — `reload()`.
 */
const status = shallowRef<BankSync[]>([])

async function reload() {
  try {
    status.value = await fetchImportStatus()
  } catch {
    // справка — без неё страница загрузки работает как прежде
  }
}

onMounted(reload)
defineExpose({ reload })

const rows = computed(() => status.value
  .map(s => {
    const at = syncedAt(s)
    const days = at ? daysSince(at) : null
    return {
      bankId: s.bankId,
      label: bankLabel(s.bankId),
      lastOperation: s.lastOperation,
      synced: days === null ? '—' : daysAgoLabel(days),
      byOperations: !s.balanceAt,
      stale: s.active && days !== null && days > STALE_DAYS,
      active: s.active,
    }
  })
  // открытые банки первыми, внутри — самые давние сверху: их и выгружать
  .sort((a, b) => Number(b.active) - Number(a.active) || Number(b.stale) - Number(a.stale) || a.label.localeCompare(b.label))
)
</script>

<template>
  <section v-if="rows.length" class="freshness card">
    <div class="fr-row fr-head">
      <span>Банк</span>
      <span>Операции по</span>
      <span>Выгружен</span>
    </div>
    <div v-for="r in rows" :key="r.bankId" class="fr-row" :class="{ inactive: !r.active }">
      <span class="fr-bank">{{ r.label }}</span>
      <span class="fr-num">{{ r.lastOperation ? formatDate(r.lastOperation) : '—' }}</span>
      <span :class="{ stale: r.stale }" :title="r.byOperations ? 'Остатков от банка нет — по последней операции' : undefined">
        <i v-if="r.stale" class="pi pi-exclamation-circle" />
        {{ r.active ? r.synced : 'счета закрыты' }}<template v-if="r.active && r.byOperations"> (по операциям)</template>
      </span>
    </div>
  </section>
</template>

<style scoped>
.freshness { display: flex; flex-direction: column; padding-block: var(--sp-2); max-width: 560px; }
.fr-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 120px 170px;
  gap: var(--sp-3);
  padding: 5px 0;
  font-size: var(--fs-sm);
  border-bottom: 1px dashed var(--border);
}
.fr-row:last-child { border-bottom: none; }
.fr-head { font-size: var(--fs-xs); font-weight: 600; color: var(--text-muted); border-bottom-style: solid; }
.fr-bank { font-weight: 500; }
.fr-num { font-variant-numeric: tabular-nums; }
.inactive { color: var(--text-muted); }
.stale { color: var(--warn); }
.stale .pi { font-size: 11px; }
</style>
