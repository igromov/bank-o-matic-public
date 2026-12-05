import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import test from 'node:test'
import ts from 'typescript'

// Run the injected function with the same isolated dependencies as chrome.scripting.
const source = ts.transpileModule(readFileSync(new URL('../src/banks/ozon.ts', import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText
const order = { number: 'order', shipments: [{ status: 'Получен', items: [] }] }

async function collect(cached, rejects = false) {
  const operations = Array.from({ length: 26 }, (_, i) => ({
    groupID: `op-${i}`, ozonOrderNumber: `order-${i}`, status: 'GROUP_OPERATION_CONFIRMED',
  }))
  const messages = []
  const requests = []
  const chrome = { runtime: { sendMessage: async (msg) => {
    if (msg.type === 'ozon-orders-reuse') {
      assert.deepEqual(msg.operations, operations)
      if (rejects) throw new Error('background unavailable')
      return cached
    }
    messages.push(msg)
  } } }
  const fetch = async (url) => {
    requests.push(url)
    const value = url.includes('modalAccounts') ? { data: { me: { client: { accountsV2: [{}] } } } }
      : url.includes('ozonUser') ? { data: { ozonUser: { firstName: 'Иван' } } }
      : url.includes('warmOperationsCache') ? {}
      : url.includes('groupOperationsV3') ? { data: { me: { client: { groupOperationsV3: { items: operations } } } } }
      : { widgetStates: { 'shipmentWidget-1': JSON.stringify({ header: [], items: [] }) } }
    return { text: async () => JSON.stringify(value) }
  }
  const factory = new Function('exports', 'chrome', 'fetch', 'setTimeout', source + '\nreturn exports.collectOzon')
  await factory({}, chrome, fetch, (fn) => fn())({ from: '2026-10-05', to: '2026-11-07' })
  const result = messages.find((msg) => msg.type === 'collector-done')?.data
  assert.ok(result, JSON.stringify(messages))
  assert.equal(result.operations.length, 26)
  assert.equal(Object.keys(result.orders).length, 26)
  return { messages, result, orderRequests: requests.filter((url) => url.includes('orderdetails')) }
}

test('25 saved orders and one new order make one request, exported JSON keeps all orders', async () => {
  const cached = Object.fromEntries(Array.from({ length: 25 }, (_, i) => [`order-${i}`, order]))
  const { orderRequests, messages, result } = await collect(cached)
  assert.equal(orderRequests.length, 1)
  assert.ok(decodeURIComponent(orderRequests[0]).includes('order=order-25'))
  assert.deepEqual(result.orders['order-0'], order)
  assert.ok(messages.some((msg) => msg.text === 'состав заказов из базы: 25'))
  assert.ok(messages.some((msg) => msg.text === 'заказы 1/1'))
})

test('all saved orders require no requests to ozon.ru', async () => {
  const cached = Object.fromEntries(Array.from({ length: 26 }, (_, i) => [`order-${i}`, order]))
  assert.equal((await collect(cached)).orderRequests.length, 0)
})

test('unavailable cache or background falls back to full collection', async () => {
  assert.equal((await collect(null)).orderRequests.length, 26)
  assert.equal((await collect(null, true)).orderRequests.length, 26)
})
