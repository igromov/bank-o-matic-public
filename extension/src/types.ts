/** Период выгрузки, YYYY-MM-DD, обе границы включительно. */
export interface Period {
  from: string
  to: string
}

/** Остаток счёта из выгрузки (BalanceDto). */
export interface BalancePreview {
  account: string
  type: string
  currency: string
  balance: number
  creditLimit: number | null
  /** Остаток прошлой выгрузки. */
  previous: number | null
  /** Расхождение с «прошлый остаток + операции»; null — сходится или не с чем сверять. */
  mismatch: number | null
}

/** Условия вкладов от банка, которые поменяются: «ставка 13,69 → 12 %». */
export interface TermsChange {
  account: string
  changes: string[]
}

/** Ответ /api/import/preview (ImportPreviewDto) — то, что нужно панели. У частей — сумма. */
export interface ImportPreview {
  bankId: string
  bankLabel: string
  dateFrom: string | null
  dateTo: string | null
  newCount: number
  changedCount: number
  sameCount: number
  newAccounts: string[]
  closingAccounts: string[]
  balances: BalancePreview[]
  terms: TermsChange[]
  skipped: Record<string, number>
  warnings: string[]
}

/** Ответ /api/import (ImportResultDto). У частей — сумма. */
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

/** Докуда загружен банк (GET /api/import/status). */
export interface BankSync {
  bankId: string
  lastOperation: string | null
  balanceAt: string | null
}

export type Phase = 'waiting-login' | 'collecting' | 'previewing' | 'preview' | 'importing' | 'imported' | 'skipped' | 'error'

/** Часть выгрузки: Т-Банк шлёт по году, остальные — одним файлом. Сам файл — в storage.local. */
export interface Part {
  label: string
  /** Размер файла, символов JSON. */
  size: number
}

/** Текущая выгрузка. Живёт в chrome.storage.session: панель могут закрыть посреди работы. */
export interface Job {
  runId: string
  tabId?: number
  bankId: string
  bankLabel: string
  period: Period
  phase: Phase
  log: string[]
  startedAt: number
  parts: Part[]
  /** Что сейчас делается с частями: «предпросмотр 2019 (3/7)». */
  progress?: string
  /** На каком шаге упало — «Повторить» продолжит с него, не собирая заново. */
  failedStep?: 'collect' | 'preview' | 'import'
  preview?: ImportPreview
  result?: ImportResult
  error?: string
}

export interface SyncState {
  batch: boolean
  jobs: Job[]
}

/** Последняя записанная выгрузка банка (chrome.storage.local, ключ lastSync) — если бэкенд молчит. */
export interface LastSync {
  to: string
  at: number
}

/** Сообщения сборщика со страницы банка. */
export type CollectorMessage = { runId?: string } & (
  | { type: 'ozon-orders-reuse'; operations: unknown[] }
  | { type: 'collector-log'; text: string }
  /** Очередная часть выгрузки (Т-Банк — год). */
  | { type: 'collector-part'; label: string; data: unknown }
  /** Конец; у банков без частей — весь файл в `data`. */
  | { type: 'collector-done'; data?: unknown }
  | { type: 'collector-error'; error: string }
)

/** Команды панели фону. */
export type PanelMessage =
  | { type: 'start-batch'; items: { bankId: string; period: Period }[] }
  | { type: 'start'; tabId: number; bankId: string; period: Period }
  | { type: 'resume-login' | 'open-tab' | 'skip-bank' | 'import' | 'retry'; runId: string }
  | { type: 'reset' }
