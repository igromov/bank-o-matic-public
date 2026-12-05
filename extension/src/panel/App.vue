<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import BatchSync from './BatchSync.vue'
import SyncJob from './SyncJob.vue'
import { BANKS, bankByUrl, type BankDef } from '../banks'
import { APP_API, APP_UI } from '../config'
import type { BankSync, LastSync, PanelMessage, SyncState } from '../types'

/** Банк на активной вкладке и её id — туда внедряется сборщик. */
const tab = ref<{ id: number; bank: BankDef } | null>(null)
const sync = ref<SyncState>({ batch: false, jobs: [] })
/** Докуда загружен каждый банк — по данным приложения. */
const synced = ref<Record<string, BankSync>>({})
/** Запасной вариант, если приложение не ответило: что записывало само расширение. */
const lastSync = ref<Record<string, LastSync>>({})
const from = ref('')
const to = ref('')

/** «Вся история»: раньше банк сам не отдаст — сборщик подрежет до своей глубины. */
const ALL_HISTORY = '2010-01-01'

function isoDate(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

/** С последней загруженной операции с запасом в 30 дней: банк мог провести операции позже. */
function sinceLastSync(bankId: string): string | null {
  const last = synced.value[bankId]?.lastOperation ?? lastSync.value[bankId]?.to
  if (!last) return null
  const d = new Date(last + 'T00:00:00')
  d.setDate(d.getDate() - 30)
  return isoDate(d)
}

function resetPeriod() {
  to.value = isoDate(new Date())
  from.value = (tab.value && sinceLastSync(tab.value.bank.id)) || ALL_HISTORY
}

async function refreshTab() {
  const [active] = await chrome.tabs.query({ active: true, lastFocusedWindow: true })
  const bank = bankByUrl(active?.url)
  const changed = bank?.id !== tab.value?.bank.id
  tab.value = bank && active?.id != null ? { id: active.id, bank } : null
  if (changed) resetPeriod()
}

async function refreshState() {
  const session = await chrome.storage.session.get('sync') as { sync?: SyncState }
  sync.value = session.sync ?? { batch: false, jobs: [] }
  const local = await chrome.storage.local.get('lastSync') as { lastSync?: Record<string, LastSync> }
  lastSync.value = local.lastSync ?? {}
}

async function refreshSynced() {
  try {
    const res = await fetch(APP_API + '/api/import/status')
    if (!res.ok) return
    const list = (await res.json()) as BankSync[]
    synced.value = Object.fromEntries(list.map((s) => [s.bankId, s]))
  } catch {
    // приложение не запущено — период посчитается по записям расширения
  }
}

function tabUpdated(_id: number, info: { url?: string; status?: string }) {
  if (info.url || info.status === 'complete') refreshTab()
}
function storageChanged(changes: Record<string, chrome.storage.StorageChange>, area: string) {
  if (area === 'session' && changes.sync) sync.value = changes.sync.newValue as SyncState ?? { batch: false, jobs: [] }
  if (area === 'local' && changes.lastSync) {
    lastSync.value = changes.lastSync.newValue as Record<string, LastSync> ?? {}
    void refreshSynced()
  }
}
onMounted(async () => {
  chrome.tabs.onActivated.addListener(refreshTab)
  chrome.tabs.onUpdated.addListener(tabUpdated)
  chrome.storage.onChanged.addListener(storageChanged)
  await Promise.all([refreshState(), refreshSynced()])
  await refreshTab()
  resetPeriod()
})
onUnmounted(() => {
  chrome.tabs.onActivated.removeListener(refreshTab)
  chrome.tabs.onUpdated.removeListener(tabUpdated)
  chrome.storage.onChanged.removeListener(storageChanged)
})

const writing = computed(() => sync.value.jobs.some((job) => job.phase === 'importing'))
const batchActive = computed(() => sync.value.batch && sync.value.jobs.some((job) => !['imported', 'skipped'].includes(job.phase)))
const manualDisabled = computed(() => batchActive.value
  || sync.value.jobs.some((job) => ['waiting-login', 'collecting', 'previewing', 'importing'].includes(job.phase)))
const batchBanks = computed(() => BANKS.map((b) => ({ ...b, detail: syncText(b.id),
  from: sinceLastSync(b.id) || ALL_HISTORY, to: isoDate(new Date()),
  known: !!synced.value[b.id] || !!lastSync.value[b.id] })))

function send(msg: PanelMessage) {
  chrome.runtime.sendMessage(msg)
}

function startSync() {
  if (!tab.value || manualDisabled.value || !from.value || !to.value || from.value > to.value) return
  send({ type: 'start', tabId: tab.value.id, bankId: tab.value.bank.id, period: { from: from.value, to: to.value } })
}

function daysAgo(iso: string): string {
  const days = Math.floor((Date.now() - new Date(iso).getTime()) / 86_400_000)
  return days <= 0 ? 'сегодня' : `${days} дн. назад`
}

function syncText(bankId: string): string {
  const s = synced.value[bankId]
  if (s?.balanceAt) return `остатки ${daysAgo(s.balanceAt)}, операции по ${s.lastOperation ?? '—'}`
  if (s?.lastOperation) return `операции загружены по ${s.lastOperation}`
  const last = lastSync.value[bankId]
  if (last) return `последняя выгрузка: по ${last.to} (${daysAgo(new Date(last.at).toISOString())})`
  return 'ещё не выгружался'
}

</script>

<template>
  <main>
    <header>
      <span class="logo">bank-o-matic</span>
      <a :href="APP_UI" target="_blank">открыть приложение ↗</a>
    </header>

    <BatchSync :banks="batchBanks" :active="batchActive" :finished="sync.batch && !batchActive"
      :busy="manualDisabled" :writing="writing" @command="send" />

    <section v-if="tab && !batchActive" class="card">
      <div class="bank">{{ tab.bank.label }}</div>
      <div class="muted">{{ syncText(tab.bank.id) }}</div>
      <div class="period">
        <input v-model="from" type="date" :disabled="manualDisabled" />
        <span>—</span>
        <input v-model="to" type="date" :disabled="manualDisabled" />
      </div>
      <div class="presets">
        <button v-if="sinceLastSync(tab.bank.id)" class="link" :disabled="manualDisabled" @click="from = sinceLastSync(tab.bank.id)!">
          с последней выгрузки
        </button>
        <button class="link" :disabled="manualDisabled" @click="from = ALL_HISTORY">вся история</button>
      </div>
      <button class="primary" :disabled="manualDisabled || !from || !to || from > to" @click="startSync">Выгрузить</button>
    </section>
    <section v-else-if="!batchActive" class="card muted">
      Откройте кабинет банка и войдите. Поддерживаются:
      <span v-for="(b, i) in BANKS" :key="b.id">{{ i ? ', ' : ' ' }}{{ b.label }} ({{ b.site }})</span>.
    </section>

    <SyncJob v-for="job in sync.jobs" :key="job.bankId" :job="job" :batch="sync.batch" :writing="writing" @command="send" />
  </main>
</template>

<style>
:root {
  --text: #1f2430;
  --muted: #6b7280;
  --line: #e3e5ea;
  --bg-soft: #f6f7f9;
  --accent: #3b5bdb;
  --ok: #1a7f37;
  --bad: #c62828;
  --warn: #92400e;
  --warn-bg: #fef3c7;
  color-scheme: light;
}
body {
  margin: 0;
  font: 13px/1.45 Inter, system-ui, sans-serif;
  color: var(--text);
  background: #fff;
  font-variant-numeric: tabular-nums;
}
main {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
header {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
}
.logo {
  font-weight: 600;
  font-size: 15px;
}
a {
  color: var(--accent);
  text-decoration: none;
}
.card {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.bank {
  font-weight: 600;
  font-size: 14px;
}
.muted {
  color: var(--muted);
}
.period {
  display: flex;
  align-items: center;
  gap: 6px;
}
.period input {
  flex: 1;
  min-width: 0;
  font: inherit;
  padding: 4px 6px;
  border: 1px solid var(--line);
  border-radius: 6px;
}
.presets {
  display: flex;
  gap: 12px;
}
button {
  font: inherit;
  cursor: pointer;
}
button:disabled {
  cursor: default;
  opacity: 0.5;
}
.primary {
  padding: 7px 12px;
  border: none;
  border-radius: 6px;
  background: var(--accent);
  color: #fff;
}
.link {
  padding: 0;
  border: none;
  background: none;
  color: var(--accent);
  text-align: left;
}
.head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
}
.phase {
  font-weight: 600;
}
.phase.imported {
  color: var(--ok);
}
.phase.error,
.error {
  color: var(--bad);
}
.counts {
  display: flex;
  gap: 16px;
}
.counts b {
  font-size: 18px;
}
.alert {
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--warn-bg);
  color: var(--warn);
}
.alert ul {
  margin: 4px 0 0;
  padding-left: 18px;
}
.balances {
  width: 100%;
  border-collapse: collapse;
}
.balances td {
  padding: 3px 0;
  border-bottom: 1px solid var(--line);
  vertical-align: top;
}
.balances .num {
  text-align: right;
  white-space: nowrap;
  padding-left: 8px;
}
.balances .bad {
  color: var(--bad);
}
.warnings {
  margin: 0;
  padding-left: 18px;
  color: var(--warn);
}
details pre {
  margin: 6px 0 0;
  max-height: 220px;
  overflow: auto;
  padding: 8px;
  background: var(--bg-soft);
  border-radius: 6px;
  font: 12px/1.4 ui-monospace, Consolas, monospace;
  white-space: pre-wrap;
}
summary {
  cursor: pointer;
  color: var(--muted);
}
</style>
