package app.bankomatic.deposit.service

import app.bankomatic.shared.Direction
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate

/**
 * Операция по счёту вклада; [interest] — начисление процентов (категория «Проценты»). [elsewhere] —
 * проценты вклада, выплаченные на другой счёт: в проценты и ставку входят, остаток вклада не меняют.
 */
data class DepositOperation(
    val date: LocalDate,
    val direction: Direction,
    val amount: BigDecimal,
    val interest: Boolean,
    val elsewhere: Boolean = false
)

/** Отрезок с одной ставкой: подряд идущие начисления, из которых выходит одна и та же ставка. */
data class RatePeriod(
    val from: LocalDate,
    val to: LocalDate,
    /** % годовых. */
    val rate: BigDecimal,
    val interest: BigDecimal
)

/** Что видно о вкладе по одним операциям. */
data class DepositFacts(
    val balance: BigDecimal,
    val firstDate: LocalDate,
    val lastDate: LocalDate,
    val closed: Boolean,
    val interestTotal: BigDecimal,
    val interestByYear: Map<Int, BigDecimal>,
    val ratePeriods: List<RatePeriod>,
    val lastInterestDate: LocalDate?,
    /**
     * Начало текущего срока: начало последнего отрезка ставки. Переоформление вклада видно как
     * смена ставки; без начислений — первая операция.
     */
    val termStart: LocalDate,
    /**
     * Проценты прибавляются к самому вкладу: true — начисления видны на счёте, false — уходят на
     * другой счёт, null — начислений не видно.
     */
    val capitalized: Boolean?
)

data class DepositForecast(
    val nextInterestDate: LocalDate,
    val nextInterest: BigDecimal,
    /** До даты окончания — если она задана. */
    val interestToEnd: BigDecimal?,
    val balanceAtEnd: BigDecimal?
)

/**
 * Расчёты по вкладу — чистые функции. Ставка вычисляется из начислений: процент за период равен
 * сумме ежедневных остатков × ставка / дней в году, отсюда ставка = начисление / Σ(остаток / дней
 * в году). Пополнения и снятия внутри периода учитываются сами — остаток считается по дням.
 * У Т-Банка совпадает до сотых процента; у других банков может быть иначе — поэтому ставку можно
 * переписать руками.
 */
object DepositCalculator {

    private val MC = MathContext.DECIMAL64
    private val HUNDRED = BigDecimal(100)

    fun facts(operations: List<DepositOperation>): DepositFacts? {
        if (operations.isEmpty()) return null
        val ops = operations.sortedBy { it.date }
        val interests = ops.filter { it.interest && it.direction == Direction.CREDIT }

        val own = ops.filterNot { it.elsewhere }
        val periods = mutableListOf<RatePeriod>()
        var from = (own.firstOrNull() ?: ops.first()).date
        for (payment in interests) {
            if (payment.date > from) {
                val rate = impliedRate(own, from, payment.date, payment.amount)
                if (rate != null) periods += RatePeriod(from, payment.date, rate, payment.amount)
            }
            from = payment.date
        }
        val merged = mergeEqual(periods)
        val balance = own.fold(BigDecimal.ZERO) { acc, op -> acc + op.signed() }

        return DepositFacts(
            balance = balance,
            firstDate = ops.first().date,
            lastDate = ops.last().date,
            closed = balance.signum() == 0,
            interestTotal = interests.fold(BigDecimal.ZERO) { acc, op -> acc + op.amount },
            interestByYear = interests.groupBy { it.date.year }
                .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { acc, op -> acc + op.amount } },
            ratePeriods = merged,
            lastInterestDate = interests.lastOrNull()?.date,
            termStart = merged.lastOrNull()?.from ?: ops.first().date,
            capitalized = if (interests.isEmpty()) null else interests.none { it.elsewhere }
        )
    }

    /** Счёт без операций (банк показал его в списке, а история не загружена или пуста). */
    fun empty(date: LocalDate) = DepositFacts(
        balance = BigDecimal.ZERO,
        firstDate = date,
        lastDate = date,
        closed = false,
        interestTotal = BigDecimal.ZERO,
        interestByYear = emptyMap(),
        ratePeriods = emptyList(),
        lastInterestDate = null,
        termStart = date,
        capitalized = null
    )

    /**
     * Ставка за период [from, to): остаток на конец каждого дня, начисление в день [to] в остаток
     * периода не входит. null — остатка не было.
     */
    internal fun impliedRate(ops: List<DepositOperation>, from: LocalDate, to: LocalDate, interest: BigDecimal): BigDecimal? {
        var weight = BigDecimal.ZERO
        var day = from
        while (day < to) {
            val balance = ops.filter { it.date <= day }.fold(BigDecimal.ZERO) { acc, op -> acc + op.signed() }
            weight += balance.divide(BigDecimal(day.lengthOfYear()), MC)
            day = day.plusDays(1)
        }
        if (weight.signum() <= 0) return null
        return interest.divide(weight, MC).multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP)
    }

    /**
     * Следующее начисление и итог к дате окончания при текущей ставке. Проценты — раз в месяц
     * в день начала срока (так у Т-Банка); при капитализации прибавляются к остатку. Выплата в конце
     * срока ([endOfTerm]) — одним начислением в дату окончания, без капитализации.
     */
    fun forecast(
        balance: BigDecimal,
        rate: BigDecimal,
        lastPayment: LocalDate,
        endsOn: LocalDate?,
        capitalization: Boolean,
        endOfTerm: Boolean = false
    ): DepositForecast? {
        if (balance.signum() <= 0 || rate.signum() <= 0) return null
        if (endOfTerm) {
            if (endsOn == null || endsOn <= lastPayment) return null
            val total = interest(balance, rate, lastPayment, endsOn)
            return DepositForecast(endsOn, total, total, balance + total)
        }
        val first = lastPayment.plusMonths(1)
        val firstEnd = if (endsOn != null && endsOn < first) endsOn else first
        if (firstEnd <= lastPayment) return null
        val next = interest(balance, rate, lastPayment, firstEnd)
        if (endsOn == null) return DepositForecast(firstEnd, next, null, null)

        var principal = balance
        var total = BigDecimal.ZERO
        var start = lastPayment
        var month = 1L
        while (start < endsOn) {
            val end = minOf(lastPayment.plusMonths(month++), endsOn)
            val accrued = interest(principal, rate, start, end)
            total += accrued
            if (capitalization) principal += accrued
            start = end
        }
        return DepositForecast(firstEnd, next, total, balance + total)
    }

    private fun interest(balance: BigDecimal, rate: BigDecimal, from: LocalDate, to: LocalDate): BigDecimal {
        var sum = BigDecimal.ZERO
        var day = from
        while (day < to) {
            sum += balance.multiply(rate).divide(HUNDRED.multiply(BigDecimal(day.lengthOfYear())), MC)
            day = day.plusDays(1)
        }
        return sum.setScale(2, RoundingMode.HALF_UP)
    }

    private fun mergeEqual(periods: List<RatePeriod>): List<RatePeriod> {
        val result = mutableListOf<RatePeriod>()
        for (period in periods) {
            val last = result.lastOrNull()
            if (last != null && last.rate.compareTo(period.rate) == 0 && last.to == period.from) {
                result[result.lastIndex] = last.copy(to = period.to, interest = last.interest + period.interest)
            } else {
                result += period
            }
        }
        return result
    }

    private fun DepositOperation.signed() = if (direction == Direction.CREDIT) amount else amount.negate()
}
