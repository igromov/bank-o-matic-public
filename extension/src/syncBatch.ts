export const partKey = (runId: string, index: number) => `part:${runId}:${index}`

/** Только ошибки входа: сбои сети и изменения API требуют внимания, а не вечных повторов. */
export function needsLogin(error: string): boolean {
  return /HTTP (401|403)\b|войдите|вошли в кабинет|нет входа|NO_BANK_AUTH|UNAUTHENTICATED|UNAUTHORIZED|INVALID_SESSION|SESSION_EXPIRED|AUTHENTICATION_REQUIRED|INSUFFICIENT_PRIVILEGES|сессия не обновляется/i.test(error)
}
