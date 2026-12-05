import type { Kind } from './transactions'
import { send } from './transactions'

/** Группа верхнего уровня; вид у всех её категорий один. */
export interface CategoryGroup {
  name: string
  kind: Kind
  categories: string[]
}

/** Запомненный получатель и сводка по его операциям. */
export interface MerchantRule {
  merchantKey: string
  /** Как получатель называется в операциях. */
  name: string
  kind: Kind
  category: string | null
  createdAt: string
  count: number
  /** Сумма операций по модулю, в рублях. */
  amount: number
  lastDate: string | null
}

let cache: Promise<CategoryGroup[]> | null = null

/** Справочник не меняется во время работы — грузим один раз на приложение. */
export function fetchCategories(): Promise<CategoryGroup[]> {
  cache ??= send<CategoryGroup[]>('GET', '/api/categories').catch(e => {
    cache = null
    throw e
  })
  return cache
}

export async function fetchMerchantRules(): Promise<MerchantRule[]> {
  return send('GET', '/api/merchant-rules')
}

/** Новая категория для всех операций получателя, кроме правленных вручную. */
export async function updateMerchantRule(merchantKey: string, category: string): Promise<void> {
  await send('PUT', '/api/merchant-rules', { merchantKey, category })
}

export async function forgetMerchant(merchantKey: string): Promise<void> {
  await send('DELETE', `/api/merchant-rules?merchantKey=${encodeURIComponent(merchantKey)}`)
}

export const KIND_LABELS: Record<Kind, string> = {
  EXPENSE: 'Трата',
  INCOME: 'Доход',
  TRANSFER: 'Перемещение'
}
