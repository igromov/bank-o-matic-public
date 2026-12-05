import type { Period } from '../types'
import { collectAtb } from './atb'
import { collectBspb } from './bspb'
import { collectOzon } from './ozon'
import { collectRaiffeisen } from './raiffeisen'
import { collectTbank } from './tbank'
import { collectYandex } from './yandex'

export interface BankDef {
  /** Как `bank_id` у адаптеров бэкенда. */
  id: string
  label: string
  /** Где открыть кабинет — подсказка в панели. */
  site: string
  /** Открыт ли на вкладке кабинет этого банка. */
  matches: (url: URL) => boolean
  /** Сборщик: выполняется на странице банка, ход и результат шлёт фону сообщениями. */
  collect: (period: Period, runId?: string) => Promise<void>
  /**
   * Мир страницы, где выполняется сборщик. MAIN — когда нужно то, что видит только само приложение
   * (Райф: заголовки его запросов); сообщения тогда идут через window.postMessage.
   */
  world?: 'ISOLATED' | 'MAIN'
}

export const BANKS: BankDef[] = [
  {
    id: 'bspb',
    label: 'Банк Санкт-Петербург',
    site: 'pwa.bspb.ru',
    matches: (url) => url.hostname === 'pwa.bspb.ru',
    collect: collectBspb,
  },
  {
    id: 'atb',
    label: 'АТБ',
    site: 'my.atb.su',
    matches: (url) => url.hostname === 'my.atb.su',
    collect: collectAtb,
  },
  {
    id: 'tbank',
    label: 'Т-Банк',
    site: 'www.tbank.ru/mybank',
    matches: (url) => url.hostname === 'www.tbank.ru' && url.pathname.startsWith('/mybank'),
    collect: collectTbank,
  },
  {
    id: 'yandex',
    label: 'Яндекс Банк',
    site: 'bank.yandex.ru',
    matches: (url) => url.hostname === 'bank.yandex.ru',
    collect: collectYandex,
  },
  {
    id: 'ozon',
    label: 'Озон Банк',
    site: 'finance.ozon.ru',
    matches: (url) => url.hostname === 'finance.ozon.ru',
    collect: collectOzon,
  },
  {
    id: 'raiffeisen',
    label: 'Райффайзен',
    site: 'online.raiffeisen.ru',
    matches: (url) => url.hostname === 'online.raiffeisen.ru',
    collect: collectRaiffeisen,
    world: 'MAIN',
  },
]

export function bankById(id: string): BankDef | undefined {
  return BANKS.find((b) => b.id === id)
}

export function bankByUrl(url: string | undefined): BankDef | undefined {
  if (!url) return undefined
  try {
    const parsed = new URL(url)
    return BANKS.find((b) => b.matches(parsed))
  } catch {
    return undefined
  }
}
