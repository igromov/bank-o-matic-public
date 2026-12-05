<script setup lang="ts">
import { computed } from 'vue'
import type { OwnBankFlow, SummaryResponse } from '../../api/stats'
import { formatAmountShort } from '../../utils/format'

/**
 * «Куда делись деньги» за окно карты — одной строкой-уравнением:
 * доходы + со своих счетов − траты − на свои счета = изменение остатков.
 *
 * «Свои счета» — банки, чьи счета ещё не загружены (Райффайзен, куда раньше приходила
 * зарплата; Яндекс до его подключения). Деньги оттуда — не доход, туда — не трата, но и не
 * пропажа: без этих слагаемых уравнение не сходилось бы.
 */
const props = defineProps<{
  summary: SummaryResponse
  /** Помельче — для страниц, где главное не сводка (карта трат). */
  compact?: boolean
}>()

function money(n: number): string {
  return `${formatAmountShort(n)} ₽`
}

function banksTitle(banks: OwnBankFlow[], pick: (b: OwnBankFlow) => number): string {
  return banks
    .filter(b => pick(b) > 0)
    .map(b => `${b.label}: ${money(pick(b))}`)
    .join('\n')
}

const inflowTitle = computed(() =>
  `Переводы себе из банков, которые ещё не загружены:\n${banksTitle(props.summary.ownBanks, b => b.inflow)}`
)
const outflowTitle = computed(() =>
  `Переводы себе в банки, которые ещё не загружены:\n${banksTitle(props.summary.ownBanks, b => b.outflow)}`
)

const balanceSign = computed(() => (props.summary.balanceChange >= 0 ? '+' : '−'))
</script>

<template>
  <div class="flow-summary" :class="{ compact }">
    <div class="term">
      <span class="term-label">Доходы</span>
      <span class="term-value credit">{{ money(summary.income) }}</span>
    </div>
    <template v-if="summary.ownInflow > 0">
      <span class="op">+</span>
      <div class="term term-own" :title="inflowTitle">
        <span class="term-label">Со своих счетов <i class="pi pi-info-circle" /></span>
        <span class="term-value">{{ money(summary.ownInflow) }}</span>
      </div>
    </template>
    <span class="op">−</span>
    <div class="term">
      <span class="term-label">Траты</span>
      <span class="term-value">{{ money(summary.expense) }}</span>
    </div>
    <template v-if="summary.ownOutflow > 0">
      <span class="op">−</span>
      <div class="term term-own" :title="outflowTitle">
        <span class="term-label">На свои счета <i class="pi pi-info-circle" /></span>
        <span class="term-value">{{ money(summary.ownOutflow) }}</span>
      </div>
    </template>
    <span class="op">=</span>
    <div class="term" title="Насколько изменились деньги на загруженных счетах, включая вклады">
      <span class="term-label">Остатки</span>
      <span class="term-value" :class="summary.balanceChange >= 0 ? 'credit' : 'debit'">
        {{ balanceSign }}{{ money(summary.balanceChange) }}
      </span>
    </div>
    <div
      v-if="summary.toDeposits !== 0"
      class="term term-aside"
      title="Чистое движение с карт на вклады и накопительные за период: плюс — отложено, минус — снято или закрыто. Это внутри остатков, не трата"
    >
      <span class="term-label">в т.ч. на вклады и накопительные</span>
      <span class="term-value">{{ summary.toDeposits > 0 ? '+' : '−' }}{{ money(summary.toDeposits) }}</span>
    </div>
  </div>
</template>

<style scoped>
.flow-summary {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: var(--sp-2) var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
  background: var(--bg-surface);
  border: 1px solid var(--border);
  border-radius: var(--radius);
}

.term { display: flex; flex-direction: column; gap: 2px; }

.term-label {
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-muted);
  white-space: nowrap;
}
.term-label .pi { font-size: 10px; }

.term-value {
  font-size: var(--fs-2xl);
  font-weight: 600;
  letter-spacing: -0.01em;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.term-value.credit { color: var(--credit); }
.term-value.debit { color: var(--debit); }

.term-own { cursor: help; }
.term-own .term-value { color: var(--text-muted); font-weight: 500; }

.op {
  font-size: var(--fs-xl);
  line-height: 1.3;
  color: color-mix(in srgb, var(--text-muted) 70%, transparent);
}

.term-aside {
  margin-left: auto;
  padding-left: var(--sp-4);
  border-left: 1px solid var(--border);
}
.term-aside .term-value { color: var(--accent); font-size: var(--fs-lg); font-weight: 500; }

/* Компактно: та же строка-уравнение, числа на ступень мельче. */
.compact { padding: var(--sp-3) var(--sp-4); }
.compact .term-value { font-size: var(--fs-lg); }
.compact .op { font-size: var(--fs-base); }
.compact .term-aside .term-value { font-size: var(--fs-base); }
</style>
