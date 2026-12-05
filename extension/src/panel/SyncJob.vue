<script setup lang="ts">
import { computed } from 'vue'
import { partKey } from '../syncBatch'
import type { BalancePreview, Job, PanelMessage } from '../types'

const props = defineProps<{ job: Job; batch: boolean; writing: boolean }>()
const emit = defineEmits<{ command: [message: PanelMessage] }>()

function command(type: 'resume-login' | 'open-tab' | 'skip-bank' | 'import' | 'retry') {
  emit('command', { type, runId: props.job.runId })
}

const busy = computed(() => ['collecting', 'previewing', 'importing'].includes(props.job.phase))
const canOpen = computed(() => ['waiting-login', 'collecting'].includes(props.job.phase) || props.job.failedStep === 'collect')
const PHASES: Record<Job['phase'], string> = {
  'waiting-login': 'Ожидаю кабинет банка…',
  collecting: 'Собираю операции на странице банка…',
  previewing: 'Предпросмотр в приложении…',
  preview: 'Предпросмотр готов',
  importing: 'Записываю…',
  imported: 'Записано',
  skipped: 'Пропущен',
  error: 'Ошибка',
}

const preview = computed(() => (props.job.phase === 'preview' || props.job.phase === 'importing' ? props.job.preview : undefined))
const changes = computed(() => (preview.value ? preview.value.newCount + preview.value.changedCount : 0))
/** Записывать есть что, даже без новых операций: остатки и закрытые счета. */
const canImport = computed(() => !!preview.value && (changes.value > 0 || preview.value.balances.length > 0 || preview.value.closingAccounts.length > 0 || preview.value.terms.length > 0))
const importLabel = computed(() => (changes.value > 0 ? 'Записать' : 'Записать остатки'))
const mismatches = computed(() => preview.value?.balances.filter((b) => b.mismatch != null) ?? [])

/** Собранные файлы как есть — для разработки адаптера и на случай ручной загрузки. */
async function saveParts() {
  const current = props.job
  for (let i = 0; i < current.parts.length; i++) {
    const key = partKey(current.runId, i)
    const raw = ((await chrome.storage.local.get(key)) as Record<string, string | undefined>)[key]
    if (!raw) continue
    const suffix = current.parts.length > 1 ? current.parts[i].label : `${current.period.from}_${current.period.to}`
    const a = document.createElement('a')
    a.href = URL.createObjectURL(new Blob([raw], { type: 'application/json' }))
    a.download = `${current.bankId}_${suffix}.json`
    a.click()
    setTimeout(() => URL.revokeObjectURL(a.href), 60_000)
  }
}

const money = (v: number, currency: string) =>
  v.toLocaleString('ru-RU', { minimumFractionDigits: 0, maximumFractionDigits: 2 }) + ' ' + (currency === 'RUB' ? '₽' : currency)

const TYPES: Record<string, string> = { CURRENT: '', CREDIT: 'кредитка', DEPOSIT: 'вклад', SAVING: 'накопительный', JOINT: 'совместный' }
const balanceNote = (b: BalancePreview) => TYPES[b.type] ?? ''

const skippedText = (skipped: Record<string, number>) =>
  Object.entries(skipped).map(([reason, n]) => `${reason}: ${n}`).join(', ')
</script>

