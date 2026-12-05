package app.bankomatic.stats.service

import app.bankomatic.stats.model.dto.MerchantPayment
import app.bankomatic.stats.model.dto.RecurringItemDto
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * Эвристический детектор регулярных платежей (подписки, связь, ЖКХ).
 *
 * Получатель считается регулярным, если платежей ≥ [MIN_PAYMENTS], медианный интервал
 * попадает в одну из канонических каденций ([CADENCES] — неделя/2 недели/месяц/квартал/год;
 * «раз в 48 дней» — совпадение, а не подписка), интервалы стабильны
 * (большинство в пределах ±25% от медианы) и суммы стабильны (MAD/медиана ≤ 30%).
 *
 * Второй режим — **по месяцам** ([analyzeMonthly]): месячный платёж, который идёт неровно или несколькими
 * частями (Т-Мобайл: два платежа в месяц с шагом 12/18 дней, Ростелеком: то 8, то 47 дней). Интервалы
 * тут ничего не значат — важно, что получатель есть почти в каждом месяце ([MIN_MONTH_SHARE]) и сумма за
 * месяц стабильна. Частые покупки (магазины, такси: десятки платежей в месяц) отсекает
 * [MAX_PAYMENTS_PER_MONTH].
 * Чистая функция — детерминирована и покрыта юнит-тестом.
 */
object RecurringDetector {

    private const val MIN_PAYMENTS = 3
    /** Каденции реальных регулярных платежей, в днях. */
    private val CADENCES = listOf(5.5..8.5, 12.5..16.5, 25.0..36.0, 82.0..100.0, 340.0..390.0)
    /** Доля интервалов, обязанных попасть в ±25% от медианного. */
    private const val MIN_REGULAR_SHARE = 0.7
    /** Максимальный разброс сумм: медианное абсолютное отклонение / медиана. */
    private const val MAX_AMOUNT_SPREAD = 0.30
    /** Режим «по месяцам»: минимум месяцев с платежом (из окна в год). */
    private const val MIN_MONTHS = 5
    /** Доля месяцев с платежом между первым и последним. */
    private const val MIN_MONTH_SHARE = 0.7
    /** Больше — это уже привычка покупок, а не платёж. */
    private const val MAX_PAYMENTS_PER_MONTH = 4.0
    /** Средняя длина месяца в днях — для оценки месячной нагрузки. */
    private val DAYS_PER_MONTH = BigDecimal("30.44")
    private const val MONTH_DAYS = 30

    fun detect(payments: List<MerchantPayment>, today: LocalDate): List<RecurringItemDto> {
        // активность меряем от конца имеющихся данных: если выписки давно не
        // импортировались, живые подписки не должны выглядеть «прекратившимися»
        val referenceDate = payments.maxOfOrNull { it.dateTime.toLocalDate() } ?: today
        return payments.groupBy { it.merchantKey }
            .values
            .mapNotNull { analyzeMerchant(it, referenceDate) ?: analyzeMonthly(it, referenceDate) }
            .sortedWith(compareByDescending<RecurringItemDto> { it.active }.thenByDescending { it.monthlyAmount })
    }

    private fun analyzeMerchant(payments: List<MerchantPayment>, referenceDate: LocalDate): RecurringItemDto? {
        if (payments.size < MIN_PAYMENTS) return null
        val sorted = payments.sortedBy { it.dateTime }

        val dates = sorted.map { it.dateTime.toLocalDate() }
        val intervals = dates.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b).toDouble() }
        val medianInterval = medianOf(intervals)
        if (CADENCES.none { medianInterval in it }) return null

        val regularShare = intervals.count {
            it >= medianInterval * 0.75 && it <= medianInterval * 1.25
        }.toDouble() / intervals.size
        if (regularShare < MIN_REGULAR_SHARE) return null

        val amounts = sorted.map { it.amount.toDouble() }
        val medianAmount = medianOf(amounts)
        if (medianAmount <= 0.0) return null
        val amountSpread = medianOf(amounts.map { kotlin.math.abs(it - medianAmount) }) / medianAmount
        if (amountSpread > MAX_AMOUNT_SPREAD) return null

        val periodDays = medianInterval.toInt().coerceAtLeast(1)
        val amount = BigDecimal.valueOf(medianAmount).setScale(2, RoundingMode.HALF_UP)
        val lastDate = dates.last()
        val nextExpected = lastDate.plusDays(periodDays.toLong())
        val monthlyAmount = amount.multiply(DAYS_PER_MONTH)
            .divide(BigDecimal(periodDays), 2, RoundingMode.HALF_UP)
        // просрочка больше половины периода после ожидаемой даты — платежи, видимо, прекратились
        val active = !referenceDate.isAfter(nextExpected.plusDays((periodDays / 2).toLong()))

        val category = sorted.mapNotNull { it.category }
            .groupingBy { it }.eachCount()
            .maxByOrNull { it.value }?.key

        return RecurringItemDto(
            merchantKey = sorted.first().merchantKey,
            name = sorted.last().displayName,
            category = category,
            amount = amount,
            periodDays = periodDays,
            count = sorted.size,
            firstDate = dates.first(),
            lastDate = lastDate,
            nextExpected = nextExpected,
            monthlyAmount = monthlyAmount,
            active = active
        )
    }

    /** Месячный платёж по присутствию в месяцах и стабильной сумме за месяц; интервалы не смотрим. */
    private fun analyzeMonthly(payments: List<MerchantPayment>, referenceDate: LocalDate): RecurringItemDto? {
        val sorted = payments.sortedBy { it.dateTime }
        val byMonth = sorted.groupBy { YearMonth.from(it.dateTime) }
        if (byMonth.size < MIN_MONTHS) return null

        val first = byMonth.keys.min()
        val last = byMonth.keys.max()
        val span = ChronoUnit.MONTHS.between(first, last) + 1
        if (byMonth.size.toDouble() / span < MIN_MONTH_SHARE) return null
        if (sorted.size.toDouble() / byMonth.size > MAX_PAYMENTS_PER_MONTH) return null

        val sums = byMonth.values.map { month -> month.sumOf { it.amount.toDouble() } }
        val medianSum = medianOf(sums)
        if (medianSum <= 0.0) return null
        val spread = medianOf(sums.map { kotlin.math.abs(it - medianSum) }) / medianSum
        if (spread > MAX_AMOUNT_SPREAD) return null

        val amount = BigDecimal.valueOf(medianSum).setScale(2, RoundingMode.HALF_UP)
        val dates = sorted.map { it.dateTime.toLocalDate() }
        val lastDate = dates.last()
        val nextExpected = lastDate.plusMonths(1)
        // последний платёж не раньше прошлого месяца относительно конца данных — иначе прекратился
        val active = last >= YearMonth.from(referenceDate).minusMonths(1)

        val category = sorted.mapNotNull { it.category }
            .groupingBy { it }.eachCount()
            .maxByOrNull { it.value }?.key

        return RecurringItemDto(
            merchantKey = sorted.first().merchantKey,
            name = sorted.last().displayName,
            category = category,
            amount = amount,
            periodDays = MONTH_DAYS,
            count = sorted.size,
            firstDate = dates.first(),
            lastDate = lastDate,
            nextExpected = nextExpected,
            monthlyAmount = amount,
            active = active
        )
    }

    private fun medianOf(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }
}
