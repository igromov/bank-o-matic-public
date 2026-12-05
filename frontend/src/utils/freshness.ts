import type { BankSync } from '../api/import'
import { pluralizeRu } from './format'

/** Банк не выгружался дольше — помечен на странице загрузки. */
export const STALE_DAYS = 3

export function daysSince(iso: string): number {
  return Math.floor((Date.now() - new Date(iso).getTime()) / 86_400_000)
}

/**
 * Когда банк выгружали: по снимку остатков, а не по последней операции — у БСПБ один вклад, и
 * последняя операция бывает месячной давности при вчерашней выгрузке. Старые файлы без остатков
 * (Яндекс, Озон до расширения) — по последней операции.
 */
export function syncedAt(s: BankSync): string | null {
  return s.balanceAt ?? s.lastOperation
}

export function daysAgoLabel(days: number): string {
  if (days <= 0) return 'сегодня'
  if (days === 1) return 'вчера'
  return `${days} ${pluralizeRu(days, ['день', 'дня', 'дней'])} назад`
}
