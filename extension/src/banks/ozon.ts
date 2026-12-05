import type { Period } from '../types'

/**
 * Сборщик Озон Банка (кабинет finance.ozon.ru). Вход в банк отдельный от ozon.ru: без него
 * кабинет отвечает `NO_BANK_AUTH`.
 *
 * Файл `bank-o-matic/ozon-feed` (разбирает OzonJsonAdapter):
 *  - `owner` — `ozonUser.firstName`: по имени узнаются переводы от себя;
 *  - `accounts` — `modalAccounts`: действующие счета с остатком (`balance` в копейках) и датой
 *    открытия. Закрытых (старый анонимный кошелёк) там нет;
 *  - `operations` — история `groupOperationsV3` за период (курсор по 100);
 *  - `orders` — состав заказов ozon.ru по `ozonOrderNumber` покупок (CORS между поддоменами открыт,
 *    cookie общие): только товары, продавцы, цены — карточка заказа целиком весит ~90 КБ. Ozon.ru
 *    не любит частые запросы — заказы грузятся по одному с паузой; не загрузился — операция
 *    придёт без состава.
 *
 * `accountToken` — подписанный токен, меняется в каждом ответе: в файл не идёт.
 *
 * Выполняется на странице банка (ISOLATED) через Function.toString(): никаких импортов и
 * замыканий, всё нужное — в аргументе. Ход и результат уходят фону сообщениями.
 */
