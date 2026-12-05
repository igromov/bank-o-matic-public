package app.bankomatic.importer.adapter.raiffeisen

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import app.bankomatic.TestResources
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.service.Classifier
import app.bankomatic.currency.service.CurrencyRates
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import org.junit.jupiter.api.Test
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class RaiffeisenJsonAdapterTest {

    private val mapper = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()
    /** Евро — по 100 ₽, остальное — не котируется. */
    private val rates = CurrencyRates { currency, _ -> if (currency == "EUR") BigDecimal("100") else null }
    private val adapter = RaiffeisenJsonAdapter("Europe/Moscow", rates)
    private val root = mapper.readTree(TestResources.fixture("raiffeisen_feed.json"))
    private val batch = adapter.parse(root)
    private val byId = batch.operations.associateBy { it.externalId }

    private val people = "a0000000-0000-0000-0000-00000000000"

    private fun classify(id: String) = byId.getValue(id).let {
        Classifier.classify(ClassifierFacts(it.direction, it.bankCategory, it.bankHint), null)
    }

    @Test
    fun `узнаёт свой формат и не узнаёт чужой`() {
        adapter.supports(root) shouldBe true
        adapter.supports(mapper.readTree("""{"format": "bank-o-matic/atb-feed"}""")) shouldBe false
        adapter.supports(root.get("operations")) shouldBe false
    }

    @Test
    fun `счета — из списка продуктов, закрытый накопительный угадан по операциям`() {
        batch.accountList shouldBe true
        batch.accounts.map { Triple(it.externalId, it.name, it.currency) } shouldContainExactlyInAnyOrder listOf(
            Triple("1001", "Райффайзен, текущий ··1111", "RUB"),
            Triple("1002", "Райффайзен, текущий ··2222 EUR", "EUR"),
            Triple("1004", "Райффайзен, Резерв ··4444", "RUB"),
            Triple("1003", "Райффайзен, Тестовая цель ··3333", "RUB")
        )
        val main = batch.accounts.first { it.externalId == "1001" }
        main.balance shouldBe BigDecimal("150000.50")
        main.openedOn shouldBe LocalDate.of(2045, 11, 30)
        main.listed shouldBe true
        // Закрытого счёта в списке нет: тип — по процентам, «listed» — нет, импорт закроет его сам.
        val savings = batch.accounts.first { it.externalId == "1003" }
        savings.type shouldBe AccountType.SAVING
        savings.listed shouldBe false
    }

    @Test
    fun `карты счёта — маска, держатель, срок`() {
        batch.cards.size shouldBe 1
        val card = batch.cards.single()
        card.mask shouldBe "520000******1111"
        card.accountExternalId shouldBe "1001"
        card.holder shouldBe "DEMO TEST"
        card.expiresOn shouldBe LocalDate.of(2057, 2, 28)
    }

    @Test
    fun `не проведённые и без своего счёта пропускаются`() {
        batch.skipped shouldBe mapOf(
            "не проведена (статус PROCESSING)" to 1,
            "без своего счёта (брокерский и т.п.)" to 1
        )
        batch.operations.size shouldBe 20
    }

    @Test
    fun `покупка картой — время с секундами, своя карта, MCC, категория банка`() {
        val op = byId.getValue("9000000001")
        op.dateTime shouldBe LocalDateTime.of(2054, 3, 9, 16, 52, 45)
        op.direction shouldBe Direction.DEBIT
        op.amount shouldBe BigDecimal("750.50")
        op.amountRub shouldBe BigDecimal("750.50")
        op.merchant shouldBe "Кафе Ромашка"
        op.mcc shouldBe "5814"
        op.card shouldBe "520000******1111"
        op.authId shouldBe null
        classify("9000000001").let {
            it.kind shouldBe Kind.EXPENSE
            it.category shouldBe "Фастфуд"
        }
    }

    @Test
    fun `СБП на свой телефон — перемещение с банком получателя, чужой — перевод человеку`() {
        val out = byId.getValue(people + "2")
        out.bankHint shouldBe BankHint.SELF
        out.counterpartyBank shouldBe "tbank"
        out.merchant shouldBe "Себе → Т-Банк"
        out.amount shouldBe BigDecimal("100000.00")
        classify(people + "2").kind shouldBe Kind.TRANSFER
        // «Тинькофф Банк» — тот же Т-Банк
        byId.getValue(people + "3").counterpartyBank shouldBe "tbank"
        byId.getValue(people + "4").merchant shouldBe "Себе ← Т-Банк"
        byId.getValue(people + "4").direction shouldBe Direction.CREDIT

        val friend = byId.getValue(people + "7")
        friend.bankHint shouldBe null
        friend.counterpartyBank shouldBe null
        friend.merchant shouldBe "Пётр Сергеевич К"
        classify(people + "7").category shouldBe "Переводы людям"
        batch.warnings.any { "··0001" in it } shouldBe true
    }

    @Test
    fun `перевод между своими счетами — две операции, по стороне на счёт`() {
        val debit = byId.getValue("b0000000-0000-0000-0000-000000000008:1003")
        val credit = byId.getValue("b0000000-0000-0000-0000-000000000008:1001")
        debit.direction shouldBe Direction.DEBIT
        debit.accountExternalId shouldBe "1003"
        debit.counterpartyAccount shouldBe "1001"
        credit.direction shouldBe Direction.CREDIT
        credit.accountExternalId shouldBe "1001"
        credit.counterpartyAccount shouldBe "1003"
        listOf(debit, credit).forEach {
            it.amount shouldBe BigDecimal("90000.00")
            it.bankHint shouldBe BankHint.SELF
            it.counterpartyBank shouldBe "raiffeisen"
            it.dateTime shouldBe LocalDateTime.of(2052, 11, 1, 23, 41, 58)
        }
    }

    @Test
    fun `проценты накопительного — доход «Проценты»`() {
        classify("9000000009").let {
            it.kind shouldBe Kind.INCOME
            it.category shouldBe "Проценты"
        }
    }

    @Test
    fun `конвертация — перемещение, рубли валютной стороны — сумма рублёвой`() {
        val rub = byId.getValue("9000000010")
        val eur = byId.getValue("9000000011")
        rub.amountRub shouldBe BigDecimal("400000.00")
        eur.currency shouldBe "EUR"
        eur.amount shouldBe BigDecimal("5923.29")
        eur.amountRub shouldBe BigDecimal("400000.00")
        listOf(rub, eur).forEach {
            it.bankHint shouldBe BankHint.SELF
            it.merchant shouldBe "Обмен валюты"
            it.counterpartyBank shouldBe "raiffeisen"
        }
    }

    @Test
    fun `валютная операция без пары — рубли по курсу ЦБ, комиссия банка`() {
        val op = byId.getValue("9000000012")
        op.amount shouldBe BigDecimal("17.70")
        op.amountRub shouldBe BigDecimal("1770.00")
        batch.warnings.any { "по курсу ЦБ" in it } shouldBe true
    }

    @Test
    fun `карта на карту «Тинькофф» — перемещение в Т-Банк`() {
        val op = byId.getValue("9000000013")
        op.bankHint shouldBe BankHint.SELF
        op.counterpartyBank shouldBe "tbank"
        op.merchant shouldBe "Себе → Т-Банк"
        classify("9000000013").kind shouldBe Kind.TRANSFER
    }

    @Test
    fun `перевод на чужую карту — человеку, карта на той стороне сохраняется`() {
        val op = byId.getValue("e0000000-0000-0000-0000-000000000020")
        op.bankHint shouldBe null
        op.card shouldBe "520000******1111"
        op.counterpartyCard shouldBe "410015******8107"
        classify("e0000000-0000-0000-0000-000000000020").category shouldBe "Переводы людям"
    }

    @Test
    fun `зарплата без категории банка — доход «Зарплата»`() {
        val op = byId.getValue("9000000014")
        op.direction shouldBe Direction.CREDIT
        op.merchant shouldBe null
        classify("9000000014").let {
            it.kind shouldBe Kind.INCOME
            it.category shouldBe "Зарплата"
        }
    }

    @Test
    fun `уведомления по карте — комиссия банка`() {
        val op = byId.getValue("9000000015")
        op.merchant shouldBe "Райффайзен"
        classify("9000000015").category shouldBe "Услуги банка"
    }

    @Test
    fun `платёж по кредиту — трата «Кредиты», копейки округлены`() {
        val op = byId.getValue("c0000000-0000-0000-0000-000000000016")
        op.amount shouldBe BigDecimal("1200.34")
        op.merchant shouldBe "Ипотека, ABC123"
        classify("c0000000-0000-0000-0000-000000000016").category shouldBe "Кредиты"
    }

    @Test
    fun `вывод с брокерского счёта — перемещение в инвестиции`() {
        val op = byId.getValue("d0000000-0000-0000-0000-000000000019")
        op.bankHint shouldBe BankHint.INVEST
        classify("d0000000-0000-0000-0000-000000000019").category shouldBe "Инвестиции"
    }

    @Test
    fun `платёж юрлицу с признаком ЖКХ — ЖКХ, назначение — описание`() {
        val op = byId.getValue("f0000000-0000-0000-0000-000000000021")
        op.merchant shouldBe "ООО Управляющая компания"
        op.description shouldBe "Квартплата 11.2052"
        classify("f0000000-0000-0000-0000-000000000021").category shouldBe "ЖКХ"
    }
}
