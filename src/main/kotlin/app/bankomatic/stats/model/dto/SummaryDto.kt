package app.bankomatic.stats.model.dto

import java.math.BigDecimal
import java.time.LocalDate

data class SummaryRequest(
    val dateFrom: LocalDate? = null,
    val dateTo: LocalDate? = null,
    val bankIds: List<String>? = null
)

/**
 * Переводы себе с одним банком «вне учёта» — его счета не загружены, поэтому деньги оттуда
 * не доход и не пропажа, а приток со своих счетов (и наоборот).
 */
data class OwnBankFlowDto(
    val bank: String,
    val label: String,
    /** Пришло оттуда (≥ 0). */
    val inflow: BigDecimal,
    /** Ушло туда (≥ 0). */
    val outflow: BigDecimal
)

/**
 * Куда делись деньги за период — по учитываемым счетам:
 * доходы + приток со своих счетов вне учёта − траты − отток на них = изменение остатков.
 * Переводы между учитываемыми счетами (в том числе на вклады) в сумме дают ноль и в итог не
 * входят; [toDeposits] показан отдельно, чтобы было видно, сколько отложено.
 */
data class SummaryResponse(
    val income: BigDecimal,
    val expense: BigDecimal,
    val ownInflow: BigDecimal,
    val ownOutflow: BigDecimal,
    val ownBanks: List<OwnBankFlowDto>,
    /** Чистое движение с карт на вклады: плюс — положено, минус — снято/закрыто. */
    val toDeposits: BigDecimal,
    val balanceChange: BigDecimal
)
