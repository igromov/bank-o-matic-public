package app.bankomatic.importer.model

import app.bankomatic.account.model.Account
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.deposit.model.InterestPayout
import app.bankomatic.shared.Direction
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

/** Результат разбора одного файла банка. */
data class ParsedBatch(
    val accounts: List<ParsedAccount>,
    val operations: List<ParsedOperation>,
    /** Пропущенные адаптером операции: причина → сколько (отклонённые, в обработке и т.п.). */
    val skipped: Map<String, Int> = emptyMap(),
    /** Что стоит показать пользователю после разбора (валюта без рублёвого эквивалента и т.п.). */
    val warnings: List<String> = emptyList(),
    /**
     * [accounts] — полный список действующих счетов банка (выгрузка расширением): названия, типы
     * и даты берутся из него, а счёт банка, которого в списке нет, — закрыт. false — счета
     * угаданы по операциям (Яндекс, Озон, части выгрузки Т-Банка за старые годы).
     */
    val accountList: Boolean = false,
    /** Момент выгрузки — к нему относятся остатки [ParsedAccount.balance]. */
    val exportedAt: Instant? = null,
    /**
     * Карты из списка банка, включая привязанные карты других банков (Т-Банк: `ExternalAccount`).
     * Карты, которые видны только в операциях своих счетов, импорт добавит сам — по [ParsedOperation.card].
     */
    val cards: List<ParsedCard> = emptyList()
)

/**
 * Тип счёта после этого файла: из списка банка — как скажет банк, иначе — сохранённый, у нового
 * (в превью его ещё нет в БД) — угаданный по операциям.
 */
fun ParsedBatch.accountTypes(known: Map<String, Account>): Map<String, AccountType> =
    accounts.associate { it.externalId to it.type } +
        known.mapValues { it.value.type } +
        accounts.filter { it.listed }.associate { it.externalId to it.type }

/** Карта из списка карт банка. */
data class ParsedCard(
    /** В виде [app.bankomatic.shared.CardMask]. */
    val mask: String,
    /** Банк-эмитент: для своих карт — сам банк, для привязанной карты другого банка — тот банк. */
    val bankId: String,
    /** Свой счёт этого банка; null — карта другого банка. */
    val accountExternalId: String?,
    val holder: String? = null,
    /** false — карта второго владельца совместного счёта. */
    val mine: Boolean = true,
    val paymentSystem: String? = null,
    val expiresOn: LocalDate? = null
)

data class ParsedAccount(
    val externalId: String,
    val name: String,
    val currency: String,
    val type: AccountType = AccountType.CURRENT,
    val openedOn: LocalDate? = null,
    /**
     * Счёт из списка счетов банка (название, тип и даты — от банка). false — угадан по операциям:
     * в выгрузке со списком это счёт, которого в списке нет, то есть закрытый.
     */
    val listed: Boolean = false,
    /** Банк сам сказал, что счёт закрыт (у АТБ `closeDate`). */
    val closedOn: LocalDate? = null,
    /** Остаток в валюте счёта на [ParsedBatch.exportedAt]; у кредитки долг со знаком минус. */
    val balance: BigDecimal? = null,
    val creditLimit: BigDecimal? = null,
    /** Условия вклада или накопительного от банка; null — банк их не отдаёт. */
    val terms: ParsedTerms? = null
)

/**
 * Условия вклада из списка счетов банка. Счёт выплаты процентов — внешний id своего счёта:
 * импорт сам найдёт его в БД.
 */
data class ParsedTerms(
    val rate: BigDecimal? = null,
    val openedOn: LocalDate? = null,
    val endsOn: LocalDate? = null,
    val capitalization: Boolean? = null,
    val payout: InterestPayout? = null,
    val payoutAccountExternalId: String? = null,
    val interest: BigDecimal? = null
)

/**
 * Операция в общем для всех банков виде. Всё, что банк знает сверх этого, лежит в [raw]
 * и показывается в карточке операции как есть.
 */
data class ParsedOperation(
    val externalId: String,
    val authId: String?,
    val accountExternalId: String,
    val dateTime: LocalDateTime,
    val direction: Direction,
    /** В валюте счёта, положительная. */
    val amount: BigDecimal,
    val currency: String,
    /** Рублёвый эквивалент на дату операции. */
    val amountRub: BigDecimal,
    val merchant: String?,
    val description: String?,
    val mcc: String?,
    val bankCategory: String?,
    val bankHint: BankHint?,
    /** Банк на той стороне перевода себе (id из [app.bankomatic.shared.Banks] или название). */
    val counterpartyBank: String?,
    val raw: JsonNode,
    /**
     * Проценты по другому своему счёту (внешний id вклада): БСПБ выплачивает проценты срочного вклада
     * на накопительный. null — проценты самого счёта или не проценты.
     */
    val interestAccountExternalId: String? = null,
    /** Своя карта, которой сделана операция ([app.bankomatic.shared.CardMask]). */
    val card: String? = null,
    /** Карта на той стороне перевода — маска или только последние 4 цифры. */
    val counterpartyCard: String? = null,
    /** Счёт на той стороне в этом же банке (внешний id) — у Т-Банка у переводов между счетами. */
    val counterpartyAccount: String? = null
)
