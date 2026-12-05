import { bankById, bankByUrl } from './banks'
import { APP_API } from './config'
import type { CollectorMessage, ImportPreview, ImportResult, Job, LastSync, PanelMessage, Period, SyncState } from './types'
import { needsLogin, partKey } from './syncBatch'

const LOG_LIMIT = 200
const LOGIN_ALARM = 'sync-login'
const finished = (job: Job) => job.phase === 'imported' || job.phase === 'skipped'
const errorText = (error: unknown) => error instanceof Error ? error.message : String(error)

async function setupPanel() {
  await chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: true })
}
chrome.runtime.onInstalled.addListener(setupPanel)
chrome.runtime.onStartup.addListener(setupPanel)

// Сериализуем изменения в хранилище. Сборщики и предпросмотры работают независимо.
let queue: Promise<unknown> = Promise.resolve()

function enqueue<T>(task: () => Promise<T>): Promise<T> {
  const next = queue.then(task)
  queue = next.catch((error) => console.error('bank-o-matic:', error))
  return next
}

async function readState(): Promise<SyncState> {
  const { sync } = await chrome.storage.session.get('sync') as { sync?: SyncState }
  return sync ?? { batch: false, jobs: [] }
}

async function saveJob(job: Job) {
  const sync = await readState()
  sync.jobs = sync.jobs.map((current) => current.bankId === job.bankId ? job : current)
  await chrome.storage.session.set({ sync })
}

const withLog = (job: Job, text: string): string[] => [...job.log, text].slice(-LOG_LIMIT)

async function fail(job: Job, error: string, failedStep: NonNullable<Job['failedStep']>) {
  await saveJob({ ...job, phase: 'error', error, failedStep, progress: undefined, log: withLog(job, 'Ошибка: ' + error) })
}

async function purgeParts() {
  const keys = chrome.storage.local.getKeys
    ? await chrome.storage.local.getKeys()
    : Object.keys(await chrome.storage.local.get(null))
  await chrome.storage.local.remove(keys.filter((key) => key.startsWith('part:') || key === 'raw'))
}

async function clearJobParts(job: Job) {
  await chrome.storage.local.remove(job.parts.map((_, i) => partKey(job.runId, i)))
}

async function readPart(job: Job, i: number): Promise<string> {
  const key = partKey(job.runId, i)
  const { [key]: raw } = await chrome.storage.local.get(key)
  if (typeof raw !== 'string') throw new Error('собранный файл потерялся — выгрузите заново')
  return raw
}

/** POST файла в приложение; ошибка — сообщение сервера (`message`), иначе статус. */
async function postFile<T>(path: string, raw: string, name: string): Promise<T> {
  const form = new FormData()
  form.append('file', new Blob([raw], { type: 'application/json' }), `${name}.json`)
  let res: Response
  try {
    res = await fetch(APP_API + path, { method: 'POST', body: form })
  } catch {
    throw new Error(`приложение не отвечает (${APP_API}) — запущен ли бэкенд?`)
  }
  const text = await res.text()
  if (!res.ok) {
    let message = `HTTP ${res.status}`
    try {
      message = JSON.parse(text).message || message
    } catch {
      // не JSON — оставить статус
    }
    throw new Error(message)
  }
  return JSON.parse(text) as T
}

function newJob(bankId: string, period: Period, tabId?: number): Job {
  const bankLabel = bankById(bankId)!.label
  return { bankId, bankLabel, period, tabId, runId: crypto.randomUUID(), phase: 'waiting-login', parts: [],
    startedAt: Date.now(), log: [`${bankLabel}: выгрузка ${period.from} — ${period.to}`] }
}

