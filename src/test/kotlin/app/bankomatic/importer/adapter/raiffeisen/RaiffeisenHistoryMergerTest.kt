package app.bankomatic.importer.adapter.raiffeisen

import io.kotest.matchers.shouldBe
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.shared.Direction
import app.bankomatic.currency.service.CurrencyRates
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.LocalDateTime

class RaiffeisenHistoryMergerTest {
    private val mapper = JsonMapper.builder().build()
    private val merger = RaiffeisenHistoryMerger(CurrencyRates { _, _ -> BigDecimal("75.00") })
    private fun op(id: String, amount: String, pdf: Boolean = false, date: String = "2049-05-11T00:00:00", loan: Boolean = false) = ParsedOperation(
        id, null, "account-1", LocalDateTime.parse(date), Direction.DEBIT, BigDecimal(amount), "RUB", BigDecimal(amount),
        "Тест", null, null, if (loan) "Кредиты" else null, null, null,
        mapper.createObjectNode().apply { if (pdf) put("format", RaiffeisenPdfAdapter.PDF_OPERATION) }
    )
    private fun merge(incoming: List<ParsedOperation>, stored: List<ParsedOperation>, pdf: Boolean = true) =
        merger.merge(ParsedBatch(emptyList(), incoming), ImportContext(bankOperations = lazyOf(stored)), pdf)

    @Test
    fun `PDF дополняет API и сохраняет точные банковские поля и рубли`() {
        val api = op("api", "100", date = "2049-05-11T15:15:15").copy(amountRub = BigDecimal("100.01"))
        val result = merge(listOf(op("pdf", "100", true), op("new", "25", true)), listOf(api))
        result.operations.size shouldBe 2
        result.operations.first() shouldBe api
    }

    @Test
    fun `повторный PDF и перекрывающийся период не дают дублей`() {
        val pdf = op("pdf-stable", "100", true)
        merge(listOf(pdf), listOf(pdf)).operations shouldBe listOf(pdf)
    }

    @Test
    fun `одинаковые суммы не схлопываются и одна строка старого источника используется один раз`() {
        val rows = listOf(op("pdf-1", "100", true), op("pdf-2", "100", true))
        val result = merge(rows, listOf(op("api", "100")))
        result.operations.size shouldBe 2
        result.operations.map { it.externalId }.toSet().size shouldBe 2
    }

    @Test
    fun `разные счета и направления не сопоставляются`() {
        val pdf = op("pdf", "100", true)
        merge(listOf(pdf), listOf(op("api", "100").copy(accountExternalId = "other"))).operations shouldBe listOf(pdf)
        merge(listOf(pdf), listOf(op("api", "100").copy(direction = Direction.CREDIT))).operations shouldBe listOf(pdf)
    }

    @Test
    fun `дата допускает PDF раньше API на четыре дня но не пять`() {
        val pdf = op("pdf", "100", true)
        merge(listOf(pdf), listOf(op("api", "100", date = "2049-05-15T00:00:00"))).operations.single().externalId shouldBe "api"
        merge(listOf(pdf), listOf(op("api", "100", date = "2049-05-16T00:00:00"))).operations.single().externalId shouldBe "pdf"
    }

    @Test
    fun `две строки кредитного платежа PDF соответствуют одному платежу API`() {
        val parts = listOf(op("principal", "90", true, loan = true), op("interest", "10", true, loan = true))
        val api = op("api", "100", loan = true)
        merge(parts, listOf(api)).operations shouldBe listOf(api)
    }

    @Test
    fun `API после двух сохранённых строк PDF не дублирует кредит и не удаляет строки`() {
        val parts = listOf(op("principal", "90", true, loan = true), op("interest", "10", true, loan = true))
        val result = merge(listOf(op("api", "100", loan = true)), parts, pdf = false)
        result.operations shouldBe parts
    }

    @Test
    fun `API после одиночной PDF строки даёт план обновления по прежнему id`() {
        val result = merge(listOf(op("api", "100")), listOf(op("pdf", "100", true)), pdf = false)
        result.operations.single().externalId shouldBe "api"
        result.operations.single().authId shouldBe "pdf"
    }

    @Test
    fun `валютная PDF строка сопоставляется по исходной валюте а не числу рублей`() {
        val pdf = op("pdf", "20", true).copy(raw = mapper.createObjectNode().apply {
            put("format", RaiffeisenPdfAdapter.PDF_OPERATION); put("originalAmount", BigDecimal("20"));
            put("originalCurrency", "EUR"); put("unresolvedCurrency", true)
        })
        val api = op("api", "1831.73").copy(raw = mapper.createObjectNode().apply {
            putObject("operationAmount").putObject("amount").put("value", BigDecimal("-20")).put("currencyId", "EUR")
        })
        merge(listOf(pdf), listOf(op("unrelated", "20"), api)).operations shouldBe listOf(api)
        merge(listOf(pdf), emptyList()).operations.size shouldBe 0
        merge(listOf(pdf), emptyList()).skipped.values.sum() shouldBe 1
    }

    @Test
    fun `USD из старого PDF получает рубли на дату и не переоценивается при повторном импорте`() {
        val pdf = op("pdf-usd", "1.00", true).copy(currency = "USD", direction = Direction.CREDIT)
        val first = merge(listOf(pdf), emptyList()).operations.single()
        first.amountRub shouldBe BigDecimal("75.00")
        val repriced = RaiffeisenHistoryMerger(CurrencyRates { _, _ -> BigDecimal("999") })
        repriced.merge(ParsedBatch(emptyList(), listOf(pdf)), ImportContext(bankOperations = lazyOf(listOf(first))), true)
            .operations.single().amountRub shouldBe BigDecimal("75.00")
    }
}
