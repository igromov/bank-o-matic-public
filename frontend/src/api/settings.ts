import { send } from './transactions'

export interface Settings {
  /**
   * Ожидаемый среднемесячный доход — знаменатель карты плиток; null или 0 снимает настройку
   * (площадь тогда нормируется на сами траты).
   */
  expectedMonthlyIncome: number | null
}

export async function fetchSettings(): Promise<Settings> {
  return send('GET', '/api/settings')
}

/** PUT заменяет настройки целиком — отправлять все поля. */
export async function updateSettings(settings: Settings): Promise<Settings> {
  return send('PUT', '/api/settings', settings)
}
