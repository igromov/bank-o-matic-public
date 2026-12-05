import type { Period } from '../types'

/**
 * Сборщик Райффайзена (кабинет online.raiffeisen.ru). Запросы кабинета подписаны токеном в
 * заголовках (`Authorization`, `X-Device-Id`, `X-Session-Id`, антифрод `X-GIB-*` — всё из памяти
 * приложения, токен живёт минуты и обновляется самим кабинетом), поэтому снаружи страницы их не
 * повторить. Сборщик работает в MAIN world как «пользователь, который нажимает кнопки»: вешается
 * на XMLHttpRequest страницы, запоминает заголовки её собственных запросов и повторяет с ними
 * свои, подставляя новый `X-Request-Id`. Токен нигде не обновляется и никуда не уходит — заголовки
 * не покидают страницу. Нет свежих заголовков — «нажимает» раздел «История» (клик по ссылке меню) и
 * ждёт, пока кабинет сам сделает запрос.
 *
 * Файл `bank-o-matic/raiffeisen-feed` — ответы кабинета как есть (разбирает RaiffeisenJsonAdapter):
 *  - `productList` — `/api/retail-account/rest/productList`: действующие счета с остатками, картами
 *    (`linkedCards`) и датой открытия. Закрытых счетов (накопительный «Тестовая цель») здесь нет —
 *    они видны только по операциям;
 *  - `operations` — `/rths/history/v2/transactions?size=100&page=N&filterType=all`: лента по всем
 *    счетам, свежая первой, до конца истории (с 2021 года); раньше API не отдаёт — только PDF-выписки.
 *    Страница — `list`, пустая — конец.
 *
 * Выполняется на странице банка (MAIN) через Function.toString(): никаких импортов и замыканий,
 * всё нужное — в аргументе. Ход и результат уходят фону через window.postMessage — ретранслятор
 * (ISOLATED) пересылает их в chrome.runtime.
 */
