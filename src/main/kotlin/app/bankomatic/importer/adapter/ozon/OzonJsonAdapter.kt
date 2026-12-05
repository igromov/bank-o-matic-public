package app.bankomatic.importer.adapter.ozon

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.importer.adapter.BankAdapter
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.adapter.decimal
import app.bankomatic.importer.adapter.text
import app.bankomatic.importer.model.ParsedAccount
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.shared.Banks
import app.bankomatic.shared.Direction
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private val log = KotlinLogging.logger {}

/**
 * Озон Банк. Ссылки на JSON у кабинета нет (история — POST с курсором), файл собирает
 * сборщик расширения (`extension/src/banks/ozon.ts`) на finance.ozon.ru:
 *
 * ```
 * { "format": "bank-o-matic/ozon-feed", "owner": "Иван", "exportedAt": "…",
 *   "accounts": [ { "accountNumber", "productTypeV3", "openDate", "balance" (копейки), "status" } ],
 *   "operations": [ <операция groupOperationsV3>, … ],
 *   "orders": { "<номер заказа>": { "shipments": [ { "items": [ { "name", "price", … } ] } ] } } }
 * ```
 *
 * Операции у Озона двух видов: покупки и возвраты на маркетплейсе (`groupOperationType`
 * OZON, у каждой номер заказа) и входящие СБП. Покупки — «Маркетплейсы»; что куплено,
 * адаптер пишет в описание (по нему ищет лента), а состав заказа целиком кладёт в
 * исходные данные операции (`order`) — его показывает карточка.
 *
 * Счёт у операции назван только типом продукта (`accountProductTypeV3`): анонимный кошелёк
 * EDS_ANON_810 со временем становится счётом EDS_UPRID_810. `accountToken` — подписанный
 * токен, который меняется в каждом ответе, — для id не годится (сборщик его и не сохраняет).
 *
 * `accounts` — список действующих счетов (`modalAccounts`) с остатком: анонимного кошелька, ставшего
 * счётом, в нём уже нет — импорт его закроет.
 */
