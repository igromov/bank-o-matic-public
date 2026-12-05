package app.bankomatic.overview.service

import app.bankomatic.overview.model.dto.OverviewRequest
import app.bankomatic.overview.model.dto.PaceForecastDto
import app.bankomatic.overview.model.dto.PaceResponse
import app.bankomatic.stats.model.dto.RecurringRequest
import app.bankomatic.stats.repository.StatsRepository
import app.bankomatic.stats.service.RecurringDetector
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@Service
class PaceService(private val repository: StatsRepository, @Value("\${app.timezone}") timezone: String) {
    private val zone = ZoneId.of(timezone)

    fun pace(request: OverviewRequest): PaceResponse {
        val (start, lastOperation) = repository.dataBounds(request.bankIds)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Операций ещё нет — загрузите выписку")
        val end = minOf(lastOperation, LocalDate.now(zone))
        val first = YearMonth.from(start)
        val last = YearMonth.from(end)
        val month = (request.month ?: last).coerceIn(first, last)
        val observedTo = minOf(month.atEndOfMonth(), end)
        val days = repository.dailyExpenses(month.atDay(1), observedTo, request.bankIds)
        val forecast = if (observedTo == month.atEndOfMonth()) null else {
            val payments = repository.merchantPayments(RecurringRequest(observedTo.minusMonths(12), observedTo, request.bankIds))
            val recurring = RecurringDetector.detect(payments, observedTo).filter { it.active }
            // Только прошлое относительно выбранного месяца, без утечки будущих операций.
            val months = (1L..6L).map { month.minusMonths(it) }.filter { it.atDay(1) >= start }
            val ordinary = repository.dailyExpenses(month.minusMonths(6).atDay(1), month.atDay(1).minusDays(1),
                request.bankIds, recurring.map { it.merchantKey }.toSet()).groupBy { YearMonth.from(it.date) }
            val rates = months.map { m ->
                (ordinary[m].orEmpty().fold(BigDecimal.ZERO) { acc, day -> acc + day.amount })
                    .coerceAtLeast(BigDecimal.ZERO).divide(BigDecimal(m.lengthOfMonth()), 2, RoundingMode.HALF_UP)
            }
            if (rates.size < 2) null else PaceForecastDto(
                dailyAmount = MonthWindows.median(rates)!!,
                historyMonths = rates.size,
                payments = PaceCalculator.payments(recurring, payments.filter { YearMonth.from(it.dateTime) == month }, observedTo)
            )
        }
        return PaceResponse(month, first, last, observedTo, days, forecast)
    }
}
