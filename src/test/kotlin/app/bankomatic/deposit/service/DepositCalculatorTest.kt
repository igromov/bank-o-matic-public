package app.bankomatic.deposit.service

import io.kotest.matchers.shouldBe
import app.bankomatic.shared.Direction
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class DepositCalculatorTest {

    private fun credit(date: String, amount: String, interest: Boolean = false) =
        DepositOperation(LocalDate.parse(date), Direction.CREDIT, BigDecimal(amount), interest)

    private fun debit(date: String, amount: String) =
        DepositOperation(LocalDate.parse(date), Direction.DEBIT, BigDecimal(amount), false)

    @Test
    fun `ставка из начислений с капитализацией, переоформление — новый отрезок`() {
        val facts = DepositCalculator.facts(
            listOf(
                credit("2026-01-10", "100000"),
                credit("2026-02-10", "1273.97", interest = true),  // 31 день под 15 %
                credit("2026-03-10", "1165.34", interest = true),  // 28 дней под 15 % на 101 273,97
                credit("2026-04-10", "1044.04", interest = true)   // переоформлен под 12 %
            )
        )!!

        facts.balance shouldBe BigDecimal("103483.35")
        facts.ratePeriods.map { it.rate.toPlainString() to it.from.toString() } shouldBe listOf(
            "15.00" to "2026-01-10",
            "12.00" to "2026-03-10"
        )
        facts.ratePeriods.first().interest shouldBe BigDecimal("2439.31")
        facts.termStart shouldBe LocalDate.parse("2026-03-10")
        facts.capitalized shouldBe true
        facts.interestByYear shouldBe mapOf(2026 to BigDecimal("3483.35"))
        facts.closed shouldBe false
    }

    @Test
    fun `пополнение внутри периода учитывается по дням`() {
        val facts = DepositCalculator.facts(
            listOf(
                credit("2026-01-10", "100000"),
                credit("2026-01-20", "50000"),
                // 10 дней × 100 000 + 21 день × 150 000 под 10 %
                credit("2026-02-10", "1136.99", interest = true)
            )
        )!!
        facts.ratePeriods.single().rate shouldBe BigDecimal("10.00")
    }

    @Test
    fun `без начислений ставки нет, закрытый — нулевой остаток`() {
        val facts = DepositCalculator.facts(
            listOf(credit("2026-01-10", "100000"), debit("2026-02-01", "100000"))
        )!!
        facts.ratePeriods shouldBe emptyList()
        facts.capitalized shouldBe null
        facts.termStart shouldBe LocalDate.parse("2026-01-10")
        facts.closed shouldBe true
    }

    @Test
    fun `проценты, выплаченные на другой счёт, — в ставке и процентах, но не в остатке`() {
        val facts = DepositCalculator.facts(
            listOf(
                credit("2026-01-10", "100000"),
                // 31 день под 12 % — на накопительный
                DepositOperation(LocalDate.parse("2026-02-10"), Direction.CREDIT, BigDecimal("1019.18"), interest = true, elsewhere = true)
            )
        )!!
        facts.balance shouldBe BigDecimal("100000")
        facts.ratePeriods.single().rate shouldBe BigDecimal("12.00")
        facts.interestTotal shouldBe BigDecimal("1019.18")
        facts.capitalized shouldBe false
        facts.lastDate shouldBe LocalDate.parse("2026-02-10")
    }

    @Test
    fun `выплата в конце срока — одно начисление в дату окончания`() {
        val start = LocalDate.parse("2026-01-10")
        val end = LocalDate.parse("2026-03-10")
        val forecast = DepositCalculator.forecast(BigDecimal("100000"), BigDecimal("12"), start, end, false, endOfTerm = true)!!
        forecast.nextInterestDate shouldBe end
        forecast.nextInterest shouldBe BigDecimal("1939.73")
        forecast.interestToEnd shouldBe BigDecimal("1939.73")
        forecast.balanceAtEnd shouldBe BigDecimal("101939.73")
        DepositCalculator.forecast(BigDecimal("100000"), BigDecimal("12"), start, null, false, endOfTerm = true) shouldBe null
    }

    @Test
    fun `прогноз к окончанию — с капитализацией и без`() {
        val start = LocalDate.parse("2026-01-10")
        val end = LocalDate.parse("2026-03-10")
        val compound = DepositCalculator.forecast(BigDecimal("100000"), BigDecimal("12"), start, end, true)!!
        compound.nextInterestDate shouldBe LocalDate.parse("2026-02-10")
        compound.nextInterest shouldBe BigDecimal("1019.18")
        compound.interestToEnd shouldBe BigDecimal("1949.11")
        compound.balanceAtEnd shouldBe BigDecimal("101949.11")

        DepositCalculator.forecast(BigDecimal("100000"), BigDecimal("12"), start, end, false)!!
            .interestToEnd shouldBe BigDecimal("1939.73")

        DepositCalculator.forecast(BigDecimal("100000"), BigDecimal("12"), start, null, true)!!
            .interestToEnd shouldBe null
    }
}
