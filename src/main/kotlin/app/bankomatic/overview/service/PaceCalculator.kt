package app.bankomatic.overview.service

import app.bankomatic.overview.model.dto.PacePaymentDto
import app.bankomatic.stats.model.dto.MerchantPayment
import app.bankomatic.stats.model.dto.RecurringItemDto
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/** Будущие списания не дублируют уже оплаченные; просроченное ожидаем на следующий день. */
object PaceCalculator {
    fun payments(items: List<RecurringItemDto>, paid: List<MerchantPayment>, observedTo: LocalDate): List<PacePaymentDto> {
        val month = YearMonth.from(observedTo)
        val end = month.atEndOfMonth()
        if (observedTo == end) return emptyList()
        return items.filter { it.active }.flatMap { item ->
            if (item.periodDays in 25..36) {
                val spent = paid.filter { it.merchantKey == item.merchantKey }
                    .fold(BigDecimal.ZERO) { acc, payment -> acc + payment.amount }
                val remaining = (item.amount - spent).coerceAtLeast(BigDecimal.ZERO)
                if (remaining.signum() == 0 || (spent.signum() == 0 && item.nextExpected > end)) emptyList()
                else listOf(PacePaymentDto(maxOf(observedTo.plusDays(1), item.nextExpected).coerceAtMost(end), item.name, remaining))
            } else {
                val result = mutableListOf<PacePaymentDto>()
                var date = maxOf(item.nextExpected, observedTo.plusDays(1))
                while (date <= end) {
                    result += PacePaymentDto(date, item.name, item.amount)
                    date = date.plusDays(item.periodDays.coerceAtLeast(1).toLong())
                }
                result
            }
        }.sortedBy { it.date }
    }
}
