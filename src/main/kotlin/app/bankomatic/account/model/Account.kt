package app.bankomatic.account.model

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * CURRENT — карта/текущий счёт; DEPOSIT — срочный вклад; SAVING — накопительный (как вклад, но
 * снять можно в любой момент); CREDIT — кредитка; JOINT — совместный счёт: деньги, переведённые
 * туда, уже общие — перевод на него трата, а операции самого счёта в траты не идут.
 */
enum class AccountType { CURRENT, DEPOSIT, SAVING, CREDIT, JOINT }

data class Account(
    val id: Long,
    val bankId: String,
    val externalId: String,
    val name: String,
    val currency: String,
    val type: AccountType,
    val openedOn: LocalDate? = null,
    val closedOn: LocalDate? = null,
    /** Последний снимок остатка из списка счетов банка; null — банк остатков не отдаёт. */
    val balance: BigDecimal? = null,
    val balanceRub: BigDecimal? = null,
    val creditLimit: BigDecimal? = null,
    val balanceAt: LocalDateTime? = null
)

/** Деньги «отложены» — вклад или накопительный: в сводке перевод на них — «в т.ч. на вклады». */
val AccountType.isSavings: Boolean get() = this == AccountType.DEPOSIT || this == AccountType.SAVING
