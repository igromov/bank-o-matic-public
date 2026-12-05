package app.bankomatic.overview.service

import app.bankomatic.category.model.Taxonomy
import app.bankomatic.overview.model.dto.CategoryNormDto
import app.bankomatic.overview.model.dto.OverviewRequest
import app.bankomatic.overview.model.dto.OverviewResponse
import app.bankomatic.stats.model.dto.RecurringRequest
import app.bankomatic.stats.model.dto.SummaryRequest
import app.bankomatic.stats.repository.StatsRepository
import app.bankomatic.stats.service.RecurringDetector
import app.bankomatic.stats.service.StatsService
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.YearMonth

/**
 * Обзор месяца. Всё считается из тех же «атомов», что и карта трат, — цифры обзора и карты за
 * тот же месяц обязаны совпадать.
 */
@Service
class OverviewService(
    private val statsService: StatsService,
    private val statsRepository: StatsRepository
) {

    fun overview(request: OverviewRequest): OverviewResponse {
        val bankIds = request.bankIds
        val (dataStart, dataEnd) = statsRepository.dataBounds(bankIds)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Операций ещё нет — загрузите выписку")
        val firstMonth = YearMonth.from(dataStart)
        val lastMonth = YearMonth.from(dataEnd)
        val month = (request.month ?: lastMonth).coerceIn(firstMonth, lastMonth)

        val window = MonthWindows.current(month, dataEnd)
        val summary = statsService.summary(SummaryRequest(window.from, window.to, bankIds))

        return OverviewResponse(
            month = month,
            dateFrom = window.from,
            dateTo = window.to,
            partial = window.to < month.atEndOfMonth(),
            firstMonth = firstMonth,
            lastMonth = lastMonth,
            summary = summary,
            categories = categories(month, window, firstMonth, bankIds),
            recurring = recurring(month, window, bankIds)
        )
    }

    private fun categories(
        month: YearMonth,
        window: DateWindow,
        firstMonth: YearMonth,
        bankIds: List<String>?
    ): List<CategoryNormDto> {
        val current = statsRepository.expenseByCategory(window.from, window.to, bankIds)
        val composition = statsRepository.expenseCompositionByCategory(window.from, window.to, bankIds)
        // Год назад — для средней нормы редких категорий; медиана берёт из него последние 6.
        // Месяцы до начала данных — не «ноль трат», а их отсутствие: в норму не идут.
        val history = MonthWindows.previous(month, window, MonthWindows.MEAN_NORM_MONTHS)
            .filter { YearMonth.from(it.from) >= firstMonth }
            .map { statsRepository.expenseByCategory(it.from, it.to, bankIds) }
            .filter { totals -> totals.values.any { it > BigDecimal.ZERO } }

        val categories = current.keys + history.flatMap { it.keys }
        return categories.map { category ->
            val amount = current[category]?.coerceAtLeast(BigDecimal.ZERO) ?: BigDecimal.ZERO
            val norm = MonthWindows.categoryNorm(history.map { (it[category] ?: BigDecimal.ZERO).coerceAtLeast(BigDecimal.ZERO) })
            val (count, largest) = composition[category] ?: (0 to null)
            CategoryNormDto(
                category = category,
                group = Taxonomy.find(category)?.group,
                amount = amount,
                norm = norm.value,
                normMonths = norm.months,
                normMean = norm.mean,
                count = count,
                largest = largest
            )
        }
            // редкую категорию без трат в этом месяце не показываем: «−100 %» у авиабилетов — не сигнал
            .filter { it.amount > BigDecimal.ZERO || (!it.normMean && (it.norm ?: BigDecimal.ZERO) > BigDecimal.ZERO) }
            .sortedByDescending { maxOf(it.amount, it.norm ?: BigDecimal.ZERO) }
    }

    private fun recurring(month: YearMonth, window: DateWindow, bankIds: List<String>?) =
        MonthWindows.recurringOfMonth(
            // Ритм — по году до конца окна: будущее не должно влиять на прошлый месяц.
            items = RecurringDetector.detect(
                statsRepository.merchantPayments(RecurringRequest(window.to.minusMonths(12), window.to, bankIds)),
                window.to
            ),
            monthPayments = statsRepository.merchantPayments(RecurringRequest(window.from, window.to, bankIds)),
            window = window,
            monthEnd = month.atEndOfMonth()
        )

}
