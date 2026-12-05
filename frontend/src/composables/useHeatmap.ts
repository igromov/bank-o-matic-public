import { shallowRef, computed, watch } from 'vue'
import type { StatsGranularity, HeatmapDirection, HeatmapResponse, SummaryResponse, TreemapResponse } from '../api/stats'
import { fetchHeatmap, fetchSummary, fetchTreemap } from '../api/stats'
import { useExpectedIncome } from './useExpectedIncome'
import { errorMessage } from '../utils/errors'
import {
  isoDate, parseIsoDate, bucketStart, nextBucket, addDays, addMonths,
  startOfMonth, endOfMonth, monthsBetween
} from '../utils/dates'
import type { PaletteKey } from '../utils/heatPalettes'
import { loadPalette, savePalette } from '../utils/heatPalettes'

/**
 * Вид карты: сетка «категория × период», календарь «день × интенсивность» либо плитки
 * «категория → получатель».
 *
 * Сетка и календарь ходят в один эндпоинт (календарь просто запрашивает дневную
 * гранулярность и складывает категории внутри дня); плитки — в свой, у них нет разреза
 * по времени, только окно целиком.
 */
export type HeatmapView = 'CATEGORIES' | 'CALENDAR' | 'TILES'

/** Глубина окна в месяцах, `ALL` — вся история, `CUSTOM` — окно выставлено вручную навигатором. */
export type RangePreset = number | 'ALL' | 'CUSTOM'

export const RANGE_PRESETS: { label: string; value: RangePreset }[] = [
  { label: '1м', value: 1 },
  { label: '3м', value: 3 },
  { label: '6м', value: 6 },
  { label: '12м', value: 12 },
  { label: '24м', value: 24 },
  { label: 'всё', value: 'ALL' }
]

const DEFAULT_PRESET = 12

/** Месячный столбик обзорной полосы навигатора. */
export interface OverviewBar {
  start: Date
  amount: number
}

/**
 * Состояние страницы тепловой карты: вид, гранулярность, окно периода, направление,
 * палитра и фильтры.
 *
 * Период задаётся произвольным диапазоном [from, to] (навигатор над картой), а не «N бакетов
 * назад от сегодня» — иначе нельзя посмотреть отрезок, не упирающийся в текущий день.
 * Гранулярность остаётся ручным переключателем и от длины окна не зависит.
 * Пустые бакеты добивает клиент ([periods]).
 */
