import type { Period } from '../types'

/**
 * Сборщик Банка Санкт-Петербург (кабинет pwa.bspb.ru, сессия в cookie). Собирает файл
 * формата `bank-o-matic/bspb-feed` — ответы кабинета как есть (разбирает BspbJsonAdapter):
 *  - `customer` — `/api/authorized-customer` (имя владельца — по нему узнаются СБП от себя);
 *  - `accounts` — `/api/accounts`: текущие счета с остатками и картами, скрытые счета,
 *    `maxTimelineDepth` — раньше этой даты банк историю не отдаёт;
 *  - `deposits` — `/api/deposits`: действующие вклады и накопительные с условиями;
 *  - `loans`, `reversed` — кредиты и отменённые операции (необязательные: ошибка не валит выгрузку);
 *  - `transactions` — лента `/api/timeline/transactions` за период. Страницы мелкие и неровные,
 *    следующая запрашивается по `ref` последней операции (`paginationRef`), пустая — конец;
 *
 * Выполняется на странице банка (ISOLATED) через Function.toString(): никаких импортов и
 * замыканий, всё нужное — в аргументе. Ход и результат уходят фону сообщениями.
 */
export async function collectBspb(period: Period, runId?: string): Promise<void> {
  const send = (msg: object) => chrome.runtime.sendMessage({ ...msg, runId }).catch(() => {})
  const log = (text: string) => send({ type: 'collector-log', text })

  async function get(path: string): Promise<any> {
    const name = path.split('?')[0]
    const res = await fetch(path, { credentials: 'include', headers: { accept: 'application/json' } })
    const text = await res.text()
    if (!res.ok) throw new Error(`${name}: HTTP ${res.status}`)
    try {
      return JSON.parse(text)
    } catch {
      throw new Error(`${name}: ответ не JSON — вы вошли в кабинет?`)
    }
  }

  /** Необязательный запрос: ошибка попадает в файл вместо ответа. */
  async function tryGet(path: string): Promise<any> {
    try {
      return await get(path)
    } catch (e) {
      return { error: e instanceof Error ? e.message : String(e) }
    }
  }

  try {
    const customer = await get('/api/authorized-customer')
    const accounts = await get('/api/accounts')
    const deposits = await get('/api/deposits')
    const loans = await tryGet('/api/loans')
    const reversed = await tryGet('/api/transactions/reversed')
    log(`счета: ${accounts.accounts?.length ?? 0}, вклады и накопительные: ${deposits.deposits?.length ?? 0}`)

    const depth: string | undefined = accounts.maxTimelineDepth
    const from = depth && period.from < depth ? depth : period.from
    if (from !== period.from) log(`банк отдаёт историю с ${depth}`)

    const transactions: any[] = []
    const seen = new Set<string>()
    let ref: string | null = null
    for (let page = 1; page <= 5000; page++) {
      const query = new URLSearchParams({ operationType: 'ALL', from, to: period.to })
      if (ref) query.set('paginationRef', ref)
      const items: any[] = (await get('/api/timeline/transactions?' + query)).transactions ?? []
      let added = 0
      for (const t of items) {
        if (seen.has(t.ref)) continue
        seen.add(t.ref)
        transactions.push(t)
        added++
      }
      if (page % 10 === 0) log(`операции: страница ${page}, всего ${transactions.length}`)
      // Повтор страницы — защита от вечного цикла, если банк перестанет понимать paginationRef.
      if (!items.length || !added) break
      ref = items[items.length - 1].ref
    }
    log(`операции: ${transactions.length}`)

    send({
      type: 'collector-done',
      data: {
        format: 'bank-o-matic/bspb-feed',
        version: 1,
        exportedAt: new Date().toISOString(),
        period: { from, to: period.to },
        customer,
        accounts,
        deposits,
        loans,
        reversed,
        transactions,
      },
    })
  } catch (e) {
    send({ type: 'collector-error', error: e instanceof Error ? e.message : String(e) })
  }
}
