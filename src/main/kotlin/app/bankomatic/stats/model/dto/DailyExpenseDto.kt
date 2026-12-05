package app.bankomatic.stats.model.dto

import java.math.BigDecimal
import java.time.LocalDate

/** Дневное нетто категории, включая отрицательные дни с возвратами. */
data class DailyExpenseDto(val date: LocalDate, val category: String?, val amount: BigDecimal)