@Component
class OzonJsonAdapter(
    @Value("\${app.timezone}") timezone: String
) : BankAdapter {

    override val bankId = "ozon"
    override val label = "Озон Банк"

    private val zone: ZoneId = ZoneId.of(timezone)

    override fun supports(root: JsonNode): Boolean = root.text("format") == FORMAT

    override fun parse(root: JsonNode, context: ImportContext): ParsedBatch {
        val skipped = mutableMapOf<String, Int>()
        val owner = root.text("owner")?.let(::normalizeName)
        val orders = root.get("orders")
        val list = root.get("accounts")?.values().orEmpty().filter { it.text("productTypeV3") != null }
        val numbers = list.associate { it.text("productTypeV3")!! to it.text("accountNumber") }

        val accounts = linkedMapOf<String, ParsedAccount>()
        for (acc in list) {
            val id = acc.text("productTypeV3")!!
            accounts[id] = ParsedAccount(
                externalId = id,
                name = "$label, ${accountName(id, numbers[id])}",
                currency = RUB,
                type = AccountType.CURRENT,
                openedOn = acc.text("openDate")?.let(LocalDate::parse),
                listed = acc.text("status") == OPENED,
                balance = acc.decimal("balance")?.movePointLeft(2)
            )
        }
        val operations = mutableListOf<ParsedOperation>()
        var withoutOrder = 0
        for (op in root.get("operations")?.values().orEmpty()) {
            val status = op.text("status")
            if (status != CONFIRMED) {
                skipped.merge("не проведена (${status?.removePrefix("GROUP_OPERATION_") ?: "—"})", 1, Int::plus)
                continue
            }
            val orderNumber = op.text("ozonOrderNumber")
            val order = orderNumber?.let { orders?.get(it) }?.takeIf { it.isObject }
            if (orderNumber != null && order == null) withoutOrder++
            val parsed = parseOperation(op, order, owner)
            if (parsed == null) {
                skipped.merge("без суммы", 1, Int::plus)
                continue
            }
            operations += parsed
            accounts.getOrPut(parsed.accountExternalId) {
                ParsedAccount(
                    externalId = parsed.accountExternalId,
                    name = "$label, ${accountName(parsed.accountExternalId, numbers[parsed.accountExternalId])}",
                    currency = RUB,
                    type = AccountType.CURRENT
                )
            }
        }

        val warnings = buildList {
            if (owner == null) add(OWNER_WARNING)
            if (withoutOrder > 0) add("У $withoutOrder покупок не загрузился состав заказа — повторите выгрузку позже")
        }
        log.debug { "Озон: разобрано ${operations.size}, пропущено $skipped, без состава $withoutOrder" }
        return ParsedBatch(
            accounts.values.toList(),
            operations,
            skipped,
            warnings,
            accountList = list.isNotEmpty(),
            exportedAt = root.text("exportedAt")?.let { Instant.parse(it) }
        )
    }

    private fun parseOperation(op: JsonNode, order: JsonNode?, owner: String?): ParsedOperation? {
        val id = op.text("groupID") ?: return null
        val amountNode = op.get("accountAmount") ?: return null
        val cents = amountNode.get("amountAbs")?.decimal("cents") ?: return null
        // Озон пишет рубли как RUR; других валют у кошелька нет.
        if (amountNode.get("amountAbs")?.text("currencyName") !in RUB_NAMES) return null
        val time = op.text("time") ?: return null

        val amount = cents.movePointLeft(2)
        val direction = if (amountNode.text("sign") == "POSITIVE") Direction.CREDIT else Direction.DEBIT
        val purpose = clean(op.text("purpose"))
        val counterparty = clean(op.text("counterpartyName"))

        val marketplace = op.text("groupOperationType") == OZON
        val self = !marketplace && direction == Direction.CREDIT && isFromSelf(op, purpose, owner)
        val counterpartyBank = if (self) counterparty?.let(Banks::idByName) else null

        val merchant = when {
            marketplace -> MERCHANT
            self -> "Себе ← ${counterpartyBank?.let(Banks::label) ?: "другой банк"}"
            else -> purpose ?: counterparty
        }
        val description = when {
            marketplace -> order?.let { goods(it, amount, direction) } ?: purpose
            else -> purpose
        }
        val bankCategory = when {
            marketplace -> MARKETPLACES
            self -> null
            // Входящий СБП не от себя — деньги от человека (возмещение и т.п.).
            op.text("groupOperationType") == SBP_INCOMING -> PEOPLE
            else -> clean(op.text("categoryGroupName"))
        }

        // Состав заказа — рядом с операцией банка: его показывает карточка операции.
        val raw = if (order != null && op is ObjectNode) op.deepCopy().also { it.set("order", order) } else op
        return ParsedOperation(
            externalId = id,
            authId = null,
            accountExternalId = op.text("accountProductTypeV3") ?: UNKNOWN_ACCOUNT,
            dateTime = LocalDateTime.ofInstant(Instant.parse(time), zone),
            direction = direction,
            amount = amount,
            currency = RUB,
            amountRub = amount,
            merchant = merchant,
            description = description?.take(DESCRIPTION_LIMIT),
            mcc = null,
            bankCategory = bankCategory,
            bankHint = if (self) BankHint.SELF else null,
            counterpartyBank = counterpartyBank,
            raw = raw
        )
    }

    /**
     * Перевод себе: отправитель — владелец (у Озона известно только имя, «Демо Тестович Д.»
     * начинается с него) или старое «Пополнение по номеру» — пополнение кошелька со своей
     * карты в другом банке по своему телефону.
     */
    private fun isFromSelf(op: JsonNode, purpose: String?, owner: String?): Boolean {
        if (op.text("groupOperationType") != SBP_INCOMING) return false
        if (purpose == TOP_UP_BY_PHONE) return true
        return owner != null && purpose != null && normalizeName(purpose).startsWith("$owner ")
    }

    /**
     * Что куплено — для описания. Частичный возврат иначе выглядел бы возвратом всего заказа,
     * поэтому у возврата — то, что вернули: отменённые отправления, если их сумма совпала с
     * возвратом (банк списывает заказ целиком, отменённое возвращает отдельно), или одна позиция
     * с той же суммой.
     */
    private fun goods(order: JsonNode, amount: BigDecimal, direction: Direction): String? {
        val shipments = order.get("shipments")?.values().orEmpty()
        val items = shipments.flatMap { it.get("items")?.values().orEmpty() }
        if (items.isEmpty()) return null
        val names = { list: List<JsonNode> ->
            list.mapNotNull { item ->
                clean(item.text("name"))?.let { name ->
                    val qty = item.get("quantity")?.takeIf { it.isNumber }?.intValue() ?: 1
                    if (qty > 1) "$name × $qty" else name
                }
            }.distinct().joinToString("; ").takeIf { it.isNotEmpty() }
        }
        if (direction == Direction.CREDIT) {
            val canceled = shipments.filter { it.text("status") == CANCELED_SHIPMENT }
                .flatMap { it.get("items")?.values().orEmpty() }
            val canceledSum = canceled.sumOf { it.decimal("price") ?: BigDecimal.ZERO }
            if (canceled.isNotEmpty() && canceledSum.compareTo(amount) == 0) return names(canceled)
            val matched = items.filter { it.decimal("price")?.compareTo(amount) == 0 }
            if (matched.size == 1) return names(matched)
        }
        return names(items)
    }

    private fun accountName(productType: String, number: String?): String = when {
        number != null -> "счёт ··${number.takeLast(4)}"
        productType == ANON_WALLET -> "кошелёк"
        else -> productType
    }

    private fun normalizeName(s: String): String = clean(s)?.lowercase()?.replace('ё', 'е') ?: s

    private fun clean(s: String?): String? = s?.replace(NON_BREAKING, " ")?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val FORMAT = "bank-o-matic/ozon-feed"
        const val CONFIRMED = "GROUP_OPERATION_CONFIRMED"
        const val OPENED = "OPENED"
        const val OZON = "OZON"
        const val SBP_INCOMING = "SBP_INCOMING"
        const val TOP_UP_BY_PHONE = "Пополнение по номеру"
        const val CANCELED_SHIPMENT = "Отменён"
        const val MERCHANT = "Ozon"
        const val MARKETPLACES = "Маркетплейсы"
        const val PEOPLE = "Переводы людям"
        const val ANON_WALLET = "EDS_ANON_810"
        const val UNKNOWN_ACCOUNT = "OZON_ACCOUNT"
        const val RUB = "RUB"
        val RUB_NAMES = setOf("RUR", "RUB")
        const val DESCRIPTION_LIMIT = 1000
        const val OWNER_WARNING =
            "В файле нет имени владельца — входящие переводы от себя посчитаны переводами людей"
        val NON_BREAKING = Regex("\\p{Zs}")
    }
}
