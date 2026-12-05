<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, shallowRef, useTemplateRef } from 'vue'
import { RouterLink } from 'vue-router'
import DataTable from 'primevue/datatable'
import Column from 'primevue/column'
import Button from 'primevue/button'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import SelectButton from 'primevue/selectbutton'
import type { ImportPreview, ImportResult, PreviewOperation, PreviewStatus } from '../api/import'
import { importFile, previewImport } from '../api/import'
import { KIND_LABELS } from '../api/categories'
import { formatDate, formatDateTime, formatAmount, pluralizeRu } from '../utils/format'
import { errorMessage } from '../utils/errors'
import StatementSources from '../components/upload/StatementSources.vue'
import BankFreshness from '../components/upload/BankFreshness.vue'

/**
 * Загрузка JSON банка: файл → превью (банк определён по содержимому, у каждой операции уже
 * видна категория) → импорт. Повторная загрузка того же периода безопасна: новые добавятся,
 * изменённые банком обновятся, правки вручную останутся.
 */
const file = shallowRef<File | null>(null)
const preview = shallowRef<ImportPreview | null>(null)
const result = shallowRef<ImportResult | null>(null)
const loading = shallowRef(false)
const importing = shallowRef(false)
const error = shallowRef<string | null>(null)
const dragging = shallowRef(false)
const fileInput = useTemplateRef<HTMLInputElement>('fileInput')
const freshness = useTemplateRef<{ reload: () => Promise<void> }>('freshness')

type StatusFilter = 'CHANGES' | 'ALL'
const statusFilter = shallowRef<StatusFilter>('CHANGES')
const statusOptions = [
  { label: 'Новые и изменённые', value: 'CHANGES' },
  { label: 'Все', value: 'ALL' }
]

const rows = computed<PreviewOperation[]>(() => {
  const ops = preview.value?.operations ?? []
  return statusFilter.value === 'ALL' ? ops : ops.filter(o => o.status !== 'SAME')
})

const uncategorized = computed(() =>
  (preview.value?.operations ?? []).filter(o => o.status !== 'SAME' && o.kind !== 'TRANSFER' && !o.category).length
)

/** Записывать есть что и без новых операций: остатки и закрытые счета из выгрузки расширением. */
const hasChanges = computed(() =>
  !!preview.value &&
  (preview.value.newCount + preview.value.changedCount > 0 ||
    preview.value.balances.length > 0 ||
    preview.value.terms.length > 0 ||
    preview.value.closingAccounts.length > 0)
)

function formatBalance(amount: number, currency: string): string {
  return `${amount < 0 ? '−' : ''}${formatAmount(amount)} ${currency === 'RUB' ? '₽' : currency}`
}

async function load(next: File) {
  file.value = next
  preview.value = null
  result.value = null
  error.value = null
  loading.value = true
  try {
    preview.value = await previewImport(next)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loading.value = false
  }
}

async function doImport() {
  if (!file.value) return
  importing.value = true
  error.value = null
  try {
    result.value = await importFile(file.value)
    void freshness.value?.reload()
    preview.value = null
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    importing.value = false
  }
}

function onDrop(e: DragEvent) {
  dragging.value = false
  const next = e.dataTransfer?.files[0]
  if (next) load(next)
}

/**
 * JSON из буфера — вместо «сохранить ответ и перетащить файл»: открыл ссылку банка, Ctrl+A,
 * Ctrl+C, вернулся сюда, Ctrl+V. Вставка в поля ввода остаётся им.
 */
function onPaste(e: ClipboardEvent) {
  const target = e.target as HTMLElement | null
  if (target?.closest('input, textarea, [contenteditable]')) return
  const text = e.clipboardData?.getData('text')?.trim()
  if (!text?.startsWith('{')) return
  e.preventDefault()
  load(new File([text], 'из буфера.json', { type: 'application/json' }))
}

onMounted(() => document.addEventListener('paste', onPaste))
onBeforeUnmount(() => document.removeEventListener('paste', onPaste))

function onFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const next = input.files?.[0]
  if (next) load(next)
  input.value = ''
}

const STATUS_LABELS: Record<PreviewStatus, string> = { NEW: 'новая', CHANGED: 'изменится', SAME: 'без изменений' }

function plural(n: number, forms: [string, string, string]) {
  return `${n} ${pluralizeRu(n, forms)}`
}
</script>

