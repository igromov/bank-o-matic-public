package app.bankomatic.plan.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import app.bankomatic.TestResources
import app.bankomatic.currency.service.CurrencyRates
import app.bankomatic.db.tables.references.ACCOUNT
import app.bankomatic.db.tables.references.CARD
import app.bankomatic.db.tables.references.DEPOSIT
import app.bankomatic.db.tables.references.MERCHANT_RULE
import app.bankomatic.db.tables.references.PLAN
import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.db.tables.references.TRANSACTION_GROUP
import app.bankomatic.importer.service.ImportService
import app.bankomatic.plan.model.PlanKind
import app.bankomatic.plan.model.dto.PlanRequest
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import app.bankomatic.stats.model.dto.Flow
import app.bankomatic.stats.model.dto.HeatmapRequest
import app.bankomatic.stats.service.StatsService
import app.bankomatic.transaction.model.dto.TransactionDto
import app.bankomatic.transaction.model.dto.TransactionFilters
import app.bankomatic.transaction.model.dto.TransactionSearchRequest
import app.bankomatic.transaction.service.TransactionService
import org.jooq.DSLContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.web.server.ResponseStatusException
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/**
 * «Впереди»: план — тег и напоминание, на статистику не влияет; остаток уменьшается на привязанное,
 * закрывается руками, просроченное не пропадает.
 */
@SpringBootTest
@Testcontainers
class PlanFlowTest {

    @TestConfiguration
    class Rates {
        @Bean
        @Primary
        fun testRates() = CurrencyRates { currency, _ ->
            when (currency) {
                "RUB" -> BigDecimal.ONE
                "USD" -> BigDecimal("80")
                else -> null
            }
        }
    }

    companion object {
        @Container
        @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:16")
    }

    @Autowired lateinit var dsl: DSLContext
    @Autowired lateinit var importService: ImportService
    @Autowired lateinit var transactionService: TransactionService
    @Autowired lateinit var planService: PlanService
    @Autowired lateinit var statsService: StatsService

    @BeforeEach
    fun cleanup() {
        dsl.deleteFrom(TRANSACTION).execute()
        dsl.deleteFrom(TRANSACTION_GROUP).execute()
        dsl.deleteFrom(PLAN).execute()
        dsl.deleteFrom(MERCHANT_RULE).execute()
        dsl.deleteFrom(DEPOSIT).execute()
        dsl.deleteFrom(CARD).execute()
        dsl.deleteFrom(ACCOUNT).execute()
        importService.import(TestResources.fixture("tbank_feed.json"))
    }

    private fun feed(filters: TransactionFilters? = null): List<TransactionDto> =
        transactionService.search(TransactionSearchRequest(filters = filters, limit = 500)).rows

    /** Рублёвая трата — для привязки к плану. */
    private fun expense(): TransactionDto =
        feed().first { it.kind == Kind.EXPENSE.name && it.direction == Direction.DEBIT.name && !it.isAggregate && it.merchantKey != null }

    private fun once(name: String, month: YearMonth, amount: Int) =
        planService.create(PlanRequest(PlanKind.ONCE, name, month.toString(), BigDecimal(amount)))

    private fun monthOf(tx: TransactionDto) = YearMonth.from(tx.dateTime)

    @Test
    fun `привязка не меняет статистику, остаток уменьшается на привязанное`() {
        val tx = expense()
        val before = statsService.heatmap(HeatmapRequest(flow = Flow.EXPENSE)).rows.map { it.category to it.total }
        val amount = tx.amountRub.toInt() * 2 + 100
        val plan = once("ДР", monthOf(tx), amount)

        planService.link(plan.id, listOf(tx.id)).linked shouldBe 1

        val today = tx.dateTime.toLocalDate()
        val item = planService.ahead(today).months.first().items.single()
        item.name shouldBe "ДР"
        item.linkedCount shouldBe 1
        item.spent.compareTo(tx.amountRub) shouldBe 0
        item.remaining.compareTo(BigDecimal(amount) - tx.amountRub) shouldBe 0
        planService.ahead(today).months.first().total.compareTo(item.remaining) shouldBe 0

        // тег виден в ленте, статистика не изменилась
        val tagged = feed().first { it.id == tx.id }
        tagged.planId shouldBe plan.id
        tagged.planName shouldBe "ДР"
        statsService.heatmap(HeatmapRequest(flow = Flow.EXPENSE)).rows.map { it.category to it.total } shouldBe before
        feed(TransactionFilters(planId = plan.id)).map { it.id } shouldBe listOf(tx.id)
        feed(TransactionFilters(noPlan = true)).none { it.id == tx.id } shouldBe true
    }

    @Test
    fun `перерасход не уходит в минус, закрытый план обнуляется и открывается обратно`() {
        val tx = expense()
        val plan = once("Мелочь", monthOf(tx), 1)
        planService.link(plan.id, listOf(tx.id))
        val today = tx.dateTime.toLocalDate()

        planService.ahead(today).months.first().items.single().remaining.signum() shouldBe 0

        planService.setClosed(plan.id, true)
        planService.ahead(today).months.first().items.single().done shouldBe true
        planService.setClosed(plan.id, false)
        planService.ahead(today).months.first().items.single().done shouldBe false
    }

