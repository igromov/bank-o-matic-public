import type { Period } from '../types'

/**
 * Сборщик Яндекс Банка (кабинет bank.yandex.ru, сессия в cookie). Всё — GraphQL с persisted
 * query: хэши зашиты здесь, если Яндекс обновит фронт — сборщик скажет «устарел хэш».
 *
 * Файл `bank-o-matic/yandex-feed` (разбирает YandexJsonAdapter):
 *  - `homeProducts` — `HomeProductsV2` (`/graphql`): продукты главной с остатками — карта Пэй
 *    (`CARD`), баллы Плюса, накопительные. Без него файл — как от старого скрипта для консоли:
 *    без остатков и списка счетов;
 *  - `sources` — лента `TransactionsFeedPfm` (`/transactions/api/graphql`, курсор по 25) по каждому
 *    своему продукту из `sourceFilter`, кроме «Других банков» (оплаты через Yandex Pay чужими
 *    картами есть в выгрузке того банка). Период и продукт — фильтром `baseFilters`, как на
 *    странице истории. У входящих — карточка `TransactionOperationDetails` (`details`): банк
 *    отправителя перевода;
 *  - `owner` — имя из шапки кабинета: по нему узнаются переводы от себя.
 *
 * Выполняется на странице банка (ISOLATED) через Function.toString(): никаких импортов и
 * замыканий, всё нужное — в аргументе. Ход и результат уходят фону сообщениями.
 */
export async function collectYandex(period: Period, runId?: string): Promise<void> {
  const send = (msg: object) => chrome.runtime.sendMessage({ ...msg, runId }).catch(() => {})
  const log = (text: string) => send({ type: 'collector-log', text })
  const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))
  const FEED = '9bf3cf40fd987f779649b53757e1ea3b6d24526cbcc16e193bb78ac398ca4e02'
  const DETAILS = 'a6773d390b7054e50574c774470564a89b6c14d68c855d4750240e9b6dccf38e'
  const HOME = '1d864720da3a3983a8b1b9209aa1b4eb06c0232b20c38dc2b819e16b37161123'

  async function call(path: string, operationName: string, sha256Hash: string, variables: unknown): Promise<any> {
    for (let attempt = 0; ; attempt++) {
      const res = await fetch(path + '?operationId=' + sha256Hash, {
        method: 'POST',
        credentials: 'include',
        headers: {
          accept: '*/*',
          'content-type': 'application/json',
          'accept-language': 'ru',
          'x-yabank-time-zone': 'Europe/Moscow',
        },
        body: JSON.stringify({ operationName, variables, extensions: { persistedQuery: { version: 1, sha256Hash } } }),
      })
      const text = await res.text()
      let json: any
      try {
        json = JSON.parse(text)
      } catch {
        // Изредка вместо JSON приходит HTML-заглушка — переждать и повторить.
        if (attempt < 4) {
          await sleep(1000 * (attempt + 1))
          continue
        }
        throw new Error(`${operationName}: ответ не JSON (HTTP ${res.status}) — вы вошли в кабинет?`)
      }
      if (json.errors?.length) {
        const message = json.errors.map((e: { message?: string }) => e.message).join('; ')
        if (/PersistedQueryNotFound/i.test(message)) {
          throw new Error(`${operationName}: Яндекс обновил сайт — устарел хэш запроса, сборщик нужно обновить`)
        }
        throw new Error(`${operationName}: ${message}`)
      }
      return json.data
    }
  }

  /** Полночь по Москве, ISO. */
  const msk = (date: string, days = 0) => new Date(Date.parse(date + 'T00:00:00+03:00') + days * 86_400_000).toISOString()

  try {
    const home = await call('/graphql', 'HomeProductsV2', HOME, { homeProductsInput: {} })
    const homeProducts = home?.homeProducts?.products ?? []

    const first = await call('/transactions/api/graphql', 'TransactionsFeedPfm', FEED, { input: { categories: [] } })
    const options: { filterId: string; title: string }[] = first?.getTransactionsFeedPfm?.sourceFilter?.options ?? []
    const products = options.filter((o) => !o.filterId.endsWith('EXTERNAL_BANKS'))
    if (!products.length) throw new Error('не нашёл своих счетов в фильтре ленты')
    log(`продукты: ${products.map((p) => p.title).join(', ')}`)

    const date = { dateStartInclusive: msk(period.from), dateEndExclusive: msk(period.to, 1) }
    const sources = []
    for (const product of products) {
      const items: any[] = []
      let cursor: string | null = null
      for (let page = 1; page <= 1000; page++) {
        const data = await call('/transactions/api/graphql', 'TransactionsFeedPfm', FEED, {
          input: { categories: [], baseFilters: { filters: [product.filterId], date }, ...(cursor ? { cursor } : {}) },
        })
        const feed = data.getTransactionsFeedPfm
        items.push(...feed.items)
        if (page % 10 === 0) log(`${product.title}: операций ${items.length}…`)
        if (!feed.cursor || !feed.items.length) break
        cursor = feed.cursor
      }
      log(`${product.title}: операций ${items.length}`)

      const incoming = items.filter((i) => i.direction === 'CREDIT' && i.statusCode === 'CLEAR')
      for (let k = 0; k < incoming.length; k++) {
        const d = await call('/transactions/api/graphql', 'TransactionOperationDetails', DETAILS, { id: incoming[k].id })
        incoming[k].details = d.getTransactionOperationDetails
        if ((k + 1) % 20 === 0 || k + 1 === incoming.length) log(`${product.title}: карточки входящих ${k + 1}/${incoming.length}`)
      }
      sources.push({ filterId: product.filterId, title: product.title, items })
    }

    const owner = document.querySelector('[class*="PlusStatusWidget"] p')?.textContent?.trim() || null
    if (!owner) log('не нашёл имя владельца в шапке — переводы от себя узнаются только по паре в другом банке')

    send({
      type: 'collector-done',
      data: {
        format: 'bank-o-matic/yandex-feed',
        version: 2,
        exportedAt: new Date().toISOString(),
        owner,
        period: { from: date.dateStartInclusive, to: date.dateEndExclusive },
        homeProducts,
        sources,
      },
    })
  } catch (e) {
    send({ type: 'collector-error', error: e instanceof Error ? e.message : String(e) })
  }
}
