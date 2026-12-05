import { computed, shallowRef } from 'vue'
import type { Transaction } from '../api/transactions'
import { createGroup, deleteGroup, fetchGroupDetail, type GroupDetail } from '../api/groups'
import { errorMessage } from '../utils/errors'

/**
 * Сплиты в ленте: сплит — одна строка (isAggregate), участники видны только в popup по клику.
 * Здесь — выбор операций для сплита, создание/разгруппировка и загрузка popup.
 */
export function useTransactionGroups(options: {
  onChanged: () => void | Promise<void>
  onError: (message: string) => void
}) {
  const selectedTransactions = shallowRef<Transaction[]>([])
  const showGroupDialog = shallowRef(false)
  const grouping = shallowRef(false)

  // Popup участников сплита (read-only).
  const groupDetail = shallowRef<GroupDetail | null>(null)
  const showGroupPopup = shallowRef(false)
  const loadingDetail = shallowRef(false)

  // Сплит — из 2+ операций, ни одна из которых не сплит и не перемещение своих денег.
  const canGroup = computed(() => {
    const sel = selectedTransactions.value
    return sel.length >= 2 && sel.every(t => !t.isAggregate && t.kind !== 'TRANSFER')
  })

  function openGroupDialog() {
    showGroupDialog.value = true
  }

  async function confirmGroup(note: string, category: string | null) {
    grouping.value = true
    try {
      const ids = selectedTransactions.value.map(t => t.id)
      await createGroup(ids, category, note.trim() || null)
      showGroupDialog.value = false
      selectedTransactions.value = []
      await options.onChanged()
    } catch (e) {
      options.onError(errorMessage(e))
    } finally {
      grouping.value = false
    }
  }

  async function ungroup(groupId: number) {
    try {
      await deleteGroup(groupId)
      showGroupPopup.value = false
      selectedTransactions.value = []
      await options.onChanged()
    } catch (e) {
      options.onError(errorMessage(e))
    }
  }

  async function openGroup(groupId: number) {
    loadingDetail.value = true
    groupDetail.value = null
    showGroupPopup.value = true
    try {
      groupDetail.value = await fetchGroupDetail(groupId)
    } catch (e) {
      options.onError(errorMessage(e))
      showGroupPopup.value = false
    } finally {
      loadingDetail.value = false
    }
  }

  return {
    selectedTransactions, showGroupDialog, grouping, canGroup,
    groupDetail, showGroupPopup, loadingDetail,
    openGroupDialog, confirmGroup, ungroup, openGroup
  }
}
