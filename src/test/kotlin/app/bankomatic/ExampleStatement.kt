package app.bankomatic

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream

/** Builds a two-row example in memory, using the font bundled with PDFBox. */
fun TestResources.exampleStatement(): ByteArray = PDDocument().use { document ->
    val page = PDPage(PDRectangle.A4).apply { rotation = 90 }
    document.addPage(page)
    val fontPath = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf"
    val font = requireNotNull(PDDocument::class.java.getResourceAsStream(fontPath)).use {
        PDType0Font.load(document, it)
    }
    PDPageContentStream(document, page).use { stream ->
        fun text(x: Int, y: Int, value: String) {
            stream.beginText()
            stream.setFont(font, 9f)
            stream.setTextMatrix(Matrix(0f, 1f, -1f, 0f, y.toFloat(), x.toFloat()))
            stream.showText(value)
            stream.endText()
        }
        text(45, 28, "Выписка по счету Райффайзен")
        text(45, 45, "Период: с 01.01.2049 по 31.01.2049")
        text(45, 62, "Текущий счет 0,00 RUB")
        text(45, 79, "40817810000000001111 90,00")
        fun row(y: Int, index: Int, date: String, column: Int, amount: String, description: String) {
            stream.addRect((y - 10).toFloat(), 43f, 16f, 45f)
            stream.stroke()
            text(48, y, index.toString())
            text(94, y, date)
            text(196, y, "TEST-$index")
            text(column, y, amount)
            text(520, y, description)
        }
        row(118, 1, "11.01.2049", 298, "100,00", "Заработная плата")
        row(140, 2, "12.01.2049", 413, "10,00", "Комиссия")
        text(45, 184, "Количество 1 1")
        text(45, 204, "Обороты 100,00 10,00")
    }
    ByteArrayOutputStream().use { output ->
        document.save(output)
        output.toByteArray()
    }
}
