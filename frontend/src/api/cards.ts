import { send } from './transactions'

/**
 * Карта — своя или второго владельца совместного счёта. По ним переводы с карт других банков
 * узнаются переводами себе («Перевод с карты» Райффайзена в Т-Банке — мои деньги, не доход).
 */
export interface Card {
  id: number
  /** 410011******8103 */
  mask: string
  last4: string
  /** Банк-эмитент. */
  bankId: string
  bankLabel: string
  /** null — счёт в банке, который не загружен. */
  accountId: number | null
  /** Имя держателя у совместного счёта. */
  holder: string | null
  /** false — карта второго владельца совместного счёта. */
  mine: boolean
  paymentSystem: string | null
  expiresOn: string | null
  /** Есть в последнем списке карт банка; false — перевыпущена, видна по операциям. */
  listed: boolean
  source: 'BANK' | 'MANUAL'
  lastOperation: string | null
}

export interface BankOption {
  id: string
  label: string
}

export async function fetchCards(): Promise<Card[]> {
  return send('GET', '/api/cards')
}

/** «Это моя карта»: её переводы станут переводами себе. */
export async function markCardMine(mask: string, bankId: string): Promise<Card> {
  return send('POST', '/api/cards', { mask, bankId })
}

/** Убрать карту, отмеченную руками. */
export async function deleteCard(id: number): Promise<void> {
  await send('DELETE', `/api/cards/${id}`)
}

export async function fetchCardBanks(): Promise<BankOption[]> {
  return send('GET', '/api/cards/banks')
}

/** «··8103» по маске — так карту показывают банки. */
export function cardTail(mask: string | null): string | null {
  return mask ? `··${mask.slice(-4)}` : null
}
