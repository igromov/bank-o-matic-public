import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import test from 'node:test'
import ts from 'typescript'

const transpile = (path) => ts.transpileModule(readFileSync(new URL(path, import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText
const rules = {}
new Function('exports', transpile('../src/syncBatch.ts'))(rules)

function harness() {
  const alarms = new Set()
  const blocked = new Map()
  const event = () => ({ listeners: [], addListener(fn) { this.listeners.push(fn) } })
  const area = () => ({
    data: {},
    async get(keys) {
      if (keys == null) return structuredClone(this.data)
      return Object.fromEntries((Array.isArray(keys) ? keys : [keys]).filter((k) => k in this.data)
        .map((k) => [k, structuredClone(this.data[k])]))
    },
    async set(values) { Object.assign(this.data, structuredClone(values)) },
    async remove(keys) { for (const key of Array.isArray(keys) ? keys : [keys]) delete this.data[key] },
  })
  const tabs = [{ id: 1, url: 'https://a.test/', status: 'complete', windowId: 1 }]
  let lastTabId = 1
  const injections = []
  const posts = []
  const chrome = {
    runtime: { onInstalled: event(), onStartup: event(), onMessage: event() },
    storage: { session: area(), local: area() },
    sidePanel: { async setPanelBehavior() {} },
    alarms: { onAlarm: event(), async get(name) { return alarms.has(name) ? { name } : undefined },
      async create(name) { alarms.add(name) }, async clear(name) { alarms.delete(name) } },
    tabs: { onUpdated: event(), onRemoved: event(), async query() { return tabs }, async get(id) { return tabs.find((t) => t.id === id) },
      async update(id, changes) { const tab = tabs.find((t) => t.id === id); Object.assign(tab, changes); return tab },
      async create({ url, active }) { const tab = { id: ++lastTabId, url, active, status: 'complete' }; tabs.push(tab); return tab } },
    windows: { async update() {} },
    scripting: { async executeScript(options) { injections.push(options) } },
  }
  const banks = ['a', 'b', 'c'].map((id) => ({ id, label: id, site: `${id}.test`, collect: async () => {},
    matches: (url) => url.hostname === `${id}.test` }))
  const preview = { bankId: 'a', bankLabel: 'a', dateFrom: null, dateTo: null,
    newCount: 1, changedCount: 0, sameCount: 0, newAccounts: [], closingAccounts: [], balances: [], terms: [], skipped: {}, warnings: [] }
  const fetch = async (url, options) => {
    const file = options.body.get('file')
    posts.push({ url: new URL(url).pathname, file: file.name, data: JSON.parse(await file.text()) })
    await blocked.get(posts.at(-1).url)
    return { ok: true, text: async () => JSON.stringify(url.endsWith('/preview') ? preview : {
      ...preview, inserted: 1, updated: 0, unchanged: 0, closedAccounts: [], balances: 0,
    }) }
  }
  new Function('require', 'exports', 'chrome', 'fetch', transpile('../src/background.ts'))((name) => {
    if (name === './banks') return { bankById: (id) => banks.find((b) => b.id === id),
      bankByUrl: (url) => url && banks.find((b) => b.matches(new URL(url))) }
    if (name === './config') return { APP_API: 'http://localhost' }
    if (name === './syncBatch') return rules
    throw new Error(name)
  }, {}, chrome, fetch)
  const flush = async () => { for (let i = 0; i < 12; i++) await new Promise(setImmediate) }
  const send = async (msg, tabId) => {
    chrome.runtime.onMessage.listeners[0](msg, tabId ? { tab: { id: tabId } } : {}, () => {})
    await flush()
  }
  const job = (bankId) => chrome.storage.session.data.sync?.jobs.find((j) => j.bankId === bankId)
  const collector = (bankId, msg) => send({ ...msg, runId: job(bankId).runId }, job(bankId).tabId)
  const command = (bankId, type) => send({ type, runId: job(bankId).runId })
  const start = () => send({ type: 'start-batch', items: ['a', 'b'].map((bankId) => ({ bankId,
    period: { from: '2026-11-01', to: '2026-11-11' } })) })
  const update = async (tab, info) => {
    Object.assign(tab, info)
    chrome.tabs.onUpdated.listeners[0](tab.id, info, structuredClone(tab))
    await flush()
  }
  const close = async (tab) => {
    tabs.splice(tabs.indexOf(tab), 1)
    chrome.tabs.onRemoved.listeners[0](tab.id)
    await flush()
  }
  const block = (path) => {
    let release
    blocked.set(path, new Promise((resolve) => { release = resolve }))
    return () => { blocked.delete(path); release() }
  }
  return { chrome, tabs, injections, posts, send, collector, command, start, flush, job, update, close, block }
}

test('opens selected cabinets together and keeps interleaved exports and previews independent', async () => {
  const h = harness()
  await h.start()
  assert.equal(h.tabs.length, 2)
  assert.equal(h.tabs[1].active, false)
  assert.deepEqual(h.injections.map(({ target }) => target.tabId), [1, 2])
  const unblock = h.block('/api/import/preview')
  await h.collector('a', { type: 'collector-part', label: '2026', data: { bank: 'a', year: 2026 } })
  await h.collector('b', { type: 'collector-done', data: { bank: 'b' } })
  await h.collector('a', { type: 'collector-part', label: '2025', data: { bank: 'a', year: 2025 } })
  await h.collector('a', { type: 'collector-done' })
  assert.equal(h.job('a').phase, 'previewing')
  assert.equal(h.job('b').phase, 'previewing')
  assert.deepEqual(h.posts.map(({ file }) => file), ['b_всё.json', 'a_2026.json'])
  unblock()
  await h.flush()
  assert.equal(h.job('a').phase, 'preview')
  assert.equal(h.job('b').phase, 'preview')
  assert.deepEqual(h.posts.map(({ data }) => data), [{ bank: 'b' }, { bank: 'a', year: 2026 }, { bank: 'a', year: 2025 }])

  const finishImport = h.block('/api/import')
  await h.command('b', 'import')
  await h.command('a', 'import')
  assert.equal(h.job('b').phase, 'importing')
  assert.equal(h.job('a').phase, 'preview')
  assert.deepEqual(h.posts.filter(({ url }) => url === '/api/import').map(({ data }) => data), [{ bank: 'b' }])
  finishImport()
  await h.flush()
  await h.command('a', 'import')
  assert.equal(h.job('a').phase, 'imported')
  assert.equal(h.job('b').phase, 'imported')
  assert.deepEqual(h.posts.filter(({ url }) => url === '/api/import').map(({ data }) => data),
    [{ bank: 'b' }, { bank: 'a', year: 2026 }, { bank: 'a', year: 2025 }])
  assert.deepEqual(Object.keys(h.chrome.storage.local.data.lastSync).sort(), ['a', 'b'])
})

test('login in a replacement tab can resume manually while the other bank reaches preview', async () => {
  const h = harness()
  await h.start()
  const oldRun = h.job('a').runId
  await h.collector('a', { type: 'collector-error', error: 'HTTP 401' })
  h.tabs[0].url = 'https://login.test/'
  await h.command('a', 'resume-login')
  assert.equal(h.job('a').phase, 'waiting-login')
  assert.match(h.job('a').error, /недоступен/)
  await h.collector('b', { type: 'collector-done', data: { bank: 'b' } })
  assert.equal(h.job('b').phase, 'preview')

  h.tabs.push({ id: 10, url: 'https://a.test/cabinet', status: 'complete' })
  await h.command('a', 'resume-login')
  assert.equal(h.job('a').tabId, 10)
  assert.notEqual(h.job('a').runId, oldRun)
  await h.send({ type: 'collector-error', runId: oldRun, error: 'stale' }, 1)
  await h.send({ type: 'collector-done', runId: h.job('a').runId, data: {} }, 2)
  assert.equal(h.job('a').phase, 'collecting')
  assert.equal(h.posts.length, 1)
})

test('URL changes resume collection after a redirect and the alarm resumes SPA login', async () => {
  const h = harness()
  await h.start()
  const original = h.job('a').runId
  await h.update(h.tabs[0], { status: 'loading', url: 'https://login.test/' })
  assert.equal(h.job('a').phase, 'waiting-login')
  await h.send({ type: 'collector-done', runId: original, data: {} }, 1)
  assert.equal(h.posts.length, 0)
  // A login redirect can update the URL after the last complete event.
  await h.update(h.tabs[0], { status: 'complete' })
  await h.update(h.tabs[0], { url: 'https://a.test/cabinet' })
  assert.equal(h.job('a').phase, 'collecting')
  await h.collector('a', { type: 'collector-error', error: 'нет входа — войдите в кабинет' })
  h.chrome.alarms.onAlarm.listeners[0]({ name: 'sync-login' })
  await h.flush()
  assert.equal(h.job('a').phase, 'collecting')
  assert.equal(h.injections.filter(({ target }) => target.tabId === 1).length, 3)
  assert.equal(h.injections.filter(({ target }) => target.tabId === 2).length, 1)
})

test('a closed cabinet can reopen and skipping or stopping discards only the intended work', async () => {
  const h = harness()
  await h.start()
  await h.collector('a', { type: 'collector-part', label: '2026', data: { bank: 'a' } })
  await h.collector('b', { type: 'collector-part', label: '2026', data: { bank: 'b' } })
  await h.close(h.tabs[0])
  assert.equal(h.job('a').phase, 'waiting-login')
  assert.equal(h.job('a').parts.length, 0)
  assert.equal(h.job('b').parts.length, 1)
  await h.command('a', 'open-tab')
  assert.equal(h.job('a').tabId, 3)
  assert.equal(h.job('a').phase, 'collecting')
  await h.command('a', 'skip-bank')
  await h.collector('a', { type: 'collector-done', data: {} })
  assert.equal(h.job('a').phase, 'skipped')
  await h.collector('b', { type: 'collector-done' })
  assert.deepEqual(h.posts.map(({ data }) => data), [{ bank: 'b' }])
  await h.send({ type: 'reset' })
  h.chrome.alarms.onAlarm.listeners[0]({ name: 'sync-login' })
  await h.flush()
  assert.equal(h.chrome.storage.session.data.sync, undefined)
  assert.equal(Object.keys(h.chrome.storage.local.data).filter((key) => key.startsWith('part:')).length, 0)
})

test('network and API errors do not trigger automatic login retry', () => {
  for (const error of ['HTTP 500', 'Failed to fetch', 'устарел хэш запроса']) assert.equal(rules.needsLogin(error), false)
  for (const error of ['HTTP 403', 'INVALID_SESSION', 'войдите заново']) assert.equal(rules.needsLogin(error), true)
})
