package app.bankomatic.transaction.group.model.dto

import app.bankomatic.transaction.model.dto.TransactionDto
import java.time.LocalDateTime

data class TransactionGroupDto(
    val id: Long,
    val category: String?,
    val merchant: String?,
    val note: String?,
    val createdAt: LocalDateTime
)

/**
 * Сплит из выбранных операций. Без [category] берётся категория самой крупной траты группы —
 * обычно это и есть общий счёт, а остальные — возвраты от друзей.
 */
data class CreateGroupRequest(
    val transactionIds: List<Long>,
    val category: String? = null,
    val note: String? = null
)

data class UpdateGroupCategoryRequest(val category: String?)

/**
 * Подсказка помощника сплита для траты [bill]: другие чеки того же места в тот же вечер и
 * входящие переводы людей за следующие дни. [preselected] — то, что скорее всего относится к
 * счёту (чеки места и переводы в первые сутки); остальное пользователь отмечает сам.
 */
data class SplitSuggestionDto(
    val bill: TransactionDto,
    val sameMerchant: List<TransactionDto>,
    val transfers: List<TransactionDto>,
    val preselected: List<Long>
)

data class GroupDetailDto(
    val group: TransactionGroupDto,
    val members: List<TransactionDto>
)
