package app.bankomatic.importer.adapter.atb

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.importer.adapter.BankAdapter
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.adapter.decimal
import app.bankomatic.importer.adapter.text
import app.bankomatic.importer.model.ParsedAccount
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedCard
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.shared.Banks
import app.bankomatic.shared.CardMask
import app.bankomatic.shared.Direction
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.ZoneId

private val log = KotlinLogging.logger {}

/**
 * АТБ (Азиатско-Тихоокеанский банк): выгрузка расширением (`bank-o-matic/atb-feed`) — ответы
 * шлюза кабинета `mobile.atb.su/atb-gateway/mobile` как есть:
 *
 * ```
 * { "accounts": [ /dcrd-orchestrator/accounts: { "accountId", "number", "currency", "amount",
 *                 "openDate", "closeDate", "cardFlag", "isSavingsAccount" } ],
 *   "cards":    [ /dcrd/v2/cards: { "cardId", "maskCardNumber", "balance", "currency",
 *                 "accountNumber", "isCreditCard", "creditLimit", "totalDebt" } ],
 *   "operations": /api/msfl/v3/operations — { "operationsPerDates": [ { "operations": [ … ] } ] } }
 * ```
 *
 * Счета — все, с остатками и датой закрытия; счёт карты (`cardFlag`) не заводится: операции идут
 * по самой карте, остаток у неё же. Продукт операции (`productId`) — карта (`cardId`) или счёт.
 * Конвертация между ними — две строки с одним `id` (списание со счёта и зачисление на карту),
 * поэтому наш id — `id` + `productId`. Суммы: `transactionAmount` — в валюте продукта,
 * `nationalAmount` — рубли банка на дату операции.
 *
 * Категории банка бесполезны: все покупки — «Гипермаркеты» с MCC 5399, поэтому покупки идут
 * без категории (её задаёт запомненный получатель).
 */
