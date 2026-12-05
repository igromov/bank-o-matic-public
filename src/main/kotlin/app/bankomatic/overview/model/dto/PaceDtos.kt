package app.bankomatic.overview.model.dto

import app.bankomatic.stats.model.dto.DailyExpenseDto
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

data class PacePaymentDto(val date: LocalDate, val name: String, val amount: BigDecimal)
data class PaceForecastDto(
    val dailyAmount: BigDecimal,
    val historyMonths: Int,
    val payments: List<PacePaymentDto>
)
data class PaceResponse(
    val month: YearMonth,
    val firstMonth: YearMonth,
    val lastMonth: YearMonth,
    val observedTo: LocalDate,
    val days: List<DailyExpenseDto>,
    /** null — полный месяц или меньше двух полных месяцев истории. */
    val forecast: PaceForecastDto?
)
