package app.bankomatic.importer.adapter.yandex

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.importer.adapter.BankAdapter
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.adapter.text
import app.bankomatic.importer.model.ParsedAccount
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.shared.Banks
import app.bankomatic.shared.CardMask
import app.bankomatic.shared.Direction
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Base64

private val log = KotlinLogging.logger {}

/**
 * Яндекс Банк (Яндекс Пэй). Готового JSON-ответа на период у веб-кабинета нет: лента —
 * GraphQL с курсором, поэтому файл собирает сборщик расширения (`extension/src/banks/yandex.ts`):
 *
 * ```
 * { "format": "bank-o-matic/yandex-feed", "owner": "Демо Д.", "exportedAt": "…",
 *   "homeProducts": [ { "id": "CARD", "value": { "amount": "4826.59", "currency": "RUB" } }, … ],
 *   "sources": [ { "filterId": "<SOURCE>::WALLET_pa_…", "title": "Карта Пэй",
 *                  "items": [ <операция ленты TransactionsFeedPfm>, … ] } ] }
 * ```
 *
 * `sources` — все свои продукты из фильтра ленты, то есть список счетов. Остаток — у продуктов
 * главной (`homeProducts`), но там они названы видом, а не id: карта Пэй (`CARD`) — это кошелёк
 * `WALLET_…`, единственный. Файлы старого скрипта для консоли — без `homeProducts`: без остатков
 * и без списка.
 *
 * Лента запрошена с фильтром по своему продукту — оплаты через Yandex Pay картами других
 * банков и баллы Плюса банк отсекает сам (они есть в выгрузке того банка). У входящих
 * операций скрипт добавляет `details` — карточку операции с банком отправителя.
 *
 * Тексты — на русском (скрипт просит `accept-language: ru`).
 */
