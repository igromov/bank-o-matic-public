package app.bankomatic.transaction.model.dto

/**
 * Смена категории операции. Вид следует из категории (у каждой категории он один).
 * rememberMerchant = true — запомнить для получателя: категория применится ко всем его
 * операциям, кроме правленных вручную, и к будущим импортам.
 */
data class ClassifyRequest(
    val category: String,
    val rememberMerchant: Boolean = false
)

data class BulkClassifyRequest(
    val ids: List<Long>,
    val category: String
)

data class UpdateNoteRequest(val note: String?)

data class DeleteTransactionsRequest(val ids: List<Long>)

data class TransactionRawDto(
    val id: Long,
    val bankId: String,
    val externalId: String,
    /** Операция ровно в том виде, в каком её отдал банк. */
    val raw: Any?
)

data class ClassifyResultDto(
    /** Сколько операций получили новую категорию (больше одной — при «запомнить для получателя»). */
    val updated: Int,
    val row: TransactionDto?
)
