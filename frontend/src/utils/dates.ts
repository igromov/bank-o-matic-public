import type { StatsGranularity } from '../api/stats'

/** Локальная дата как yyyy-MM-dd (без UTC-сдвига, в отличие от toISOString). */
export function isoDate(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

/** Разбор yyyy-MM-dd в локальную дату (new Date(string) дал бы UTC-полночь). */
export function parseIsoDate(s: string): Date {
  const [y, m, d] = s.split('-').map(Number)
  return new Date(y, m - 1, d)
}

export function addDays(d: Date, n: number): Date {
  return new Date(d.getFullYear(), d.getMonth(), d.getDate() + n)
}

export function addMonths(d: Date, n: number): Date {
  return new Date(d.getFullYear(), d.getMonth() + n, 1)
}

export function startOfMonth(d: Date): Date {
  return new Date(d.getFullYear(), d.getMonth(), 1)
}

export function endOfMonth(d: Date): Date {
  return new Date(d.getFullYear(), d.getMonth() + 1, 0)
}

/** Понедельник ISO-недели, содержащей дату (как date_trunc('week') в Postgres). */
export function isoWeekStart(d: Date): Date {
  return addDays(d, -((d.getDay() + 6) % 7))
}

/** Начало бакета, в котором лежит дата — зеркало серверного date_trunc. */
export function bucketStart(d: Date, granularity: StatsGranularity): Date {
  if (granularity === 'MONTH') return startOfMonth(d)
  if (granularity === 'WEEK') return isoWeekStart(d)
  return new Date(d.getFullYear(), d.getMonth(), d.getDate())
}

export function nextBucket(d: Date, granularity: StatsGranularity): Date {
  if (granularity === 'MONTH') return addMonths(d, 1)
  return addDays(d, granularity === 'WEEK' ? 7 : 1)
}

/**
 * Длина диапазона в месяцах, дробная: неполный месяц считается по доле своих дней.
 * Целые месяцы дают ровные числа (1 фев — 28 фев → 1.0, весь год → 12.0), поэтому
 * «месячный доход × эта величина» на месячном окне равен ровно месячному доходу.
 */
export function monthsBetween(from: Date, to: Date): number {
  if (to < from) return 0
  let total = 0
  for (let month = startOfMonth(from); month <= to; month = addMonths(month, 1)) {
    const monthEnd = endOfMonth(month)
    const start = month < from ? from : month
    const end = monthEnd > to ? to : monthEnd
    total += daysBetween(start, end) / monthEnd.getDate()
  }
  return total
}

/** Количество дней в диапазоне включительно. */
export function daysBetween(from: Date, to: Date): number {
  const ms = bucketStart(to, 'DAY').getTime() - bucketStart(from, 'DAY').getTime()
  return Math.round(ms / 86_400_000) + 1
}
