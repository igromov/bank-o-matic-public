import { shallowRef, watch, onScopeDispose } from 'vue'
import { fetchPace, type PaceResponse } from '../api/overview'
import { useTransactionDetails } from './useTransactionDetails'
import { errorMessage } from '../utils/errors'

/** Загрузка месяца с защитой от запоздалых ответов и обновлением после правки операций. */
export function useSpendingPace(month: () => string | null) {
  const data = shallowRef<PaceResponse | null>(null)
  const loading = shallowRef(false)
  const error = shallowRef<string | null>(null)
  let sequence = 0
  async function reload() {
    const request = ++sequence
    loading.value = true
    error.value = null
    data.value = null
    try {
      const result = await fetchPace({ month: month() })
      if (request === sequence) data.value = result
    } catch (cause) {
      if (request === sequence) error.value = errorMessage(cause)
    } finally {
      if (request === sequence) loading.value = false
    }
  }
  const details = useTransactionDetails()
  watch(details.patched, patch => {
    if (patch && ('category' in patch || 'kind' in patch)) void reload()
  })
  watch([month, details.structureChanged], () => void reload(), { immediate: true })
  onScopeDispose(() => { sequence++ })
  return { data, loading, error, reload }
}
