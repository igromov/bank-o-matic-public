import { shallowRef } from 'vue'
import type { Settings } from '../api/settings'
import { fetchSettings, updateSettings } from '../api/settings'
import { fetchHeatmap } from '../api/stats'
import { errorMessage } from '../utils/errors'

/**
 * Ожидаемый среднемесячный доход — знаменатель плиток на карте трат и в обзоре месяца.
 * Модульный стейт: правка на одной странице сразу видна на другой.
 */
const expectedIncome = shallowRef<number | null>(null)
const incomeSaving = shallowRef(false)
const saveError = shallowRef<string | null>(null)
let loadedSettings: Settings | null = null
let loading: Promise<void> | null = null
let saveTimer: ReturnType<typeof setTimeout> | null = null

/** Настройки тянем один раз на приложение; без них плитки просто нормируются на траты. */
function loadSettings(): Promise<void> {
  if (loadedSettings) return Promise.resolve()
  loading ??= fetchSettings()
    .then(settings => {
      loadedSettings = settings
      expectedIncome.value = settings.expectedMonthlyIncome
    })
    .catch(() => {
      // Доход — не обязательное условие: ошибку настроек не показываем поверх страницы.
      loading = null
    })
  return loading
}

function setExpectedIncome(value: number | null): void {
  const next = value !== null && value > 0 ? value : null
  if (next === expectedIncome.value) return
  expectedIncome.value = next

  // Доход правят стрелками и с клавиатуры — сохраняем после паузы, а не на каждый шаг.
  if (saveTimer) clearTimeout(saveTimer)
  saveTimer = setTimeout(async () => {
    incomeSaving.value = true
    saveError.value = null
    try {
      loadedSettings = await updateSettings({ expectedMonthlyIncome: next })
    } catch (e) {
      saveError.value = errorMessage(e)
    } finally {
      incomeSaving.value = false
    }
  }, 600)
}

/**
 * Подсказка «из данных»: медианный месячный доход за последние 6 месяцев с поступлениями.
 * Медиана, а не среднее — одна премия или возврат иначе задерут планку на весь год.
 */
async function suggestIncome(): Promise<number | null> {
  const response = await fetchHeatmap({ direction: 'CREDIT', granularity: 'MONTH' })
  const totals = new Map<string, number>()
  for (const row of response.rows) {
    for (const cell of row.cells) totals.set(cell.periodStart, (totals.get(cell.periodStart) ?? 0) + cell.amount)
  }
  const amounts = [...totals.entries()]
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([, amount]) => amount)
    .filter(amount => amount > 0)
    .slice(-6)
    .sort((a, b) => a - b)
  if (amounts.length === 0) return null
  const middle = Math.floor(amounts.length / 2)
  return amounts.length % 2 === 1 ? amounts[middle] : (amounts[middle - 1] + amounts[middle]) / 2
}

export function useExpectedIncome() {
  return { expectedIncome, incomeSaving, saveError, loadSettings, setExpectedIncome, suggestIncome }
}
