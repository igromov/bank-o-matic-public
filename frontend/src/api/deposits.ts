import { send } from './transactions'

/** Отрезок с одной ставкой: подряд идущие начисления под один процент. */
export interface RatePeriod {
  from: string
  to: string
  /** % годовых. */
  rate: number
  interest: number
}

export interface DepositForecast {
  nextInterestDate: string
  nextInterest: number
  /** К дате окончания — если она задана. */
  interestToEnd: number | null
  balanceAtEnd: number | null
}

/** Ручные условия; PUT заменяет их целиком, null — не задано. */
export interface DepositTerms {
  rate: number | null
  openedOn: string | null
  endsOn: string | null
  capitalization: boolean | null
  note: string | null
}

/** Условия вклада от банка (последняя выгрузка). */
export interface BankTerms {
  rate: number | null
  openedOn: string | null
  endsOn: string | null
  capitalization: boolean | null
  payout: 'MONTHLY' | 'END' | 'OTHER' | null
  /** Счёт, куда выплачиваются проценты, если не на сам вклад. */
  payoutAccount: string | null
  /** Выплачено процентов за всё время, по данным банка. */
  interest: number | null
}

/**
 * Вклад или накопительный. `…Auto` — как видно по операциям, `bank` — как говорит банк, без
 * суффикса — что действует: ручное > банк > по операциям. Суммы — в валюте вклада.
 */
export interface Deposit {
  accountId: number
  type: 'DEPOSIT' | 'SAVING'
  bankId: string
  bankLabel: string
  name: string
  currency: string
  /** Остаток от банка, без него — сумма операций. */
  balance: number
  closed: boolean
  closedOn: string | null
  firstDate: string
  lastDate: string
  termStart: string
  termStartAuto: string
  rate: number | null
  rateAuto: number | null
  ratePeriods: RatePeriod[]
  capitalization: boolean | null
  capitalizationAuto: boolean | null
  interestTotal: number
  interestThisYear: number
  lastInterestDate: string | null
  endsOn: string | null
  daysLeft: number | null
  forecast: DepositForecast | null
  note: string | null
  manual: DepositTerms
  bank: BankTerms | null
}

/** Деньги в банке против лимита АСВ. */
export interface BankDeposits {
  bankId: string
  label: string
  /** Остатки всех открытых счетов банка (у банка без остатков — вклады по операциям). */
  amount: number
  /** Из них на вкладах и накопительных. */
  deposits: number
  count: number
  /** По остаткам от банка; false — только вклады по операциям. */
  fromBalances: boolean
}

/** Пополнение или закрытие вклада, которого нет в данных. */
export interface UnlinkedOperation {
  transactionId: number
  date: string
  direction: 'DEBIT' | 'CREDIT'
  amount: number
  description: string | null
}

export interface DepositsResponse {
  deposits: Deposit[]
  savings: Deposit[]
  banks: BankDeposits[]
  insuranceLimit: number
  /** Все проценты (вклады и остатки на счетах) по годам. */
  interestByYear: { year: number; amount: number }[]
  unlinked: UnlinkedOperation[]
}

export async function fetchDeposits(): Promise<DepositsResponse> {
  return send('GET', '/api/deposits')
}

export async function updateDepositTerms(accountId: number, terms: DepositTerms): Promise<DepositsResponse> {
  return send('PUT', `/api/deposits/${accountId}`, terms)
}
