export function formatDateTime(iso: string): string {
  const d = new Date(iso)
  return d.toLocaleString('ru-RU', {
    day: '2-digit', month: '2-digit', year: 'numeric',
    hour: '2-digit', minute: '2-digit'
  })
}

export function formatDate(iso: string | null): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleDateString('ru-RU', { day: '2-digit', month: '2-digit', year: 'numeric' })
}

/**
 * Человекочитаемая дата: «16 июня» для текущего года, «12 янв 2026» для прошлых.
 *
 * Месяц у прошлых лет сокращается намеренно: полная форма с годом («12 января 2026 г.»)
 * не помещается в колонку даты и рвётся на три строки — в аналитике, где смотрят прошлые
 * периоды, это была бы каждая вторая строка.
 */
export function formatDateHuman(iso: string): string {
  const d = new Date(iso)
  const sameYear = d.getFullYear() === new Date().getFullYear()
  if (sameYear) return d.toLocaleDateString('ru-RU', { day: 'numeric', month: 'long' })
  return d
    .toLocaleDateString('ru-RU', { day: 'numeric', month: 'short', year: 'numeric' })
    .replace(' г.', '')
}

/** Только время операции, «16:38». */
export function formatTime(iso: string): string {
  return new Date(iso).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })
}

const amountFormatter = new Intl.NumberFormat('ru-RU', {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2
})

export function formatAmount(amount: number): string {
  return amountFormatter.format(Math.abs(amount))
}

const shortAmountFormatter = new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 0 })

/** Сумма без копеек — для подписей на плитках, где важен порядок, а не точность до рубля. */
export function formatAmountShort(amount: number): string {
  return shortAmountFormatter.format(Math.abs(amount))
}

export function pluralizeRu(n: number, [one, few, many]: [string, string, string]): string {
  const mod10 = n % 10
  const mod100 = n % 100
  if (mod10 === 1 && mod100 !== 11) return one
  if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) return few
  return many
}
