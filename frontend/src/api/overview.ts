import { send } from './transactions'
import type { SummaryResponse } from './stats'

/** Месяц в формате `YYYY-MM`. */
export type YearMonth = string

export interface OverviewRequest {
  /** Не задан — последний месяц с данными. */
  month?: YearMonth | null
  bankIds?: string[]
}

/** Трата категории за месяц против её нормы — медианы тех же окон в 6 предыдущих месяцах. */
export interface CategoryNorm {
  category: string | null
  group: string | null
  amount: number
  /** null — истории нет. */
  norm: number | null
  normMonths: number
  /** Норма — среднее за год, а не медиана: категорию платят не каждый месяц (ЖКХ). */
  normMean: boolean
  /** Сколько трат в месяце (без возвратов) и крупнейшая. */
  count: number
  largest: number | null
}

/** PAID — списано в месяце; EXPECTED — ещё впереди; MISSING — должно было пройти, а не видно. */
export type RecurringStatus = 'PAID' | 'EXPECTED' | 'MISSING'

export interface MonthRecurring {
  merchantKey: string
  name: string
  category: string | null
  status: RecurringStatus
  date: string
  amount: number
  periodDays: number
}

export interface OverviewResponse {
  month: YearMonth
  dateFrom: string
  dateTo: string
  /** Месяц не закончился или загружен не до конца — сравнение идёт с теми же днями. */
  partial: boolean
  firstMonth: YearMonth
  lastMonth: YearMonth
  summary: SummaryResponse
  categories: CategoryNorm[]
  recurring: MonthRecurring[]
}

export async function fetchOverview(request: OverviewRequest): Promise<OverviewResponse> {
  return send('POST', '/api/overview', request)
}

export interface DailyExpense {
  date: string
  category: string | null
  amount: number
}
export interface PacePayment {
  date: string
  name: string
  amount: number
}
export interface PaceResponse {
  month: YearMonth
  firstMonth: YearMonth
  lastMonth: YearMonth
  observedTo: string
  days: DailyExpense[]
  forecast: { dailyAmount: number; historyMonths: number; payments: PacePayment[] } | null
}
export function fetchPace(request: OverviewRequest): Promise<PaceResponse> {
  return send('POST', '/api/overview/pace', request)
}
