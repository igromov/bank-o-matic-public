package app.bankomatic.importer.adapter.tbank

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private val log = KotlinLogging.logger {}

/**
 * Т-Банк: выгрузка расширением (`bank-o-matic/tbank-feed`) — ответы кабинета как есть:
 *  - `operations` — лента `mybank/api/operations/timeline/.../operations`;
 *  - `accountsFlat` — `/api/common/v1/accounts_flat`: все действующие счета с остатками. Большую
 *    выгрузку расширение шлёт частями по годам, и список есть только в самой свежей части —
 *    без него счета угадываются по операциям.
 *
 * Против OFX здесь есть всё, ради чего v2 перешёл на JSON: категория банка отдельным полем,
 * нормальное имя получателя (`brand.name`), явные маркеры перевода себе (`isInner`,
 * «Себе в другой банк» / «Себе из другого банка»), MCC и стабильная пара id (`id` +
 * `authorizationId`) — OFX отдавал то один, то другой, и одна операция импортировалась дважды.
 */
@Component
class TBankJsonAdapter(
    @Value("\${app.timezone}") timezone: String
) : BankAdapter {

    override val bankId = "tbank"
    override val label = "Т-Банк"

    private val zone: ZoneId = ZoneId.of(timezone)

    override fun supports(root: JsonNode): Boolean = root.text("format") == FORMAT

    override fun parse(root: JsonNode, context: ImportContext): ParsedBatch {
        val skipped = mutableMapOf<String, Int>()
        val warnings = mutableListOf<String>()

        val confirmed = root.get("operations")?.values().orEmpty().filter { op ->
            val status = op.text("status")
            if (status != "OK") skipped.merge("не проведена (статус ${status ?: "—"})", 1, Int::plus)
            status == "OK"
        }
        // В старых годах помеченных переводов себе нет — «кто я» учим и по уже сохранённым.
        val owner = Owner.learn(confirmed + context.selfTransfers)

        val accountList = root.get("accountsFlat")?.takeIf { it.isArray }
        val listed = accountList?.let { listedAccounts(it) }
        val multiDeposits = accountList?.values().orEmpty()
            .filter { it.text("accountType") == MULTI_DEPOSIT }
            .mapNotNull { it.text("id") }
            .toSet()

        val operations = confirmed.mapNotNull { op ->
            parseOperation(op, owner, multiDeposits, warnings).also {
                if (it == null) skipped.merge("не хватает обязательных полей", 1, Int::plus)
            }
        }

        // Счета из списка банка; видные только в операциях — угаданные (в выгрузке со списком это
        // закрытые: закрытых банк не показывает).
        val listedIds = listed.orEmpty().map { it.externalId }.toSet()
        val accounts = listed.orEmpty() + accountsFromOperations(operations.filter { it.accountExternalId !in listedIds })

        log.debug { "Т-Банк: разобрано ${operations.size}, пропущено $skipped, свои телефоны ${owner.phones.size}" }
        return ParsedBatch(
            accounts = accounts,
            operations = operations,
            skipped = skipped,
            warnings = warnings.distinct(),
            accountList = listed != null,
            exportedAt = root.text("exportedAt")?.let { Instant.parse(it) },
            cards = accountList?.let { cards(it) }.orEmpty()
        )
    }

    /**
     * Карты счетов (`cardNumbers`) и привязанные карты других банков (`ExternalAccount` «Райффайзен
     * Банк *8101»): переводы с них — мои деньги из того банка. У совместного счёта карта второго
     * владельца несёт `sharedResourceId`, имя держателя — в названии карты («Пример А.»).
     */
    private fun cards(list: JsonNode): List<ParsedCard> = list.values().flatMap { acc ->
        val id = acc.text("id") ?: return@flatMap emptyList()
        val type = acc.text("accountType")
        if (type == BNPL) return@flatMap emptyList()
        val external = type == EXTERNAL_ACCOUNT
        val joint = isJoint(acc)
        val issuer = if (external) clean(acc.text("name"))?.substringBefore(" *")?.let { Banks.idByName(it) } else bankId
        acc.get("cardNumbers")?.values().orEmpty().mapNotNull { card ->
            ParsedCard(
                mask = CardMask.of(card.text("value")) ?: return@mapNotNull null,
                bankId = issuer ?: return@mapNotNull null,
                accountExternalId = id.takeUnless { external },
                holder = clean(card.text("name")).takeIf { joint },
                mine = card.text("sharedResourceId") == null,
                paymentSystem = card.text("paymentSystem"),
                // Срок банк отдаёт началом следующего месяца (02/36 → 01.03.2036 00:00) — последний день раньше.
                expiresOn = date(card.get("expiration"))?.minusDays(1)
            )
        }
    }

    /** Совместный счёт — у него есть карта второго владельца. */
    private fun isJoint(acc: JsonNode): Boolean =
        acc.get("cardNumbers")?.values().orEmpty().any { it.text("sharedResourceId") != null }

    /**
     * Счета из `accounts_flat` с остатками. Привязанные карты других банков (`ExternalAccount`) и
     * «Долями» (`BNPL`) — не наши счета. Мультивклад — по счёту на валюту: рублёвый под id вклада
     * (так он заведён с первых импортов), остальные — `id:валюта`.
     *
     * Условия: у мультивклада — у каждого подсчёта своя ставка и проценты, срок общий; начало срока —
     * последнее переоформление (`lastRenewalDate`), иначе открытие. Проценты — раз в месяц, на сам
     * вклад (`typeOfInterest` TO_DEPOSIT) или на привязанный счёт. У накопительного — только ставка.
     */
    private fun listedAccounts(list: JsonNode): List<ParsedAccount> = list.values().flatMap { acc ->
        val id = acc.text("id") ?: return@flatMap emptyList()
        val type = acc.text("accountType")
        val openedOn = date(acc.get("openDate")) ?: date(acc.get("creationDate"))
        when (type) {
            in NOT_OURS -> emptyList()
            MULTI_DEPOSIT -> acc.get("accounts")?.values().orEmpty().mapNotNull { sub ->
                val (balance, currency) = money(sub.get("moneyAmount")) ?: return@mapNotNull null
                val capitalization = sub.text("typeOfInterest")?.let { it == TO_DEPOSIT }
                val terms = ParsedTerms(
                    rate = sub.decimal("depositRate"),
                    openedOn = date(acc.get("lastRenewalDate")) ?: openedOn,
                    endsOn = date(acc.get("plannedCloseDate")),
                    capitalization = capitalization,
                    payout = InterestPayout.MONTHLY,
                    payoutAccountExternalId = sub.text("currentLinkedAccount").takeIf { capitalization == false },
                    interest = money(sub.get("interest"))?.first
                )
                ParsedAccount(
                    externalId = subAccountId(id, currency),
                    name = "$label, вклад ··${id.takeLast(4)}${if (currency == RUB) "" else " $currency"}",
                    currency = currency,
                    type = AccountType.DEPOSIT,
                    openedOn = openedOn,
                    listed = true,
                    balance = balance,
                    terms = terms
                )
            }
            else -> {
                val currency = acc.get("currency")?.text("name") ?: return@flatMap emptyList()
                val credit = type == CREDIT
                val limit = money(acc.get("creditLimit"))?.first
                val balance = if (credit) {
                    // Долг со знаком минус; без него — доступное минус лимит.
                    money(acc.get("debtAmount"))?.first?.negate()
                        ?: money(acc.get("moneyAmount"))?.first?.let { it - (limit ?: BigDecimal.ZERO) }
                } else {
                    (money(acc.get("accountBalance")) ?: money(acc.get("moneyAmount")))?.first
                }
                listOf(
                    ParsedAccount(
                        externalId = id,
                        name = "$label, ${clean(acc.text("name")) ?: type} ··${id.takeLast(4)}",
                        currency = currency,
                        type = when {
                            type == CREDIT -> AccountType.CREDIT
                            type == SAVING -> AccountType.SAVING
                            isJoint(acc) -> AccountType.JOINT
                            else -> AccountType.CURRENT
                        },
                        openedOn = openedOn,
                        listed = true,
                        balance = balance,
                        creditLimit = limit.takeIf { credit },
                        terms = if (type == SAVING) ParsedTerms(rate = acc.decimal("rate")) else null
                    )
                )
            }
        }
    }

    private fun subAccountId(depositId: String, currency: String) =
        if (currency == RUB) depositId else "$depositId:$currency"

    private fun date(node: JsonNode?): LocalDate? =
        node?.get("milliseconds")?.takeIf { it.isNumber }?.longValue()
            ?.let { LocalDate.ofInstant(Instant.ofEpochMilli(it), zone) }

    /**
     * Счета, видные только по операциям. Счёт — вклад, если на него пришло «Пополнение вклада»:
     * у карты это списание, у вклада — зачисление. Без этого вклад выглядел бы ещё одной картой.
     */
    private fun accountsFromOperations(operations: List<ParsedOperation>): List<ParsedAccount> =
        operations.groupBy { it.accountExternalId }.map { (id, ops) ->
            val deposit = ops.any {
                it.direction == Direction.CREDIT && it.description?.contains(DEPOSIT_TOP_UP, ignoreCase = true) == true
            }
            ParsedAccount(
                externalId = id,
                name = "$label${if (deposit) ", вклад" else ""} ··${id.substringBefore(':').takeLast(4)}",
                currency = ops.first().currency,
                type = if (deposit) AccountType.DEPOSIT else AccountType.CURRENT
            )
        }

    private fun parseOperation(op: JsonNode, owner: Owner, multiDeposits: Set<String>, warnings: MutableList<String>): ParsedOperation? {
        val id = op.text("id") ?: return null
        val account = op.text("account") ?: return null
        val millis = op.get("operationTime")?.get("milliseconds")?.takeIf { it.isNumber }?.longValue()
            ?: return null

        val accountAmount = money(op.get("accountAmount"))
        val operationAmount = money(op.get("amount"))
        val rubAmount = money(op.get("rubAmount"))
        val (amount, currency) = accountAmount ?: operationAmount ?: return null

        // Мультивклад: операции ссылаются на общий id вклада, валюта — в сумме.
        val accountId = if (account in multiDeposits) subAccountId(account, currency) else account

        // Рублёвый эквивалент фиксируется сейчас: архив не должен «дорожать» вместе с курсом.
        // У операций валютного счёта банк отдаёт его сам — `rubAmount` на дату операции.
        val amountRub = when {
            currency == RUB -> amount
            rubAmount?.second == RUB -> rubAmount.first
            operationAmount?.second == RUB -> operationAmount.first
            else -> {
                warnings += "Операции в $currency без рублёвого эквивалента посчитаны по номиналу"
                amount
            }
        }

        val direction = if (op.text("type") == "Credit") Direction.CREDIT else Direction.DEBIT
        val description = clean(op.text("description"))
        val bankCategory = clean(
            op.get("categoryInfo")?.get("bankCategory")?.text("name")
                ?: op.get("spendingCategory")?.text("name")
        )
        val self = owner.isSelfTransfer(op)
        val hint = bankHint(op, description, bankCategory, self)
        val card = CardMask.of(op.text("cardNumber"))
        val payment = op.get("payment")
        // Только переводы: у возврата покупки по QR (группа INCOME) в платеже — своя карта покупки.
        val transfer = payment?.text("paymentType") == TRANSFER_PAYMENT
        val fields = payment?.get("fieldsValues")

        return ParsedOperation(
            externalId = id,
            authId = op.text("authorizationId") ?: op.get("operationId")?.text("value"),
            accountExternalId = accountId,
            dateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), zone),
            direction = direction,
            amount = amount.abs(),
            currency = currency,
            amountRub = amountRub.abs(),
            merchant = merchant(op, description, self, direction),
            description = description,
            mcc = mcc(op),
            bankCategory = bankCategory,
            bankHint = hint,
            counterpartyBank = counterpartyBank(op, hint, self),
            raw = op,
            card = card,
            // В платеже `payment.cardNumber` и `bankAccountId` — источник: у входящего это другая
            // сторона, у исходящего — свои карта и счёт (бывают и не те, что у операции: перевод по
            // шаблону с долларовой карты). Куда ушёл исходящий — `bankCard` и `bankContract`.
            counterpartyCard = when {
                !transfer -> null
                direction == Direction.DEBIT -> CardMask.of(fields?.text("bankCard"))
                else -> CardMask.of(payment?.text("cardNumber"))?.takeIf { it != card }
            },
            counterpartyAccount = when {
                !transfer -> null
                direction == Direction.DEBIT -> fields?.text("bankContract")
                else -> payment?.text("bankAccountId")
            }?.takeIf { it != account }
        )
    }

    /**
     * У покупок получатель — бренд («Пекарня» вместо «BAKERY»). У переводов `brand` — это
     * банк человека, поэтому получатель там — описание (имя человека). Перевод себе подписываем
     * банком на той стороне: так встречную операцию легко узнать глазами.
     */
    private fun merchant(op: JsonNode, description: String?, self: Boolean, direction: Direction): String? {
        val brand = clean(op.get("brand")?.text("name"))
        if (self && brand != null) return if (direction == Direction.DEBIT) "Себе → $brand" else "Себе ← $brand"
        val isTransfer = op.text("group") in TRANSFER_GROUPS
        return if (isTransfer) description else brand ?: description
    }

    private fun bankHint(op: JsonNode, description: String?, bankCategory: String?, self: Boolean): BankHint? {
        val aboutDeposit = description != null && DEPOSIT_MOVE.containsMatchIn(description) &&
            bankCategory !in INCOME_CATEGORIES
        // isInner у Т-Банка — «внутри банка», а не «между своими»: он стоит и на оплате
        // Т-Мобайла, и на возвратах покупок. Перевод себе — только среди переводов.
        val innerTransfer = op.get("isInner")?.asBoolean(false) == true && op.text("group") in TRANSFER_GROUPS
        return when {
            aboutDeposit -> BankHint.DEPOSIT
            innerTransfer || self -> BankHint.SELF
            // Подгруппа «Пополнения» бывает и у переводов людей — маркер пополнения с карты
            // другого банка точнее.
            op.text("partnerType") == BANK_DEPOSITION -> BankHint.TOP_UP
            else -> null
        }
    }

    /**
     * Банк на той стороне перевода себе: у «Себе → / ←» это `brand` (банк получателя или
     * отправителя), у перевода между своими счетами — сам Т-Банк. Вклады — внутри банка, их
     * отличает категория, а не банк.
     */
    private fun counterpartyBank(op: JsonNode, hint: BankHint?, self: Boolean): String? = when {
        hint != BankHint.SELF -> null
        self -> clean(op.get("brand")?.text("name"))?.let { Banks.idByName(it) }
        else -> bankId
    }

    /** У переводов T-Банк ставит служебные MCC вроде 0001 — это не код торговой точки. */
    private fun mcc(op: JsonNode): String? {
        val code = op.get("mcc")?.takeIf { it.isNumber }?.intValue() ?: return null
        return if (code >= MIN_REAL_MCC) "%04d".format(code) else null
    }

    private fun money(node: JsonNode?): Pair<BigDecimal, String>? {
        if (node == null) return null
        val value = node.decimal("value") ?: return null
        val currency = node.get("currency")?.text("name") ?: return null
        return value to currency
    }

    /**
     * Кто такой «я» — выучено из помеченных переводов себе: файла и уже сохранённых. Т-Банк явно
     * помечает их («Себе в другой банк» / «Себе из другого банка»), но не всегда: старые (до осени
     * 2025) идут как обычный перевод человеку. Из помеченных берём свои телефоны, маску имени и
     * банки, откуда приходят свои деньги, и по ним узнаём непомеченные.
     */
    private class Owner(
        val phones: Set<String>,
        val names: Set<String>,
        val sourceBanks: Set<String>
    ) {
        fun isSelfTransfer(op: JsonNode): Boolean {
            when (op.text("subcategory")) {
                SELF_TO_OTHER_BANK, SELF_FROM_OTHER_BANK -> return true
            }
            val pointer = op.get("payment")?.get("fieldsValues")?.text("pointer")
            if (op.text("type") == "Debit") return pointer != null && pointer in phones
            // Входящий: отправитель с моим именем из банка, откуда я уже переводил себе. Банк в
            // условии — чтобы тёзка с такой же маской «Имя Ф.» не превратился в перевод себе.
            return op.text("group") == "INCOME" &&
                op.text("senderDetails") in names &&
                op.get("brand")?.text("name") in sourceBanks
        }

        companion object {
            fun learn(operations: List<JsonNode>): Owner {
                val phones = mutableSetOf<String>()
                val names = mutableSetOf<String>()
                val banks = mutableSetOf<String>()
                for (op in operations) {
                    when (op.text("subcategory")) {
                        SELF_TO_OTHER_BANK -> {
                            val fields = op.get("payment")?.get("fieldsValues")
                            fields?.text("pointer")?.let { phones += it }
                            fields?.text("maskedFIO")?.let { names += it }
                        }
                        SELF_FROM_OTHER_BANK -> {
                            op.text("senderDetails")?.let { names += it }
                            op.get("brand")?.text("name")?.let { banks += it }
                        }
                    }
                }
                // Свой банк — и тот, куда я переводил себе (помеченно или на свой телефон): деньги
                // оттуда «от Демо Д.» — мои, даже если обратных помеченных переводов не было.
                for (op in operations) {
                    if (op.text("type") != "Debit") continue
                    val pointer = op.get("payment")?.get("fieldsValues")?.text("pointer")
                    if (op.text("subcategory") == SELF_TO_OTHER_BANK || pointer != null && pointer in phones) {
                        op.get("brand")?.text("name")?.let { banks += it }
                    }
                }
                return Owner(phones, names, banks)
            }
        }
    }

    /** Т-Банк местами ставит неразрывные пробелы («Ремонт и мебель») — ключи из-за них расходились бы. */
    private fun clean(s: String?): String? = s?.replace(NON_BREAKING, " ")?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val FORMAT = "bank-o-matic/tbank-feed"
        const val RUB = "RUB"
        const val CREDIT = "Credit"
        const val SAVING = "Saving"
        const val MULTI_DEPOSIT = "MultiDeposit"
        const val TO_DEPOSIT = "TO_DEPOSIT"
        const val EXTERNAL_ACCOUNT = "ExternalAccount"
        const val BNPL = "BNPL"
        val NOT_OURS = setOf(EXTERNAL_ACCOUNT, BNPL)
        const val SELF_TO_OTHER_BANK = "Себе в другой банк"
        const val SELF_FROM_OTHER_BANK = "Себе из другого банка"
        const val BANK_DEPOSITION = "BankDepositionType"
        const val DEPOSIT_TOP_UP = "пополнение вклада"
        const val MIN_REAL_MCC = 700
        val TRANSFER_GROUPS = setOf("TRANSFER", "INCOME")
        const val TRANSFER_PAYMENT = "Transfer"
        val INCOME_CATEGORIES = setOf("Проценты", "Бонусы")
        val DEPOSIT_MOVE = Regex("(пополнение|закрытие|снятие|списание|перевод)[^\\n]*вклад", RegexOption.IGNORE_CASE)
        val NON_BREAKING = Regex("\\p{Zs}")
    }
}
