import { shallowRef, onScopeDispose } from 'vue'
import type { FeedCursor, Transaction, TransactionSearchRequest } from '../api/transactions'
import { searchTransactions } from '../api/transactions'
import { errorMessage } from '../utils/errors'

/**
 * Бесконечная лента транзакций поверх POST /api/transactions/search (keyset-пагинация).
 *
 * Использование: представление держит свои фильтры и описывает их в buildRequest();
 * при изменении фильтров зовёт reload() (или reloadDebounced() для текстовых),
 * а onLazyLoad передаётся в virtualScrollerOptions DataTable.
 */
export function useTransactionFeed(options: {
  buildRequest: () => Omit<TransactionSearchRequest, 'cursor' | 'limit'>
  pageSize?: number
  onError?: (message: string) => void
}) {
  const pageSize = options.pageSize ?? 150
  /** За сколько строк до конца загруженного начинаем тянуть следующую страницу. */
  const prefetchThreshold = 40

  const rows = shallowRef<Transaction[]>([])
  const total = shallowRef<number | null>(null)
  const totalUncategorized = shallowRef<number | null>(null)
  const loading = shallowRef(false)
  const loadingMore = shallowRef(false)

  let nextCursor: FeedCursor | null = null
  let requestSeq = 0
  let debounceTimer: ReturnType<typeof setTimeout> | null = null

  async function fetchPage(cursor: FeedCursor | null): Promise<void> {
    const seq = ++requestSeq
    const isFirstPage = cursor === null
    if (isFirstPage) loading.value = true
    else loadingMore.value = true
    try {
      const response = await searchTransactions({
        ...options.buildRequest(),
        cursor,
        limit: pageSize
      })
      if (seq !== requestSeq) return // пришёл устаревший ответ — фильтры уже поменялись
      nextCursor = response.nextCursor
      if (isFirstPage) {
        rows.value = response.rows
        total.value = response.total
        totalUncategorized.value = response.totalUncategorized
      } else {
        rows.value = [...rows.value, ...response.rows]
      }
    } catch (e) {
      if (seq === requestSeq) options.onError?.(errorMessage(e))
    } finally {
      if (seq === requestSeq) {
        loading.value = false
        loadingMore.value = false
      }
    }
  }

  function reload(): Promise<void> {
    if (debounceTimer) { clearTimeout(debounceTimer); debounceTimer = null }
    nextCursor = null
    return fetchPage(null)
  }

  function reloadDebounced(delayMs = 300): void {
    if (debounceTimer) clearTimeout(debounceTimer)
    debounceTimer = setTimeout(() => { debounceTimer = null; reload() }, delayMs)
  }

  function loadMore(): Promise<void> {
    if (loading.value || loadingMore.value || nextCursor === null) return Promise.resolve()
    return fetchPage(nextCursor)
  }

  /**
   * Грузит страницы подряд, пока predicate не найдёт строку среди загруженных,
   * либо фид не исчерпается. Возвращает индекс найденной строки в rows или -1,
   * если строки в фиде нет.
   *
   * Используется для «показать в общем списке»: сбрасываем фильтры, reload(),
   * затем докручиваем фид до искомой транзакции, как будто пользователь долистал.
   * Вызывать только после reload().
   */
  async function loadUntil(predicate: (row: Transaction) => boolean): Promise<number> {
    while (true) {
      const idx = rows.value.findIndex(predicate)
      if (idx !== -1) return idx
      if (nextCursor === null) return -1
      const before = rows.value.length
      await loadMore()
      // Не сдвинулись (ошибка запроса / устаревший ответ) — выходим, чтобы не зациклиться.
      if (rows.value.length === before) return -1
    }
  }

  /** Обработчик lazy-события VirtualScroller: догружаем при приближении к концу. */
  function onLazyLoad(event: { first: number; last: number }): void {
    if (event.last >= rows.value.length - prefetchThreshold) loadMore()
  }

  onScopeDispose(() => {
    if (debounceTimer) clearTimeout(debounceTimer)
    requestSeq++ // отменяет обработку ответов в полёте
  })

  return { rows, total, totalUncategorized, loading, loadingMore, reload, reloadDebounced, loadMore, loadUntil, onLazyLoad }
}