function launchCollector(job: Job) {
  const bank = bankById(job.bankId)!
  const tabId = job.tabId!
  const run = async () => {
    let target: chrome.scripting.InjectionTarget = { tabId }
    if (bank.world === 'MAIN') {
      const [relay] = await chrome.scripting.executeScript({ target, world: 'ISOLATED', func: relayPageMessages })
      if (relay?.documentId) target = { tabId, documentIds: [relay.documentId] }
    }
    await chrome.scripting.executeScript({ target, world: bank.world ?? 'ISOLATED', func: bank.collect, args: [job.period, job.runId] })
  }
  void run().catch((error) => during(job, async (current) => {
    const tab = await chrome.tabs.get(tabId).catch(() => undefined)
    if (tab && (tab.status === 'loading' || bankByUrl(tab.url)?.id !== job.bankId)) await waitForPage(current)
    else await fail(current, `Не удалось запустить сбор: ${errorText(error)}`, 'collect')
  }))
}

async function ensureAlarm() {
  if (!(await chrome.alarms.get(LOGIN_ALARM))) await chrome.alarms.create(LOGIN_ALARM, { periodInMinutes: 0.5 })
}

async function waitForPage(job: Job) {
  await clearJobParts(job)
  await saveJob({ ...job, phase: 'waiting-login', parts: [], error: undefined, progress: undefined })
  await ensureAlarm()
}

function cabinetTab(job: Job, tabs: chrome.tabs.Tab[]) {
  const matches = (tab: chrome.tabs.Tab) => tab.id != null && bankByUrl(tab.pendingUrl ?? tab.url)?.id === job.bankId
  const ready = (tab: chrome.tabs.Tab) => tab.status === 'complete' && !tab.discarded && !tab.pendingUrl
  return tabs.find((tab) => tab.id === job.tabId && ready(tab) && matches(tab))
    ?? tabs.find((tab) => ready(tab) && matches(tab))
    ?? tabs.find((tab) => tab.id === job.tabId && matches(tab))
    ?? tabs.find(matches)
}

async function resumeLogin(job: Job, tabs: chrome.tabs.Tab[], manual = false) {
  const tab = cabinetTab(job, tabs)
  if (tab?.id != null && tab.status === 'complete' && !tab.discarded && !tab.pendingUrl) {
    await clearJobParts(job)
    const next: Job = { ...job, tabId: tab.id, runId: crypto.randomUUID(), phase: 'collecting',
      parts: [], error: undefined, failedStep: undefined }
    await saveJob(next)
    launchCollector(next)
  } else if (manual) {
    const error = tab && !tab.discarded ? 'Дождитесь загрузки кабинета. Сбор запустится автоматически.'
      : 'Кабинет пока недоступен. Откройте вкладку банка и завершите вход.'
    await saveJob({ ...job, tabId: tab?.id ?? job.tabId, phase: 'waiting-login', failedStep: undefined, error })
  }
}

async function openCabinet(job: Job, activate: boolean) {
  try {
    const tabs = await chrome.tabs.query({})
    const tracked = tabs.find((tab) => tab.id === job.tabId)
    const trackedBank = bankByUrl(tracked?.pendingUrl ?? tracked?.url)
    const canFocusTracked = activate && (!trackedBank || trackedBank.id === job.bankId)
    const existing = job.phase === 'collecting' ? tracked : cabinetTab(job, tabs) ?? (canFocusTracked ? tracked : undefined)
    if (job.phase === 'collecting' && !existing) return
    const tab = existing ?? await chrome.tabs.create({ url: `https://${bankById(job.bankId)!.site}`, active: activate })
    if (tab.id == null) throw new Error('Браузер не открыл вкладку')
    if (activate && existing) {
      await chrome.tabs.update(tab.id, { active: true })
      if (tab.windowId != null) await chrome.windows.update(tab.windowId, { focused: true })
    }
    const updated = { ...job, tabId: tab.id }
    await saveJob(updated)
    if (job.phase === 'waiting-login' || job.failedStep === 'collect') {
      await resumeLogin(updated, await chrome.tabs.query({}), activate)
    }
  } catch (error) {
    if (job.phase === 'waiting-login' || job.failedStep === 'collect') {
      await fail(job, `Не удалось открыть банк: ${errorText(error)}`, 'collect')
    }
  }
}

