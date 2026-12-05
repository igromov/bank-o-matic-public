package app.bankomatic.plan.service

import java.math.BigDecimal
import java.time.LocalDate
import kotlin.math.roundToLong

data class TopUp(val date: LocalDate, val amount: BigDecimal)

/**
 * Предоплаченный сервис (хостинг, связь на балансе): цена в месяц известна, деньги кладутся раз в
 * несколько месяцев. «Покрыто до» — каждое пополнение продлевает срок на сумма / цена месяцев;
 * если срок к пополнению уже истёк, отсчёт идёт от даты пополнения (просрочку не «доплачивают»).
 * Чистая функция.
 */
object PrepaidCalculator {

    /** Средняя длина месяца: пополнение в 1,5 цены — полтора месяца, а не «45 дней». */
    private const val DAYS_IN_MONTH = 30.4375

    /**
     * @param anchor «покрыто до», заданное руками (пополнения в [topUps] — только после него);
     *   null — считаем с первого пополнения.
     * @return null, если нет ни якоря, ни пополнений.
     */
    fun coveredUntil(price: BigDecimal, topUps: List<TopUp>, anchor: LocalDate?): LocalDate? {
        if (price.signum() <= 0) return anchor
        var until = anchor
        for (top in topUps.sortedBy { it.date }) {
            val start = if (until == null || until.isBefore(top.date)) top.date else until
            val days = (top.amount.toDouble() / price.toDouble() * DAYS_IN_MONTH).roundToLong()
            until = start.plusDays(days)
        }
        return until
    }
}