export function useHeatmap() {
  const view = shallowRef<HeatmapView>('CATEGORIES')
  const granularity = shallowRef<StatsGranularity>('MONTH')
  const direction = shallowRef<HeatmapDirection>('DEBIT')
  const bankIds = shallowRef<string[]>([])
  const paletteKey = shallowRef<PaletteKey>(loadPalette())

  watch(paletteKey, savePalette)

  // Плитки — беззнаковая площадь, нетто-режим для них не определён.
  watch(view, v => {
    if (v === 'TILES' && direction.value === 'ALL') direction.value = 'DEBIT'
  })

  // ─── Окно периода ──────────────────────────────────────────────────

  const today = bucketStart(new Date(), 'DAY')
  const from = shallowRef<Date>(addMonths(startOfMonth(today), -(DEFAULT_PRESET - 1)))
  const to = shallowRef<Date>(today)
  const preset = shallowRef<RangePreset>(DEFAULT_PRESET)

  /** Границы обзорной полосы = границы данных; до загрузки обзора — последние два года. */
  const bounds = computed<{ min: Date; max: Date }>(() => {
    const bars = overview.value
    if (bars.length === 0) {
      return { min: addMonths(startOfMonth(today), -23), max: endOfMonth(today) }
    }
    return { min: bars[0].start, max: endOfMonth(bars[bars.length - 1].start) }
  })

  /**
   * Правый край пресетов. Выписки импортируются с лагом, поэтому якорь — последний день
   * с данными, а не сегодня: иначе «12 месяцев» упираются в пустой хвост.
   */
  const anchor = computed<Date>(() => (bounds.value.max < today ? bounds.value.max : today))

  function setRange(next: { from: Date; to: Date }): void {
    setWindow(next.from, next.to)
    preset.value = 'CUSTOM'
  }

  function setPreset(value: RangePreset): void {
    preset.value = value
    if (value === 'ALL') {
      setWindow(bounds.value.min, bounds.value.max)
    } else if (typeof value === 'number') {
      const end = anchor.value
      setWindow(maxDate(addMonths(startOfMonth(end), -(value - 1)), bounds.value.min), end)
    }
  }

  /** Присваиваем только при реальном сдвиге — иначе новый Date перезапустит загрузку впустую. */
  function setWindow(nextFrom: Date, nextTo: Date): void {
    if (+nextFrom !== +from.value) from.value = nextFrom
    if (+nextTo !== +to.value) to.value = nextTo
  }

  // ─── Сетка бакетов ─────────────────────────────────────────────────

  /** Гранулярность запроса: календарь всегда дневной, независимо от переключателя сетки. */
  const effectiveGranularity = computed<StatsGranularity>(() =>
    view.value === 'CALENDAR' ? 'DAY' : granularity.value
  )

  /**
   * Запрашиваемое начало: календарь равняется по началу месяца, сетка — по своему бакету,
   * плитки берут окно как есть (бакетов у них нет, округление только соврало бы про период).
   */
  const rangeFrom = computed<Date>(() => {
    if (view.value === 'CALENDAR') return startOfMonth(from.value)
    if (view.value === 'TILES') return from.value
    return bucketStart(from.value, granularity.value)
  })

  /** Запрашиваемый конец: календарь дотягивает месяц до конца, чтобы блок был целым. */
  const rangeTo = computed<Date>(() =>
    view.value === 'CALENDAR' ? endOfMonth(to.value) : to.value
  )

  /**
   * Отрезок, который карта показывает на самом деле: она всегда рисует целые бакеты, поэтому
   * окно «23 июн — 14 нояб» на месячной гранулярности покрывает июнь и ноябрь целиком.
   * Навигатор показывает именно эту пару — иначе подпись окна обещала бы не то, что на карте.
   *
   * Края подрезаны границами данных: недельный бакет может начаться до первой операции, и
   * ручка окна уехала бы за обрез полосы (в этом хвосте данных всё равно нет).
   */
  const effectiveFrom = computed<Date>(() =>
    rangeFrom.value < bounds.value.min ? bounds.value.min : rangeFrom.value
  )

  const effectiveTo = computed<Date>(() => {
    const g = effectiveGranularity.value
    // плитки не округляют окно до бакета — показываем ровно то, что запрошено
    const end = view.value === 'TILES' ? rangeTo.value : addDays(nextBucket(bucketStart(rangeTo.value, g), g), -1)
    return end > bounds.value.max ? bounds.value.max : end
  })

  /** Полная сетка бакетов окна (для календаря — список дней), включая пустые. */
  const periods = computed<Date[]>(() => {
    if (view.value === 'TILES') return []
    const result: Date[] = []
    const g = effectiveGranularity.value
    const last = bucketStart(rangeTo.value, g)
    let current = rangeFrom.value
    while (current <= last) {
      result.push(current)
      current = nextBucket(current, g)
    }
    return result
  })

  // ─── Данные ────────────────────────────────────────────────────────

  const data = shallowRef<HeatmapResponse | null>(null)
  /** Листья карты плиток; своя переменная — форма ответа с тепловой картой не совпадает. */
  const tiles = shallowRef<TreemapResponse | null>(null)
  const loading = shallowRef(false)
  const error = shallowRef<string | null>(null)
  let requestSeq = 0

  /**
   * Сводка «куда делись деньги» за то же окно, что и карта. Отдельный запрос: от вида и
   * гранулярности она не зависит, только от окна и банков.
   */
  const summary = shallowRef<SummaryResponse | null>(null)
  let summarySeq = 0

  async function loadSummary(): Promise<void> {
    const seq = ++summarySeq
    try {
      const response = await fetchSummary({
        dateFrom: isoDate(rangeFrom.value),
        dateTo: isoDate(rangeTo.value),
        bankIds: bankIds.value.length > 0 ? bankIds.value : undefined
      })
      if (seq === summarySeq) summary.value = response
    } catch {
      // сводка — дополнение к карте: её ошибку не показываем поверх ошибки самой карты
      if (seq === summarySeq) summary.value = null
    }
  }

  /** Помесячные итоги за всю историю — фон навигатора и источник границ данных. */
  const overview = shallowRef<OverviewBar[]>([])
  const overviewLoading = shallowRef(false)
  let overviewSeq = 0

  async function load(): Promise<void> {
    const seq = ++requestSeq
    loading.value = true
    error.value = null
    try {
      const window = {
        dateFrom: isoDate(rangeFrom.value),
        dateTo: isoDate(rangeTo.value),
        bankIds: bankIds.value.length > 0 ? bankIds.value : undefined
      }
      if (view.value === 'TILES') {
        // ALL уже сброшен вотчером вида, но сузить тип всё равно надо
        const tileDirection = direction.value === 'CREDIT' ? 'CREDIT' : 'DEBIT'
        const response = await fetchTreemap({ ...window, direction: tileDirection })
        if (seq !== requestSeq) return
        tiles.value = response
      } else {
        const response = await fetchHeatmap({
          ...window,
          direction: direction.value,
          granularity: effectiveGranularity.value
        })
        if (seq !== requestSeq) return
        data.value = response
      }
    } catch (e) {
      if (seq === requestSeq) error.value = errorMessage(e)
    } finally {
      if (seq === requestSeq) loading.value = false
    }
  }

  /**
   * Обзор грузится без границ по датам — это один месячный запрос на всю историю.
   * После него пресет пересчитывается: до загрузки границы данных ещё неизвестны.
   */
  async function loadOverview(): Promise<void> {
    const seq = ++overviewSeq
    overviewLoading.value = true
    try {
      const response = await fetchHeatmap({
        bankIds: bankIds.value.length > 0 ? bankIds.value : undefined,
        direction: direction.value,
        granularity: 'MONTH'
      })
      if (seq !== overviewSeq) return
      overview.value = foldMonths(response)
      if (preset.value !== 'CUSTOM') setPreset(preset.value)
    } catch {
      // Навигатор — вспомогательный контрол: ошибку обзора не показываем, чтобы не
      // перекрывать ошибку самой карты. Пустой обзор просто даёт запасные границы.
      if (seq === overviewSeq) overview.value = []
    } finally {
      if (seq === overviewSeq) overviewLoading.value = false
    }
  }

  // ─── Ожидаемый доход: знаменатель плиток (общий с обзором месяца) ──

  const income = useExpectedIncome()
  const { expectedIncome, incomeSaving, setExpectedIncome, suggestIncome } = income

  /** Настройки нужны только плиткам — тянем их при первом переключении на этот вид. */
  watch(view, v => { if (v === 'TILES') void income.loadSettings() }, { immediate: true })
  watch(income.saveError, e => { if (e) error.value = e })

  /** Длина окна в месяцах — коэффициент экстраполяции месячного дохода на произвольный период. */
  const budgetMonths = computed<number>(() => monthsBetween(rangeFrom.value, rangeTo.value))

  /** Знаменатель площади карты: доход, растянутый на окно. null — доход не задан. */
  const budget = computed<number | null>(() =>
    expectedIncome.value === null ? null : expectedIncome.value * budgetMonths.value
  )

  watch([view, granularity, from, to, direction, bankIds], load, { immediate: true })
  watch([direction, bankIds], loadOverview, { immediate: true })
  // по строкам дат: computed отдаёт новый Date на каждый пересчёт, даже если день тот же
  watch(() => [isoDate(rangeFrom.value), isoDate(rangeTo.value), bankIds.value], loadSummary, { immediate: true })

  return {
    view,
    granularity,
    direction,
    bankIds,
    paletteKey,
    from,
    to,
    preset,
    bounds,
    overview,
    overviewLoading,
    setRange,
    setPreset,
    effectiveGranularity,
    rangeFrom,
    rangeTo,
    effectiveFrom,
    effectiveTo,
    periods,
    data,
    tiles,
    summary,
    expectedIncome,
    incomeSaving,
    setExpectedIncome,
    suggestIncome,
    budget,
    budgetMonths,
    loading,
    error,
    load
  }
}

/** Свёртка ответа карты в помесячный ряд без пропусков (месяцы без операций — нули). */
function foldMonths(response: HeatmapResponse): OverviewBar[] {
  const totals = new Map<string, number>()
  for (const row of response.rows) {
    for (const cell of row.cells) {
      totals.set(cell.periodStart, (totals.get(cell.periodStart) ?? 0) + cell.amount)
    }
  }
  if (totals.size === 0) return []

  const starts = [...totals.keys()].map(parseIsoDate).sort((a, b) => +a - +b)
  const last = starts[starts.length - 1]
  const bars: OverviewBar[] = []
  for (let m = startOfMonth(starts[0]); m <= last; m = addMonths(m, 1)) {
    bars.push({ start: m, amount: totals.get(isoDate(m)) ?? 0 })
  }
  return bars
}

function maxDate(a: Date, b: Date): Date {
  return a >= b ? a : b
}
