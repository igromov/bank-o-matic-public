import { shallowRef } from 'vue'
import { fetchTransactionRaw, type Transaction, type TransactionRaw } from '../api/transactions'
import { errorMessage } from '../utils/errors'

/**
 * Модульный (глобальный) стейт карточки операции.
 * Один диалог смонтирован в App.vue; любая таблица/строка вызывает `open(tx)` —
 * карточка показывается поверх всего приложения (без проброса emit-ов через каждую таблицу).
 *
 * Карточка не только показывает, но и правит (категория, заметка). Чтобы таблица под ней
 * не перезагружала фид (это сбросило бы скролл), правка публикуется в [patched] —
 * представление подписывается и патчит свою строку на месте.
 */
const visible = shallowRef(false)
const summary = shallowRef<Transaction | null>(null)
const raw = shallowRef<TransactionRaw | null>(null)
const loading = shallowRef(false)
const error = shallowRef<string | null>(null)

/**
 * Состав ленты изменился (из карточки собран сплит): строки не патчатся, а перезагружаются.
 * Счётчик — просто повод для watch.
 */
const structureChanged = shallowRef(0)

/** Последняя правка из карточки: `{id, ...изменённые поля}`. Меняется на каждое сохранение. */
const patched = shallowRef<Partial<Transaction> & { id: number } | null>(null)

let token = 0

async function open(tx: Transaction) {
  summary.value = tx
  raw.value = null
  error.value = null
  visible.value = true
  // Синтетический агрегат группы не приходит из банка — сырых данных нет.
  if (tx.isAggregate) return
  loading.value = true
  const my = ++token
  try {
    const result = await fetchTransactionRaw(tx.id)
    if (my !== token) return
    raw.value = result
  } catch (e) {
    if (my !== token) return
    error.value = errorMessage(e)
  } finally {
    if (my === token) loading.value = false
  }
}

/** Применяет сохранённую правку к открытой карточке и публикует её наружу. */
function applyPatch(patch: Partial<Transaction>) {
  const current = summary.value
  if (!current) return
  summary.value = { ...current, ...patch }
  patched.value = { ...patch, id: current.id }
}

function close() {
  visible.value = false
}

function notifyStructureChanged() {
  structureChanged.value++
}

export function useTransactionDetails() {
  return { visible, summary, raw, loading, error, patched, structureChanged, open, close, applyPatch, notifyStructureChanged }
}
