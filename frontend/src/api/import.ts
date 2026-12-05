import type { Kind } from './transactions'
import { errorText } from './transactions'

/** NEW — операции ещё нет; CHANGED — есть, но банк отдал её иначе; SAME — ничего не поменялось. */
export type PreviewStatus = 'NEW' | 'CHANGED' | 'SAME'

export interface PreviewOperation {
  externalId: string
  dateTime: string
  direction: 'DEBIT' | 'CREDIT'
  amount: number
  currency: string
  amountRub: number
  merchant: string | null
  description: string | null
  bankCategory: string | null
  kind: Kind
  category: string | null
  status: PreviewStatus
  /** У «изменится» — что именно поменял банк. */
  changes: string[]
}

/** Остаток счёта из выгрузки расширением. */
export interface BalancePreview {
  account: string
  type: string
  currency: string
  balance: number
  creditLimit: number | null
  previous: number | null
  /** Расхождение с «прошлый остаток + операции»; null — сходится или не с чем сверять. */
  mismatch: number | null
}

/** Условия вкладов от банка, которые поменяются: «ставка 13,69 → 12 %». */
export interface TermsChange {
  account: string
  changes: string[]
}

export interface ImportPreview {
  bankId: string
  bankLabel: string
  dateFrom: string | null
  dateTo: string | null
  newCount: number
  changedCount: number
  sameCount: number
  newAccounts: string[]
  /** Счета, которых нет в списке банка, — будут помечены закрытыми. */
  closingAccounts: string[]
  balances: BalancePreview[]
  terms: TermsChange[]
  /** Пропущенные банком операции: причина → сколько. */
  skipped: Record<string, number>
  warnings: string[]
  operations: PreviewOperation[]
}

export interface ImportResult {
  bankId: string
  bankLabel: string
  dateFrom: string | null
  dateTo: string | null
  inserted: number
  updated: number
  unchanged: number
  closedAccounts: string[]
  balances: number
  skipped: Record<string, number>
  warnings: string[]
}

/** Банк определяется сервером по содержимому файла. */
export async function previewImport(file: File): Promise<ImportPreview> {
  return upload('/api/import/preview', file)
}

export async function importFile(file: File): Promise<ImportResult> {
  return upload('/api/import', file)
}

async function upload<T>(url: string, file: File): Promise<T> {
  const body = new FormData()
  body.append('file', file)
  const res = await fetch(url, { method: 'POST', body })
  if (!res.ok) throw new Error(await errorText(res))
  return res.json()
}

/** Докуда загружен банк: последняя операция и последний снимок остатков (дата выгрузки). */
export interface BankSync {
  bankId: string
  lastOperation: string | null
  balanceAt: string | null
  /** Есть открытые счета — по такому банку свежесть имеет смысл. */
  active: boolean
}

export async function fetchImportStatus(): Promise<BankSync[]> {
  const res = await fetch('/api/import/status')
  if (!res.ok) throw new Error(await errorText(res))
  return res.json()
}