    @Test
    fun `возвратов больше трат - остаток не растёт выше начальной суммы`() {
        val refund = feed().first { it.direction == Direction.CREDIT.name && it.kind != Kind.TRANSFER.name && !it.isAggregate }
        val plan = once("ДР", monthOf(refund), 1000)
        planService.link(plan.id, listOf(refund.id))

        val item = planService.ahead(refund.dateTime.toLocalDate()).months.first().items.single()
        item.spent.signum() shouldBe -1
        item.remaining.compareTo(BigDecimal(1000)) shouldBe 0
    }

    @Test
    fun `незакрытый план прошлого месяца - в просроченных и в сумме текущего месяца`() {
        val tx = expense()
        val month = monthOf(tx)
        val plan = once("Налог", month, 45_000)
        val next = month.plusMonths(1).atDay(5)

        val ahead = planService.ahead(next)
        ahead.overdue.single().name shouldBe "Налог"
        ahead.overdueTotal.compareTo(BigDecimal(45_000)) shouldBe 0
        ahead.currentTotal.compareTo(BigDecimal(45_000)) shouldBe 0

        // перенос на текущий месяц снимает просрочку
        planService.moveToMonth(plan.id, month.plusMonths(1).toString())
        val moved = planService.ahead(next)
        moved.overdue.size shouldBe 0
        moved.months.first().items.single().name shouldBe "Налог"
    }

    @Test
    fun `план дальше горизонта - справка, в суммы не входит`() {
        val today = LocalDate.of(2026, 1, 15)
        once("Отпуск", YearMonth.of(2026, 9), 500_000)
        val ahead = planService.ahead(today)
        ahead.later.single().name shouldBe "Отпуск"
        ahead.months.sumOf { it.total }.signum() shouldBe 0
    }

    @Test
    fun `ежемесячный платёж не закрывается сам, неоплаченные прошлые месяцы помнятся`() {
        val plan = planService.create(PlanRequest(PlanKind.MONTHLY, "ЖКХ", amount = BigDecimal(6_900)))
        val today = LocalDate.now()
        val current = YearMonth.from(today)

        planService.ahead(today).months.first().items.single().done shouldBe false
        planService.setPaid(plan.id, current.toString(), true)
        val paid = planService.ahead(today).months.first()
        paid.items.single().done shouldBe true
        paid.total.signum() shouldBe 0

        // платёж «существует» с месяца создания; создадим его три месяца назад
        dsl.update(PLAN).set(PLAN.CREATED_AT, LocalDateTime.now().minusMonths(3)).where(PLAN.ID.eq(plan.id)).execute()
        val ahead = planService.ahead(today)
        ahead.overdue.map { it.month }.toSet() shouldBe setOf(
            current.minusMonths(1).toString(), current.minusMonths(2).toString(), current.minusMonths(3).toString()
        )
        planService.setPaid(plan.id, current.minusMonths(1).toString(), true)
        planService.ahead(today).overdue.size shouldBe 2
    }

    @Test
    fun `предоплата - покрыто до выводится из пополнений по получателю`() {
        val tx = expense()
        val key = tx.merchantKey!!
        val tops = feed(TransactionFilters(merchant = key)).filter { it.direction == Direction.DEBIT.name && it.kind == Kind.EXPENSE.name }
        val total = tops.fold(BigDecimal.ZERO) { a, t -> a + t.amountRub }

        // дешёвый сервис: хватит на годы вперёд - справка
        planService.create(PlanRequest(PlanKind.PREPAID, "Хостинг", amount = BigDecimal.ONE, merchantKey = key))
        val far = planService.ahead(tx.dateTime.toLocalDate().plusDays(1))
        far.later.single().name shouldBe "Хостинг"
        (far.later.single().coveredUntil!! > tx.dateTime.toLocalDate().plusYears(1)) shouldBe true

        // дорогой: пополнение закрыло меньше дня, к следующему месяцу уже просрочено
        dsl.deleteFrom(PLAN).execute()
        val price = total.multiply(BigDecimal(1000))
        planService.create(PlanRequest(PlanKind.PREPAID, "Хостинг", amount = price, merchantKey = key))
        val late = planService.ahead(tx.dateTime.toLocalDate().plusMonths(1))
        late.overdue.single().name shouldBe "Хостинг"
        late.overdueTotal.compareTo(price) shouldBe 0
    }

    @Test
    fun `предоплате операции не привязываются, сплиты пропускаются`() {
        val tx = expense()
        val prepaid = planService.create(PlanRequest(PlanKind.PREPAID, "VPN", amount = BigDecimal(300), merchantKey = tx.merchantKey))
        shouldThrow<ResponseStatusException> { planService.link(prepaid.id, listOf(tx.id)) }

        val plan = once("ДР", monthOf(tx), 1000)
        val result = planService.link(plan.id, listOf(tx.id, -5L))
        result.linked shouldBe 1
        result.skipped shouldBe 1
    }

    @Test
    fun `удаление плана снимает теги, состав заменяется целиком`() {
        val txs = feed().filter { it.kind == Kind.EXPENSE.name && !it.isAggregate }.take(3)
        val plan = once("ДР", monthOf(txs.first()), 10_000)
        planService.replaceLinked(plan.id, txs.map { it.id })
        planService.linkedRows(plan.id).size shouldBe 3

        planService.replaceLinked(plan.id, listOf(txs.first().id))
        planService.linkedRows(plan.id).map { it.id } shouldBe listOf(txs.first().id)

        planService.delete(plan.id)
        feed().none { it.planId != null } shouldBe true
    }
}
