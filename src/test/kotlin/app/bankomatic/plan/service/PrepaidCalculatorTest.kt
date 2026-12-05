package app.bankomatic.plan.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class PrepaidCalculatorTest {

    private fun topUp(date: String, amount: Int) = TopUp(LocalDate.parse(date), BigDecimal(amount))
    private val price = BigDecimal(1000)

    @Test
    fun `без пополнений и якоря срок неизвестен`() {
        PrepaidCalculator.coveredUntil(price, emptyList(), null) shouldBe null
    }

    @Test
    fun `пополнение продлевает срок на сумма делить на цену месяцев`() {
        // 3 месяца = 91 день (3 × 30,4375, округлено)
        PrepaidCalculator.coveredUntil(price, listOf(topUp("2026-01-10", 3000)), null) shouldBe LocalDate.parse("2026-04-11")
    }

    @Test
    fun `пополнение до конца срока продлевает от конца`() {
        val until = PrepaidCalculator.coveredUntil(
            price, listOf(topUp("2026-01-10", 1000), topUp("2026-01-20", 1000)), null
        )
        // 30 + 30 дней от 10 января
        until shouldBe LocalDate.parse("2026-01-10").plusDays(30).plusDays(30)
    }

    @Test
    fun `пополнение после конца срока отсчитывается от своей даты`() {
        val until = PrepaidCalculator.coveredUntil(
            price, listOf(topUp("2026-01-10", 1000), topUp("2026-06-01", 1000)), null
        )
        until shouldBe LocalDate.parse("2026-06-01").plusDays(30)
    }

    @Test
    fun `пополнения считаются от даты, заданной руками`() {
        val until = PrepaidCalculator.coveredUntil(price, listOf(topUp("2026-03-01", 2000)), LocalDate.parse("2026-04-01"))
        // срок ещё не кончился — продлеваем от якоря
        until shouldBe LocalDate.parse("2026-04-01").plusDays(61)
    }

    @Test
    fun `дробное число месяцев не теряется`() {
        // полтора месяца ≈ 46 дней
        PrepaidCalculator.coveredUntil(price, listOf(topUp("2026-01-01", 1500)), null) shouldBe LocalDate.parse("2026-01-01").plusDays(46)
    }
}
