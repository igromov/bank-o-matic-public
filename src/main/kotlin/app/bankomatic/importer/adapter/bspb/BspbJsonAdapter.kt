package app.bankomatic.importer.adapter.bspb

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.Taxonomy
import app.bankomatic.deposit.model.InterestPayout
import app.bankomatic.importer.adapter.BankAdapter
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.adapter.decimal
import app.bankomatic.importer.adapter.text
import app.bankomatic.importer.model.ParsedAccount
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedCard
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.importer.model.ParsedTerms
import app.bankomatic.shared.Banks
import app.bankomatic.shared.CardMask
import app.bankomatic.shared.Direction
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId

private val log = KotlinLogging.logger {}

/**
 * Банк «Санкт-Петербург» (кабинет pwa.bspb.ru): выгрузка расширением (`bank-o-matic/bspb-feed`) —
 * ответы кабинета как есть:
 *
 * ```
 * { "customer": /api/authorized-customer — { "names": [фамилия, имя, отчество], "mobilePhone" },
 *   "accounts": /api/accounts — { "accounts": [ { "id", "number", "type", "currency", "balance" } ] },
 *   "deposits": /api/deposits — { "deposits": [ { "type" DEPOSIT/SAVINGS_ACCOUNT, "name", "startDate",
 *                                 "accountBalance", "account": { "id", "number", "type" } } ] },
 *   "transactions": /api/timeline/transactions — лента целиком }
 * ```
 *
 * Операция ленты — проводка по счёту (`ref` = `STATEMENT_SERVICE:…`) или платёжный документ
 * (`PAYMENT_SERVICE:…`). Кабинет показывает обе, и документ то дублирует проводку, то заменяет её
 * (открытие вклада видно только документом). Поэтому документ отбрасывается, если по тому же
 * счёту есть проводка с тем же `operationCode` — или с той же суммой в пределах 5 минут (бывает
 * дубль с другим кодом).
 *
 * Списания между своими счетами банк датирует полуночью — время берём у встречной стороны (тот же
 * `operationCode`). Свой счёт на той стороне узнаётся по `party.accountId`: у чужих его нет.
 * Закрытых вкладов в списках нет — их счета видны только по операциям.
 *
 * Условия вкладов и накопительных — из `/api/deposits`: ставка, срок, выплата процентов. Проценты
 * срочного вклада банк может выплатить на другой счёт («Перечисление процентов по договору № …» на
 * накопительном) — вклад узнаётся по номеру договора: у действующих он в списке (`agreementNumber`),
 * у закрытых — в их же операциях (открытие, начисления, возврат).
 */
