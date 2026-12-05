package app.bankomatic.importer.adapter.raiffeisen

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import app.bankomatic.exampleStatement
import app.bankomatic.TestResources
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class RaiffeisenPdfReaderTest {
    @Test
    fun `читает повёрнутую таблицу и проверяет число операций и остаток`() {
        val statement = RaiffeisenPdfReader().read(TestResources.exampleStatement())
        statement.account shouldBe "40817810000000001111"
        statement.currency shouldBe "RUB"
        statement.opening shouldBe BigDecimal("0.00")
        statement.closing shouldBe BigDecimal("90.00")
        statement.rows.size shouldBe 2
        statement.rows[0].originalAmount shouldBe BigDecimal("100.00")
        statement.rows[0].credit shouldBe true
        statement.rows[0].details shouldBe "Заработная плата"
        statement.rows[1].credit shouldBe false
    }

    @Test
    fun `повреждённый PDF не принимается за пустую выписку`() {
        shouldThrow<Exception> { RaiffeisenPdfReader().read("%PDF-broken".toByteArray()) }
    }
}
