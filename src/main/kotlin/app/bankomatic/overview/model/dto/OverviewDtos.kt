package app.bankomatic.overview.model.dto

import app.bankomatic.stats.model.dto.SummaryResponse
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

data class OverviewRequest(
    /** null — последний месяц, за который есть данные. */
    val month: YearMonth? = null,
    val bankIds: List<String>? = null
)

/**
 * Обзор месяца — главная страница: куда делись деньги, какие категории вышли за свою норму,
 * что из регулярного списалось.
 */
data class OverviewResponse(
    val month: YearMonth,
    /** Окно месяца: с 1-го числа до конца месяца или до последнего дня с данными. */
    val dateFrom: LocalDate,
    val dateTo: LocalDate,
    /** Месяц ещё не закончился (или данные за него загружены не до конца). */
    val partial: Boolean,
    /** Границы навигации — месяцы, за которые вообще есть данные. */
    val firstMonth: YearMonth,
    val lastMonth: YearMonth,
    val summary: SummaryResponse,
    val categories: List<CategoryNormDto>,
    val recurring: List<MonthRecurringDto>
)

/**
 * Трата категории за месяц против её нормы — медианы тех же окон в 6 предыдущих месяцах
 * (у неполного месяца — тех же первых N дней), у редкой категории — среднего за 12.
 * Месяцы без данных в норму не идут.
 */
data class CategoryNormDto(
    val category: String?,
    val group: String?,
    val amount: BigDecimal,
    /** null — истории нет ни за один предыдущий месяц. */
    val norm: BigDecimal?,
    val normMonths: Int,
    /** Норма — среднее за год, а не медиана: категорию платят не каждый месяц. */
    val normMean: Boolean,
    /** Сколько трат в месяце (без возвратов) и крупнейшая — из чего сложено отклонение. */
    val count: Int,
    val largest: BigDecimal?
)

enum class RecurringStatus {
    /** Списание в этом месяце есть. */
    PAID,
    /** Ожидается позже в этом месяце. */
    EXPECTED,
    /** Ожидался раньше конца окна, но списания не видно. */
    MISSING
}

data class MonthRecurringDto(
    val merchantKey: String,
    val name: String,
    val category: String?,
    val status: RecurringStatus,
    /** Дата списания (PAID) или ожидаемая дата. */
    val date: LocalDate,
    /** Списано в этом месяце (PAID) или типичная сумма. */
    val amount: BigDecimal,
    val periodDays: Int
)
