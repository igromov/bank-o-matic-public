package app.bankomatic.overview.service

import io.kotest.matchers.shouldBe
import app.bankomatic.db.tables.references.ACCOUNT
import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.db.tables.references.TRANSACTION_GROUP
import app.bankomatic.overview.model.dto.OverviewRequest
import app.bankomatic.stats.model.dto.SummaryRequest
import app.bankomatic.stats.repository.StatsRepository
import org.jooq.DSLContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

@SpringBootTest
@Testcontainers
class PaceFlowTest {
    companion object {
        @Container @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:16")
    }
    @Autowired lateinit var dsl: DSLContext
    @Autowired lateinit var service: PaceService
    @Autowired lateinit var stats: StatsRepository
    private var accountId = 0L
    private var sequence = 0
    private val now = LocalDateTime.of(2026, 1, 1, 0, 0)

    @BeforeEach
    fun setup() {
        dsl.deleteFrom(TRANSACTION).execute()
        dsl.deleteFrom(TRANSACTION_GROUP).execute()
        accountId = dsl.insertInto(ACCOUNT).set(ACCOUNT.BANK_ID, "pace").set(ACCOUNT.EXTERNAL_ID, "test-${System.nanoTime()}")
            .set(ACCOUNT.NAME, "Test").set(ACCOUNT.CURRENCY, "RUB").set(ACCOUNT.TYPE, "CURRENT")
            .set(ACCOUNT.CREATED_AT, now).returning(ACCOUNT.ID).fetchOne()!!.id!!
    }
    private fun operation(date: String, amount: Int, credit: Boolean = false, kind: String = "EXPENSE", group: Long? = null, merchant: String? = null) {
        dsl.insertInto(TRANSACTION).set(TRANSACTION.BANK_ID, "pace").set(TRANSACTION.ACCOUNT_ID, accountId)
            .set(TRANSACTION.EXTERNAL_ID, "op-${++sequence}").set(TRANSACTION.DATE_TIME, LocalDate.parse(date).atTime(12, 0))
            .set(TRANSACTION.DIRECTION, if (credit) "CREDIT" else "DEBIT")
            .set(TRANSACTION.AMOUNT, BigDecimal(amount)).set(TRANSACTION.AMOUNT_RUB, BigDecimal(amount))
            .set(TRANSACTION.CURRENCY, "RUB").set(TRANSACTION.KIND, kind).set(TRANSACTION.CATEGORY, "Покупки")
            .set(TRANSACTION.GROUP_ID, group).set(TRANSACTION.MERCHANT_KEY, merchant).set(TRANSACTION.MERCHANT, merchant)
            .set(TRANSACTION.CLASS_SOURCE, "BANK").set(TRANSACTION.IMPORTED_AT, now).set(TRANSACTION.UPDATED_AT, now).execute()
    }

    @Test
    fun `возврат в отдельный день уменьшает итог и сплиты учитывают возврат друга без перемещений`() {
        val group = dsl.insertInto(TRANSACTION_GROUP).set(TRANSACTION_GROUP.CATEGORY, "Рестораны")
            .set(TRANSACTION_GROUP.CREATED_AT, now).returning(TRANSACTION_GROUP.ID).fetchOne()!!.id!!
        operation("2026-09-01", 1000)
        operation("2026-09-02", 600, credit = true)
        operation("2026-09-03", 2000, group = group)
        operation("2026-09-04", 500, credit = true, kind = "INCOME", group = group)
        operation("2026-09-05", 50000, kind = "TRANSFER")
        operation("2026-10-01", 1, kind = "INCOME", credit = true)
        val result = service.pace(OverviewRequest(YearMonth.of(2026, 9)))
        result.days.map { it.amount.toInt() } shouldBe listOf(1000, -600, 2000, -500)
        result.days.last().category shouldBe "Рестораны"
        val total = result.days.fold(BigDecimal.ZERO) { sum, day -> sum + day.amount }
        total.compareTo(stats.incomeAndExpense(SummaryRequest(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30))).second) shouldBe 0
        result.forecast shouldBe null
        result.observedTo shouldBe LocalDate.of(2026, 9, 30)
    }

    @Test
    fun `прогноз отделяет регулярные и не размножает текущую крупную покупку`() {
        for (month in 1..6) {
            operation("2026-0$month-01", 3000)
            operation("2026-0$month-25", 1000, merchant = "subscription")
        }
        operation("2026-07-10", 100000)
        val result = service.pace(OverviewRequest(YearMonth.of(2026, 7)))
        val forecast = result.forecast!!
        forecast.historyMonths shouldBe 6
        // Медиана 3000 / длина месяца, а не 100000 / 10; регулярная 1000 исключена из повседневной нормы.
        forecast.dailyAmount shouldBe BigDecimal("98.39")
        forecast.payments.map { it.amount.toInt() } shouldBe listOf(1000)
        result.days.sumOf { it.amount.toInt() } shouldBe 100000
        service.pace(OverviewRequest(YearMonth.of(2026, 1))).forecast shouldBe null
    }
    @Test
    fun `первый неполный месяц не идёт в историю и прогноз без двух полных месяцев скрыт`() {
        operation("2026-01-15", 1000)
        operation("2026-02-15", 1000)
        operation("2026-03-15", 1000)
        service.pace(OverviewRequest()).forecast shouldBe null
        operation("2026-04-15", 1000)
        service.pace(OverviewRequest()).forecast!!.historyMonths shouldBe 2
        // Запрос далёкого будущего зажимается до последнего месяца с данными.
        service.pace(OverviewRequest(YearMonth.of(2030, 1))).month shouldBe YearMonth.of(2026, 4)
    }

}