<template>
  <section class="card">
    <div class="head">
      <span :class="['phase', job.phase]">{{ job.bankLabel }} · {{ PHASES[job.phase] }}</span>
      <button v-if="!batch && job.phase !== 'importing'" class="link" @click="emit('command', { type: 'reset' })">убрать</button>
    </div>
    <button v-if="canOpen" class="link" @click="command('open-tab')">Открыть вкладку банка</button>
    <div v-if="job.progress" class="muted">{{ job.progress }}</div>
    <button v-if="job.phase === 'waiting-login'" class="primary" @click="command('resume-login')">Я вошёл — продолжить сейчас</button>
    <button v-if="job.phase === 'error' && job.failedStep === 'collect'" class="primary" @click="command('resume-login')">Повторить сбор</button>

    <template v-if="preview">
      <div class="counts">
        <div><b>{{ preview.newCount }}</b> новых</div>
        <div><b>{{ preview.changedCount }}</b> изменится</div>
        <div><b>{{ preview.sameCount }}</b> без изменений</div>
      </div>
      <div v-if="preview.dateFrom" class="muted">операции {{ preview.dateFrom }} — {{ preview.dateTo }}</div>

      <div v-if="preview.closingAccounts.length" class="alert">
        Будут помечены закрытыми — их нет в списке счетов банка:
        <ul>
          <li v-for="name in preview.closingAccounts" :key="name">{{ name }}</li>
        </ul>
      </div>
      <div v-if="preview.newAccounts.length" class="block">Новые счета: {{ preview.newAccounts.join(', ') }}</div>

      <table v-if="preview.balances.length" class="balances">
        <tbody>
          <tr v-for="b in preview.balances" :key="b.account">
            <td>
              {{ b.account }}
              <span v-if="balanceNote(b)" class="muted">· {{ balanceNote(b) }}</span>
            </td>
            <td class="num" :class="{ bad: b.balance < 0 }">{{ money(b.balance, b.currency) }}</td>
          </tr>
        </tbody>
      </table>
      <div v-if="preview.terms.length" class="block">
        Условия вкладов:
        <ul>
          <li v-for="t in preview.terms" :key="t.account">{{ t.account }}: {{ t.changes.join(', ') }}</li>
        </ul>
      </div>
      <ul v-if="mismatches.length" class="warnings">
        <li v-for="b in mismatches" :key="b.account">
          {{ b.account }}: остаток не сходится с операциями на {{ money(b.mismatch!, b.currency) }} — пропущены
          операции или ещё не проведены
        </li>
      </ul>

      <div v-if="Object.keys(preview.skipped).length" class="block muted">Пропущено: {{ skippedText(preview.skipped) }}</div>
      <ul v-if="preview.warnings.length" class="warnings">
        <li v-for="w in preview.warnings" :key="w">{{ w }}</li>
      </ul>
      <button v-if="job.phase === 'preview'" class="primary" :disabled="!canImport || writing" @click="command('import')">
        {{ importLabel }}
      </button>
    </template>

    <template v-if="job.result">
      <div class="counts">
        <div><b>{{ job.result.inserted }}</b> добавлено</div>
        <div><b>{{ job.result.updated }}</b> обновлено</div>
        <div><b>{{ job.result.unchanged }}</b> без изменений</div>
      </div>
      <div v-if="job.result.balances" class="muted">остатков записано: {{ job.result.balances }}</div>
      <div v-if="job.result.closedAccounts.length" class="block">Закрыты: {{ job.result.closedAccounts.join(', ') }}</div>
      <ul v-if="job.result.warnings.length" class="warnings">
        <li v-for="w in job.result.warnings" :key="w">{{ w }}</li>
      </ul>
    </template>

    <div v-if="job.error" class="error">{{ job.error }}</div>
    <button
      v-if="job.phase === 'error' && (job.failedStep === 'preview' || job.failedStep === 'import')"
      class="primary"
      :disabled="writing && job.failedStep === 'import'"
      @click="command('retry')"
    >
      {{ job.failedStep === 'import' ? 'Повторить запись' : 'Повторить предпросмотр' }}
    </button>

    <div v-if="writing && job.phase === 'preview' && canImport" class="muted">Дождитесь записи другого банка.</div>
    <button v-if="batch && !['importing', 'imported', 'skipped'].includes(job.phase)" class="link" @click="command('skip-bank')">Пропустить банк</button>

    <details v-if="job.phase !== 'skipped'" :open="busy || job.phase === 'error'">
      <summary>журнал</summary>
      <pre>{{ job.log.join('\n') }}</pre>
    </details>
    <button v-if="job.parts.length && !busy" class="link" @click="saveParts">
      сохранить собранный JSON{{ job.parts.length > 1 ? ` (${job.parts.length} файла по годам)` : '' }}
    </button>
  </section>
</template>
