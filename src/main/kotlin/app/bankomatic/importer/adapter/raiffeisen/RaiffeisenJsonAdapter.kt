package app.bankomatic.importer.adapter.raiffeisen

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.currency.service.CurrencyRates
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
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

private val log = KotlinLogging.logger {}

/**
 * Райффайзен: выгрузка расширением (`bank-o-matic/raiffeisen-feed`) — ответы кабинета как есть:
 *
 * ```
 * { "productList": [ /api/retail-account/rest/productList: { "id", "cba", "openDate", "accountType",
 *                     "currency", "balance": { "available" }, "linkedCards": [ { "pan", "expire", … } ],
 *                     "preferences": { "name" } } ],
 *   "operations":  [ /rths/history/v2/transactions → list[]: { "primaryId", "title", "date", "time",
 *                     "accountAmount", "operationType", "operationSubtype", "category", "accounts",
 *                     "cards", "merchant", "transferByPhone", … } ] }
 * ```
 *
 * Лента — по всем счетам сразу, свежая первой, глубина — с 2021 года (раньше только PDF-выписки).
 * Счёт операции — `accounts[].accountId` (тот же `id`, что в списке продуктов); без своего счёта
 * (зачисление на брокерский) операция пропускается. Закрытых счетов в списке нет — они видны
 * только по операциям (накопительный «Тестовая цель»: `SAVING_ACC_INCOME` — проценты).
 *
 * Суммы: `accountAmount` — со знаком, в валюте счёта (`RUR` и `RUB` — одно и то же); рублёвого
 * эквивалента у валютных операций нет — берётся из парной конвертации (`FX_TRANSFER` с тем же
 * `trxNewInterimId`), иначе курс ЦБ на дату. `trxNewInterimId` не уникален (у кредита — номер
 * договора), поэтому id авторизации не заводится.
 *
 * Перемещения (`BankHint.SELF`):
 *  - `TRANSFER_TO_YOURSELF` — между своими счетами: лента отдаёт её одной записью, операций две
 *    (`id:счёт` на каждой стороне, по `accounts[].role`);
 *  - `FX_TRANSFER` — конвертация между своими валютными счетами;
 *  - СБП на свой телефон: владельца кабинет не называет, свой телефон — самый частый получатель СБП
 *    (≥ 5 переводов и втрое чаще следующего); банк — из `transferByPhone.bankInfo`;
 *  - `CARD` «Тинькофф» в «Платежи и переводы» — перевод с карты на карту своего Т-Банка: банк в
 *    `merchant` — известный банк из справочника.
 * Вывод с брокерского счёта (`RETRBE_MONEY_OUT_ONLINE`) — `INVEST`.
 *
 * Категории банка — общие для переводов («Платежи и переводы») и потому бесполезны: переводы людям
 * и кредиты размечает адаптер по подтипу, остальное — `category.name` через алиасы `Taxonomy`.
 */
