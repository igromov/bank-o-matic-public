package app.bankomatic.currency.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.nio.charset.Charset
import java.time.LocalDate

class CbrCurrencyRatesTest {

    /** Как отдаёт ЦБ: windows-1251, запятая в числах, у части валют номинал не 1. */
    private val xml = """<?xml version="1.0" encoding="windows-1251"?>
        <ValCurs Date="03.10.2026" name="Foreign Currency Market">
        <Valute ID="R01235"><NumCode>840</NumCode><CharCode>USD</CharCode><Nominal>1</Nominal><Name>Доллар США</Name><Value>81,5025</Value><VunitRate>81,5025</VunitRate></Valute>
        <Valute ID="R01700J"><NumCode>949</NumCode><CharCode>TRY</CharCode><Nominal>10</Nominal><Name>Турецких лир</Name><Value>19,4532</Value><VunitRate>1,94532</VunitRate></Valute>
        </ValCurs>""".toByteArray(Charset.forName("windows-1251"))

    @Test
    fun `курс на единицу валюты с учётом номинала`() {
        val rates = CbrCurrencyRates.parse(xml)
        rates["USD"]!!.compareTo(BigDecimal("81.5025")) shouldBe 0
        rates["TRY"]!!.compareTo(BigDecimal("1.94532")) shouldBe 0
    }

    @Test
    fun `дневной ряд использует последний установленный курс до следующего изменения`() {
        val friday = LocalDate.of(2026, 10, 2)
        val xml = """
            <ValCurs ID="R01700J">
              <Record Date="06.10.2026" Id="R01700J"><Nominal>10</Nominal><Value>20,456</Value></Record>
            </ValCurs>
        """.trimIndent().toByteArray()

        val rates = CbrCurrencyRates.parseHistory(xml, "R01700J", friday, friday.plusDays(5), BigDecimal("1.9"))

        rates.values.toList() shouldBe List(4) { BigDecimal("1.9") } + List(2) { BigDecimal("2.045600") }
    }
}
