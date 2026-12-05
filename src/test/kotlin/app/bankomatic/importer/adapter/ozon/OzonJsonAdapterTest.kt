package app.bankomatic.importer.adapter.ozon

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import app.bankomatic.TestResources
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.service.Classifier
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import org.junit.jupiter.api.Test
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class OzonJsonAdapterTest {

    private val mapper = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()
    private val adapter = OzonJsonAdapter("Europe/Moscow")
    private val root = mapper.readTree(TestResources.fixture("ozon_feed.json"))
    private val batch = adapter.parse(root)
    private val byId = batch.operations.associateBy { it.externalId }

    private fun classify(id: String) = byId.getValue(id).let {
        Classifier.classify(ClassifierFacts(it.direction, it.bankCategory, it.bankHint), null)
    }

    @Test
    fun `узнаёт свой формат и не узнаёт чужой`() {
        adapter.supports(root) shouldBe true
        adapter.supports(mapper.readTree("""{"format": "bank-o-matic/yandex-feed"}""")) shouldBe false
    }

    @Test
    fun `счета по типу продукта, отменённые пропускаются`() {
        batch.accounts.map { it.externalId to it.name } shouldContainExactlyInAnyOrder listOf(
            "EDS_UPRID_810" to "Озон Банк, счёт ··1111",
            "EDS_ANON_810" to "Озон Банк, кошелёк"
        )
        batch.skipped shouldBe mapOf("не проведена (CANCELED)" to 1)
        batch.warnings shouldBe listOf("У 1 покупок не загрузился состав заказа — повторите выгрузку позже")
    }

    @Test
    fun `список счетов с остатком — анонимного кошелька в нём нет, он закрыт`() {
        batch.accountList shouldBe true
        val account = batch.accounts.first { it.externalId == "EDS_UPRID_810" }
        account.listed shouldBe true
        account.balance shouldBe BigDecimal("3508.50")
        account.openedOn shouldBe LocalDate.of(2052, 1, 15)
        batch.accounts.first { it.externalId == "EDS_ANON_810" }.listed shouldBe false
    }

    @Test
    fun `без списка счетов — счета по операциям`() {
        val old = (root.deepCopy() as ObjectNode).apply { remove("accounts") }
        val parsed = adapter.parse(old)
        parsed.accountList shouldBe false
        parsed.accounts.map { it.balance }.distinct() shouldBe listOf(null)
    }

    @Test
    fun `покупка — Маркетплейсы, в описании товары, состав заказа в исходных данных`() {
        val op = byId.getValue("aaaaaaaa-0000-0000-0000-000000000001")
        op.dateTime shouldBe LocalDateTime.of(2054, 9, 19, 12, 50, 48)
        op.direction shouldBe Direction.DEBIT
        op.amount shouldBe BigDecimal("820.00")
        op.merchant shouldBe "Ozon"
        op.description shouldBe "Товар А × 2; Товар Б"
        op.raw.get("order").get("shipments").get(0).get("items").size() shouldBe 2
        classify(op.externalId).let {
            it.kind shouldBe Kind.EXPENSE
            it.category shouldBe "Маркетплейсы"
        }
    }

    @Test
    fun `возврат уменьшает Маркетплейсы и называет возвращённую позицию`() {
        val op = byId.getValue("aaaaaaaa-0000-0000-0000-000000000002")
        op.direction shouldBe Direction.CREDIT
        op.description shouldBe "Товар Б"
        classify(op.externalId).let {
            it.kind shouldBe Kind.EXPENSE
            it.category shouldBe "Маркетплейсы"
        }
    }

    @Test
    fun `возврат за отменённые отправления называет их`() {
        byId.getValue("aaaaaaaa-0000-0000-0000-000000000005").description shouldBe
            "Товар В; Товар Г; Товар Д"
        byId.getValue("aaaaaaaa-0000-0000-0000-000000000006").description shouldBe
            "Товар Г; Товар Д"
    }

    @Test
    fun `покупка без загруженного заказа — описание банка`() {
        val op = byId.getValue("aaaaaaaa-0000-0000-0000-000000000004")
        op.description shouldBe "Ozon"
        op.raw.has("order") shouldBe false
    }

    @Test
    fun `СБП от себя — перемещение с банком отправителя, от человека — переводы людям`() {
        val self = byId.getValue("A0000000000000000000000000000001")
        self.bankHint shouldBe BankHint.SELF
        self.counterpartyBank shouldBe "tbank"
        self.merchant shouldBe "Себе ← Т-Банк"

        val oldTopUp = byId.getValue("B0000000000000000000000000000003")
        oldTopUp.bankHint shouldBe BankHint.SELF
        oldTopUp.counterpartyBank shouldBe "raiffeisen"
        oldTopUp.accountExternalId shouldBe "EDS_ANON_810"

        val person = byId.getValue("A0000000000000000000000000000002")
        person.bankHint shouldBe null
        person.merchant shouldBe "Пример Тестовна Б."
        classify(person.externalId).let {
            it.kind shouldBe Kind.EXPENSE
            it.category shouldBe "Переводы людям"
        }
    }
}