<template>
  <div class="upload-view page-enter">
    <header class="page-head upload-head">
      <h1 class="page-title">Загрузка выписки</h1>
      <span class="page-sub">банк определится сам, повторная загрузка того же периода ничего не задвоит</span>
    </header>

    <!-- Что уже загружено: какой банк пора выгрузить заново. -->
    <BankFreshness ref="freshness" />

    <!-- Сначала — где взять файл, потом — куда его бросить: так идёт сам сценарий. -->
    <StatementSources />

    <div
      class="drop-zone"
      :class="{ 'drop-zone--dragging': dragging, 'drop-zone--compact': loading || preview || result }"
      @dragover.prevent="dragging = true"
      @dragleave="dragging = false"
      @drop.prevent="onDrop"
      @click="fileInput?.click()"
    >
      <i class="pi pi-upload drop-zone-icon" />
      <span class="drop-zone-hint">
        <template v-if="file && (loading || preview)">
          <b>{{ file.name }}</b> · выбрать другой файл или вставить JSON (Ctrl+V)
        </template>
        <template v-else>
          <b>2. Перетащите JSON или PDF Райффайзена сюда</b>, нажмите, чтобы выбрать файл, или вставьте JSON из буфера (Ctrl+V)
        </template>
      </span>
      <input ref="fileInput" type="file" accept=".json,.pdf,application/json,application/pdf" style="display: none" @change="onFileChange" />
    </div>

    <div v-if="error" class="message-area">
      <Message severity="error" :closable="false">{{ error }}</Message>
    </div>

    <div v-if="result" class="message-area">
      <Message severity="success" :closable="false">
        {{ result.bankLabel }}, {{ formatDate(result.dateFrom) }} — {{ formatDate(result.dateTo) }}:
        добавлено {{ result.inserted }}, обновлено {{ result.updated }}, без изменений {{ result.unchanged }}.
        <RouterLink to="/transactions" class="result-link">Открыть операции →</RouterLink>
      </Message>
      <Message v-for="w in result.warnings" :key="w" severity="warn" :closable="false">{{ w }}</Message>
    </div>

    <div v-if="loading" class="center-state">
      <ProgressSpinner />
      <span class="loading-hint">Разбираем файл…</span>
    </div>

    <template v-else-if="preview">
      <div class="summary-bar">
        <div class="summary-stats">
          <span class="stat">
            <span class="stat-label">Банк</span>
            <span class="stat-value">{{ preview.bankLabel }}</span>
          </span>
          <span class="stat">
            <span class="stat-label">Период</span>
            <span class="stat-value">{{ formatDate(preview.dateFrom) }} — {{ formatDate(preview.dateTo) }}</span>
          </span>
          <span class="stat">
            <span class="stat-label">Новых</span>
            <span class="stat-value stat-new">{{ preview.newCount }}</span>
          </span>
          <span class="stat">
            <span class="stat-label">Изменится</span>
            <span class="stat-value">{{ preview.changedCount }}</span>
          </span>
          <span class="stat">
            <span class="stat-label">Без изменений</span>
            <span class="stat-value stat-muted">{{ preview.sameCount }}</span>
          </span>
          <span v-if="uncategorized > 0" class="stat">
            <span class="stat-label">Без категории</span>
            <span class="stat-value stat-warn">{{ uncategorized }}</span>
          </span>
        </div>
        <Button
          label="Импортировать"
          icon="pi pi-check"
          :disabled="!hasChanges || importing"
          :loading="importing"
          @click="doImport"
        />
      </div>

      <div
        v-if="preview.newAccounts.length || preview.closingAccounts.length || preview.balances.length || preview.terms.length || Object.keys(preview.skipped).length || preview.warnings.length"
        class="notes"
      >
        <span v-if="preview.newAccounts.length">
          Новые счета: {{ preview.newAccounts.join(', ') }}.
        </span>
        <span v-if="preview.closingAccounts.length" class="note-warn">
          Будут помечены закрытыми (их нет в списке счетов банка): {{ preview.closingAccounts.join(', ') }}.
        </span>
        <span v-if="preview.balances.length">
          Остатки: {{ preview.balances.map(b => `${b.account} — ${formatBalance(b.balance, b.currency)}`).join('; ') }}.
        </span>
        <span v-for="t in preview.terms" :key="'t' + t.account">
          {{ t.account }}: {{ t.changes.join(', ') }}.
        </span>
        <span v-for="b in preview.balances.filter(b => b.mismatch != null)" :key="'m' + b.account" class="note-warn">
          {{ b.account }}: остаток не сходится с операциями на {{ formatBalance(b.mismatch!, b.currency) }}.
        </span>
        <span v-for="(count, reason) in preview.skipped" :key="reason">
          Пропущено {{ plural(count, ['операция', 'операции', 'операций']) }}: {{ reason }}.
        </span>
        <span v-for="w in preview.warnings" :key="w" class="note-warn">{{ w }}.</span>
      </div>

      <div class="table-toolbar">
        <SelectButton v-model="statusFilter" :options="statusOptions" option-label="label" option-value="value" :allow-empty="false" size="small" />
      </div>

      <div class="table-wrapper">
        <DataTable
          :value="rows"
          data-key="externalId"
          scrollable
          scroll-height="flex"
          :virtual-scroller-options="{ itemSize: 44 }"
          size="small"
          class="preview-table"
          :row-class="(r: PreviewOperation) => r.kind === 'TRANSFER' ? 'row-transfer' : undefined"
        >
          <Column field="dateTime" header="Дата" style="width: 150px">
            <template #body="{ data }">{{ formatDateTime(data.dateTime) }}</template>
          </Column>
          <Column field="merchant" header="Получатель" style="min-width: 220px">
            <template #body="{ data }">
              <span class="text-ellipsis" :title="data.description ?? ''">{{ data.merchant || data.description || '—' }}</span>
            </template>
          </Column>
          <Column field="category" header="Категория" style="width: 220px">
            <template #body="{ data }">
              <span v-if="data.category" class="cat">{{ data.category }}</span>
              <span v-else class="cat-missing">без категории</span>
              <span class="kind">{{ KIND_LABELS[data.kind as keyof typeof KIND_LABELS].toLowerCase() }}</span>
            </template>
          </Column>
          <Column field="amountRub" header="Сумма" style="width: 140px" body-style="text-align: right">
            <template #body="{ data }">
              <span :class="data.kind === 'TRANSFER' ? 'amount-zero' : data.direction === 'CREDIT' ? 'amount-credit' : 'amount-debit'">
                {{ data.direction === 'CREDIT' ? '+' : '−' }}{{ formatAmount(data.amount) }}
                <template v-if="data.currency !== 'RUB'"> {{ data.currency }}</template>
              </span>
            </template>
          </Column>
          <Column field="status" header="" style="width: 180px">
            <template #body="{ data }">
              <span class="status" :class="`status-${data.status.toLowerCase()}`">{{ STATUS_LABELS[data.status as PreviewStatus] }}</span>
              <div v-if="data.changes?.length" class="status-changes">{{ data.changes.join(', ') }}</div>
            </template>
          </Column>
        </DataTable>
      </div>
    </template>

  </div>
