package app.bankomatic.transaction.model.dto

import app.bankomatic.shared.Kind
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Фильтры ленты. Применяются к строке, которую видит пользователь: у сплита — к строке-агрегату
 * (его категория, получатель, нетто-сумма).
 */
data class TransactionFilters(
    /** Подстрока в получателе, описании или заметке. */
    val searchText: String? = null,
    val bankIds: List<String>? = null,
    val kinds: List<Kind>? = null,
    val dateFrom: LocalDate? = null,
    val dateTo: LocalDate? = null,
    /** Границы по рублёвой сумме. */
    val amountMin: BigDecimal? = null,
    val amountMax: BigDecimal? = null,
    val categories: List<String>? = null,
    /** true — только операции без категории. */
    val noCategory: Boolean? = null,
    /**
     * Точное совпадение с ключом получателя — тем же, по которому сложены плитки: drill-down
     * плитки обязан показать ровно её операции, без соседей по подстроке.
     */
    val merchant: String? = null,
    /** Только операции, привязанные к этому плану. */
    val planId: Long? = null,
    /** true — только операции, не привязанные ни к какому плану. */
    val noPlan: Boolean? = null
)

enum class FeedSortField { DATE_TIME, AMOUNT }
enum class FeedSortOrder { ASC, DESC }

/** Keyset-курсор: значения сортовых ключей последней строки страницы. Клиенту непрозрачен. */
data class FeedCursor(
    val dateTime: LocalDateTime? = null,
    val amount: BigDecimal? = null,
    val id: Long = 0
)

data class TransactionSearchRequest(
    val filters: TransactionFilters? = null,
    val sortField: FeedSortField = FeedSortField.DATE_TIME,
    val sortOrder: FeedSortOrder = FeedSortOrder.DESC,
    val cursor: FeedCursor? = null,
    val limit: Int = 150
)

data class TransactionSearchResponse(
    val rows: List<TransactionDto>,
    /** null — данных больше нет. */
    val nextCursor: FeedCursor?,
    /** Только на первой странице. */
    val total: Int? = null,
    /** Трат и доходов без категории под теми же фильтрами; только на первой странице. */
    val totalUncategorized: Int? = null
)