async function startBatch(items: { bankId: string; period: Period }[]) {
  const jobs = items.filter(({ bankId, period }, index) => bankById(bankId)
    && items.findIndex((item) => item.bankId === bankId) === index
    && /^\d{4}-\d{2}-\d{2}$/.test(period.from) && /^\d{4}-\d{2}-\d{2}$/.test(period.to) && period.from <= period.to)
    .map(({ bankId, period }) => newJob(bankId, period))
  if (!jobs.length) return
  await purgeParts()
  await chrome.storage.session.set({ sync: { batch: true, jobs } satisfies SyncState })
  await ensureAlarm()
  for (const job of jobs) await openCabinet(job, false)
}

chrome.alarms.onAlarm.addListener((alarm) => {
  if (alarm.name !== LOGIN_ALARM) return
  void enqueue(async () => {
    const { jobs } = await readState()
    const waiting = jobs.filter((job) => job.phase === 'waiting-login')
    if (waiting.length) {
      const tabs = await chrome.tabs.query({})
      for (const job of waiting) await resumeLogin(job, tabs)
    }
    if (!(await readState()).jobs.some((job) => job.phase === 'waiting-login')) await chrome.alarms.clear(LOGIN_ALARM)
  })
})

chrome.tabs.onUpdated.addListener((id, info, tab) => {
  if (!info.url && info.status !== 'loading' && info.status !== 'complete') return
  void enqueue(async () => {
    const { jobs } = await readState()
    const current = jobs.find((job) => job.tabId === id && job.phase === 'collecting')
    if (current && info.status === 'loading') {
      await waitForPage(current)
      return
    }
    const bankId = bankByUrl(tab?.pendingUrl ?? tab?.url ?? info.url)?.id
    const waiting = jobs.find((job) => job.phase === 'waiting-login' && job.bankId === bankId)
    if (waiting) await resumeLogin(waiting, await chrome.tabs.query({}))
  })
})

chrome.tabs.onRemoved.addListener((id) => {
  void enqueue(async () => {
    const { jobs } = await readState()
    const job = jobs.find((job) => job.tabId === id && ['collecting', 'waiting-login'].includes(job.phase))
    if (!job) return
    const waiting = { ...job, tabId: undefined, parts: [], phase: 'waiting-login' as const }
    await clearJobParts(job)
    await ensureAlarm()
    await resumeLogin(waiting, await chrome.tabs.query({}), true)
  })
})

/** Выполняется на странице (ISOLATED): сообщения сборщика из MAIN world — фону. Один раз на страницу. */
function relayPageMessages() {
  const w = window as unknown as { __bankOMaticRelay?: boolean }
  if (w.__bankOMaticRelay) return
  w.__bankOMaticRelay = true
  window.addEventListener('message', (e) => {
    if (e.source !== window || !e.data || !e.data.__bankOMatic) return
    chrome.runtime.sendMessage(e.data.__bankOMatic).catch(() => {})
  })
}

async function savePart(job: Job, label: string, data: unknown): Promise<Job> {
  const raw = JSON.stringify(data)
  await chrome.storage.local.set({ [partKey(job.runId, job.parts.length)]: raw })
  const parts = [...job.parts, { label, size: raw.length }]
  return { ...job, parts, log: withLog(job, `собрано: ${label} — ${(raw.length / 1024).toFixed(0)} КБ`) }
}

function sumCounts(into: Record<string, number>, add: Record<string, number>) {
  for (const [k, v] of Object.entries(add)) into[k] = (into[k] ?? 0) + v
  return into
}

const minDate = (a: string | null, b: string | null) => (a && b ? (a < b ? a : b) : a ?? b)
const maxDate = (a: string | null, b: string | null) => (a && b ? (a > b ? a : b) : a ?? b)
const union = (a: string[], b: string[]) => [...new Set([...a, ...b])]

