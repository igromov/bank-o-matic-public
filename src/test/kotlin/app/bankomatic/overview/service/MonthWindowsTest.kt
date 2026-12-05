package app.bankomatic.overview.service

import io.kotest.matchers.shouldBe
import app.bankomatic.overview.model.dto.RecurringStatus
import app.bankomatic.stats.model.dto.MerchantPayment
import app.bankomatic.stats.model.dto.RecurringItemDto
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

class MonthWindowsTest {

    @Test
    fun `полный месяц сравнивается с полными, неполный — с теми же первыми днями`() {
        val september = YearMonth.of(2026, 9)
        val full = MonthWindows.current(september, LocalDate.of(2026, 10, 7))
        full shouldBe DateWindow(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30))
        MonthWindows.previous(september, full, 2) shouldBe listOf(
            DateWindow(LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)),
            DateWindow(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31))
        )

        val march = YearMonth.of(2026, 3)
        val partial = MonthWindows.current(march, LocalDate.of(2026, 3, 30))
        // 30 дней марта против 28 дней февраля (больше в феврале нет) и 30 дней января
        MonthWindows.previous(march, partial, 2) shouldBe listOf(
            DateWindow(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)),
            DateWindow(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 30))
        )
    }

    @Test
    fun `норма редкой категории — среднее за год, обычной — медиана полугода`() {
        fun months(vararg v: Int) = v.map { BigDecimal(it) }

        // ЖКХ раз в 2–3 месяца: медиана полугода была бы 0
        MonthWindows.categoryNorm(months(0, 13800, 0, 0, 7000, 0, 0, 6900, 0, 0, 0, 13700)) shouldBe
            CategoryNorm(BigDecimal("3450.00"), 12, true)
        // каждый месяц — медиана последних шести, старше не смотрим
        MonthWindows.categoryNorm(months(100, 300, 200, 150, 400, 500, 90000)) shouldBe
            CategoryNorm(BigDecimal("250.00"), 6, false)
        // хоть один месяц без трат — уже среднее: медиана 4 из 6 занижала бы
        MonthWindows.categoryNorm(months(14700, 0, 4700, 22100, 0, 9700)) shouldBe
            CategoryNorm(BigDecimal("8533.33"), 6, true)
        // новая категория: за год ничего — медиана ноль («новое»)
        MonthWindows.categoryNorm(months(0, 0, 0)) shouldBe CategoryNorm(BigDecimal(0), 3, false)
        MonthWindows.categoryNorm(emptyList()) shouldBe CategoryNorm(null, 0, false)
    }

    @Test
    fun медиана() {
        MonthWindows.median(emptyList()) shouldBe null
        MonthWindows.median(listOf(BigDecimal(5), BigDecimal(1), BigDecimal(3))) shouldBe BigDecimal(3)
        MonthWindows.median(listOf(BigDecimal(1), BigDecimal(4))) shouldBe BigDecimal("2.50")
    }

    @Test
    fun `регулярные месяца — списано, ожидается, не видно, а прекратившиеся не показываются`() {
        fun item(key: String, next: LocalDate, active: Boolean = true) = RecurringItemDto(
            merchantKey = key, name = key, category = null, amount = BigDecimal(100), periodDays = 30, count = 5,
            firstDate = next.minusMonths(5), lastDate = next.minusDays(30), nextExpected = next,
            monthlyAmount = BigDecimal(100), active = active
        )
        val window = DateWindow(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 7))
        val result = MonthWindows.recurringOfMonth(
            items = listOf(
                item("связь", LocalDate.of(2026, 11, 3)),
                item("парковка", LocalDate.of(2026, 10, 10)),
                item("спортзал", LocalDate.of(2026, 10, 5)),
                item("старая подписка", LocalDate.of(2026, 10, 20), active = false)
            ),
            monthPayments = listOf(
                MerchantPayment("связь", "связь", null, LocalDate.of(2026, 10, 3).atTime(9, 0), BigDecimal(650))
            ),
            window = window,
            monthEnd = LocalDate.of(2026, 10, 31)
        )
        result.map { Triple(it.name, it.status, it.date) } shouldBe listOf(
            Triple("связь", RecurringStatus.PAID, LocalDate.of(2026, 10, 3)),
            Triple("спортзал", RecurringStatus.MISSING, LocalDate.of(2026, 10, 5)),
            Triple("парковка", RecurringStatus.EXPECTED, LocalDate.of(2026, 10, 10))
        )
        result.first().amount shouldBe BigDecimal(650)
    }
}
