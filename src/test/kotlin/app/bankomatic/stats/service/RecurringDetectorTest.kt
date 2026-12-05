package app.bankomatic.stats.service

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import app.bankomatic.stats.model.dto.MerchantPayment
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class RecurringDetectorTest {

    private val today = LocalDate.of(2026, 7, 20)

    private fun payment(merchant: String, dateTime: LocalDateTime, amount: String, category: String? = null) =
        MerchantPayment(
            merchantKey = merchant.lowercase(),
            displayName = merchant,
            category = category,
            dateTime = dateTime,
            amount = BigDecimal(amount)
        )

    /** Платежи одному получателю с фиксированным шагом в днях. */
    private fun regularPayments(
        merchant: String,
        start: LocalDateTime,
        stepDays: Long,
        count: Int,
        amount: String,
        category: String? = null
    ): List<MerchantPayment> =
        (0 until count).map { payment(merchant, start.plusDays(it * stepDays), amount, category) }

    @Test
    fun `detects monthly subscription with equal amounts`() {
        val items = RecurringDetector.detect(
            regularPayments("Кинопоиск", LocalDateTime.of(2026, 1, 5, 12, 0), 30, 7, "399.00", "Онлайн-кинотеатры"),
            today
        )

        items.size shouldBe 1
        with(items.first()) {
            name shouldBe "Кинопоиск"
            category shouldBe "Онлайн-кинотеатры"
            amount shouldBe BigDecimal("399.00")
            periodDays shouldBe 30
            count shouldBe 7
            lastDate shouldBe LocalDate.of(2026, 7, 4)
            nextExpected shouldBe LocalDate.of(2026, 8, 3)
            active.shouldBeTrue()
        }
    }

    @Test
    fun `monthly estimate scales weekly payments to a month`() {
        val items = RecurringDetector.detect(
            regularPayments("Фитнес", LocalDateTime.of(2026, 6, 1, 8, 0), 7, 8, "700.00"),
            today
        )

        items.size shouldBe 1
        // 700 × 30.44 / 7 = 3044.00
        items.first().monthlyAmount shouldBe BigDecimal("3044.00")
    }

    @Test
    fun `rejects irregular intervals like grocery shopping`() {
        val start = LocalDateTime.of(2026, 5, 1, 10, 0)
        val steps = listOf(0L, 1, 2, 6, 7, 15, 16, 20, 33, 34)
        val payments = steps.map { payment("Супермаркет", start.plusDays(it), "1500.00") }

        RecurringDetector.detect(payments, today).shouldBeEmpty()
    }

    @Test
    fun `rejects unstable amounts`() {
        val start = LocalDateTime.of(2026, 1, 10, 10, 0)
        val amounts = listOf("500.00", "2500.00", "900.00", "4000.00", "700.00", "3000.00")
        val payments = amounts.mapIndexed { i, a -> payment("Маркетплейс", start.plusDays(i * 30L), a) }

        RecurringDetector.detect(payments, today).shouldBeEmpty()
    }

    @Test
    fun `marks long-stopped subscription as inactive relative to freshest data`() {
        // активность меряется от конца данных: Иви умерла на фоне живого Кинопоиска
        val payments =
            regularPayments("Иви", LocalDateTime.of(2025, 8, 1, 12, 0), 30, 5, "299.00") +
                regularPayments("Кинопоиск", LocalDateTime.of(2026, 1, 5, 12, 0), 30, 7, "399.00")

        val items = RecurringDetector.detect(payments, today)

        items.size shouldBe 2
        items.first { it.name == "Кинопоиск" }.active.shouldBeTrue()
        items.first { it.name == "Иви" }.active.shouldBeFalse()
    }

    @Test
    fun `stale data does not kill a subscription`() {
        // выписки не импортировались давно: подписка, регулярная до конца данных, активна
        val items = RecurringDetector.detect(
            regularPayments("Иви", LocalDateTime.of(2025, 8, 1, 12, 0), 30, 5, "299.00"),
            today
        )

        items.size shouldBe 1
        items.first().active.shouldBeTrue()
    }

    @Test
    fun `rejects intervals outside canonical cadences`() {
        // стабильный интервал 48 дней — совпадение, а не подписка
        val items = RecurringDetector.detect(
            regularPayments("Кофейня", LocalDateTime.of(2026, 3, 1, 12, 0), 48, 4, "740.00"),
            today
        )

        items.shouldBeEmpty()
    }

    @Test
    fun `requires at least three payments`() {
        val items = RecurringDetector.detect(
            regularPayments("Новая подписка", LocalDateTime.of(2026, 6, 1, 12, 0), 30, 2, "199.00"),
            today
        )

        items.shouldBeEmpty()
    }

    @Test
    fun `sorts active items before inactive and by monthly amount`() {
        val payments =
            regularPayments("Дешёвая", LocalDateTime.of(2026, 2, 1, 9, 0), 30, 6, "100.00") +
                regularPayments("Дорогая", LocalDateTime.of(2026, 2, 3, 9, 0), 30, 6, "1000.00") +
                regularPayments("Умершая", LocalDateTime.of(2025, 6, 1, 9, 0), 30, 5, "5000.00")

        RecurringDetector.detect(payments, today).map { it.name } shouldBe
            listOf("Дорогая", "Дешёвая", "Умершая")
    }

    @Test
    fun `monthly payment in two parts with uneven steps is detected by months`() {
        // Т-Мобайл: два платежа в месяц, шаг 11/20 дней — по интервалам не подписка, по месяцам — 486 ₽
        val payments = (1..8).flatMap { m ->
            listOf(
                payment("Т-Мобайл", LocalDateTime.of(2026, m, 5, 10, 0), "188.00"),
                payment("Т-Мобайл", LocalDateTime.of(2026, m, 16, 10, 0), "298.00")
            )
        }

        val item = RecurringDetector.detect(payments, today).single()
        item.amount shouldBe BigDecimal("486.00")
        item.monthlyAmount shouldBe BigDecimal("486.00")
        item.periodDays shouldBe 30
        item.active.shouldBeTrue()
    }

    @Test
    fun `frequent purchases are not a monthly payment`() {
        // магазин: каждый месяц, но по десятку покупок с разной суммой
        val payments = (1..8).flatMap { m ->
            (1..10).map { d -> payment("Магазин", LocalDateTime.of(2026, m, d * 2, 19, 0), (300 + d * 17 + m * 5).toString()) }
        }

        RecurringDetector.detect(payments, today).shouldBeEmpty()
    }

    @Test
    fun `payments with long gaps between months are not regular`() {
        val months = listOf(1, 4, 5, 10, 11)
        val payments = months.map { payment("Редкий", LocalDateTime.of(2025, it, 5, 10, 0), "1000.00") }

        RecurringDetector.detect(payments, today).shouldBeEmpty()
    }
}
