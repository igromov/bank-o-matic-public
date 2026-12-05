import type { Transaction } from './transactions'
import { send } from './transactions'

/** Сплит: общий счёт и возвраты от друзей — одна трата с нетто-суммой. */
export interface TransactionGroup {
  id: number
  category: string | null
  merchant: string | null
  note: string | null
  createdAt: string
}

export interface GroupDetail {
  group: TransactionGroup
  members: Transaction[]
}

/** Без категории берётся категория самой крупной траты группы. */
export async function createGroup(
  transactionIds: number[],
  category: string | null,
  note: string | null
): Promise<TransactionGroup> {
  return send('POST', '/api/groups', { transactionIds, category, note })
}

/**
 * Помощник сплита для траты: другие чеки того же места в тот же вечер и входящие переводы людей
 * за следующие дни. preselected — то, что скорее всего относится к счёту.
 */
export interface SplitSuggestion {
  bill: Transaction
  sameMerchant: Transaction[]
  transfers: Transaction[]
  preselected: number[]
}

export async function fetchSplitSuggestion(transactionId: number): Promise<SplitSuggestion> {
  return send('GET', `/api/groups/suggest/${transactionId}`)
}

export async function fetchGroupDetail(id: number): Promise<GroupDetail> {
  return send('GET', `/api/groups/${id}`)
}

export async function deleteGroup(id: number): Promise<void> {
  await send('DELETE', `/api/groups/${id}`)
}
