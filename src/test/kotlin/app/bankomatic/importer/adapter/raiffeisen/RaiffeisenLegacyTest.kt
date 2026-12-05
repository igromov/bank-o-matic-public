package app.bankomatic.importer.adapter.raiffeisen

import io.kotest.matchers.shouldBe
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.service.Classifier
import app.bankomatic.currency.service.CurrencyRates
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.shared.Banks
import app.bankomatic.shared.Kind
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

class RaiffeisenLegacyTest {
    private val mapper = JsonMapper.builder().build()
    private val adapter = RaiffeisenJsonAdapter("Europe/Moscow", CurrencyRates { _, _ -> null }, "79000000001")
    private fun operation(text: String, amount: Int = 100, phone: String? = null) = mapper.createObjectNode().apply {
        putObject("primaryId").put("value", "legacy-1")
        put("status", "COMPLETE"); put("date", "2049-05-11T00:00 +03:00")
        put("operationType", "ACCOUNT"); put("operationSubtype", "UNKNOWN"); put("title", text)
        putObject("accountAmount").putObject("amount").put("value", amount).put("currencyId", "RUR")
        putArray("accounts").addObject().put("accountId", "1001")
        if (phone != null) putObject("transferByPhone").put("phoneNumber", phone).putObject("bankInfo").put("name", "Т-Банк (Тинькофф)")
    }
    private fun parse(text: String, amount: Int = 100, phone: String? = null) = adapter.parse(mapper.createObjectNode().apply {
        putArray("operations").add(operation(text, amount, phone))
    }).operations.single()
    private fun classification(text: String, amount: Int = 100) = parse(text, amount).let {
        Classifier.classify(ClassifierFacts(it.direction, it.bankCategory, it.bankHint), null)
    }

    @Test
    fun `старое поручение на свой накопительный — перемещение`() {
        val op = parse("Перевод собственных средств По пост. поруч No TEST от 15.09.2047.")
        op.bankHint shouldBe BankHint.SELF
        op.counterpartyBank shouldBe "raiffeisen"
        classification(op.description!!).kind shouldBe Kind.TRANSFER
    }

    @Test
    fun `свой ВТБ — перемещение с указанием банка`() {
        val op = parse("рублевый перевод,На свой счёт ВТБ По пост. поруч No TEST от 15.09.2047.", -1200)
        op.bankHint shouldBe BankHint.SELF
        op.counterpartyBank shouldBe "vtb"
    }

    @Test
    fun `подтверждённый телефон узнаётся в старом тексте без transferByPhone`() {
        for (text in listOf(
            "Перевод на номер 0079000000001. Получатель: Иван Иванович И. Осуществлен через СБП.",
            "Перевод с номера 0079000000001. Отправитель: Иван Иванович И. Осуществлен через СБП."
        )) {
            parse(text).bankHint shouldBe BankHint.SELF
            // Банк неизвестен: не записываем строку «другой банк» как bank_id и не блокируем пары.
            parse(text).counterpartyBank shouldBe null
        }
    }

    @Test
    fun `нормализация российского телефона и приоритет подтверждения над частотой`() {
        for (phone in listOf("+7 (900) 000-00-01", "89000000001", "0079000000001")) {
            parse("Перевод", phone = phone).bankHint shouldBe BankHint.SELF
        }
        val root = mapper.createObjectNode().apply {
            putArray("operations").apply {
                repeat(10) { i -> add(operation("Другой человек", phone = "79000000002").apply { putObject("primaryId").put("value", "friend-$i") }) }
                add(operation("Я", phone = "79000000001"))
            }
        }
        val batch = adapter.parse(root)
        batch.operations.count { it.bankHint == BankHint.SELF } shouldBe 1
    }

    @Test
    fun `комиссия со своим телефоном — расход банка`() {
        val text = "Комиссия за перевод на номер 0079000000001. Получатель: Иван Иванович И. Осуществлен через СБП."
        parse(text, -190).bankHint shouldBe null
        classification(text, -190).category shouldBe "Услуги банка"
        classification("Пакет услуг «Золотой»", -500).category shouldBe "Услуги банка"
    }

    @Test
    fun `старые переводы от людей уменьшают траты и сохраняют имя`() {
        val text = "рублевый перевод,От: ИВАНОВ И. И. Перевод средств по номеру телефона,номер счета отправителя-40817000000000000000"
        parse(text).merchant shouldBe "ИВАНОВ И. И."
        classification(text).kind shouldBe Kind.EXPENSE
        classification(text).category shouldBe "Переводы людям"
        classification("рублевый перевод,From: IVANOV I. I. Ruble transfer by phone number").category shouldBe "Переводы людям"
    }

    @Test
    fun `старое погашение кредита — кредиты а выдача не угадывается`() {
        for (text in listOf("TEST PRIN REPAY VAL 01JAN30", "TEST INTR REPAY VAL 01JAN30", "Погашение суммы основного долга по кредиту")) {
            classification(text, -100).category shouldBe "Кредиты"
        }
        classification("TEST LOAN TO 01JUN45").kind shouldBe Kind.INCOME
    }

    @Test
    fun `история помогает узнать телефон в короткой выгрузке без большинства`() {
        val old = (1..5).map { i -> operation("Я", phone = "79000000001").apply { putObject("primaryId").put("value", "old-$i") } }
        val unconfigured = RaiffeisenJsonAdapter("Europe/Moscow", CurrencyRates { _, _ -> null })
        val root = mapper.createObjectNode().apply { putArray("operations").add(operation("Я", phone = "79000000001")) }
        unconfigured.parse(root, ImportContext(selfTransfers = lazyOf(old))).operations.single().bankHint shouldBe BankHint.SELF
    }

    @Test
    fun `все подтверждённые имена банков нормализуются`() {
        Banks.idByName("Т-Банк (Тинькофф)") shouldBe "tbank"
        for (name in listOf("Озон Банк (Ozon)", "Озон (Еком Банк)", "Озон Счёт (Еком Банк)", "ОЗОН СЧЕТ (ЕКОМ БАНК)")) {
            Banks.idByName(name) shouldBe "ozon"
        }
    }
}
