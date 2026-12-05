package app.bankomatic.currency.service

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory

private val log = KotlinLogging.logger {}

/** Курс рубля к валюте на дату — для рублёвого эквивалента остатков валютных счетов. */
fun interface CurrencyRates {
    /** Рублей за единицу валюты; null — курс не получить (нет сети, ЦБ валюту не котирует). */
    fun rubPerUnit(currency: String, date: LocalDate): BigDecimal?

    fun dailyRubPerUnit(currency: String, from: LocalDate, to: LocalDate): Map<LocalDate, BigDecimal> =
        from.datesUntil(to.plusDays(1)).toList().mapNotNull { date ->
            rubPerUnit(currency, date)?.let { date to it }
        }.toMap()
}

/**
 * Официальные курсы ЦБ (`XML_daily.asp`): на выходные и праздники ЦБ сам отдаёт последний
 * установленный курс. Нужны только для остатков: рубли операций банки отдают сами. Курсы дня
 * кэшируются в памяти — выгрузка спрашивает их по разу на счёт.
 *
 * По http, а не https: сертификат cbr.ru выпущен HARICA (корень «HARICA TLS RSA Root CA 2021»),
 * которого нет в хранилище JDK 21.0.5 — Java рвёт TLS-рукопожатие. Курсы — открытые данные, ЦБ
 * отдаёт их по http без переадресации.
 */
@Service
class CbrCurrencyRates(
    @Value("\${app.cbr-url:http://www.cbr.ru/scripts/XML_daily.asp}") private val url: String,
    @Value("\${app.cbr-history-url:http://www.cbr.ru/scripts/XML_dynamic.asp}") private val historyUrl: String
) : CurrencyRates {

    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private data class Quote(val id: String, val rate: BigDecimal)
    private data class RateHistory(val from: LocalDate, val to: LocalDate, val rates: Map<LocalDate, BigDecimal>)

    private val cache = ConcurrentHashMap<LocalDate, Map<String, Quote>>()
    private val histories = ConcurrentHashMap<String, RateHistory>()

    override fun rubPerUnit(currency: String, date: LocalDate): BigDecimal? {
        if (currency == RUB) return BigDecimal.ONE
        return quotes(date)?.get(currency)?.rate
    }

    override fun dailyRubPerUnit(currency: String, from: LocalDate, to: LocalDate): Map<LocalDate, BigDecimal> {
        if (currency == RUB) return super.dailyRubPerUnit(currency, from, to)
        val history = histories.compute(currency) { _, cached ->
            if (cached != null && from >= cached.from && to <= cached.to) cached
            else fetchHistory(currency, from, to) ?: cached
        }
        return history?.rates.orEmpty()
    }

    private fun fetchHistory(currency: String, from: LocalDate, to: LocalDate): RateHistory? {
        return try {
            val firstDay = quotes(from) ?: error("нет курсов на $from")
            val first = firstDay[currency]
            val code = first?.id ?: quotes(to)?.get(currency)?.id ?: return null
            val xml = request("$historyUrl?date_req1=${from.format(CBR_DATE)}&date_req2=${to.format(CBR_DATE)}&VAL_NM_RQ=$code")
            RateHistory(from, to, parseHistory(xml, code, from, to, first?.rate))
        } catch (e: Exception) {
            log.warn { "История курса ЦБ для $currency за $from — $to не получена: ${e.message}" }
            null
        }
    }

    private fun quotes(date: LocalDate): Map<String, Quote>? = cache.compute(date) { _, cached -> cached ?: fetch(date) }

    private fun fetch(date: LocalDate): Map<String, Quote>? = try {
        parseQuotes(request("$url?date_req=${date.format(CBR_DATE)}")).takeIf { it.isNotEmpty() } ?: error("пустой ответ")
    } catch (e: Exception) {
        log.warn { "Курсы ЦБ на $date не получены: ${e.message}" }
        null
    }

    private fun request(uri: String): ByteArray {
        val request = HttpRequest.newBuilder(URI.create(uri))
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
        if (response.statusCode() != 200) error("HTTP ${response.statusCode()}")
        return response.body()
    }

    companion object {
        private const val RUB = "RUB"
        private val CBR_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        private val CBR_RECORD_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy")

        /** Код валюты → рублей за единицу. Кодировку (windows-1251) парсер берёт из заголовка XML. */
        fun parse(xml: ByteArray): Map<String, BigDecimal> = parseQuotes(xml).mapValues { it.value.rate }

        internal fun parseHistory(
            xml: ByteArray, code: String, from: LocalDate, to: LocalDate, initialRate: BigDecimal?
        ): Map<LocalDate, BigDecimal> {
            val root = parseXml(xml)
            check(root.tagName == "ValCurs" && root.getAttribute("ID") == code) { "неожиданный ответ ЦБ" }
            val changes = TreeMap<LocalDate, BigDecimal>()
            if (initialRate != null) changes[from] = initialRate
            for (record in root.elements("Record")) {
                changes[LocalDate.parse(record.getAttribute("Date"), CBR_RECORD_DATE)] = record.rate()
            }
            return from.datesUntil(to.plusDays(1)).toList().mapNotNull { date ->
                changes.floorEntry(date)?.value?.let { date to it }
            }.toMap()
        }

        private fun parseQuotes(xml: ByteArray): Map<String, Quote> = parseXml(xml).elements("Valute").associate {
            it.field("CharCode") to Quote(it.getAttribute("ID"), it.rate())
        }

        private fun parseXml(xml: ByteArray): Element {
            val factory = DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            return factory.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
        }

        private fun Element.elements(name: String): List<Element> {
            val nodes = getElementsByTagName(name)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }

        private fun Element.field(name: String) = getElementsByTagName(name).item(0).textContent.trim()

        private fun Element.rate(): BigDecimal =
            BigDecimal(field("Value").replace(',', '.')).divide(BigDecimal(field("Nominal")), 6, RoundingMode.HALF_UP)
    }
}
