import type { Period } from '../types'

/**
 * Сборщик АТБ (кабинет my.atb.su). Данные отдаёт шлюз mobile.atb.su — сессия в его cookie,
 * CORS для my.atb.su открыт, поэтому запросы идут со страницы кабинета. Вход в my.atb.su
 * держится в sessionStorage вкладки, но шлюзу хватает cookie.
 *
 * Файл `bank-o-matic/atb-feed` — ответы шлюза как есть (разбирает AtbJsonAdapter):
 *  - `client` — `/entry/client/info` (владелец);
 *  - `accounts` — `/dcrd-orchestrator/accounts`: все счета с остатком (`amount`), датами
 *    открытия/закрытия, `cardFlag` (счёт карты), `isSavingsAccount`;
 *  - `cards` — `/dcrd/v2/cards`: карты с остатком;
 *  - `deposits`, `credits` — вклады и кредиты (необязательные: ошибка не валит выгрузку);
 *  - `rates` — курсы банка и ЦБ на сегодня (для рублёвого эквивалента валютных остатков);
 *  - `operations` — `/api/msfl/v3/operations` за период: вся история одним ответом,
 *    пагинации нет (`operationsPerDates[].operations[]` + `accounts[]`, `cards[]`).
 *
 * Выполняется на странице банка (ISOLATED) через Function.toString(): никаких импортов и
 * замыканий, всё нужное — в аргументе. Ход и результат уходят фону сообщениями.
 */
export async function collectAtb(period: Period, runId?: string): Promise<void> {
  const send = (msg: object) => chrome.runtime.sendMessage({ ...msg, runId }).catch(() => {})
  const log = (text: string) => send({ type: 'collector-log', text })
  const GATEWAY = 'https://mobile.atb.su/atb-gateway/mobile'

  async function get(path: string): Promise<any> {
    const name = path.split('?')[0]
    const res = await fetch(GATEWAY + path, { credentials: 'include', headers: { accept: 'application/json' } })
    const text = await res.text()
    if (res.status === 401 || res.status === 403) throw new Error(`${name}: нет входа — войдите в кабинет АТБ`)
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
    const accounts = await get('/dcrd-orchestrator/accounts')
    const cards = await tryGet('/dcrd/v2/cards')
    const client = await tryGet('/entry/client/info')
    const deposits = await tryGet('/api/mdic/v1/client/deposits/list')
    const credits = await tryGet('/mspl-dbmf-aggregator/v1/credits')
    const rates = await tryGet('/api/msfl/v1/rate')
    log(`счета: ${Array.isArray(accounts) ? accounts.length : '?'}, карты: ${Array.isArray(cards) ? cards.length : '?'}`)

    const query = new URLSearchParams({
      groupingOperation: 'true',
      timezone: '+03:00',
      dateFrom: period.from,
      dateTo: period.to,
    })
    const operations = await get('/api/msfl/v3/operations?' + query)
    const count = (operations.operationsPerDates ?? []).reduce((n: number, d: any) => n + (d.operations?.length ?? 0), 0)
    log(`операции: ${count}`)

    send({
      type: 'collector-done',
      data: {
        format: 'bank-o-matic/atb-feed',
        version: 1,
        exportedAt: new Date().toISOString(),
        period,
        client,
        accounts,
        cards,
        deposits,
        credits,
        rates,
        operations,
      },
    })
  } catch (e) {
    send({ type: 'collector-error', error: e instanceof Error ? e.message : String(e) })
  }
}
