import { send } from './transactions'

export type StatsGranularity = 'DAY' | 'WEEK' | 'MONTH'

/**
 * Режим карт в UI: DEBIT — траты (нетто возвратов), CREDIT — доходы, ALL — нетто (доход − траты).
 * Перемещения (переводы себе, вклады) не попадают ни в один режим. На сервер уходит как `flow`.
 */
export type StatsDirection = 'DEBIT' | 'CREDIT'
export type HeatmapDirection = StatsDirection | 'ALL'

type Flow = 'EXPENSE' | 'INCOME' | 'ALL'

function toFlow(direction: HeatmapDirection | undefined): Flow | undefined {
  if (direction === undefined) return undefined
  return direction === 'DEBIT' ? 'EXPENSE' : direction === 'CREDIT' ? 'INCOME' : 'ALL'
}

// ─── Тепловая карта «категория × период» ─────────────────────

export interface HeatmapRequest {
  dateFrom?: string
  dateTo?: string
  bankIds?: string[]
  direction?: HeatmapDirection
  granularity?: StatsGranularity
}

/**
 * Ячейка строки; пустые бакеты сервер не присылает — клиент добивает сеткой.
 * amount положительна при DEBIT/CREDIT и знаковая при ALL.
 */
export interface HeatmapCell {
  periodStart: string
  amount: number
  count: number
}

/** Строка карты; category === null — операции без категории. Отсортированы по |total| по убыванию. */
export interface HeatmapRow {
  category: string | null
  /** Группа категории верхнего уровня. */
  group: string | null
  total: number
  count: number
  cells: HeatmapCell[]
}

export interface HeatmapResponse {
  rows: HeatmapRow[]
}

export async function fetchHeatmap(request: HeatmapRequest): Promise<HeatmapResponse> {
  const { direction, ...rest } = request
  return post('/api/stats/heatmap', { ...rest, flow: toFlow(direction) })
}

// ─── Карта плиток «категория → получатель» ───────────────────

export interface TreemapRequest {
  dateFrom?: string
  dateTo?: string
  bankIds?: string[]
  /** DEBIT — траты (по умолчанию), CREDIT — доходы. Нетто-режима нет: площадь беззнаковая. */
  direction?: StatsDirection
}

/**
 * Лист карты — пара (категория, получатель), сумма — нетто по этому получателю.
 * merchant === null — у операций нет получателя.
 */
export interface TreemapCell {
  category: string | null
  group: string | null
  merchant: string | null
  name: string | null
  amount: number
  count: number
}

export interface TreemapResponse {
  cells: TreemapCell[]
  /** Сумма всех листьев — знаменатель, когда ожидаемый доход не задан. */
  total: number
}

export async function fetchTreemap(request: TreemapRequest): Promise<TreemapResponse> {
  const { direction, ...rest } = request
  return post('/api/stats/treemap', { ...rest, flow: toFlow(direction) })
}

// ─── Сводка «куда делись деньги» ─────────────────────────────

export interface SummaryRequest {
  dateFrom?: string
  dateTo?: string
  bankIds?: string[]
}

/** Переводы себе с банком, чьи счета не загружены: деньги оттуда не доход, туда — не трата. */
export interface OwnBankFlow {
  bank: string
  label: string
  inflow: number
  outflow: number
}

/** доходы + приток со своих счетов вне учёта − траты − отток на них = изменение остатков. */
export interface SummaryResponse {
  income: number
  expense: number
  ownInflow: number
  ownOutflow: number
  ownBanks: OwnBankFlow[]
  /** Чистое движение с карт на вклады: плюс — положено, минус — снято. */
  toDeposits: number
  balanceChange: number
}

export async function fetchSummary(request: SummaryRequest): Promise<SummaryResponse> {
  return post('/api/stats/summary', request)
}

function post<T>(url: string, body: unknown): Promise<T> {
  return send('POST', url, body)
}
