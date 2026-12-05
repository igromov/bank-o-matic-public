package app.bankomatic.deposit.model

import java.math.BigDecimal
import java.time.LocalDate

/** Когда выплачиваются проценты: раз в месяц, в конце срока или как-то иначе (раз в квартал и т.п.). */
enum class InterestPayout { MONTHLY, END, OTHER }

/**
 * Условия вклада или накопительного от банка — из списка счетов в выгрузке. Перезаписываются каждой
 * выгрузкой; ручные поля ([DepositTerms]) главнее, вычисленное по операциям — запасное.
 */
data class BankTerms(
    /** % годовых. */
    val rate: BigDecimal? = null,
    /** Начало текущего срока (у Т-Банка — последнее переоформление). */
    val openedOn: LocalDate? = null,
    val endsOn: LocalDate? = null,
    /** Проценты прибавляются к самому вкладу. */
    val capitalization: Boolean? = null,
    val payout: InterestPayout? = null,
    /** Куда выплачиваются проценты, если не на сам вклад. */
    val payoutAccountId: Long? = null,
    /** Выплачено процентов за всё время. */
    val interest: BigDecimal? = null
)