</template>

<style scoped>
.upload-view {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  max-width: 1280px;
  width: 100%;
  margin: 0 auto;
  background: var(--bg-surface);
  border-inline: 1px solid var(--border);
}

.upload-head { padding: var(--sp-5) var(--sp-5) var(--sp-1); flex-shrink: 0; }

.drop-zone {
  flex-shrink: 0;
  margin: var(--sp-2) var(--sp-5) var(--sp-4);
  height: 120px;
  border: 2px dashed var(--border);
  border-radius: var(--radius);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--sp-2);
  padding: 0 16px;
  cursor: pointer;
  transition: border-color 180ms ease, background 180ms ease, height 180ms ease;
  user-select: none;
}
.drop-zone:hover { border-color: var(--text-muted); background: color-mix(in srgb, var(--accent) 4%, transparent); }
.drop-zone--dragging { border-color: var(--accent); background: var(--accent-light); }
.drop-zone-icon { font-size: 22px; color: var(--text-muted); }
.drop-zone-hint { font-size: var(--fs-base); color: var(--text-muted); }
.drop-zone-hint b { color: var(--text); font-weight: 600; }

/* Файл выбран — зона уступает место превью. */
.drop-zone--compact { height: 52px; flex-direction: row; justify-content: flex-start; margin-bottom: var(--sp-2); }
.drop-zone--compact .drop-zone-icon { font-size: 15px; }
.drop-zone--compact .drop-zone-hint { font-size: var(--fs-sm); }

.message-area {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 16px 0;
  flex-shrink: 0;
}
.result-link { margin-left: 6px; font-weight: 600; color: inherit; }

.summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 10px 16px;
  border-bottom: 1px solid var(--border);
  flex-shrink: 0;
}
.summary-stats { display: flex; flex-wrap: wrap; gap: 6px 22px; }
.stat { display: flex; flex-direction: column; gap: 1px; }
.stat-label {
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-muted);
}
.stat-value { font-size: var(--fs-lg); font-weight: 600; font-variant-numeric: tabular-nums; }
.stat-new { color: var(--credit); }
.stat-muted { color: var(--text-muted); }
.stat-warn { color: var(--accent); }

.notes {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  padding: 8px 16px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
  border-bottom: 1px solid var(--border);
  flex-shrink: 0;
}
.note-warn { color: var(--accent); }

.table-toolbar { padding: 8px 16px; flex-shrink: 0; }

.table-wrapper { flex: 1; min-height: 0; display: flex; flex-direction: column; }

.cat { font-size: var(--fs-sm); }
.cat-missing { font-size: var(--fs-sm); color: var(--accent); }
.kind { margin-left: 6px; font-size: var(--fs-xs); color: var(--text-muted); }

:deep(tr.row-transfer) td { color: var(--text-muted); }

.status { font-size: var(--fs-xs); color: var(--text-muted); }
.status-changes { margin-top: 2px; font-size: var(--fs-xs); color: var(--text-muted); line-height: 1.4; }
.status-new { color: var(--credit); font-weight: 600; }
.status-changed { color: var(--accent); font-weight: 600; }

.center-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
}
.loading-hint { font-size: var(--fs-sm); color: var(--text-muted); }
</style>
