import { shallowRef } from 'vue'
import { fetchAhead, type AheadResponse } from '../api/plans'
import { errorMessage } from '../utils/errors'

/**
 * Блок «Впереди»: модульный стейт, чтобы любая правка плана (из блока, из панели выбора в ленте)
 * обновляла его без проброса событий. Мутации API возвращают свежий ответ — [apply] кладёт его сюда.
 */
const data = shallowRef<AheadResponse | null>(null)
const loading = shallowRef(false)
const error = shallowRef<string | null>(null)

let seq = 0

async function load() {
  const my = ++seq
  loading.value = true
  try {
    const response = await fetchAhead()
    if (my === seq) {
      data.value = response
      error.value = null
    }
  } catch (e) {
    if (my === seq) error.value = errorMessage(e)
  } finally {
    if (my === seq) loading.value = false
  }
}

/** Выполняет изменение плана и принимает свежий ответ; ошибка остаётся в [error]. */
async function mutate(action: () => Promise<AheadResponse>): Promise<boolean> {
  seq++ // устаревший ответ загрузки не должен затереть этот
  try {
    data.value = await action()
    error.value = null
    return true
  } catch (e) {
    error.value = errorMessage(e)
    return false
  }
}

export function useAhead() {
  return { data, loading, error, load, mutate }
}
