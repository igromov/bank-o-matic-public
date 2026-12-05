package app.bankomatic.category.model

import app.bankomatic.account.model.AccountType
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import java.time.LocalDateTime

/**
 * Явный маркер банка, который не надо угадывать по суммам:
 * - SELF / DEPOSIT / INVEST — перемещение своих денег (себе, на вклад, брокеру);
 * - TOP_UP — пополнение с карты другого банка («Пополнение через Сбербанк»): деньги пришли
 *   извне учитываемых счетов, это доход, даже если банк записал операцию в «Переводы».
 * - REFUND — возврат покупки, уменьшающий траты даже без категории банка.
 */
enum class BankHint { SELF, DEPOSIT, INVEST, TOP_UP, REFUND }

/** Откуда у операции вид и категория. MANUAL автоматика не трогает никогда. */
enum class ClassSource { BANK, RULE, MANUAL }

data class Classification(val kind: Kind, val category: String?, val source: ClassSource)

/** Что классификатор знает об операции — всё сохранено на строке: пересчитать можно без файла банка. */
data class ClassifierFacts(
    val direction: Direction,
    val bankCategory: String?,
    val bankHint: BankHint?,
    /** Тип счёта операции. */
    val accountType: AccountType = AccountType.CURRENT,
    /** Тип своего счёта на той стороне перевода; null — банк счёт не назвал или он не наш. */
    val counterpartyAccountType: AccountType? = null,
    /** На той стороне перевода — своя карта (например, Райффайзена, привязанная в Т-Банке). */
    val ownCard: Boolean = false
)

/** Запомненный получатель: вид и категория для всех его операций. */
data class MerchantRule(
    val merchantKey: String,
    val kind: Kind,
    val category: String?,
    val createdAt: LocalDateTime
)