export async function collectRaiffeisen(period: Period, runId?: string): Promise<void> {
  const send = (msg: object) => window.postMessage({ __bankOMatic: { ...msg, runId } }, '*')
  const log = (text: string) => send({ type: 'collector-log', text })
  const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

  type W = Window & { __bankOMaticRaif?: { headers: Record<string, string> | null; version: number } }
  const w = window as W

  // Хук ставится один раз на страницу и живёт до перезагрузки; повторная выгрузка берёт его же.
  if (!w.__bankOMaticRaif) {
    const state = { headers: null as Record<string, string> | null, version: 0 }
    w.__bankOMaticRaif = state
    const open = XMLHttpRequest.prototype.open
    const setHeader = XMLHttpRequest.prototype.setRequestHeader
    XMLHttpRequest.prototype.open = function (this: any, ...args: any[]) {
      this.__bomHeaders = {}
      return (open as any).apply(this, args)
    }
    XMLHttpRequest.prototype.setRequestHeader = function (this: any, name: string, value: string) {
      if (this.__bomHeaders) this.__bomHeaders[name] = value
      return setHeader.call(this, name, value)
    }
    const sendXhr = XMLHttpRequest.prototype.send
    XMLHttpRequest.prototype.send = function (this: any, ...args: any[]) {
      const h = this.__bomHeaders as Record<string, string> | undefined
      // Свои запросы кабинета к API (с токеном); наши (`__bomOwn`) сюда не попадают.
      if (h && !this.__bomOwn && Object.keys(h).some((k) => k.toLowerCase() === 'authorization')) {
        state.headers = h
        state.version++
      }
      return (sendXhr as any).apply(this, args)
    }
  }
  const state = w.__bankOMaticRaif!

  /** Ждёт, пока кабинет сделает запрос с токеном новее `after`. */
  async function freshHeaders(after: number, timeoutMs: number): Promise<boolean> {
    const until = Date.now() + timeoutMs
    while (Date.now() < until) {
      if (state.headers && state.version > after) return true
      await sleep(250)
    }
    return false
  }

  /** «Нажимает» на ссылку меню с таким текстом — кабинет сам делает запросы со свежим токеном. */
  function clickMenu(text: string): boolean {
    const candidates = Array.from(document.querySelectorAll<HTMLElement>('a, button, [role="link"], div, span')).filter(
      (el) => el.children.length === 0 && el.textContent?.trim() === text,
    )
    const target = candidates[0]
    if (!target) return false
    target.click()
    return true
  }

  function xhr(url: string): Promise<{ status: number; text: string }> {
    return new Promise((resolve, reject) => {
      const x = new XMLHttpRequest() as XMLHttpRequest & { __bomOwn?: boolean }
      x.__bomOwn = true
      x.open('GET', url)
      const headers = { ...(state.headers ?? {}), 'X-Request-Id': crypto.randomUUID() }
      for (const [k, v] of Object.entries(headers)) x.setRequestHeader(k, v)
      x.onloadend = () => resolve({ status: x.status, text: x.responseText })
      x.onerror = () => reject(new Error('сеть недоступна'))
      x.send()
    })
  }

  /** GET с заголовками кабинета; 401 — токен протух, ждём, пока кабинет выдаст новый. */
  async function get(url: string): Promise<any> {
    const name = url.split('?')[0]
    for (let attempt = 0; ; attempt++) {
      const version = state.version
      const res = await xhr(url)
      if (res.status === 401 || res.status === 403) {
        if (attempt >= 3) throw new Error(`${name}: сессия не обновляется — откройте кабинет и повторите`)
        log('токен протух — жду, пока кабинет обновит сессию')
        clickMenu('История')
        if (!(await freshHeaders(version, 30000))) throw new Error(`${name}: кабинет не обновил сессию — войдите заново`)
        continue
      }
      if (res.status === 429 || res.status >= 500) {
        if (attempt >= 3) throw new Error(`${name}: HTTP ${res.status}`)
        await sleep(1500 * (attempt + 1))
        continue
      }
      if (res.status < 200 || res.status >= 300) throw new Error(`${name}: HTTP ${res.status} ${res.text.slice(0, 200)}`)
      try {
        return JSON.parse(res.text)
      } catch {
        throw new Error(`${name}: ответ не JSON`)
      }
    }
  }

  try {
    if (!state.headers) {
      log('жду запрос кабинета (открываю «Историю»)')
      clickMenu('История')
      if (!(await freshHeaders(0, 20000))) {
        throw new Error('кабинет не сделал ни одного запроса — войдите в кабинет и откройте раздел «История»')
      }
    }

    const productList = await get('/api/retail-account/rest/productList')
    log(`счета: ${Array.isArray(productList) ? productList.length : '?'}`)

    const operations: any[] = []
    const seen = new Set<string>()
    for (let page = 0; page < 1000; page++) {
      const res = await get(`/rths/history/v2/transactions?size=100&page=${page}&filterType=all`)
      const items: any[] = res.list ?? []
      let added = 0
      for (const op of items) {
        const id = String(op.primaryId?.value ?? '') + '|' + String(op.identifiers?.trxNewInterimId ?? '') + '|' + op.date
        if (seen.has(id)) continue
        seen.add(id)
        operations.push(op)
        added++
      }
      if (!items.length || !added) break
      const oldest = String(items[items.length - 1].date ?? '').slice(0, 10)
      log(`операции: страница ${page + 1}, всего ${operations.length}, до ${oldest}`)
      if (oldest && oldest < period.from) break
    }
    const inPeriod = operations.filter((op) => {
      const day = String(op.date ?? '').slice(0, 10)
      return day >= period.from && day <= period.to
    })
    log(`операции за период: ${inPeriod.length}`)

    send({
      type: 'collector-done',
      data: {
        format: 'bank-o-matic/raiffeisen-feed',
        version: 1,
        exportedAt: new Date().toISOString(),
        period,
        productList,
        operations: inPeriod,
      },
    })
  } catch (e) {
    send({ type: 'collector-error', error: e instanceof Error ? e.message : String(e) })
  }
}