@Component
class YandexJsonAdapter(
    @Value("\${app.timezone}") timezone: String,
    private val objectMapper: ObjectMapper
) : BankAdapter {

    override val bankId = "yandex"
    override val label = "Яндекс Банк"

    private val zone: ZoneId = ZoneId.of(timezone)

    override fun supports(root: JsonNode): Boolean = root.text("format") == FORMAT

    override fun parse(root: JsonNode, context: ImportContext): ParsedBatch {
        val skipped = mutableMapOf<String, Int>()
        val owner = root.text("owner")?.let(::normalizeName)
        val accounts = mutableListOf<ParsedAccount>()
        val operations = mutableListOf<ParsedOperation>()
        val warnings = mutableListOf<String>()
        val homeProducts = root.get("homeProducts")?.takeIf { it.isArray }
        val sources = root.get("sources")?.values().orEmpty()
        val wallets = sources.mapNotNull { it.text("filterId")?.substringAfter(SOURCE_PREFIX) }.filter { it.startsWith(WALLET) }

        for (source in sources) {
            val accountId = source.text("filterId")?.substringAfter(SOURCE_PREFIX) ?: continue
            accounts += ParsedAccount(
                externalId = accountId,
                name = "$label, ${source.text("title") ?: accountId}",
                currency = RUB,
                // Накопительные «Сейвы» тоже придут отдельным источником — как они выглядят, узнаем, когда появятся.
                type = AccountType.CURRENT,
                listed = homeProducts != null,
                balance = if (homeProducts != null && wallets == listOf(accountId)) cardBalance(homeProducts) else null
            )
            for (item in source.get("items")?.values().orEmpty()) {
                val status = item.text("statusCode")
                if (status != CLEAR) {
                    skipped.merge("не проведена (статус ${status ?: "—"})", 1, Int::plus)
                    continue
                }
                val op = parseOperation(item, accountId, owner)
                if (op == null) skipped.merge("без суммы в рублях (баллы Плюса и т.п.)", 1, Int::plus)
                else operations += op
            }
        }

        log.debug { "Яндекс: разобрано ${operations.size}, пропущено $skipped, владелец ${owner != null}" }
        if (owner == null) warnings += OWNER_WARNING
        if (homeProducts != null) {
            if (wallets.size > 1) warnings += "Карт Пэй в ленте несколько (${wallets.size}) — остаток не к чему привязать"
            unmatchedBalances(homeProducts).forEach { warnings += "Остаток «$it» не к чему привязать: такой счёт Яндекса ещё не разбирали" }
        }
        return ParsedBatch(
            accounts,
            operations,
            skipped,
            warnings,
            accountList = homeProducts != null,
            exportedAt = root.text("exportedAt")?.let { Instant.parse(it) }
        )
    }

    /** Остаток карты Пэй с главной, в рублях. */
    private fun cardBalance(homeProducts: JsonNode): BigDecimal? =
        homeProducts.values().firstOrNull { it.text("id") == CARD_PRODUCT }
            ?.get("value")?.takeIf { it.text("currency") == RUB }
            ?.text("amount")?.toBigDecimalOrNull()

    /** Продукты главной с деньгами, кроме карты и баллов Плюса, — накопительные и т.п., которых мы ещё не видели. */
    private fun unmatchedBalances(homeProducts: JsonNode): List<String> =
        homeProducts.values()
            .filter { it.text("id") !in KNOWN_PRODUCTS && it.get("value")?.text("currency") == RUB }
            .map { it.text("title") ?: it.text("id") ?: "?" }

    private fun parseOperation(item: JsonNode, accountId: String, owner: String?): ParsedOperation? {
        val money = item.get("amount")?.get("money")?.takeIf { it.isObject } ?: return null
        val amount = money.text("amount")?.toBigDecimalOrNull() ?: return null
        val currency = money.text("currency") ?: return null
        // Счета Яндекса — рублёвые; на случай иного честно не выдумываем курс.
        if (currency != RUB) return null
        val date = item.text("date") ?: return null
        val feedId = item.text("id") ?: return null

        val direction = if (item.text("direction") == "CREDIT") Direction.CREDIT else Direction.DEBIT
        val title = item.get("title")?.text("plain")?.let(::clean)
        val description = item.text("description")?.let(::clean)
        val service = title?.let { SERVICES[it.lowercase()] }

        val kind = when {
            description == TRANSFER -> OpKind.TRANSFER
            description == REFUND -> OpKind.REFUND
            description?.startsWith(FROM_CARD) == true -> OpKind.TOP_UP
            else -> OpKind.PURCHASE
        }
        val senderBank = detailField(item, SENDER_BANK)?.let(::clean)
        val self = when (kind) {
            // Пополнение с карты — с моей карты в другом банке (карту в Яндекс Пэй привязывает владелец).
            OpKind.TOP_UP -> true
            OpKind.TRANSFER -> direction == Direction.CREDIT && owner != null && title?.let(::normalizeName) == owner
            else -> false
        }

        val merchant = when {
            kind == OpKind.TOP_UP -> "Себе ← карта ··${description!!.takeLast(4)}"
            self -> "Себе ← ${senderBank ?: "другой банк"}"
            else -> service?.merchant ?: title?.replace("Яндекс.", "Яндекс ")
        }
        val bankCategory = when (kind) {
            OpKind.PURCHASE -> service?.category ?: description
            // Возврат уменьшает траты той же категории, что и покупка.
            OpKind.REFUND -> service?.category
            OpKind.TRANSFER -> description
            OpKind.TOP_UP -> null
        }

        return ParsedOperation(
            externalId = operationId(feedId),
            authId = null,
            accountExternalId = accountId,
            dateTime = LocalDateTime.ofInstant(Instant.parse(date), zone),
            direction = direction,
            amount = amount.abs(),
            currency = currency,
            amountRub = amount.abs(),
            merchant = merchant,
            description = description,
            mcc = null,
            bankCategory = bankCategory,
            bankHint = if (self) BankHint.SELF else null,
            counterpartyBank = if (self && senderBank != null) Banks.idByName(senderBank) else null,
            raw = item,
            // «С карты •••• 8106» — банк этой карты знает таблица карт (если карта загружена).
            counterpartyCard = if (kind == OpKind.TOP_UP) CardMask.of(description) else null
        )
    }

    /**
     * id ленты — склейка вида `FEED_VIEW::UNQ_YABANK::…::V4::[{"type":"DEPOT","operationId":"5386…"}]::true`.
     * Стабильный ключ — operationId из DEPOT (он же id карточки операции); если формат
     * поменяется — base64-сегмент, а в крайнем случае id целиком.
     */
    private fun operationId(feedId: String): String {
        val chain = feedId.substringAfter("::[", "").substringBeforeLast("]::", "")
        if (chain.isNotEmpty()) {
            try {
                objectMapper.readTree("[$chain]").values()
                    .firstOrNull { it.text("type") == "DEPOT" }
                    ?.text("operationId")
                    ?.let { return it }
            } catch (_: JacksonException) {
                // формат склейки поменялся — пробуем дальше
            }
        }
        return feedId.split("::")
            .filter { it.length % 4 == 0 && BASE64_ID.matches(it) }
            .firstNotNullOfOrNull { segment ->
                runCatching { String(Base64.getDecoder().decode(segment)) }.getOrNull()
                    ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            }
            ?: feedId
    }

    private fun detailField(item: JsonNode, name: String): String? =
        item.get("details")?.get("additionalFieldsList")?.values().orEmpty()
            .flatMap { it.get("additionalFields")?.values().orEmpty() }
            .firstOrNull { it.text("name") == name }
            ?.text("value")

    private enum class OpKind { PURCHASE, REFUND, TRANSFER, TOP_UP }

    /** Сервис Яндекса: получатель в том же виде, что у Т-Банка (`brand.name`), и категория, как у Т-Банка. */
    private class Service(val merchant: String, val category: String)

    /** «Демо Д. » в ленте и «Демо Д.» в шапке кабинета — одно имя. */
    private fun normalizeName(s: String): String = clean(s)?.lowercase()?.replace('ё', 'е') ?: s

    /** Неразрывные пробелы и дефисы (Т‑Банк через U+2011) — ключи из-за них расходились бы. */
    private fun clean(s: String): String? =
        s.replace(NON_BREAKING, " ").replace(NON_BREAKING_HYPHEN, "-").trim().takeIf { it.isNotEmpty() }

    private companion object {
        const val FORMAT = "bank-o-matic/yandex-feed"
        const val SOURCE_PREFIX = "<SOURCE>::"
        const val WALLET = "WALLET_"
        const val CARD_PRODUCT = "CARD"
        val KNOWN_PRODUCTS = setOf(CARD_PRODUCT, "PLUS")
        const val CLEAR = "CLEAR"
        const val RUB = "RUB"
        const val TRANSFER = "Перевод"
        const val REFUND = "Возврат"
        const val FROM_CARD = "С карты"
        const val SENDER_BANK = "Банк отправителя"
        const val OWNER_WARNING =
            "В файле нет имени владельца — входящие переводы от себя посчитаны переводами людей"
        val NON_BREAKING = Regex("\\p{Zs}")
        val NON_BREAKING_HYPHEN = Regex("[\\u2010\\u2011]")
        val BASE64_ID = Regex("[A-Za-z0-9+/]+={0,2}")

        /**
         * Сервисы Яндекса по заголовку операции. Категория банка у них часто просто «Яндекс»,
         * а одна и та же Лавка бывает то «Яндексом», то «Супермаркетами» — сервис точнее.
         */
        val SERVICES: Map<String, Service> = listOf(
            listOf("Такси", "Яндекс Go") to Service("Яндекс Такси", "Такси"),
            listOf("Лавка", "Яндекс Лавка") to Service("Яндекс Лавка", "Супермаркеты"),
            listOf("Еда", "Яндекс.Еда", "Яндекс Еда") to Service("Яндекс Еда", "Фастфуд"),
            listOf("Маркет", "Яндекс Маркет") to Service("Яндекс Маркет", "Маркетплейсы"),
            listOf("Заправки", "АЗК") to Service("Яндекс Заправки", "Заправки"),
            listOf("Доставка", "Яндекс.Доставка") to Service("Яндекс Доставка", "Различные услуги"),
            listOf("Яндекс Аптеки") to Service("Яндекс Аптеки", "Аптеки"),
            listOf("Афиша") to Service("Яндекс Афиша", "Развлечения"),
            listOf("Путешествия") to Service("Яндекс Путешествия", "Турагентства"),
            listOf("Яндекс Плюс") to Service("Яндекс Плюс", "Экосистема Яндекс"),
            listOf("Яндекс 360") to Service("Яндекс 360", "Экосистема Яндекс"),
            listOf("Яндекс.Почта") to Service("Яндекс Почта", "Экосистема Яндекс"),
            listOf("Сервисы Яндекса") to Service("Сервисы Яндекса", "Экосистема Яндекс"),
            listOf("Яндекс.Чаевые") to Service("Яндекс Чаевые", "Рестораны")
        ).flatMap { (titles, service) -> titles.map { it.lowercase() to service } }.toMap()
    }
}
