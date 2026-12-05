const BANK_LABELS: Record<string, string> = {
  tbank: 'Т-Банк',
  yandex: 'Яндекс',
  ozon: 'Озон',
  atb: 'АТБ',
  raiffeisen: 'Райффайзен',
  bspb: 'БСПБ',
}

export function bankLabel(bankId: string | null): string {
  if (bankId === null) return '—'
  return BANK_LABELS[bankId] ?? bankId
}