@Component
class RaiffeisenJsonAdapter(
    @Value("\${app.timezone}") timezone: String,
    private val rates: CurrencyRates,
    @Value("\${app.raiffeisen-own-phone:}") private val confirmedPhone: String = ""
) : BankAdapter {

    override val bankId = "raiffeisen"
    override val label = "Райффайзен"

    private val zone: ZoneId = ZoneId.of(timezone)

    override fun supports(root: JsonNode): Boolean = root.text("format") == FORMAT

    override fun parse(root: JsonNode, context: ImportContext): ParsedBatch {
        val skipped = mutableMapOf<String, Int>()
        val warnings = mutableListOf<String>()
        val all = root.get("operations")?.values().orEmpty().toList()
        val accounts = listedAccounts(root)
        val ownPhone = normalizePhone(confirmedPhone)?.let { it to 0 }
            ?: ownPhone(all + context.selfTransfers)
        if (ownPhone != null && ownPhone.second > 0) {
            warnings += "СБП себе: свой телефон ··${ownPhone.first.takeLast(4)} определён по частоте (${ownPhone.second} переводов)"
        }
        // Конвертация: рубли валютной стороны — сумма рублёвой стороны с тем же номером операции.
        val fxRub: Map<String, BigDecimal> = all.filter { it.text("operationSubtype") == FX_TRANSFER }
            .mapNotNull { op ->
                val id = op.get("identifiers")?.text("trxNewInterimId") ?: return@mapNotNull null
                val amount = money(op) ?: return@mapNotNull null
                if (amount.second == RUB) id to amount.first.abs() else null
            }.toMap()

        val saved = context.bankOperations.associateBy { it.externalId }
        val operations = mutableListOf<ParsedOperation>()
        var cbr = 0
        for (op in all) {
            val status = op.text("status")
            if (status != COMPLETE) {
                skipped.merge("не проведена (статус ${status ?: "—"})", 1, Int::plus)
                continue
            }
            val (signed, currency) = money(op) ?: run {
                skipped.merge("без суммы", 1, Int::plus)
                continue
            }
            val date = dateTime(op) ?: run {
                skipped.merge("без даты", 1, Int::plus)
                continue
            }
            val own = op.get("accounts")?.values().orEmpty().filter { it.get("accountId") != null }
            if (own.isEmpty()) {
                skipped.merge("без своего счёта (брокерский и т.п.)", 1, Int::plus)
                continue
            }

            val amount = signed.abs()
            val amountRub = when {
                currency == RUB -> amount
                else -> fxRub[op.get("identifiers")?.text("trxNewInterimId")]?.takeIf { op.text("operationSubtype") == FX_TRANSFER }
                    ?: saved[op.get("primaryId")?.text("value")]?.takeIf {
                        it.currency == currency && it.amount.compareTo(amount) == 0 && it.dateTime == date
                    }?.amountRub
                    ?: rates.rubPerUnit(currency, date.toLocalDate())?.also { cbr++ }?.multiply(amount)
                    ?.setScale(2, RoundingMode.HALF_UP)
            }
            if (amountRub == null) {
                skipped.merge("нет курса $currency", 1, Int::plus)
                continue
            }

            val facts = Facts(op, ownPhone?.first)
            val twoSided = own.size > 1 && facts.subtype == TRANSFER_TO_YOURSELF
            // Между своими счетами — по записи на каждую сторону, иначе одна — со стороны счёта.
            for (side in if (twoSided) own else own.take(1)) {
                val accountId = side.get("accountId").asString()
                val direction = when {
                    twoSided -> if (side.text("role") == CREDIT_ROLE) Direction.CREDIT else Direction.DEBIT
                    signed.signum() < 0 -> Direction.DEBIT
                    else -> Direction.CREDIT
                }
                val other = if (twoSided) own.first { it !== side }.get("accountId").asString() else null
                operations += ParsedOperation(
                    externalId = if (twoSided) "${facts.id}:$accountId" else facts.id,
                    authId = null,
                    accountExternalId = accountId,
                    dateTime = date,
                    direction = direction,
                    amount = amount,
                    currency = currency,
                    amountRub = amountRub,
                    merchant = facts.merchant(direction, twoSided),
                    description = facts.description,
                    mcc = op.get("merchant")?.text("mcc"),
                    bankCategory = facts.bankCategory(direction),
                    bankHint = facts.hint,
                    counterpartyBank = facts.selfBank?.takeUnless { it == "другой банк" },
                    raw = op,
                    card = facts.ownCard,
                    counterpartyCard = facts.counterpartyCard,
                    counterpartyAccount = other
                )
                // Счёт, которого нет в списке, — закрытый: заводим по самой операции.
                accounts.getOrPut(accountId) { guessAccount(side, currency) }
                if (facts.subtype == SAVING_INCOME && accounts.getValue(accountId).let { !it.listed && it.type != AccountType.SAVING }) {
                    accounts[accountId] = accounts.getValue(accountId).copy(type = AccountType.SAVING)
                }
            }
        }
        if (cbr > 0) warnings += "Рубли валютных операций ($cbr) — по курсу ЦБ на дату: банк их не отдаёт"

        log.debug { "Райффайзен: разобрано ${operations.size}, пропущено $skipped" }
        return ParsedBatch(
            accounts = accounts.values.toList(),
            operations = operations,
            skipped = skipped,
            warnings = warnings,
            accountList = true,
            exportedAt = root.text("exportedAt")?.let { Instant.parse(it) },
            cards = cards(root)
        )
    }

    /** Действующие счета из списка продуктов; карта берёт номер счёта по `linkedCards`. */
    private fun listedAccounts(root: JsonNode): LinkedHashMap<String, ParsedAccount> {
        val accounts = linkedMapOf<String, ParsedAccount>()
        for (p in root.get("productList")?.values().orEmpty()) {
            val id = p.get("id")?.asString() ?: continue
            val currency = currency(p.get("currency")?.text("shortName") ?: p.get("currency")?.text("id")) ?: RUB
            val type = when (p.get("accountType")?.text("value")) {
                "SAVING", "SAVINGS" -> AccountType.SAVING
                "DEPOSIT" -> AccountType.DEPOSIT
                "CREDIT" -> AccountType.CREDIT
                else -> AccountType.CURRENT
            }
            val name = p.get("preferences")?.text("name") ?: p.get("accountType")?.text("name")?.lowercase() ?: "счёт"
            accounts[id] = ParsedAccount(
                externalId = id,
                name = accountName(name, p.text("cba"), currency),
                currency = currency,
                type = type,
                openedOn = p.text("openDate")?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                listed = true,
                balance = p.get("balance")?.decimal("available")
            )
        }
        return accounts
    }

    private fun cards(root: JsonNode): List<ParsedCard> = root.get("productList")?.values().orEmpty().flatMap { p ->
        p.get("linkedCards")?.values().orEmpty().mapNotNull { card ->
            ParsedCard(
                mask = CardMask.of(card.text("pan")) ?: return@mapNotNull null,
                bankId = bankId,
                accountExternalId = p.get("id")?.asString(),
                holder = card.text("cardholder"),
                paymentSystem = card.text("paymentSystem"),
                expiresOn = card.text("expire")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            )
        }
    }

    private fun guessAccount(side: JsonNode, currency: String) = ParsedAccount(
        externalId = side.get("accountId").asString(),
        name = accountName(side.text("accountName") ?: "счёт", side.text("shortCba"), currency),
        currency = currency,
        type = AccountType.CURRENT
    )

    private fun accountName(name: String, number: String?, currency: String): String {
        val last4 = number?.filter(Char::isDigit)?.takeLast(4)?.let { " ··$it" } ?: ""
        return "$label, $name$last4${if (currency == RUB) "" else " $currency"}"
    }

    /** Свой телефон для СБП — самый частый, если он явно один (иначе СБП себе не распознаём). */
    private fun ownPhone(ops: List<JsonNode>): Pair<String, Int>? {
        val counts = ops.distinctBy { it.get("primaryId")?.text("value") ?: it.toString() }
            .filter { it.text("status") == COMPLETE }
            .mapNotNull { normalizePhone(it.get("transferByPhone")?.text("phoneNumber")) }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        val top = counts.firstOrNull() ?: return null
        val second = counts.getOrNull(1)?.value ?: 0
        return if (top.value >= OWN_PHONE_MIN && top.value >= 3 * second) top.key to top.value else null
    }

    /** Сумма со знаком в валюте счёта. */
    private fun money(op: JsonNode): Pair<BigDecimal, String>? {
        val amount = op.get("accountAmount")?.get("amount") ?: return null
        val value = amount.decimal("value") ?: return null
        val currency = currency(amount.text("currencyId")) ?: return null
        return value.setScale(2, RoundingMode.HALF_UP) to currency
    }

    /** «RUR» у банка — это рубль. */
    private fun currency(code: String?): String? = code?.let { if (it == "RUR") RUB else it }

    private fun dateTime(op: JsonNode): LocalDateTime? {
        val date = op.text("date") ?: return null
        val m = DATE.matchEntire(date) ?: return null
        val seconds = op.text("time")?.takeIf { TIME.matches(it) }?.takeLast(2) ?: "00"
        return runCatching {
            OffsetDateTime.parse("${m.groupValues[1]}:$seconds${m.groupValues[2]}").atZoneSameInstant(zone).toLocalDateTime()
        }.getOrNull()
    }

    /** Всё, что адаптер понимает про одну запись ленты. */
    private inner class Facts(val op: JsonNode, ownPhone: String?) {
        val id: String = op.get("primaryId")?.text("value") ?: op.get("identifiers")?.text("operationId") ?: op.text("title").orEmpty()
        val subtype: String = op.text("operationSubtype") ?: "UNKNOWN"
        private val type = op.text("operationType")
        private val title = clean(op.text("title"))
        private val categoryName = op.get("category")?.text("name")
        private val bankMerchant = op.get("merchant")
        private val cards = op.get("cards")?.values().orEmpty().toList()

        /** Карта операции: у своей карты есть `cardId`, у чужой на той стороне — нет. */
        val ownCard = CardMask.of(cards.firstOrNull { it.get("cardId") != null }?.text("shortNum"))
        val counterpartyCard = CardMask.of(cards.firstOrNull { it.get("cardId") == null }?.text("shortNum"))

        val purpose: String? = clean(
            op.get("rurPayment")?.text("purpose")
                ?: op.get("sbpPaymentC2B")?.text("paymentPurpose")
                ?: op.get("sbpPaymentB2C")?.text("paymentPurpose")
                ?: detail("PAYMENT_PURPOSE")
                ?: op.get("activeOperation")?.text("description")
        )

        private val legacyPhone = LEGACY_PHONE.find(purpose ?: title.orEmpty())
        private val legacyPeople = LEGACY_PEOPLE.containsMatchIn(purpose ?: title.orEmpty())
        private val ownText = OWN_TRANSFER.containsMatchIn(purpose ?: title.orEmpty())
        private val person = subtype in PEOPLE || legacyPeople || legacyPhone != null
        private val phone = op.get("transferByPhone")

        /** Банк на той стороне перевода себе; null — не перевод себе. */
        val selfBank: String? = when {
            fee() -> null
            ownText -> ownTextBank()
            ownPhone != null && normalizePhone(legacyPhone?.groupValues?.get(1)) == ownPhone -> "другой банк"
            subtype == TRANSFER_TO_YOURSELF || subtype == FX_TRANSFER -> bankId
            ownPhone != null && normalizePhone(phone?.text("phoneNumber")) == ownPhone ->
                phone.get("bankInfo")?.text("name")?.let { Banks.idByName(it) } ?: "другой банк"
            // Карта на карту своего Т-Банка: «Тинькофф» в «Платежи и переводы», банк — получатель.
            type == "CARD" && subtype == "UNKNOWN" && op.get("category")?.text("id") == TRANSFERS_CATEGORY ->
                bankMerchant?.text("description")?.let { Banks.idByName(it) }?.takeIf { it in Banks.list().map { b -> b.first } }
            else -> null
        }

        val hint: BankHint? = when {
            selfBank != null -> BankHint.SELF
            subtype == BROKER_OUT -> BankHint.INVEST
            else -> null
        }

        val description: String? = when {
            selfBank != null && subtype == FX_TRANSFER -> title
            purpose != null -> purpose
            type == "ACCOUNT" && subtype == "UNKNOWN" -> title
            else -> null
        }

        /** Контрагент перевода людям: имя из счёта на той стороне, иначе из названия. */
        private fun personName(): String? =
            legacyPhone?.let { LEGACY_NAME.find(purpose ?: title.orEmpty())?.groupValues?.get(1)?.trim() }
                ?: LEGACY_PEOPLE_NAME.find(purpose ?: title.orEmpty())?.groupValues?.get(1)?.trim()
                ?: op.get("accounts")?.values().orEmpty().firstOrNull { it.get("accountId") == null }?.text("clientName")
                ?: phone?.text("pam")
                ?: title?.removePrefix("Пришел перевод: ")?.removePrefix("Перевели: ")?.trim()?.takeIf { it.isNotEmpty() }

        fun merchant(direction: Direction, twoSided: Boolean): String? = when {
            subtype == FX_TRANSFER -> "Обмен валюты"
            twoSided -> "Между своими счетами"
            selfBank != null -> {
                val bank = Banks.label(selfBank)
                if (direction == Direction.DEBIT) "Себе → $bank" else "Себе ← $bank"
            }
            fee() -> label
            subtype in PEOPLE_NAMED || legacyPeople || legacyPhone != null -> personName() ?: title
            person -> title
            subtype in LOANS -> op.get("loan")?.text("title") ?: title
            subtype == SAVING_INCOME -> label
            subtype == BROKER_OUT -> title
            type == "ACCOUNT" && subtype == "UNKNOWN" -> null
            else -> clean(bankMerchant?.text("descriptionRu") ?: bankMerchant?.text("description")) ?: title
        }

        private fun fee() = listOfNotNull(title, purpose).any {
            it.startsWith("Уведомления", true) || it.startsWith("Комиссия", true) || it.startsWith("Пакет услуг", true)
        }

        private fun ownTextBank(): String =
            OWN_BANK.find(purpose ?: title.orEmpty())?.groupValues?.get(1)?.trim()
                ?.let { Banks.idByName(it) } ?: bankId


        private fun detail(key: String): String? =
            op.get("operationDetails")?.values().orEmpty().firstOrNull { it.text("key") == key }?.text("value")

        private fun utility() = op.get("techDetails")?.values().orEmpty()
            .any { it.text("key") == "UTILITY_PAYMENT_INDICATOR" && it.text("value") == "true" }

        fun bankCategory(direction: Direction): String? = when {
            selfBank != null || subtype == BROKER_OUT -> null
            subtype == SAVING_INCOME -> "Проценты"
            fee() -> "Услуги банка"
            person -> "Переводы"
            subtype == "TRANSFER_TO_LEGAL" -> if (utility()) "ЖКХ" else "Различные услуги"
            subtype == "A3_HCS_PAYMENT" -> "ЖКХ"
            subtype == "MOBILE_PAYMENT" -> "Мобильная связь"
            subtype in LOANS || LEGACY_LOAN.containsMatchIn(purpose ?: title.orEmpty()) -> "Кредиты"
            direction == Direction.CREDIT && SALARY.containsMatchIn("${purpose.orEmpty()} ${title.orEmpty()}") -> "Зарплата"
            else -> categoryName
        }
    }

    private fun clean(s: String?): String? = s?.replace(NON_BREAKING, " ")?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val FORMAT = "bank-o-matic/raiffeisen-feed"
        const val RUB = "RUB"
        const val COMPLETE = "COMPLETE"
        const val CREDIT_ROLE = "CREDIT"
        const val TRANSFER_TO_YOURSELF = "TRANSFER_TO_YOURSELF"
        const val FX_TRANSFER = "FX_TRANSFER"
        const val SAVING_INCOME = "SAVING_ACC_INCOME"
        const val BROKER_OUT = "RETRBE_MONEY_OUT_ONLINE"
        /** Категория банка «Платежи и переводы» — общая для любых переводов. */
        const val TRANSFERS_CATEGORY = "14"
        /** Минимум СБП-переводов на один номер, чтобы счесть его своим. */
        const val OWN_PHONE_MIN = 5
        val LOANS = setOf("PLAN_PAYMENT", "PART_EARLY_PAYMENT")
        /** Переводы людям: СБП, внутри банка по телефону, на карту, клиентам банка. */
        val PEOPLE = setOf(
            "SBP_TRANSFER_OUTGOING", "SBP_TRANSFER_INCOMING", "TRANSFER_TO_CLIENT", "TRANSFER_FROM_CLIENT",
            "ACCT_TRNSFR_PHONE", "EXTERNAL_C2C"
        )
        /** Из них те, где в записи есть имя человека. */
        val PEOPLE_NAMED = PEOPLE - "EXTERNAL_C2C"
        val LEGACY_PHONE = Regex("(?iu)Перевод (?:на|с) номер[а]? ([+\\d ()-]+)[.]")
        val LEGACY_NAME = Regex("(?iu)(?:Получатель|Отправитель): (.+?)(?:[.] Осуществлен|$)")
        val LEGACY_PEOPLE = Regex("(?iu)Перевод средств по номеру телефона|Ruble transfer by phone number")
        val LEGACY_PEOPLE_NAME = Regex("(?iu)(?:От:|From:) (.+?)(?: Перевод средств| Ruble transfer)")
        val OWN_TRANSFER = Regex("(?iu)Перевод собственных средств|На свой сч[её]т")
        val OWN_BANK = Regex("(?iu)На свой сч[её]т (.+?)(?: По пост[.]|$)")
        val LEGACY_LOAN = Regex("(?iu)\\b(?:PRIN|INTR) REPAY\\b|Погашение (?:суммы основного долга|процентов)|Перевод для полного досрочного погашения")

        fun normalizePhone(value: String?): String? {
            val digits = value?.filter(Char::isDigit)?.removePrefix("00") ?: return null
            return when {
                digits.length == 11 && digits.first() in "78" -> "7" + digits.drop(1)
                digits.length == 10 -> "7$digits"
                else -> null
            }
        }

        val SALARY = Regex("(?iu)заработн\\p{L}*\\s+плат|зарплат|аванс")
        val DATE = Regex("(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}) ?([+-]\\d{2}:\\d{2})")
        val TIME = Regex("\\d{2}:\\d{2}:\\d{2}")
        val NON_BREAKING = Regex("\\p{Zs}")
    }
}
