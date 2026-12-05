import type { Period } from '../types'

/**
 * Сборщик Т-Банка (кабинет www.tbank.ru/mybank, сессия в cookie). В Яндекс Браузере на
 * tbank.ru нужно выключить «Защищённый режим» — иначе браузер отключает расширения.
 *
 * Файлы `bank-o-matic/tbank-feed` (разбирает TBankJsonAdapter) — ответы кабинета как есть:
 *  - `accountsFlat` — `/api/common/v1/accounts_flat`: все действующие счета с остатками,
 *    включая скрытые валютные, кредитку, накопительный и вклады (`MultiDeposit` — подсчета по
 *    валютам с остатком, ставкой, процентами и плановой датой закрытия). Закрытых счетов банк
 *    не отдаёт нигде;
 *  - `accountsLight` — `/api/common/v1/accounts_light_ib`: те же счета с картами;
 *  - `operations` — лента `…/timeline/public/legacy/v1/operations` за год (2–7 МБ, одним ответом
 *    без пагинации). Без `accounts=` она отдаёт все действующие счета, скрытые тоже.
 *    `sessionid` ей не нужен; счетам нужен — это cookie `psid`.
 *
 * Вся история — около 57 МБ: больше лимита загрузки бэкенда и почти лимит сообщения расширения.
 * Поэтому выгрузка идёт частями по годам, от свежего к старым: каждая часть — отдельный файл,
 * список счетов — только в первой. Свежий год записывается первым: по его помеченным переводам
 * себе бэкенд узнаёт старые, где пометок ещё нет.
 *
 * Выполняется на странице банка (ISOLATED) через Function.toString(): никаких импортов и
 * замыканий, всё нужное — в аргументе. Ход и результат уходят фону сообщениями.
 */
export async function collectTbank(period: Period, runId?: string): Promise<void> {
  const send = (msg: object) => chrome.runtime.sendMessage({ ...msg, runId }).catch(() => {})
  const log = (text: string) => send({ type: 'collector-log', text })
  const COMMON = { origin: 'web,ib5,platform', appName: 'supreme', appVersion: '0.0.1' }

  async function get(path: string, params: Record<string, string>): Promise<any> {
    const res = await fetch(path + '?' + new URLSearchParams(params), {
      credentials: 'include',
      headers: { accept: 'application/json' },
    })
    const text = await res.text()
    if (!res.ok) throw new Error(`${path}: HTTP ${res.status}`)
    let json: any
    try {
      json = JSON.parse(text)
    } catch {
      throw new Error(`${path}: ответ не JSON — вы вошли в кабинет?`)
    }
    if (json.resultCode && json.resultCode !== 'OK') throw new Error(`${path}: ${json.resultCode} ${json.plainMessage ?? ''}`)
    return json
  }

  /** Начало дня по Москве, мс. */
  const msk = (date: string) => Date.parse(date + 'T00:00:00+03:00')

  try {
    const sessionid = document.cookie
      .split(';')
      .map((c) => c.trim().split('='))
      .find(([k]) => k === 'psid')?.[1]
    if (!sessionid) throw new Error('нет cookie psid — войдите в кабинет Т-Банка')
    const withSession = { ...COMMON, sessionid: decodeURIComponent(sessionid), platform: 'web' }

    const accountsFlat = (await get('/api/common/v1/accounts_flat', withSession)).payload
    const accountsLight = (await get('/api/common/v1/accounts_light_ib', withSession)).payload
    log(`счета: ${accountsFlat.length}`)

    const exportedAt = new Date().toISOString()
    const seen = new Set<string>()
    const firstYear = Number(period.from.slice(0, 4))
    let parts = 0
    for (let year = Number(period.to.slice(0, 4)); year >= firstYear; year--) {
      const from = year === firstYear ? period.from : `${year}-01-01`
      const to = year === Number(period.to.slice(0, 4)) ? period.to : `${year}-12-31`
      const json = await get('/mybank/api/operations/timeline/public/legacy/v1/operations', {
        ...COMMON,
        start: String(msk(from)),
        end: String(msk(to) + 86_400_000 - 1),
      })
      const operations = (json.payload ?? []).filter((op: any) => !seen.has(op.id) && seen.add(op.id))
      log(`${year}: ${operations.length} операций`)
      // Пустые старые годы не шлём, но самую свежую часть — всегда: в ней список счетов и остатки.
      if (!operations.length && parts > 0) continue
      send({
        type: 'collector-part',
        label: String(year),
        data: {
          format: 'bank-o-matic/tbank-feed',
          version: 1,
          exportedAt,
          period: { from, to },
          ...(parts === 0 ? { accountsFlat, accountsLight } : {}),
          operations,
        },
      })
      parts++
    }
    send({ type: 'collector-done' })
  } catch (e) {
    send({ type: 'collector-error', error: e instanceof Error ? e.message : String(e) })
  }
}