@Component
class BspbJsonAdapter(
    @Value("\${app.timezone}") timezone: String
) : BankAdapter {

    override val bankId = "bspb"
    override val label = "БСПБ"

    private val zone: ZoneId = ZoneId.of(timezone)

    override fun supports(root: JsonNode): Boolean = root.text("format") == FORMAT

    override fun parse(root: JsonNode, context: ImportContext): ParsedBatch {
        val skipped = mutableMapOf<String, Int>()
        val warnings = mutableListOf<String>()

        val owner = Owner.of(root.get("customer"))
        if (owner == null) warnings += OWNER_WARNING

        val done = root.get("transactions")?.values().orEmpty().filter { op ->
            val status = op.text("status")
            if (status != DONE) skipped.merge("не проведена (статус ${status ?: "—"})", 1, Int::plus)
            status == DONE
        }
        val unique = dropDuplicateDocuments(done)
        if (done.size > unique.size) skipped.merge("дубль платёжного документа", done.size - unique.size, Int::plus)

        val listed = listedAccounts(root)
        // Тип и название своего счёта — из списка, а закрытого — из операций, где он «owner».
        val known = done.mapNotNull { it.get("owner") }.associateBy { id(it, "accountId") }
        val accountTypes = known.mapValues { (_, o) -> o.text("accountType") } + listed.associate { it.externalId to it.bankType }

        val times = realTimes(unique)
        val contracts = contractAccounts(unique, listed)
        val operations = unique.mapNotNull { op ->
            parseOperation(op, times, accountTypes, contracts, owner, warnings).also {
                if (it == null) skipped.merge("не хватает обязательных полей", 1, Int::plus)
            }
        }

        val listedIds = listed.map { it.externalId }.toSet()
        val fromOperations = operations.map { it.accountExternalId }.distinct().filter { it !in listedIds }.mapNotNull { id ->
            val o = known[id] ?: return@mapNotNull null
            account(id, o.text("accountType"), o.text("accountNumber"), o.text("depositName"), RUB, listed = false)
        }

        log.debug { "БСПБ: разобрано ${operations.size}, пропущено $skipped" }
        return ParsedBatch(
            accounts = listed.map { it.account } + fromOperations,
            operations = operations,
            skipped = skipped,
            warnings = warnings.distinct(),
            accountList = true,
            exportedAt = root.text("exportedAt")?.let { Instant.parse(it) },
            cards = cards(root)
        )
    }

    /** Карты текущих счетов. Номер банк отдаёт целиком — храним только маску. */
    private fun cards(root: JsonNode): List<ParsedCard> {
        val accounts = root.get("accounts")
        return (accounts?.get("accounts")?.values().orEmpty() + accounts?.get("hiddenAccounts")?.values().orEmpty())
            .flatMap { acc ->
                val id = id(acc, "id") ?: return@flatMap emptyList()
                acc.get("cards")?.values().orEmpty().mapNotNull { card ->
                    ParsedCard(
                        mask = CardMask.of(card.text("number")) ?: return@mapNotNull null,
                        bankId = bankId,
                        accountExternalId = id,
                        paymentSystem = card.text("paymentSystem"),
                        expiresOn = card.text("expirationDate")?.let(LocalDate::parse)
                    )
                }
            }
    }

    private class Listed(
        val account: ParsedAccount,
        val bankType: String?,
        val contract: String? = null,
        val number: String? = null
    ) {
        val externalId get() = account.externalId
    }

    /**
     * Номер договора → счёт вклада. У действующих — из списка; у закрытых — договор, который чаще
     * всего упоминается в операциях самого вклада или накопительного (открытие, начисления, возврат):
     * на накопительный могут прийти и проценты чужого договора, но своих там больше. Карта не в счёт —
     * на неё приходит возврат вклада.
     */
    private fun contractAccounts(ops: List<JsonNode>, listed: List<Listed>): Map<String, String> {
        val result = listed.mapNotNull { l -> l.contract?.let { it to l.externalId } }.toMap().toMutableMap()
        val known = result.values.toSet()
        ops.mapNotNull { op ->
            val owner = op.get("owner")
            if (owner?.text("accountType") !in SAVINGS_TYPES) return@mapNotNull null
            val account = id(owner, "accountId")?.takeIf { it !in known } ?: return@mapNotNull null
            val contract = contract(clean(op.text("description"))) ?: return@mapNotNull null
            account to contract
        }
            .groupBy({ it.first }, { it.second })
            .map { (account, contracts) -> account to contracts.groupingBy { it }.eachCount().maxBy { it.value } }
            .sortedByDescending { (_, main) -> main.value }
            .forEach { (account, main) -> result.putIfAbsent(main.key, account) }
        return result
    }

    private fun contract(description: String?): String? =
        description?.let { CONTRACT.find(it) }?.groupValues?.get(1)

    /** Текущие счета (`/api/accounts`) и вклады с накопительными (`/api/deposits`), скрытые тоже. */
    private fun listedAccounts(root: JsonNode): List<Listed> {
        val accounts = root.get("accounts")
        val current = (accounts?.get("accounts")?.values().orEmpty() + accounts?.get("hiddenAccounts")?.values().orEmpty())
            .mapNotNull { acc ->
                val id = id(acc, "id") ?: return@mapNotNull null
                val type = acc.text("type")
                Listed(
                    account(id, type, acc.text("number"), null, acc.text("currency") ?: RUB, listed = true)
                        .copy(balance = acc.decimal("balance")),
                    type,
                    number = acc.text("number")
                )
            }
        val deposits = root.get("deposits")
        val savings = (deposits?.get("deposits")?.values().orEmpty() + deposits?.get("hiddenDeposits")?.values().orEmpty())
            .mapNotNull { dep ->
                val acc = dep.get("account") ?: return@mapNotNull null
                val id = id(acc, "id") ?: return@mapNotNull null
                val type = acc.text("type")
                val name = dep.get("name")?.text("ru") ?: dep.text("description")
                Listed(
                    account(id, type, acc.text("number"), name, dep.text("currency") ?: RUB, listed = true)
                        .copy(
                            balance = dep.decimal("accountBalance"),
                            openedOn = dep.text("startDate")?.let(LocalDate::parse),
                            terms = terms(dep, type, current)
                        ),
                    type,
                    contract = dep.text("agreementNumber")
                )
            }
        return current + savings
    }

    /**
     * Условия из `/api/deposits`. Капитализация — проценты идут на сам вклад (`toDepositAccount`) и
     * не в конце срока; иначе — на счёт выплаты (`payoutAccountNumber` или служебный счёт вклада).
     * Срок — только у срочного вклада.
     */
    private fun terms(dep: JsonNode, type: String?, current: List<Listed>): ParsedTerms {
        val payout = dep.get("interestPayout")
        val toDeposit = payout?.get("toDepositAccount")?.takeIf { it.isBoolean }?.booleanValue()
        val payoutAccount = if (toDeposit == false) {
            val number = dep.text("payoutAccountNumber")
            current.find { number != null && it.number == number }?.externalId
                ?: id(dep, "serviceAccountId").takeIf { payout.get("toServiceAccount")?.asBoolean(false) == true }
        } else null
        val period = payout?.text("period")?.lowercase()
        val payoutPeriod = when {
            period == null -> null
            "ежемесячно" in period -> InterestPayout.MONTHLY
            "окончании" in period -> InterestPayout.END
            else -> InterestPayout.OTHER
        }
        val term = type == DEPOSIT
        return ParsedTerms(
            rate = dep.decimal("rate"),
            openedOn = dep.text("startDate")?.let(LocalDate::parse)?.takeIf { term },
            endsOn = dep.text("until")?.let(LocalDate::parse)?.takeIf { term },
            capitalization = toDeposit?.let { it && payoutPeriod != InterestPayout.END },
            payout = payoutPeriod,
            payoutAccountExternalId = payoutAccount,
            interest = dep.decimal("periodInterestAmount")
        )
    }

    private fun account(id: String, bankType: String?, number: String?, depositName: String?, currency: String, listed: Boolean): ParsedAccount {
        val last4 = "··${number?.takeLast(4) ?: id.takeLast(4)}"
        val (type, name) = when (bankType) {
            DEPOSIT -> AccountType.DEPOSIT to "вклад${depositName?.let { " «$it»" } ?: ""} $last4"
            SAVINGS -> AccountType.SAVING to "накопительный $last4"
            else -> AccountType.CURRENT to "счёт $last4"
        }
        return ParsedAccount(externalId = id, name = "$label, $name", currency = currency, type = type, listed = listed)
    }

    /**
     * Платёжный документ, который дублирует проводку по тому же счёту: тот же `operationCode`
     * или та же сумма в пределах 5 минут (дубль бывает и с другим кодом).
     */
    private fun dropDuplicateDocuments(ops: List<JsonNode>): List<JsonNode> {
        val postings = ops.filter { it.text("ref")?.startsWith(STATEMENT) == true }
        return ops.filter { op ->
            if (op.text("ref")?.startsWith(STATEMENT) == true) return@filter true
            val account = id(op.get("owner"), "accountId")
            val amount = op.get("amount")?.decimal("value")
            val time = op.text("date")?.let(OffsetDateTime::parse)
            postings.none { s ->
                id(s.get("owner"), "accountId") == account && (
                    s.text("operationCode") == op.text("operationCode") ||
                        s.get("amount")?.decimal("value")?.compareTo(amount) == 0 &&
                        time != null && s.text("date")?.let(OffsetDateTime::parse)
                            ?.let { Duration.between(it, time).abs() <= DUPLICATE_WINDOW } == true
                    )
            }
        }
    }

    /** Время операций с одним `operationCode`: у списания полночь, настоящее — у встречной стороны. */
    private fun realTimes(ops: List<JsonNode>): Map<String, LocalDateTime> =
        ops.mapNotNull { op ->
            val code = op.text("operationCode") ?: return@mapNotNull null
            val time = op.text("date")?.let(::localTime) ?: return@mapNotNull null
            (code to time).takeUnless { time.toLocalTime() == LocalTime.MIDNIGHT }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, times) -> times.min() }

    private fun parseOperation(
        op: JsonNode,
        times: Map<String, LocalDateTime>,
        accountTypes: Map<String?, String?>,
        contracts: Map<String, String>,
        owner: Owner?,
        warnings: MutableList<String>
    ): ParsedOperation? {
        val ref = op.text("ref") ?: return null
        val account = id(op.get("owner"), "accountId") ?: return null
        val value = op.get("amount")?.decimal("value") ?: return null
        val currency = op.get("amount")?.text("currency") ?: RUB
        if (currency != RUB) warnings += "Операции в $currency посчитаны в рублях по номиналу"
        val code = op.text("operationCode")
        val date = localTime(op.text("date") ?: return null)
        val dateTime = if (date.toLocalTime() == LocalTime.MIDNIGHT) code?.let { times[it] } ?: date else date

        val direction = if (value.signum() >= 0) Direction.CREDIT else Direction.DEBIT
        val description = clean(op.text("description"))
        val party = op.get("party")
        val partyAccount = id(party, "accountId")
        val fast = op.get("fast")

        var hint: BankHint? = null
        var counterpartyBank: String? = null
        val merchant: String?
        var bankCategory: String? = null
        var interestAccount: String? = null
        when {
            // Свой счёт на той стороне: банк отдаёт его id только у своих.
            partyAccount != null -> {
                val types = setOf(accountTypes[account], accountTypes[partyAccount])
                val savings = DEPOSIT in types || SAVINGS in types
                hint = if (savings) BankHint.DEPOSIT else BankHint.SELF
                if (!savings) counterpartyBank = bankId
                val other = shortName(accountTypes[partyAccount], party?.text("accountNumber"))
                merchant = if (direction == Direction.DEBIT) "Себе → $other" else "Себе ← $other"
            }
            op.text("type") == INTEREST_TYPE || description?.startsWith(INTEREST_TEXT) == true -> {
                merchant = label
                bankCategory = Taxonomy.INTEREST
                // Проценты чужого договора: вклад выплачивает их на этот счёт.
                interestAccount = contract(description)?.let { contracts[it] }?.takeIf { it != account }
            }
            fast != null -> {
                val payer = clean(fast.text("payer"))
                val bank = clean(fast.text("bankName"))
                if (owner != null && owner.matches(payer, fast.text("phone"))) {
                    hint = BankHint.SELF
                    counterpartyBank = bank?.let { Banks.idByName(it) }
                    val bankLabel = counterpartyBank?.let(Banks::label) ?: "другой банк"
                    merchant = if (direction == Direction.DEBIT) "Себе → $bankLabel" else "Себе ← $bankLabel"
                } else {
                    merchant = payer ?: clean(party?.text("terminal")) ?: clean(party?.text("name"))
                    bankCategory = PEOPLE
                }
            }
            else -> {
                merchant = clean(party?.text("terminal")) ?: clean(party?.text("name")) ?: description
                bankCategory = clean(op.get("merchant")?.text("category"))
            }
        }

        return ParsedOperation(
            externalId = ref,
            // Документ и его проводка — одна операция: если кабинет позже покажет проводку вместо
            // документа, импорт найдёт прежнюю строку по этому ключу.
            authId = code?.let { "$it:$account" },
            accountExternalId = account,
            dateTime = dateTime,
            direction = direction,
            amount = value.abs(),
            currency = currency,
            amountRub = value.abs(),
            merchant = merchant,
            description = description,
            mcc = null,
            bankCategory = bankCategory,
            bankHint = hint,
            counterpartyBank = counterpartyBank,
            raw = op,
            interestAccountExternalId = interestAccount,
            counterpartyAccount = partyAccount
        )
    }

    private fun shortName(bankType: String?, number: String?): String {
        val last4 = number?.takeLast(4)?.let { " ··$it" } ?: ""
        return when (bankType) {
            DEPOSIT -> "вклад$last4"
            SAVINGS -> "накопительный$last4"
            else -> "счёт$last4"
        }
    }

    /**
     * Владелец кабинета: СБП «от себя» — плательщик «Имя Отчество Ф» с моим именем или с моего
     * телефона.
     */
    private class Owner(private val name: String?, private val phone: String?) {
        fun matches(payer: String?, payerPhone: String?): Boolean =
            payer != null && name != null && normalize(payer) == name ||
                payerPhone != null && phone != null && digits(payerPhone).takeLast(10) == phone

        companion object {
            fun of(customer: JsonNode?): Owner? {
                val names = customer?.get("names")?.values()?.mapNotNull { it.stringValue() }.orEmpty()
                val name = if (names.size >= 3) normalize("${names[1]} ${names[2]} ${names[0].first()}") else null
                val phone = (customer?.text("mobilePhone") ?: customer?.text("mainPhone"))?.let(::digits)?.takeLast(10)
                return if (name == null && phone == null) null else Owner(name, phone)
            }

            private fun normalize(s: String) = s.trim().lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ")
            private fun digits(s: String) = s.filter(Char::isDigit)
        }
    }

    private fun id(node: JsonNode?, name: String): String? =
        node?.get(name)?.takeUnless { it.isNull }?.asString()?.takeIf { it.isNotBlank() }

    private fun localTime(iso: String): LocalDateTime = OffsetDateTime.parse(iso).atZoneSameInstant(zone).toLocalDateTime()

    /** Хвосты кабинета («НДС не облагается.», «Интернет-банк») смысла не несут. */
    private fun clean(s: String?): String? = s
        ?.replace(NON_BREAKING, " ")
        ?.replace(NOISE, "")
        ?.replace(Regex("[\\s.,]+$"), "")
        ?.replace(Regex("\\s{2,}"), " ")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    private companion object {
        const val FORMAT = "bank-o-matic/bspb-feed"
        const val DONE = "DONE"
        const val RUB = "RUB"
        const val STATEMENT = "STATEMENT_SERVICE:"
        const val DEPOSIT = "DEPOSIT"
        const val SAVINGS = "SAVINGS"
        val SAVINGS_TYPES = setOf(DEPOSIT, SAVINGS)
        const val INTEREST_TYPE = "COMMON"
        const val INTEREST_TEXT = "Перечисление процентов"
        const val PEOPLE = "Переводы людям"
        const val OWNER_WARNING =
            "В файле нет имени владельца — входящие СБП от себя посчитаны переводами людей"
        val DUPLICATE_WINDOW: Duration = Duration.ofMinutes(5)
        val NON_BREAKING = Regex("\\p{Zs}")
        val NOISE = Regex("НДС не облагается\\.*|Интернет-банк")
        val CONTRACT = Regex("договору\\s*№\\s*(\\S+)")
    }
}
