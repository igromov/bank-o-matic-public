package app.bankomatic.importer.adapter.atb

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import app.bankomatic.TestResources
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.service.Classifier
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import org.junit.jupiter.api.Test
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class AtbJsonAdapterTest {

    private val mapper = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()
    private val adapter = AtbJsonAdapter("Europe/Moscow")
    private val root = mapper.readTree(TestResources.fixture("atb_feed.json"))
    private val batch = adapter.parse(root)
    private val byId = batch.operations.associateBy { it.externalId }

    private fun classify(id: String) = byId.getValue(id).let {
        Classifier.classify(ClassifierFacts(it.direction, it.bankCategory, it.bankHint), null)
    }

    @Test
    fun `узнаёт свой формат и не узнаёт чужой`() {
        adapter.supports(root) shouldBe true
        adapter.supports(mapper.readTree("""{"resultCode": "OK", "payload": []}""")) shouldBe false
        // голый ответ ленты (старый формат) больше не принимается
        adapter.supports(root.get("operations")) shouldBe false
    }

    @Test
    fun `счета — карта и счета из списка банка, счёт карты не заводится`() {
        batch.accountList shouldBe true
        batch.accounts.map { Triple(it.externalId, it.name, it.currency) } shouldContainExactlyInAnyOrder listOf(
            Triple("900000000001", "АТБ, карта ··1111", "CNY"),
            Triple("900000000002", "АТБ, счёт ··2222", "RUB"),
            Triple("900000000004", "АТБ, накопительный ··4444", "RUB")
        )
        batch.accounts.all { it.listed } shouldBe true
    }

    @Test
    fun `остатки строками, даты счёта у карты, закрытие от банка`() {
        val card = batch.accounts.first { it.externalId == "900000000001" }
        card.balance shouldBe BigDecimal("634.53")
        card.openedOn shouldBe LocalDate.of(2054, 8, 26)
        card.type shouldBe AccountType.CURRENT
        batch.accounts.first { it.externalId == "900000000002" }.balance shouldBe BigDecimal("1500.5")
        val savings = batch.accounts.first { it.externalId == "900000000004" }
        savings.type shouldBe AccountType.SAVING
        savings.closedOn shouldBe LocalDate.of(2054, 9, 30)
    }

    @Test
    fun `проводятся только PROCESSED, конвертация — две операции с разными id`() {
        batch.operations.map { it.externalId } shouldContainExactlyInAnyOrder listOf(
            "5001:900000000001", "5003:900000000001",
            "6001:900000000001", "6001:900000000002",
            "A0000000000000000000000000000001:900000000002", "6002:900000000001"
        )
        batch.skipped shouldBe mapOf("не проведена (статус IN_PROGRESS)" to 1)
    }

    @Test
    fun `покупка в юанях — сумма в валюте карты, рубли банка, без категории`() {
        val op = byId.getValue("5001:900000000001")
        op.dateTime shouldBe LocalDateTime.of(2054, 9, 15, 7, 19, 33)
        op.direction shouldBe Direction.DEBIT
        op.amount shouldBe BigDecimal("160")
        op.currency shouldBe "CNY"
        op.amountRub shouldBe BigDecimal("2059.2")
        op.merchant shouldBe "SHAirportDutyFree"
        op.description shouldBe null
        classify("5001:900000000001").let {
            it.kind shouldBe Kind.EXPENSE
            it.category shouldBe null
        }
        byId.getValue("5003:900000000001").direction shouldBe Direction.CREDIT
    }

    @Test
    fun `конвертация — перемещение внутри АТБ с обеих сторон`() {
        val card = byId.getValue("6001:900000000001")
        val account = byId.getValue("6001:900000000002")
        card.direction shouldBe Direction.CREDIT
        card.amount shouldBe BigDecimal("1152.07")
        card.currency shouldBe "CNY"
        account.direction shouldBe Direction.DEBIT
        account.amount shouldBe BigDecimal("15000")
        listOf(card, account).forEach {
            it.amountRub shouldBe BigDecimal("15000")
            it.bankHint shouldBe BankHint.SELF
            it.counterpartyBank shouldBe "atb"
            it.merchant shouldBe "Конвертация"
        }
        classify("6001:900000000001").kind shouldBe Kind.TRANSFER
    }

    @Test
    fun `СБП себе из другого банка — перемещение с банком отправителя`() {
        val op = byId.getValue("A0000000000000000000000000000001:900000000002")
        op.bankHint shouldBe BankHint.SELF
        op.counterpartyBank shouldBe "tbank"
        op.merchant shouldBe "Себе ← Т-Банк"
        op.dateTime shouldBe LocalDateTime.of(2054, 9, 14, 15, 52, 20)
    }

    @Test
    fun `комиссия банка — трата «Комиссия»`() {
        val op = byId.getValue("6002:900000000001")
        op.merchant shouldBe "АТБ"
        op.bankHint shouldBe null
        classify("6002:900000000001").let {
            it.kind shouldBe Kind.EXPENSE
            it.category shouldBe "Комиссия"
        }
    }
}
