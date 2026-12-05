package app.bankomatic.deposit.model

import java.math.BigDecimal
import java.time.LocalDate

/** Условия вклада, введённые руками: всё необязательное — то, что видно из операций, берётся оттуда. */
data class DepositTerms(
    val accountId: Long,
    /** % годовых — вместо вычисленной по начислениям. */
    val rate: BigDecimal? = null,
    /** Начало текущего срока — вместо видного по операциям. */
    val openedOn: LocalDate? = null,
    val endsOn: LocalDate? = null,
    /** null — как видно по начислениям. */
    val capitalization: Boolean? = null,
    val note: String? = null
)