export async function collectOzon(period: Period, runId?: string): Promise<void> {
  const send = (msg: object) => chrome.runtime.sendMessage({ ...msg, runId }).catch(() => {})
  const log = (text: string) => send({ type: 'collector-log', text })
  const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

  async function post(path: string, body: unknown): Promise<any> {
    const name = path.split('/').pop()
    const res = await fetch(path, {
      method: 'POST',
      credentials: 'include',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(body),
    })
    const text = await res.text()
    let json: any
    try {
      json = JSON.parse(text)
    } catch {
      throw new Error(`${name}: ответ не JSON (HTTP ${res.status}) — вы вошли в кабинет?`)
    }
    const errors: { message?: string }[] = json.errors ?? []
    if (errors.some((e) => e.message === 'NO_BANK_AUTH')) throw new Error('нет входа в Озон Банк — войдите на finance.ozon.ru')
    if (errors.length && !json.data) throw new Error(`${name}: ${errors.map((e) => e.message).join('; ')}`)
    return json
  }

  /** Карточка заказа ozon.ru → только то, что нужно для импорта. */
  function parseOrder(page: any, number: string) {
    const ws: Record<string, string> = page.widgetStates || {}
    const states = (prefix: string) =>
      Object.entries(ws)
        .filter(([k]) => k.startsWith(prefix + '-'))
        .map(([, v]) => {
          try {
            return JSON.parse(v)
          } catch {
            return null
          }
        })
        .filter(Boolean)
    const money = (t: unknown) => {
      const m = String(t ?? '').replace(/[\s  ]/g, '').match(/^(\d+(?:[.,]\d+)?)₽$/)
      return m ? Number(m[1].replace(',', '.')) : null
    }
    const shipments = states('shipmentWidget').map((s: any) => ({
      status: s.header?.find((h: any) => h.type === 'textIcon')?.textIcon?.text?.text ?? null,
      items: (s.items ?? []).flatMap((it: any) =>
        (it.sellers ?? []).flatMap((seller: any) =>
          (seller.products ?? []).map((p: any) => {
            const prices: any[] = p.price?.price ?? []
            const qty = prices.map((x) => x.text?.match(/^(\d+)\s*x\s/)?.[1]).find(Boolean)
            const link: string | null = p.title?.common?.action?.link ?? null
            return {
              name: p.title?.name?.text ?? null,
              seller: seller.name?.text ?? null,
              sku: p.favoriteIconButton?.common?.action?.params?.sku ?? link?.match(/-(\d+)\/?(\?|$)/)?.[1] ?? null,
              // Сумма строки (количество × цена), как в карточке заказа.
              price: money(prices.find((x) => x.textStyle === 'PRICE')?.text),
              quantity: qty ? Number(qty) : 1,
              attributes: (p.attributes ?? []).map((a: any) => a.text).filter(Boolean),
              link: link ? link.split('?')[0] : null,
            }
          }),
        ),
      ),
    }))
    const total: any = states('orderDoneTotal')[0]
    const lines = Object.fromEntries(
      (total?.prices?.elements ?? []).map((e: any) => [
        e.left?.title?.text,
        e.right?.atomPrice?.price?.[0]?.text ?? e.right?.price?.text,
      ]),
    )
    return {
      number,
      title: (states('titleWithTimer')[0] as any)?.title?.text ?? null,
      paidWith: total?.total?.left?.subtitle?.text ?? null,
      total: money(total?.total?.right?.price?.text),
      goods: money(lines['Товары']),
      delivery: lines['Доставка'] ?? null,
      shipments,
    }
  }

  async function loadOrder(number: string) {
    const url =
      'https://www.ozon.ru/api/entrypoint-api.bx/page/json/v2?url=' +
      encodeURIComponent('/my/orderdetails/?order=' + number)
    for (let attempt = 0; attempt < 4; attempt++) {
      try {
        const res = await fetch(url, { credentials: 'include' })
        const order = parseOrder(JSON.parse(await res.text()), number)
        if (order.shipments.length) return order
      } catch {
        // антибот или сеть — переждать и повторить
      }
      await sleep(2000 * (attempt + 1))
    }
    return null
  }

  try {
    const accounts: any[] = (await post('/apps/pfm/api/operations/modalAccounts', {}))?.data?.me?.client?.accountsV2 ?? []
    if (!accounts.length) throw new Error('кабинет не отдал ни одного счёта')
    const owner = (await post('/apps/ultra/api/ozonUser', {}))?.data?.ozonUser?.firstName ?? null
    log(`счета: ${accounts.length}`)

    await post('/apps/pfm/api/operations/warmOperationsCache', { dateFrom: period.from })
    const operations: any[] = []
    let cursor: string | null = null
    for (let page = 1; page <= 1000; page++) {
      const json = await post('/apps/pfm/api/operations/groupOperationsV3', {
        filter: {
          dateRange: { from: period.from, to: period.to },
          effect: 'EFFECT_UNKNOWN',
          coopAccountIDs: [],
          accountTokens: [],
          pfmTags: [],
          timeZone: 'Europe/Moscow',
        },
        cursorPagination: { cursor, perPage: 100 },
      })
      const feed = json?.data?.me?.client?.groupOperationsV3
      if (!feed) throw new Error('история операций не отдалась: ' + JSON.stringify(json).slice(0, 200))
      operations.push(...feed.items)
      cursor = feed.cursors?.next ?? null
      if (!cursor || !feed.items.length) break
    }
    log(`операции: ${operations.length}`)
    for (const op of operations) delete op.accountToken
    for (const acc of accounts) delete acc.accountToken

    const numbers = [
      ...new Set(
        operations
          .filter((o) => o.ozonOrderNumber && o.status === 'GROUP_OPERATION_CONFIRMED')
          .map((o) => o.ozonOrderNumber as string),
      ),
    ]
    const orders: Record<string, unknown> = {}
    try {
      const cached = await chrome.runtime.sendMessage({ type: 'ozon-orders-reuse', operations })
      if (cached && typeof cached === 'object') {
        for (const number of numbers) {
          if (cached[number]) orders[number] = cached[number]
        }
        if (Object.keys(orders).length) log(`состав заказов из базы: ${Object.keys(orders).length}`)
      } else {
        log('состав заказов из базы недоступен — загрузка с Озона')
      }
    } catch {
      log('состав заказов из базы недоступен — загрузка с Озона')
    }
    const pending = numbers.filter((number) => !orders[number])
    const failed: string[] = []
    for (let k = 0; k < pending.length; k++) {
      const order = await loadOrder(pending[k])
      if (order) orders[pending[k]] = order
      else failed.push(pending[k])
      if ((k + 1) % 10 === 0 || k + 1 === pending.length) log(`заказы ${k + 1}/${pending.length}`)
      await sleep(400)
    }
    if (failed.length) log(`не загрузился состав ${failed.length} заказов: ${failed.join(', ')}`)

    send({
      type: 'collector-done',
      data: {
        format: 'bank-o-matic/ozon-feed',
        version: 2,
        exportedAt: new Date().toISOString(),
        owner,
        period,
        accounts,
        operations,
        orders,
      },
    })
  } catch (e) {
    send({ type: 'collector-error', error: e instanceof Error ? e.message : String(e) })
  }
}
