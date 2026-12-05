package app.bankomatic.importer.adapter.raiffeisen

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import app.bankomatic.account.model.Account
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.service.Classifier
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.shared.Kind
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime

class RaiffeisenPdfAdapterTest {
    private val adapter = RaiffeisenPdfAdapter(RaiffeisenPdfReader(), JsonMapper.builder().build())
    private val account = Account(1, "raiffeisen", "1001", "Райффайзен ··1111", "RUB", AccountType.CURRENT)
    private val context = ImportContext(knownAccounts = lazyOf(listOf(account)))
    private fun statement(text: String, credit: Boolean = true) = RaiffeisenPdfReader.Statement(
        "40817810000000001111", "RUB", LocalDate.of(2047, 1, 1), LocalDate.of(2048, 1, 1), BigDecimal.ZERO, BigDecimal.TEN,
        listOf(RaiffeisenPdfReader.Row(1, LocalDate.of(2047, 3, 27), LocalTime.MIDNIGHT, "1", credit, BigDecimal.TEN, "RUB", text, "**1111", 1))
    )
    private fun classify(text: String, credit: Boolean = true) = adapter.parse(statement(text, credit), context).operations.single().let {
        Classifier.classify(ClassifierFacts(it.direction, it.bankCategory, it.bankHint), null)
    }

    @Test
    fun `открытие и закрытие старого вклада — перемещения`() {
        classify("Открытие срочного вклада (перевод с текущего счета).", false).kind shouldBe Kind.TRANSFER
        classify("Досрочное закрытие срочного вклада (перевод средств на текущий счет).").category shouldBe "Вклады"
    }

    @Test
    fun `возврат покупки без категории — уменьшение трат`() {
        classify("Возврат покупки по карте. CARD **1111 27APR RUR 10 SHOP").let {
            it.kind shouldBe Kind.EXPENSE
            it.category shouldBe null
        }
    }

    @Test
    fun `старый перевод с произвольным назначением — людям а внесение наличных — пополнение`() {
        classify("От: ИВАНОВ И. И. обед").category shouldBe "Переводы людям"
        classify("From: IVANOV I. I. lunch").kind shouldBe Kind.EXPENSE
        classify("Зачисление средств на карту с карты Банка. CARD **1111 27APR RUR 10 C2C R-ONLINE").category shouldBe "Переводы людям"
        classify("Внесение наличных. ПКО №4.").category shouldBe "Пополнения"
    }

    @Test
    fun `номер строки и период не входят в id а карта операции сохраняется`() {
        val original = statement("Перевод собственных средств")
        val a = adapter.parse(original, context).operations.single()
        val b = adapter.parse(original.copy(from = original.from.plusMonths(1), rows = original.rows.map { it.copy(number = 200) }), context).operations.single()
        a.externalId shouldBe b.externalId
        a.card shouldBe "******1111"
        a.bankHint shouldBe BankHint.SELF
    }

    @Test
    fun `комиссия за вклад не становится перемещением и неоднозначный счёт останавливает импорт`() {
        classify("Комиссия за закрытие вклада", false).category shouldBe "Услуги банка"
        shouldThrow<IllegalStateException> {
            adapter.parse(statement("Тест"), ImportContext(knownAccounts = lazyOf(listOf(account, account.copy(id = 2)))))
        }
    }
}