function mergePreview(a: ImportPreview | undefined, b: ImportPreview): ImportPreview {
  if (!a) return b
  return {
    ...a,
    dateFrom: minDate(a.dateFrom, b.dateFrom),
    dateTo: maxDate(a.dateTo, b.dateTo),
    newCount: a.newCount + b.newCount,
    changedCount: a.changedCount + b.changedCount,
    sameCount: a.sameCount + b.sameCount,
    newAccounts: union(a.newAccounts, b.newAccounts),
    closingAccounts: union(a.closingAccounts, b.closingAccounts),
    balances: [...a.balances, ...b.balances],
    terms: [...a.terms, ...b.terms],
    skipped: sumCounts({ ...a.skipped }, b.skipped),
    warnings: union(a.warnings, b.warnings),
  }
}

function mergeResult(a: ImportResult | undefined, b: ImportResult): ImportResult {
  if (!a) return b
  return {
    ...a,
    dateFrom: minDate(a.dateFrom, b.dateFrom),
    dateTo: maxDate(a.dateTo, b.dateTo),
    inserted: a.inserted + b.inserted,
    updated: a.updated + b.updated,
    unchanged: a.unchanged + b.unchanged,
    closedAccounts: union(a.closedAccounts, b.closedAccounts),
    balances: a.balances + b.balances,
    skipped: sumCounts({ ...a.skipped }, b.skipped),
    warnings: union(a.warnings, b.warnings),
  }
}

const partName = (job: Job, i: number) => `${job.bankId}_${job.parts[i].label}`
const step = (job: Job, verb: string, i: number) =>
  job.parts.length > 1 ? `${verb} ${job.parts[i].label} (${i + 1}/${job.parts.length})…` : `${verb}…`

// Во время запроса к приложению пользователь может пропустить банк или остановить сбор.
function during(job: Job, action: (current: Job) => Promise<void>): Promise<boolean> {
  return enqueue(async () => {
    const { jobs } = await readState()
    const current = jobs.find((j) => j.runId === job.runId && j.phase === job.phase)
    if (!current) return false
    await action(current)
    return true
  })
}

async function previewParts(job: Job) {
  let preview: ImportPreview | undefined
  try {
    for (let i = 0; i < job.parts.length; i++) {
      if (!(await during(job, (j) => saveJob({ ...j, progress: step(j, 'предпросмотр', i) })))) return
      preview = mergePreview(preview, await postFile<ImportPreview>('/api/import/preview', await readPart(job, i), partName(job, i)))
    }
    await during(job, (j) => saveJob({ ...j, phase: 'preview', preview, progress: undefined }))
  } catch (error) {
    await during(job, (j) => fail(j, errorText(error), 'preview'))
  }
}

async function importParts(job: Job) {
  let result: ImportResult | undefined
  try {
    for (let i = 0; i < job.parts.length; i++) {
      await during(job, (j) => saveJob({ ...j, progress: step(j, 'записываю', i) }))
      result = mergeResult(result, await postFile<ImportResult>('/api/import', await readPart(job, i), partName(job, i)))
    }
    await during(job, async (j) => {
      const { lastSync = {} } = await chrome.storage.local.get('lastSync') as { lastSync?: Record<string, LastSync> }
      lastSync[job.bankId] = { to: job.period.to, at: Date.now() }
      await chrome.storage.local.set({ lastSync })
      await saveJob({ ...j, phase: 'imported', result, progress: undefined })
    })
  } catch (error) {
    await during(job, (j) => fail(j, errorText(error), 'import'))
  }
}

/** Необязательная оптимизация: старый/недоступный бэкенд — полная загрузка с банка. */
async function reusableOzonOrders(operations: unknown[]): Promise<Record<string, unknown>> {
  const res = await fetch(APP_API + '/api/import/ozon/orders/reuse', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(operations),
    signal: AbortSignal.timeout(10000),
  })
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return await res.json()
}

