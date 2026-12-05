package app.bankomatic.overview.service

import app.bankomatic.overview.model.dto.MonthRecurringDto
import app.bankomatic.overview.model.dto.RecurringStatus
import app.bankomatic.stats.model.dto.MerchantPayment
import app.bankomatic.stats.model.dto.RecurringItemDto
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

/** Окно дат включительно. */
data class DateWindow(val from: LocalDate, val to: LocalDate)

/** Норма категории: значение, по скольким месяцам и как посчитана. */
data class CategoryNorm(val value: BigDecimal?, val months: Int, val mean: Boolean)

/**
 * Чистые расчёты обзора: окна месяцев, норма категории, статусы регулярных платежей.
 */
object MonthWindows {

    const val NORM_MONTHS = 6
    /** Окно средней нормы у редких категорий. */
    const val MEAN_NORM_MONTHS = 12

    /**
     * Окно месяца: до конца месяца или до последнего дня с данными — банки выгружаются с
     * лагом, и неполный месяц иначе выглядел бы «экономным».
     */
    fun current(month: YearMonth, dataEnd: LocalDate): DateWindow =
        DateWindow(month.atDay(1), minOf(month.atEndOfMonth(), dataEnd))

    /**
     * Те же окна в [count] предыдущих месяцах: у полного месяца — месяцы целиком, у неполного —
     * те же первые N дней (8 дней октября сравниваются с 8 днями сентября, а не с целым).
     */
    fun previous(month: YearMonth, window: DateWindow, count: Int = NORM_MONTHS): List<DateWindow> {
        val full = window.to == month.atEndOfMonth()
        val days = window.to.dayOfMonth
        return (1..count).map { k ->
            val m = month.minusMonths(k.toLong())
            DateWindow(m.atDay(1), if (full) m.atEndOfMonth() else m.atDay(minOf(days, m.lengthOfMonth())))
        }
    }

    /**
     * Норма категории по прошлым месяцам с данными (свежие первыми): обычно — медиана последних
     * [NORM_MONTHS]. Категорию, которую платят не каждый месяц (ЖКХ «когда вспомню», раз в 1–3
     * месяца), медиана занижает — каждый платёж выглядел бы «+300 %», — её норма — среднее за
     * [MEAN_NORM_MONTHS] месяцев.
     */
    fun categoryNorm(history: List<BigDecimal>): CategoryNorm {
        val recent = history.take(NORM_MONTHS)
        if (recent.isEmpty()) return CategoryNorm(null, 0, false)
        val year = history.take(MEAN_NORM_MONTHS)
        val rare = recent.any { it.signum() == 0 } && year.any { it > BigDecimal.ZERO }
        if (!rare) return CategoryNorm(median(recent), recent.size, false)
        val mean = year.fold(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal(year.size), 2, RoundingMode.HALF_UP)
        return CategoryNorm(mean, year.size, true)
    }

    fun median(values: List<BigDecimal>): BigDecimal? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid]
        else (sorted[mid - 1] + sorted[mid]).divide(BigDecimal(2), 2, RoundingMode.HALF_UP)
    }

    /**
     * Что из регулярного касается месяца: списанное в нём (PAID) и ожидавшееся в нём по ритму
     * получателя — ещё впереди (EXPECTED) или уже должно было пройти, а его нет (MISSING).
     * Прекратившиеся платежи без списания в месяце не показываются.
     */
    fun recurringOfMonth(
        items: List<RecurringItemDto>,
        monthPayments: List<MerchantPayment>,
        window: DateWindow,
        monthEnd: LocalDate
    ): List<MonthRecurringDto> {
        val paidBy = monthPayments.groupBy { it.merchantKey }
        return items.mapNotNull { item ->
            val paid = paidBy[item.merchantKey]
            if (paid != null) {
                return@mapNotNull MonthRecurringDto(
                    merchantKey = item.merchantKey,
                    name = item.name,
                    category = item.category,
                    status = RecurringStatus.PAID,
                    date = paid.maxOf { it.dateTime }.toLocalDate(),
                    amount = paid.fold(BigDecimal.ZERO) { acc, p -> acc + p.amount },
                    periodDays = item.periodDays
                )
            }
            val expected = item.nextExpected
            if (!item.active || expected < window.from || expected > monthEnd) return@mapNotNull null
            MonthRecurringDto(
                merchantKey = item.merchantKey,
                name = item.name,
                category = item.category,
                status = if (expected > window.to) RecurringStatus.EXPECTED else RecurringStatus.MISSING,
                date = expected,
                amount = item.amount,
                periodDays = item.periodDays
            )
        }.sortedWith(compareBy<MonthRecurringDto> { it.date }.thenBy { it.name })
    }
}
