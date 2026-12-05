import { send } from './transactions'

/** JOINT — совместный счёт: перевод на него — трата, деньги на нём в «Всего» не входят. */
export type AccountType = 'CURRENT' | 'DEPOSIT' | 'SAVING' | 'CREDIT' | 'JOINT'

/** Счёт со страницы «Счета». Суммы — в валюте счёта, `balanceRub` — по курсу ЦБ на дату снимка. */
export interface Account {
  id: number
  bankId: string
  bankLabel: string
  name: string
  currency: string
  type: AccountType
  openedOn: string | null
  closedOn: string | null
  /** Остаток от банка; null — банк остатков не отдаёт (Яндекс, Озон). */
  balance: number | null
  balanceRub: number | null
  creditLimit: number | null
  balanceAt: string | null
  /** Сумма всех операций счёта — оценка остатка, если загружена вся история. */
  computedBalance: number
  lastOperation: string | null
}

export async function fetchAccounts(): Promise<Account[]> {
  return send('GET', '/api/accounts')
}

export interface BalanceHistoryPoint {
  date: string
  totalRub: number
  banks: { bankId: string; label: string; amountRub: number }[]
  approximate: boolean
  missing: number
}

export async function fetchBalanceHistory(period: number | { from: string; to: string }): Promise<BalanceHistoryPoint[]> {
  const query = new URLSearchParams(typeof period === 'number' ? { months: String(period) } : period)
  return send('GET', `/api/accounts/history?${query}`)
}

/** Закрыть счёт руками (дата — последняя операция) или открыть обратно. */
export async function setAccountClosed(id: number, closed: boolean): Promise<Account> {
  return send('PATCH', `/api/accounts/${id}/closed`, { closed })
}
