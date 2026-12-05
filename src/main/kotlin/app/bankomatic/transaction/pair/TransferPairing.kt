package app.bankomatic.transaction.pair

import app.bankomatic.shared.Direction
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime

/** Перемещение — кандидат в пару. */
data class TransferCandidate(
    val id: Long,
    val accountId: Long,
    val bankId: String,
    val direction: Direction,
    val amountRub: BigDecimal,
    val dateTime: LocalDateTime,
    /** Банк на той стороне, если банк его назвал. */
    val counterpartyBank: String?
)

/**
 * Встречные операции перемещения: списание на одном своём счёте ↔ зачисление на другом.
 *
 * Общего id у сторон нет (у Т-Банка нет кода СБП), поэтому пара — по сумме и времени: межбанковский
 * СБП доходит за секунды (Т-Банк → Яндекс: 2–5 с), перевод между своими счетами и пополнение
 * вклада — в ту же секунду. Чтобы не связать с чужим переводом той же суммы, обе стороны —
 * перемещения, а названный банк на той стороне должен совпадать с банком встречной.
 *
 * Жадно по близости во времени: две «пятёрки» подряд разойдутся по своим парам.
 */
object TransferPairing {

    val WINDOW: Duration = Duration.ofMinutes(10)

    /** Пары (id списания, id зачисления). */
    fun match(candidates: List<TransferCandidate>): List<Pair<Long, Long>> {
        val credits = candidates.filter { it.direction == Direction.CREDIT }
            .groupBy { it.amountRub.stripTrailingZeros() }

        val edges = candidates.filter { it.direction == Direction.DEBIT }.flatMap { debit ->
            credits[debit.amountRub.stripTrailingZeros()].orEmpty()
                .filter { compatible(debit, it) }
                .mapNotNull { credit ->
                    val gap = Duration.between(debit.dateTime, credit.dateTime).abs()
                    when {
                        gap <= WINDOW -> Edge(debit.id, credit.id, gap)
                        sameDayWithoutTime(debit, credit) -> Edge(debit.id, credit.id, Duration.ofDays(2) + gap)
                        else -> null
                    }
                }
        }

        val used = mutableSetOf<Long>()
        val pairs = mutableListOf<Pair<Long, Long>>()
        for (edge in edges.sortedWith(compareBy<Edge> { it.gap }.thenBy { it.debitId }.thenBy { it.creditId })) {
            if (edge.debitId in used || edge.creditId in used) continue
            used += edge.debitId
            used += edge.creditId
            pairs += edge.debitId to edge.creditId
        }
        return pairs
    }

    /** У старого Райффайзена 00:00 означает дату без времени. Точные совпадения — первые. */
    private fun sameDayWithoutTime(debit: TransferCandidate, credit: TransferCandidate): Boolean =
        debit.dateTime.toLocalDate() == credit.dateTime.toLocalDate() &&
            ((debit.bankId == "raiffeisen" && debit.dateTime.toLocalTime() == LocalTime.MIDNIGHT) ||
                (credit.bankId == "raiffeisen" && credit.dateTime.toLocalTime() == LocalTime.MIDNIGHT)) &&
            (debit.counterpartyBank == credit.bankId || credit.counterpartyBank == debit.bankId)

    private fun compatible(debit: TransferCandidate, credit: TransferCandidate): Boolean =
        debit.accountId != credit.accountId &&
            (debit.counterpartyBank == null || debit.counterpartyBank == credit.bankId) &&
            (credit.counterpartyBank == null || credit.counterpartyBank == debit.bankId)

    private data class Edge(val debitId: Long, val creditId: Long, val gap: Duration)
}
