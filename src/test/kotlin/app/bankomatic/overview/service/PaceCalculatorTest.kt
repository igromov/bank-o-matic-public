package app.bankomatic.overview.service

import io.kotest.matchers.shouldBe
import app.bankomatic.stats.model.dto.MerchantPayment
import app.bankomatic.stats.model.dto.RecurringItemDto
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class PaceCalculatorTest {
    private val observed = LocalDate.of(2026, 10, 20)
    private fun item(key: String, next: String, period: Int = 30, active: Boolean = true) = RecurringItemDto(
        key, key, null, BigDecimal(1000), period, 6, observed.minusMonths(6),
        LocalDate.parse(next).minusDays(period.toLong()), LocalDate.parse(next), BigDecimal(1000), active
    )
    private fun paid(key: String, amount: Int) = MerchantPayment(key, key, null, observed.atStartOfDay(), BigDecimal(amount))

    @Test
    fun `оплаченный месячный платёж не дублируется а частичный дополняется до типичной суммы`() {
        val result = PaceCalculator.payments(
            listOf(item("paid", "2026-11-03"), item("partial", "2026-11-03")),
            listOf(paid("paid", 1200), paid("partial", 400)), observed
        )
        result.map { it.name to it.amount } shouldBe listOf("partial" to BigDecimal(600))
        result.single().date shouldBe LocalDate.of(2026, 10, 31)
    }

    @Test
    fun `недельный платёж повторяется после оплаты а прекратившийся не прогнозируется`() {
        val result = PaceCalculator.payments(
            listOf(item("weekly", "2026-10-22", 7), item("old", "2026-10-22", active = false)),
            listOf(paid("weekly", 1000)), observed
        )
        result.map { it.date } shouldBe listOf(LocalDate.of(2026, 10, 22), LocalDate.of(2026, 10, 29))
        result.map { it.name } shouldBe listOf("weekly", "weekly")
    }

    @Test
    fun `просроченный ожидается завтра а будущий месячный не переносится в текущий`() {
        val result = PaceCalculator.payments(listOf(item("late", "2026-10-18"), item("later", "2026-11-02")), emptyList(), observed)
        result.single().name shouldBe "late"
        result.single().date shouldBe observed.plusDays(1)
        PaceCalculator.payments(listOf(item("late", "2026-10-18")), emptyList(), LocalDate.of(2026, 10, 31)) shouldBe emptyList()
    }
}
