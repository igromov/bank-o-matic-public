package app.bankomatic.importer.adapter.raiffeisen

import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.graphics.image.PDImage
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.springframework.stereotype.Component
import java.awt.geom.Point2D
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

/** Таблица стандартной PDF-выписки Райффайзена. Геометрия нужна из-за переноса строк и поворота страниц. */
@Component
class RaiffeisenPdfReader {
    data class Row(
        val number: Int, val date: LocalDate, val time: LocalTime, val document: String?,
        val credit: Boolean, val originalAmount: BigDecimal, val originalCurrency: String,
        val details: String, val card: String?, val page: Int
    )
    data class Statement(
        val account: String, val currency: String, val from: LocalDate, val to: LocalDate,
        val opening: BigDecimal, val closing: BigDecimal, val rows: List<Row>
    )

    fun read(content: ByteArray): Statement = Loader.loadPDF(content).use { pdf ->
        require(pdf.numberOfPages in 1..1000) { "В PDF должно быть от 1 до 1000 страниц" }
        val text = PDFTextStripper().apply { sortByPosition = true; endPage = 1 }.getText(pdf).clean()
        require("Выписка по счету" in text && "Райффайзен" in text) { "Поддерживается PDF-выписка по счёту Райффайзена" }
        val period = Regex("Период: с ($DATE) по +($DATE)").find(text)
            ?: error("Не найден период PDF-выписки")
        val account = Regex("40817[ \\d]{15,30}").find(text)?.value?.filter(Char::isDigit)
            ?.take(20)?.takeIf { it.length == 20 } ?: error("Не найден номер счёта PDF-выписки")
        val currency = Regex("Текущий счет ([\\d ,]+) ([A-Z]{3})").find(text)
            ?: error("Не найдены валюта и начальный остаток PDF-выписки")
        val closingLine = text.lines().firstOrNull { account.takeLast(7) in it.replace(" ", "") }
            ?: error("Не найден конечный остаток PDF-выписки")
        val closing = MONEY.find(closingLine.substringAfter(Regex("40817(?: *\\d){15}").find(closingLine)?.value ?: "\u0000"))?.value?.money()
            ?: error("Не найден конечный остаток PDF-выписки")
        val glyphs = GlyphCollector().apply { getText(pdf) }.pages
        val rows = mutableListOf<Row>()
        for ((pageIndex, page) in pdf.pages.withIndex()) {
            require(page.rotation == 90 && abs(page.mediaBox.width - 595f) < 3) { "Не узнаю расположение таблицы PDF на странице ${pageIndex + 1}" }
            val bands = TableBands(page).apply { processPage(page) }.bands.distinct().sortedBy { it.first }
            val letters = glyphs[pageIndex + 1].orEmpty()
            for ((top, bottom) in bands) {
                val inside = letters.filter { it.y >= top && it.y < bottom }
                fun cell(left: Float, right: Float) = words(inside.filter { it.x >= left && it.x < right })
                val number = cell(42f, 90f).toIntOrNull() ?: continue
                val dates = cell(90f, 190f)
                val date = Regex(DATE).find(dates)?.value?.let { LocalDate.parse(it, DATE_FORMAT) }
                    ?: error("Не разобрана дата строки $number")
                val time = Regex("\\d{2}:\\d{2}").find(dates)?.value?.let(LocalTime::parse) ?: LocalTime.MIDNIGHT
                val incoming = cell(290f, 405f)
                val outgoing = cell(405f, 515f)
                require(incoming.isBlank() != outgoing.isBlank()) { "Не разобрано направление строки $number" }
                val money = if (incoming.isNotBlank()) incoming else outgoing
                val value = MONEY.find(money)?.value?.money() ?: error("Не разобрана сумма строки $number")
                val details = cell(515f, 740f)
                val originalCurrency = Regex("\\b\\d{2}[A-Z]{3} ([A-Z]{3}) ").find(details)?.groupValues?.get(1)
                    ?: when { "€" in money -> "EUR"; "$" in money -> "USD"; "₽" in money -> "RUB"; else -> currency.groupValues[2] }
                rows += Row(number, date, time, cell(190f, 290f).ifBlank { null }, incoming.isNotBlank(), value,
                    originalCurrency.let { if (it == "RUR") "RUB" else it }, details, cell(740f, 842f).ifBlank { null }, pageIndex + 1)
            }
        }
        val footer = PDFTextStripper().apply { sortByPosition = true; startPage = pdf.numberOfPages }.getText(pdf).clean()
        val counts = Regex("Количество[^\\n]*?([\\d ]+)\\n").find(footer)?.groupValues?.get(1)
            ?.trim()?.split(Regex(" +"))?.mapNotNull(String::toIntOrNull)
        require(counts?.size == 2 && rows.count { it.credit } == counts[0] && rows.count { !it.credit } == counts[1]) {
            "Число разобранных операций (${rows.size}) не совпало с итогом PDF — импорт остановлен"
        }
        val turns = Regex("Обороты[^\\n]*").find(footer)?.value?.let { MONEY.findAll(it).map { m -> m.value.money() }.toList() }
        val opening = currency.groupValues[1].money()
        require(turns?.size == 2 && (opening + turns[0] - turns[1]).compareTo(closing) == 0) {
            "Обороты PDF не сходятся с остатками — импорт остановлен"
        }
        require(rows.map { it.number }.distinct().size == rows.size) { "В PDF повторяются номера строк" }
        Statement(account, currency.groupValues[2].let { if (it == "RUR") "RUB" else it },
            LocalDate.parse(period.groupValues[1], DATE_FORMAT), LocalDate.parse(period.groupValues[2], DATE_FORMAT), opening, closing, rows)
    }

