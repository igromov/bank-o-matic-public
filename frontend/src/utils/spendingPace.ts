import type { PaceResponse } from '../api/overview'
import { addDays, endOfMonth, isoDate, parseIsoDate } from './dates'
import { assignCategoryHues, NO_CATEGORY_HUE } from './heatPalettes'

export interface PaceDay {
  date: string
  amount: number
  cumulative: number
  projected: number | null
  observed: boolean
  categories: { category: string | null; amount: number; color: string }[]
}
export interface DayRange { from: string; to: string }

export function buildSpendingPace(data: PaceResponse): PaceDay[] {
  const totals = new Map<string | null, number>()
  const byDate = new Map<string, typeof data.days>()
  for (const cell of data.days) {
    totals.set(cell.category, (totals.get(cell.category) ?? 0) + cell.amount)
    const list = byDate.get(cell.date) ?? []
    list.push(cell)
    byDate.set(cell.date, list)
  }
  const hues = assignCategoryHues([...totals].sort((a, b) => b[1] - a[1]).map(([category]) => category))
  const payments = new Map<string, number>()
  for (const payment of data.forecast?.payments ?? []) {
    payments.set(payment.date, (payments.get(payment.date) ?? 0) + payment.amount)
  }
  let cumulative = 0
  let projected = 0
  const days: PaceDay[] = []
  const start = parseIsoDate(`${data.month}-01`)
  const end = endOfMonth(start)
  for (let date = start; date <= end; date = addDays(date, 1)) {
    const key = isoDate(date)
    const observed = key <= data.observedTo
    const cells = byDate.get(key) ?? []
    const amount = cells.reduce((sum, cell) => sum + cell.amount, 0)
    if (observed) { cumulative += amount; projected = cumulative }
    else if (data.forecast) projected += data.forecast.dailyAmount + (payments.get(key) ?? 0)
    days.push({
      date: key, amount, cumulative, observed,
      projected: key >= data.observedTo && data.forecast ? projected : null,
      categories: cells.map(cell => ({
        category: cell.category, amount: cell.amount,
        color: `rgb(${(hues.get(cell.category) ?? NO_CATEGORY_HUE).join(',')})`
      })).sort((a, b) => b.amount - a.amount)
    })
  }
  return days
}

export function summarizeRange(days: PaceDay[], range: DayRange) {
  const categories = new Map<string | null, { category: string | null; amount: number; color: string }>()
  for (const day of days) {
    if (!day.observed || day.date < range.from || day.date > range.to) continue
    for (const cell of day.categories) {
      const row = categories.get(cell.category) ?? { ...cell, amount: 0 }
      row.amount += cell.amount
      categories.set(cell.category, row)
    }
  }
  return [...categories.values()].filter(row => Math.abs(row.amount) >= 0.005).sort((a, b) => b.amount - a.amount)
}

export const money = (amount: number) => `${Math.round(amount).toLocaleString('ru-RU')} ₽`
export const shortDate = (date: string) => parseIsoDate(date).toLocaleDateString('ru-RU', { day: 'numeric', month: 'short' })
export function validMonth(value: unknown): string | null {
  return typeof value === 'string' && /^\d{4}-(0[1-9]|1[0-2])$/.test(value) ? value : null
}