@Component
class AtbJsonAdapter(
    @Value("\${app.timezone}") timezone: String
) : BankAdapter {

    override val bankId = "atb"
    override val label = "АТБ"

    private val zone: ZoneId = ZoneId.of(timezone)

    override fun supports(root: JsonNode): Boolean = root.text("format") == FORMAT

    override fun parse(root: JsonNode, context: ImportContext): ParsedBatch {
        val skipped = mutableMapOf<String, Int>()
        val accounts = listedAccounts(root)
        val feed = root.get("operations")

        val operations = mutableListOf<ParsedOperation>()
        for (op in feed?.get("operationsPerDates")?.values().orEmpty().flatMap { it.get("operations")?.values().orEmpty() }) {
            val status = op.text("status")
            if (status != PROCESSED) {
                skipped.merge("не проведена (статус ${status ?: "—"})", 1, Int::plus)
                continue
            }
            val parsed = parseOperation(op)
            if (parsed == null) {
                skipped.merge("без суммы или продукта", 1, Int::plus)
                continue
            }
            operations += parsed
            // Продукт, которого нет в справочнике ответа, — заводим по самой операции.
            accounts.getOrPut(parsed.accountExternalId) {
                val name = op.text("maskCardNumber")?.let { "карта ··${last4(it)}" } ?: "счёт ${parsed.accountExternalId}"
                account(parsed.accountExternalId, name, parsed.currency)
            }
        }

        log.debug { "АТБ: разобрано ${operations.size}, пропущено $skipped" }
        return ParsedBatch(
            accounts = accounts.values.toList(),
            operations = operations,
            skipped = skipped,
            accountList = true,
            exportedAt = root.text("exportedAt")?.let { Instant.parse(it) },
            cards = cards(root)
        )
    }

    /** Карты — они же счета (`cardId`); срок «08/29» — до конца месяца. */
    private fun cards(root: JsonNode): List<ParsedCard> = root.get("cards")?.values().orEmpty().mapNotNull { card ->
        ParsedCard(
            mask = CardMask.of(card.text("maskCardNumber")) ?: return@mapNotNull null,
            bankId = bankId,
            accountExternalId = card.text("cardId"),
            paymentSystem = card.text("paymentSystemType"),
            expiresOn = card.text("expDate")?.let { runCatching { YearMonth.parse(it, EXPIRY).atEndOfMonth() }.getOrNull() }
        )
    }

    /**
     * Карты и счета банка. Карта берёт даты у своего счёта (по номеру); у кредитки остаток — долг
     * со знаком минус.
     */
    private fun listedAccounts(root: JsonNode): LinkedHashMap<String, ParsedAccount> {
        val accounts = linkedMapOf<String, ParsedAccount>()
        val byNumber = root.get("accounts")?.values().orEmpty().associateBy { it.text("number") }
        for (card in root.get("cards")?.values().orEmpty()) {
            val id = card.text("cardId") ?: continue
            val cardAccount = byNumber[card.text("accountNumber")]
            val credit = card.get("isCreditCard")?.asBoolean(false) == true
            val balance = if (credit) card.decimal("totalDebt")?.negate() ?: card.decimal("balance") else card.decimal("balance")
            accounts[id] = ParsedAccount(
                externalId = id,
                name = "$label, карта ··${last4(card.text("maskCardNumber"))}",
                currency = card.text("currency") ?: RUB,
                type = if (credit) AccountType.CREDIT else AccountType.CURRENT,
                openedOn = cardAccount?.text("openDate")?.let(LocalDate::parse),
                closedOn = cardAccount?.text("closeDate")?.let(LocalDate::parse),
                listed = true,
                balance = balance,
                creditLimit = card.decimal("creditLimit").takeIf { credit }
            )
        }
        for (acc in root.get("accounts")?.values().orEmpty()) {
            if (acc.get("cardFlag")?.asBoolean(false) == true) continue
            val id = acc.text("accountId") ?: continue
            val savings = acc.get("isSavingsAccount")?.asBoolean(false) == true
            accounts[id] = ParsedAccount(
                externalId = id,
                name = "$label, ${if (savings) "накопительный" else "счёт"} ··${last4(acc.text("number"))}",
                currency = acc.text("currency") ?: RUB,
                type = if (savings) AccountType.SAVING else AccountType.CURRENT,
                openedOn = acc.text("openDate")?.let(LocalDate::parse),
                closedOn = acc.text("closeDate")?.let(LocalDate::parse),
                listed = true,
                balance = acc.decimal("amount")
            )
        }
        return accounts
    }

    private fun parseOperation(op: JsonNode): ParsedOperation? {
        val id = op.text("id") ?: return null
        val productId = op.text("productId") ?: return null
        val amount = op.get("transactionAmount")?.decimal("amount") ?: return null
        val currency = op.get("transactionAmount")?.text("currency") ?: return null
        val amountRub = op.get("nationalAmount")?.decimal("amount") ?: return null
        val date = op.text("transactionDate") ?: op.text("operationDate") ?: return null

        val direction = if (op.text("changeType") == INCREASE) Direction.CREDIT else Direction.DEBIT
        val operationType = op.text("operationType")
        val name = clean(op.text("name"))
        val self = operationType == ME2ME || op.text("category") == OWN_ACCOUNTS
        // У конвертации банк той стороны — сам АТБ, у СБП себе — банк отправителя/получателя.
        val counterpartyBank = when {
            !self -> null
            operationType == ME2ME -> clean(op.text("corrBank"))?.let { Banks.idByName(it) }
            else -> bankId
        }
        val purchase = operationType == PAY_SERVICE

        val merchant = when {
            purchase -> clean(op.text("title")) ?: name
            self -> {
                val bank = counterpartyBank?.let(Banks::label) ?: "другой банк"
                when {
                    operationType != ME2ME -> name
                    direction == Direction.DEBIT -> "Себе → $bank"
                    else -> "Себе ← $bank"
                }
            }
            name == FEE -> label
            else -> clean(op.text("corrName")) ?: name
        }
        val bankCategory = when {
            purchase || self -> null
            name == FEE -> FEE
            else -> clean(op.text("categoryName"))
        }

        return ParsedOperation(
            externalId = "$id:$productId",
            authId = null,
            accountExternalId = productId,
            dateTime = OffsetDateTime.parse(date).atZoneSameInstant(zone).toLocalDateTime(),
            direction = direction,
            amount = amount.abs(),
            currency = currency,
            amountRub = amountRub.abs(),
            merchant = merchant,
            description = if (purchase) null else clean(op.text("purpose")) ?: name,
            mcc = op.get("merchant")?.text("mcc"),
            bankCategory = bankCategory,
            bankHint = if (self) BankHint.SELF else null,
            counterpartyBank = counterpartyBank,
            raw = op,
            card = CardMask.of(op.text("maskCardNumber"))
        )
    }

    private fun account(id: String, name: String, currency: String?) =
        ParsedAccount(externalId = id, name = "$label, $name", currency = currency ?: RUB, type = AccountType.CURRENT)

    private fun last4(number: String?): String = number?.filter(Char::isDigit)?.takeLast(4) ?: "????"

    private fun clean(s: String?): String? = s?.replace(NON_BREAKING, " ")?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        val EXPIRY: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/yy")
        const val FORMAT = "bank-o-matic/atb-feed"
        const val PROCESSED = "PROCESSED"
        const val INCREASE = "INCREASE"
        const val RUB = "RUB"
        const val PAY_SERVICE = "PayService"
        /** Входящий (и исходящий) СБП «себе» из другого банка. */
        const val ME2ME = "TransferMe2Me"
        /** Категория «Между своими счетами» — конвертация и переводы внутри АТБ. */
        const val OWN_ACCOUNTS = "money_transfers_own"
        /** «Гашение суммы комиссий по договору …» — плата за выпуск/обслуживание. */
        const val FEE = "Комиссия"
        val NON_BREAKING = Regex("\\p{Zs}")
    }
}