async function panelCommand(msg: PanelMessage) {
  const { batch, jobs } = await readState()
  const writing = jobs.some((job) => job.phase === 'importing')
  const busy = batch ? jobs.some((job) => !finished(job))
    : jobs.some((job) => ['waiting-login', 'collecting', 'previewing', 'importing'].includes(job.phase))
  switch (msg.type) {
    case 'start-batch':
      if (!busy) await startBatch(msg.items)
      return
    case 'start': {
      if (busy || !bankById(msg.bankId)) return
      const job = newJob(msg.bankId, msg.period, msg.tabId)
      await purgeParts()
      await chrome.storage.session.set({ sync: { batch: false, jobs: [job] } satisfies SyncState })
      await ensureAlarm()
      await resumeLogin(job, await chrome.tabs.query({}), true)
      return
    }
    case 'reset':
      if (!writing) {
        await chrome.storage.session.remove('sync')
        await chrome.alarms.clear(LOGIN_ALARM)
        await purgeParts()
      }
      return
  }

  const job = jobs.find((j) => j.runId === msg.runId)
  if (!job || finished(job)) return
  switch (msg.type) {
    case 'open-tab':
      if (job.phase === 'waiting-login' || job.phase === 'collecting' || job.failedStep === 'collect') {
        await ensureAlarm()
        await openCabinet(job, true)
      }
      break
    case 'resume-login':
      if (job.phase === 'waiting-login' || job.failedStep === 'collect') {
        await ensureAlarm()
        await resumeLogin(job, await chrome.tabs.query({}), true)
      }
      break
    case 'skip-bank':
      if (batch && job.phase !== 'importing') {
        await clearJobParts(job)
        await saveJob({ ...job, phase: 'skipped', parts: [], progress: undefined, error: undefined })
      }
      break
    case 'retry':
    case 'import': {
      const retry = msg.type === 'retry' && job.phase === 'error'
      if (retry && job.failedStep === 'preview') {
        const next: Job = { ...job, phase: 'previewing', error: undefined, failedStep: undefined }
        await saveJob(next)
        void previewParts(next)
      } else if (!writing && ((msg.type === 'import' && job.phase === 'preview') || (retry && job.failedStep === 'import'))) {
        const next: Job = { ...job, phase: 'importing', error: undefined, failedStep: undefined }
        await saveJob(next)
        void importParts(next)
      }
      break
    }
  }
}

function matchesSender(job: Job, msg: CollectorMessage, sender: chrome.runtime.MessageSender) {
  return job.phase === 'collecting' && msg.runId === job.runId && sender.tab?.id === job.tabId
    && (sender.frameId ?? 0) === 0 && (!sender.url || bankByUrl(sender.url)?.id === job.bankId)
}

async function collectorMessage(msg: CollectorMessage, sender: chrome.runtime.MessageSender) {
  const { jobs } = await readState()
  const job = jobs.find((j) => matchesSender(j, msg, sender))
  if (!job) return
  switch (msg.type) {
    case 'collector-log':
      await saveJob({ ...job, log: withLog(job, msg.text) })
      break
    case 'collector-part':
      await saveJob(await savePart(job, msg.label, msg.data))
      break
    case 'collector-error':
      if (needsLogin(msg.error)) {
        await saveJob({ ...job, phase: 'waiting-login', error: msg.error, log: withLog(job, 'Ожидаю входа в банк') })
        await ensureAlarm()
      } else await fail(job, msg.error, 'collect')
      break
    case 'collector-done': {
      const collected = msg.data === undefined ? job : await savePart(job, 'всё', msg.data)
      if (!collected.parts.length) {
        await fail(collected, 'Сборщик ничего не прислал', 'collect')
        return
      }
      const next: Job = { ...collected, phase: 'previewing' }
      await saveJob(next)
      void previewParts(next)
      break
    }
  }
}

chrome.runtime.onMessage.addListener((msg: CollectorMessage | PanelMessage, sender, respond) => {
  switch (msg.type) {
    case 'ozon-orders-reuse':
      readState().then(({ jobs }) => jobs.some((j) => j.bankId === 'ozon' && matchesSender(j, msg, sender))
        ? reusableOzonOrders(msg.operations) : null).then(respond).catch(() => respond(null))
      return true
    case 'collector-log':
    case 'collector-part':
    case 'collector-error':
    case 'collector-done':
      void enqueue(() => collectorMessage(msg, sender))
      break
    default:
      if (!sender.tab) void enqueue(() => panelCommand(msg))
      break
  }
  return false
})
