package app.bankomatic.importer.adapter

import app.bankomatic.account.model.Account
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.importer.model.ParsedBatch
import tools.jackson.databind.JsonNode
import java.math.BigDecimal

/**
 * Адаптер банка: разбирает JSON-ответ веб-кабинета. Банк определяется по содержимому
 * файла ([supports]) — выбирать его руками при загрузке не нужно.
 */
interface BankAdapter {
    val bankId: String
    val label: String

    fun supports(root: JsonNode): Boolean

    fun parse(root: JsonNode, context: ImportContext = ImportContext()): ParsedBatch
}

/** Что импорт знает о банке до этого файла. */
class ImportContext(
    /**
     * Исходный JSON уже сохранённых переводов себе этого банка: по ним адаптер узнаёт владельца,
     * даже если в самом файле помеченных переводов нет (выгрузка Т-Банка за старый год).
     */
    selfTransfers: Lazy<List<JsonNode>> = lazyOf(emptyList()),
    knownAccounts: Lazy<List<Account>> = lazyOf(emptyList()),
    bankOperations: Lazy<List<ParsedOperation>> = lazyOf(emptyList())
) {
    val selfTransfers: List<JsonNode> by selfTransfers
    val knownAccounts: List<Account> by knownAccounts
    val bankOperations: List<ParsedOperation> by bankOperations
}

/** Непустая строка поля или null — пустые строки банков в БД не тащим. */
internal fun JsonNode.text(name: String): String? =
    get(name)?.takeIf { it.isString }?.stringValue()?.trim()?.takeIf { it.isNotEmpty() }

/** Число — или число строкой: АТБ отдаёт остатки так (`"amount": "634.53"`). */
internal fun JsonNode.decimal(name: String): BigDecimal? {
    val node = get(name) ?: return null
    return when {
        node.isNumber -> node.decimalValue()
        node.isString -> node.stringValue().trim().toBigDecimalOrNull()
        else -> null
    }
}