    private data class Glyph(val x: Float, val y: Float, val width: Float, val text: String)
    private class GlyphCollector : PDFTextStripper() {
        val pages = mutableMapOf<Int, MutableList<Glyph>>()
        override fun processTextPosition(text: TextPosition) {
            pages.getOrPut(currentPageNo) { mutableListOf() } += Glyph(text.xDirAdj, text.yDirAdj, text.widthDirAdj, text.unicode)
        }
    }
    private fun words(glyphs: List<Glyph>): String = glyphs.groupBy { (it.y * 2).roundToInt() }.toSortedMap().values.joinToString(" ") { line ->
        buildString {
            var right: Float? = null
            for (g in line.sortedBy { it.x }) {
                if (right != null && g.x - right!! > 1.5f) append(' ')
                append(g.text); right = g.x + g.width
            }
        }
    }.clean().trim()

    /** Прямоугольники первого столбца: raw PDF x соответствует экранному y при rotation=90. */
    private class TableBands(page: PDPage) : PDFGraphicsStreamEngine(page) {
        val bands = mutableListOf<Pair<Float, Float>>()
        private var point = Point2D.Float()
        override fun appendRectangle(p0: Point2D, p1: Point2D, p2: Point2D, p3: Point2D) {
            val points = listOf(p0, p1, p2, p3)
            val left = points.minOf { it.y }; val right = points.maxOf { it.y }
            val top = points.minOf { it.x }.toFloat(); val bottom = points.maxOf { it.x }.toFloat()
            if (left >= 40 && right <= 91 && bottom - top > 5) bands += top to bottom
        }
        override fun moveTo(x: Float, y: Float) { point = Point2D.Float(x, y) }
        override fun lineTo(x: Float, y: Float) { point = Point2D.Float(x, y) }
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { point = Point2D.Float(x3, y3) }
        override fun getCurrentPoint(): Point2D = point
        override fun closePath() = Unit
        override fun endPath() = Unit
        override fun strokePath() = Unit
        override fun fillPath(windingRule: Int) = Unit
        override fun fillAndStrokePath(windingRule: Int) = Unit
        override fun clip(windingRule: Int) = Unit
        override fun drawImage(image: PDImage) = Unit
        override fun shadingFill(shadingName: COSName) = Unit
    }
    private fun String.clean() = replace("\r", "").replace(Regex("[\\p{Zs}\\t]+"), " ")
    private fun String.money() = replace(" ", "").replace(',', '.').toBigDecimal()
    private companion object {
        const val DATE = "\\d{2}\\.\\d{2}\\.\\d{4}"
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
        val MONEY = Regex("\\d[\\d ]*,\\d{2}")
    }
}
