import { send, type Transaction } from './transactions'

/**
 * ONCE — разовая трата («ДР», «путешествие»), MONTHLY — ежемесячный платёж («ЖКХ»),
 * PREPAID — предоплаченный сервис («HIP-HOSTING»): цена в месяц, «хватит до» выводится из пополнений.
 */
export type PlanKind = 'ONCE' | 'MONTHLY' | 'PREPAID'

export const PLAN_KIND_LABELS: Record<PlanKind, string> = {
  ONCE: 'Разовая',
  MONTHLY: 'Каждый месяц',
  PREPAID: 'Предоплата'
}

/** План в выпадающем списке «В план…». */
export interface PlanOption {
  id: number
  name: string
  kind: PlanKind
  /** ONCE: месяц `YYYY-MM`. */
  month: string | null
}

export interface AheadItem {
  planId: number
  kind: PlanKind
  name: string
  /** Месяц строки `YYYY-MM`. */
  month: string
  /** Исходная сумма: оценка, платёж или цена в месяц. */
  amount: number
  /** Нетто привязанных операций. */
  spent: number
  /** Сколько ещё предстоит; 0 — закрыто или перерасход. */
  remaining: number
  linkedCount: number
  /** ONCE: закрыт; MONTHLY: месяц оплачен. */
  done: boolean
  overdue: boolean
  merchantKey: string | null
  /** MONTHLY с получателем: по нему в этом месяце уже прошло (подсказка, не закрывает). */
  seen: number | null
  /** PREPAID: хватит до. */
  coveredUntil: string | null
  coveredManual: boolean
}

export interface AheadMonth {
  month: string
  items: AheadItem[]
  total: number
}

export interface AheadResponse {
  today: string
  month: string
  months: AheadMonth[]
  overdue: AheadItem[]
  overdueTotal: number
  later: AheadItem[]
  currentTotal: number
}

export interface PlanRequest {
  kind?: PlanKind
  name: string
  month?: string | null
  amount: number
  merchantKey?: string | null
  coveredUntil?: string | null
}

export interface PlanLinkResult {
  linked: number
  skipped: number
}

export const fetchAhead = (): Promise<AheadResponse> => send('GET', '/api/plans/ahead')

export const fetchPlanOptions = (): Promise<PlanOption[]> => send('GET', '/api/plans/options')

export interface PlanCreated {
  id: number
  ahead: AheadResponse
}

export const createPlan = (request: PlanRequest): Promise<PlanCreated> => send('POST', '/api/plans', request)

export const updatePlan = (id: number, request: PlanRequest): Promise<AheadResponse> =>
  send('PUT', `/api/plans/${id}`, request)

export const deletePlan = (id: number): Promise<AheadResponse> => send('DELETE', `/api/plans/${id}`)

export const closePlan = (id: number): Promise<AheadResponse> => send('POST', `/api/plans/${id}/close`)

export const reopenPlan = (id: number): Promise<AheadResponse> => send('POST', `/api/plans/${id}/reopen`)

export const movePlan = (id: number, month: string): Promise<AheadResponse> =>
  send('PATCH', `/api/plans/${id}/month`, { month })

export const setPlanPaid = (id: number, month: string, paid: boolean): Promise<AheadResponse> =>
  send('PUT', `/api/plans/${id}/months/${month}/paid`, { paid })

/** Привязать операции к плану; planId = null снимает тег. Строки-сплиты пропускаются. */
export const linkTransactions = (planId: number | null, ids: number[]): Promise<PlanLinkResult> =>
  send('POST', '/api/plans/link', { planId, ids })

export const fetchPlanTransactions = (id: number): Promise<Transaction[]> =>
  send('GET', `/api/plans/${id}/transactions`)

/** Состав плана целиком: выбранные привязываются, остальные освобождаются. */
export const replacePlanTransactions = (id: number, ids: number[]): Promise<PlanLinkResult> =>
  send('PUT', `/api/plans/${id}/transactions`, { ids })
