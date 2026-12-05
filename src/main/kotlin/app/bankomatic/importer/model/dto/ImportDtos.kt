package app.bankomatic.importer.model.dto

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** NEW — операции ещё нет; CHANGED — есть, но банк отдал её иначе; SAME — ничего не поменялось. */
enum class PreviewStatus { NEW, CHANGED, SAME }

data class PreviewOperationDto(
    val externalId: String,
    val dateTime: LocalDateTime,
    val direction: String,
    val amount: BigDecimal,
    val currency: String,
    val amountRub: BigDecimal,
    val merchant: String?,
    val description: String?,
    val bankCategory: String?,
    /** Вид и категория, которые операция получит (у правленных вручную — останутся прежними). */
    val kind: String,
    val category: String?,
    val status: PreviewStatus,
    /** У CHANGED — что именно поменял банк, по-человечески («банк провёл операцию», «сумма 100 → 120»). */
    val changes: List<String> = emptyList()
)

data class ImportPreviewDto(
    val bankId: String,
    val bankLabel: String,
    val dateFrom: LocalDate?,
    val dateTo: LocalDate?,
    val newCount: Int,
    val changedCount: Int,
    val sameCount: Int,
    /** Счета, которые появятся после импорта. */
    val newAccounts: List<String>,
    /** Счета, которые импорт пометит закрытыми: их нет в списке счетов банка. */
    val closingAccounts: List<String>,
    /** Остатки из списка счетов банка — запишутся при импорте. */
    val balances: List<BalanceDto>,
    /** Условия вкладов от банка, которые поменяются (у новых — все). */
    val terms: List<TermsChangeDto>,
    val skipped: Map<String, Int>,
    val warnings: List<String>,
    val operations: List<PreviewOperationDto>
)

/** Докуда загружен банк: последняя операция и последний снимок остатков. */
data class BankSyncDto(
    val bankId: String,
    val lastOperation: LocalDate?,
    val balanceAt: LocalDateTime?,
    /** Есть открытые счета: по такому банку свежесть данных имеет смысл. */
    val active: Boolean
)

/** Изменения условий вклада: «ставка 13,69 → 12 %», «окончание 09.11.2026». */
data class TermsChangeDto(
    val account: String,
    val changes: List<String>
)

/** Остаток счёта из выгрузки. */
data class BalanceDto(
    val account: String,
    val type: String,
    val currency: String,
    /** В валюте счёта; у кредитки долг со знаком минус. */
    val balance: BigDecimal,
    val creditLimit: BigDecimal?,
    /** Остаток прошлой выгрузки — для сравнения. */
    val previous: BigDecimal?,
    /**
     * Насколько остаток банка расходится с «прошлый остаток + операции между выгрузками»; null —
     * сходится или сверять не с чем. Расхождение — пропущенные или ещё не проведённые операции.
     */
    val mismatch: BigDecimal?
)

data class ImportResultDto(
    val bankId: String,
    val bankLabel: String,
    val dateFrom: LocalDate?,
    val dateTo: LocalDate?,
    val inserted: Int,
    val updated: Int,
    val unchanged: Int,
    /** Счета, помеченные закрытыми. */
    val closedAccounts: List<String>,
    /** Сколько остатков записано. */
    val balances: Int,
    val skipped: Map<String, Int>,
    val warnings: List<String>
)
