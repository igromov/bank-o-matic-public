package app.bankomatic.importer.adapter.raiffeisen

import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.adapter.decimal
import app.bankomatic.importer.adapter.text
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.currency.service.CurrencyRates
import org.springframework.stereotype.Component
import java.time.Duration

/** Сопоставляет строки разных источников один к одному, а кредитный платёж — с суммой двух строк PDF. */
@Component
class RaiffeisenHistoryMerger(private val rates: CurrencyRates) {
    fun merge(batch: ParsedBatch, context: ImportContext, pdf: Boolean): ParsedBatch {
        val stored = context.bankOperations
        if (stored.isEmpty() && !pdf) return batch
        val incoming = batch.operations
        val used = mutableSetOf<String>()
        val result = mutableMapOf<String, ParsedOperation>()
        val warnings = batch.warnings.toMutableList()
        var matched = 0
        var unresolved = 0
        val handled = mutableSetOf<String>()

        if (!pdf) {
            val canonical = stored.associateBy { it.externalId }
            for (op in incoming) {
                val old = canonical[op.externalId] ?: continue
                handled += op.externalId
                used += old.externalId
                result[op.externalId] = op.copy(authId = old.authId ?: op.authId)
            }
        }

        // Наиболее точные совпадения первыми: одинаковые суммы рядом по времени — отдельные операции.
        val edges = incoming.flatMap { op -> stored.filter { old ->
            (pdf || isPdf(old)) && compatible(op, old) &&
                (sameId(op, old) || originalCurrencyMatch(op, old) ||
                    (op.raw.get("unresolvedCurrency")?.asBoolean() != true && op.amount.compareTo(old.amount) == 0))
        }.map { old -> Triple(op, old, if (sameId(op, old)) -1L else gap(op, old)) } }.sortedBy { it.third }
        for ((op, old, _) in edges) {
            if (op.externalId in handled || old.externalId in used) continue
            // Две PDF-строки в новом файле не должны схлопываться с одной старой по разным id.
            if (isPdf(op) && isPdf(old) && !sameId(op, old)) continue
            handled += op.externalId; used += old.externalId; matched++
            result[op.externalId] = when {
                pdf && isPdf(old) -> op.copy(amountRub = old.amountRub)
                pdf -> old
                else -> op.copy(authId = old.externalId)
            }
        }

        // PDF: сопоставить две строки долга/процентов с одним сохранённым платежом API.
        // API после PDF: оставить уже сохранённые две строки, без удаления заметок и ручных правок.
        val singles = if (pdf) stored.filter { !isPdf(it) && it.externalId !in used && loan(it) }
            else incoming.filter { it.externalId !in handled && loan(it) }
        val parts = if (pdf) incoming.filter { it.externalId !in handled && loan(it) }
            else stored.filter { isPdf(it) && it.externalId !in used && loan(it) }
        for (single in singles) {
            val candidates = parts.filter { part ->
                (if (pdf) part.externalId !in handled else part.externalId !in used) && compatible(single, part)
            }
            val pair = candidates.indices.firstNotNullOfOrNull { i ->
                (i + 1 until candidates.size).firstNotNullOfOrNull { j ->
                    val a = candidates[i]; val b = candidates[j]
                    if (a.dateTime.toLocalDate() == b.dateTime.toLocalDate() && (a.amount + b.amount).compareTo(single.amount) == 0) a to b else null
                }
            } ?: continue
            if (pdf) {
                handled += pair.first.externalId; handled += pair.second.externalId; used += single.externalId
                result[pair.first.externalId] = single
                matched += 2
            } else {
                handled += single.externalId; used += pair.first.externalId; used += pair.second.externalId
                result[pair.first.externalId] = pair.first; result[pair.second.externalId] = pair.second
                matched++
            }
        }
        for (op in incoming) {
            if (op.externalId in handled) continue
            if (pdf && op.raw.get("unresolvedCurrency")?.asBoolean() == true) {
                unresolved++
                warnings += "Строка PDF ${op.raw.get("row")}: валютная покупка ${op.raw.get("originalAmount")} ${op.raw.text("originalCurrency")} без точной суммы в валюте счёта — не добавлена"
            } else result[op.externalId] = op
        }
        if (matched > 0) warnings += "PDF/API: сопоставлено $matched операций; повторные строки не добавляются"
        val skipped = if (unresolved > 0) batch.skipped + ("PDF: нет точной суммы в валюте счёта" to unresolved) else batch.skipped
        val resolved = result.values.mapNotNull { op ->
            if (!pdf || !isPdf(op) || op.currency == "RUB") return@mapNotNull op
            val previous = stored.firstOrNull { sameId(op, it) }
            if (previous != null) return@mapNotNull op.copy(amountRub = previous.amountRub)
            val rate = rates.rubPerUnit(op.currency, op.dateTime.toLocalDate())
                ?: error("Нет курса ${op.currency} на ${op.dateTime.toLocalDate()}: PDF не импортирован")
            warnings += "PDF: рубли ${op.currency}-операции от ${op.dateTime.toLocalDate()} — по курсу ЦБ"
            op.copy(amountRub = (op.amount * rate).setScale(2, java.math.RoundingMode.HALF_UP))
        }
        return batch.copy(operations = resolved, warnings = warnings, skipped = skipped)
    }

    private fun compatible(a: ParsedOperation, b: ParsedOperation) =
        a.accountExternalId == b.accountExternalId && a.direction == b.direction && a.currency == b.currency &&
            (sameId(a, b) || Duration.between(a.dateTime.toLocalDate().atStartOfDay(), b.dateTime.toLocalDate().atStartOfDay()).abs().toDays() <= 4)
    private fun sameId(a: ParsedOperation, b: ParsedOperation) = a.externalId == b.externalId || a.externalId == b.authId || a.authId == b.externalId
    private fun gap(a: ParsedOperation, b: ParsedOperation) = Duration.between(a.dateTime, b.dateTime).abs().seconds
    private fun isPdf(op: ParsedOperation) = op.raw.text("format") == RaiffeisenPdfAdapter.PDF_OPERATION
    private fun loan(op: ParsedOperation) = op.bankCategory == "Кредиты" || op.raw.text("operationSubtype") in setOf("PLAN_PAYMENT", "PART_EARLY_PAYMENT")
    private fun originalCurrencyMatch(a: ParsedOperation, b: ParsedOperation): Boolean {
        val pdf = if (isPdf(a)) a else if (isPdf(b)) b else return false
        val api = if (pdf === a) b else a
        val money = api.raw.get("operationAmount")?.get("amount") ?: return false
        return money.text("currencyId")?.let { if (it == "RUR") "RUB" else it } == pdf.raw.text("originalCurrency") &&
            money.decimal("value")?.abs()?.compareTo(pdf.raw.decimal("originalAmount")) == 0
    }
}
