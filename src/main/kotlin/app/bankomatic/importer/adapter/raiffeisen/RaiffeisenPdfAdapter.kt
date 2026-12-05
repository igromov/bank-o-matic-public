package app.bankomatic.importer.adapter.raiffeisen

import app.bankomatic.category.model.BankHint
import app.bankomatic.importer.adapter.BankAdapter
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedAccount
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.shared.Banks
import app.bankomatic.shared.CardMask
import app.bankomatic.shared.Direction
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.security.MessageDigest

/** PDF дополняет историю JSON, не перезаписывает список счетов и более свежие снимки остатков. */
@Component
class RaiffeisenPdfAdapter(private val reader: RaiffeisenPdfReader, private val mapper: ObjectMapper) : BankAdapter {
    override val bankId = "raiffeisen"
    override val label = "Райффайзен · PDF"
    override fun supports(root: JsonNode) = false
    override fun parse(root: JsonNode, context: ImportContext): ParsedBatch = error("Ожидается PDF-файл")

    fun parse(content: ByteArray, context: ImportContext): ParsedBatch = parse(reader.read(content), context)

    internal fun parse(statement: RaiffeisenPdfReader.Statement, context: ImportContext): ParsedBatch {
        val suffix = statement.account.takeLast(4)
        val account = context.knownAccounts.filter { it.currency == statement.currency && "··$suffix" in it.name }.singleOrNull()
            ?: error("Сначала загрузите JSON Райффайзена: не найден однозначный счёт ··$suffix ${statement.currency}")
        val occurrences = mutableMapOf<String, Int>()
        val operations = statement.rows.map { row ->
            val details = row.details
            val source = listOf(statement.account, row.date, row.time, row.document, row.credit,
                row.originalAmount.stripTrailingZeros(), row.originalCurrency, details, row.card).joinToString("|")
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(source.toByteArray()).joinToString("") { "%02x".format(it) }.take(48)
            val occurrence = occurrences.merge(fingerprint, 1, Int::plus)!!
            val id = "raif-pdf:$fingerprint:$occurrence"
            val foreign = row.originalCurrency != statement.currency
            val fee = Regex("(?iu)комисси|уведомлени|пакет услуг").containsMatchIn(details)
            val refund = details.startsWith("Возврат покупки", ignoreCase = true)
            val deposit = Regex("(?iu)(?:открытие|закрытие|пополнение).{0,30}вклада").containsMatchIn(details)
            val cashIn = Regex("(?iu)Внесение наличных|Пополнение наличными").containsMatchIn(details)
            val own = Regex("(?iu)Перевод собственных средств|На свой сч[её]т|Конверсионная операция").containsMatchIn(details)
            val tbank = Regex("(?iu)TINKOFF|TCS BANK|ТИНЬКОФФ").containsMatchIn(details)
            val investment = Regex("(?iu)брокерск").containsMatchIn(details)
            val phone = Regex("(?iu)перевод.+(?:номер|телефон)|Ruble transfer by phone|(?:^|,)(?:От:|From:)|перевод между картами|перевод с карты на карту|Зачисление средств на карту (?:с карты|из стороннего)").containsMatchIn(details)
            val category = when {
                fee -> "Услуги банка"
                Regex("(?iu)Выплата процентов|Interest$").containsMatchIn(details) -> "Проценты"
                Regex("(?iu)заработн\\p{L}*\\s+плат|зарплат|аванс").containsMatchIn(details) -> "Зарплата"
                Regex("(?iu)Погашение.+(?:долг|процент)|\\b(?:PRIN|INTR) REPAY\\b").containsMatchIn(details) -> "Кредиты"
                Regex("(?iu)выдача наличных|снятие наличных|получение наличных").containsMatchIn(details) -> "Наличные"
                phone -> "Переводы"
                else -> null
            }
            val hint = when {
                fee -> null
                refund -> BankHint.REFUND
                deposit -> BankHint.DEPOSIT
                cashIn -> BankHint.TOP_UP
                investment -> BankHint.INVEST
                own || tbank -> BankHint.SELF
                else -> null
            }
            val otherBank = if (tbank) "tbank" else if (own) {
                Regex("(?iu)На свой сч[её]т (.+?)(?: По пост[.]|$)").find(details)?.groupValues?.get(1)?.let(Banks::idByName)
                    ?: "raiffeisen"
            } else if (deposit) "raiffeisen" else null
            val direction = if (row.credit) Direction.CREDIT else Direction.DEBIT
            val merchant = when {
                fee || category == "Проценты" -> "Райффайзен"
                hint == BankHint.SELF -> if (row.credit) "Себе ← ${Banks.label(otherBank!!)}" else "Себе → ${Banks.label(otherBank!!)}"
                investment -> "Брокерский счёт"
                else -> Regex("CARD \\*\\*\\d{4} \\d{2}[A-Z]{3} [A-Z]{3} [\\d.]+ (.+)").find(details)?.groupValues?.get(1)
                    ?: Regex("(?iu)(?:От:|From:) (\\p{L}+ (?:\\p{L}[.] ?){1,2})").find(details)?.groupValues?.get(1)?.trim()
                    ?: Regex("(?iu)(?:От:|From:) (.+?)(?: Перевод средств| Ruble transfer)").find(details)?.groupValues?.get(1)
            }
            val raw = mapper.createObjectNode().apply {
                put("format", PDF_OPERATION); put("statementKey", id); put("account", statement.account)
                put("date", row.date.toString()); put("document", row.document); put("details", details)
                put("originalAmount", row.originalAmount); put("originalCurrency", row.originalCurrency)
                put("unresolvedCurrency", foreign); put("page", row.page); put("row", row.number)
            }
            ParsedOperation(id, null, account.externalId, row.date.atTime(row.time), direction,
                row.originalAmount, statement.currency, row.originalAmount, merchant, details, null, category, hint, otherBank, raw,
                card = CardMask.of(row.card))
        }
        return ParsedBatch(
            accounts = listOf(ParsedAccount(account.externalId, account.name, account.currency, account.type)),
            operations = operations,
            warnings = listOf("PDF ··$suffix: ${statement.rows.size} строк; остаток ${statement.closing} ${statement.currency}. Остатки счетов сохраняются из JSON банка.")
        )
    }

    companion object { const val PDF_OPERATION = "bank-o-matic/raiffeisen-pdf-operation" }
}
