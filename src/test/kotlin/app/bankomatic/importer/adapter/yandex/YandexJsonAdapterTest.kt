package app.bankomatic.importer.adapter.yandex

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
import java.time.LocalDateTime

class YandexJsonAdapterTest {

    private val mapper = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()
    private val adapter = YandexJsonAdapter("Europe/Moscow", mapper)
    private val root = mapper.readTree(TestResources.fixture("yandex_feed.json"))
    private val batch = adapter.parse(root)
    private val byId = batch.operations.associateBy { it.externalId }

    private fun classify(id: String) = byId.getValue(id).let {
        Classifier.classify(ClassifierFacts(it.direction, it.bankCategory, it.bankHint), null)
    }

    @Test
    fun `узнаёт свой формат и не узнаёт чужой`() {
        adapter.supports(root) shouldBe true
        adapter.supports(mapper.readTree("""{"resultCode": "OK", "payload": []}""")) shouldBe false
    }

    @Test
    fun `проводятся только CLEAR, баллы без рублей пропускаются`() {
        batch.operations.map { it.externalId } shouldContainExactlyInAnyOrder
            listOf("2001", "2002", "2003", "2004", "2033", "2034", "2035", "2039", "2040")
        batch.skipped shouldBe mapOf(
            "не проведена (статус FAIL)" to 1,
            "не проведена (статус CANCEL)" to 1,
            "без суммы в рублях (баллы Плюса и т.п.)" to 1
        )
        batch.warnings shouldBe emptyList()
    }

    @Test
    fun `сервис Яндекса — получатель как у Т-Банка и категория по сервису, а не «Яндекс»`() {
        val taxi = byId.getValue("2001")
        taxi.dateTime shouldBe LocalDateTime.of(2054, 9, 7, 12, 0)
        taxi.direction shouldBe Direction.DEBIT
        taxi.amount shouldBe BigDecimal("774.00")
        taxi.amountRub shouldBe BigDecimal("774.00")
        taxi.merchant shouldBe "Яндекс Такси"
        taxi.bankCategory shouldBe "Такси"
        taxi.description shouldBe "Яндекс"

        byId.getValue("2002").merchant shouldBe "Яндекс Лавка"
        byId.getValue("2002").bankCategory shouldBe "Супермаркеты"
        byId.getValue("2039").merchant shouldBe "Яндекс Доставка"
    }

    @Test
    fun `обычная покупка — категория банка через алиасы`() {
        byId.getValue("2003").merchant shouldBe "Победа"
        classify("2003").category shouldBe "Авиабилеты"
        classify("2040").category shouldBe "Фастфуд"
    }

    @Test
    fun `возврат уменьшает траты категории сервиса`() {
        val refund = byId.getValue("2004")
        refund.direction shouldBe Direction.CREDIT
        refund.merchant shouldBe "Яндекс Лавка"
        classify("2004").kind shouldBe Kind.EXPENSE
        classify("2004").category shouldBe "Супермаркеты"
    }

    @Test
    fun `перевод от себя — перемещение с банком отправителя, от человека — переводы людям`() {
        val self = byId.getValue("2033")
        self.bankHint shouldBe BankHint.SELF
        self.merchant shouldBe "Себе ← Т-Банк"
        self.counterpartyBank shouldBe "tbank"
        classify("2033").kind shouldBe Kind.TRANSFER

        val person = byId.getValue("2034")
        person.bankHint shouldBe null
        person.merchant shouldBe "Пример Б."
        person.counterpartyBank shouldBe null
        classify("2034").category shouldBe "Переводы людям"
    }

    @Test
    fun `пополнение с карты — перевод себе`() {
        val topUp = byId.getValue("2035")
        topUp.bankHint shouldBe BankHint.SELF
        topUp.merchant shouldBe "Себе ← карта ··1234"
        topUp.counterpartyBank shouldBe null
    }

    @Test
    fun `id — operationId из склейки ленты, без неё — base64-сегмент`() {
        byId.getValue("2002").authId shouldBe null
        byId.containsKey("2040") shouldBe true
    }

    @Test
    fun `счёт — свой продукт из фильтра ленты`() {
        batch.accounts.map { it.externalId } shouldBe listOf("WALLET_pa_FIXTURE")
        batch.accounts.single().name shouldBe "Яндекс Банк, Карта Пэй"
        batch.operations.map { it.accountExternalId }.distinct() shouldBe listOf("WALLET_pa_FIXTURE")
    }

    @Test
    fun `файл без продуктов главной — без остатков и без списка счетов`() {
        batch.accountList shouldBe false
        batch.accounts.single().balance shouldBe null
    }

    @Test
    fun `остаток карты Пэй — у кошелька, продукты ленты — список счетов`() {
        val withHome = (root.deepCopy() as ObjectNode).apply {
            set("homeProducts", mapper.readTree(
                """[{"id": "PLUS", "title": "Баллы Плюса", "value": {"amount": "246.0000", "currency": "RUB"}},
                    {"id": "CARD", "title": "Карта", "value": {"amount": "4826.59", "currency": "RUB"}},
                    {"id": "SAVING_PROMO", "title": "Сейвы", "value": null}]"""
            ))
        }
        val parsed = adapter.parse(withHome)
        parsed.accountList shouldBe true
        parsed.accounts.single().listed shouldBe true
        parsed.accounts.single().balance shouldBe BigDecimal("4826.59")
        parsed.warnings shouldBe emptyList()
    }

    @Test
    fun `незнакомый продукт с деньгами — предупреждение`() {
        val withHome = (root.deepCopy() as ObjectNode).apply {
            set("homeProducts", mapper.readTree("""[{"id": "SAVING", "title": "Сейв", "value": {"amount": "1000", "currency": "RUB"}}]"""))
        }
        adapter.parse(withHome).warnings shouldBe listOf("Остаток «Сейв» не к чему привязать: такой счёт Яндекса ещё не разбирали")
    }

    @Test
    fun `без имени владельца переводы от себя не узнаются — и об этом предупреждение`() {
        val anonymous = (root.deepCopy() as ObjectNode).apply { remove("owner") }
        val parsed = adapter.parse(anonymous)
        parsed.operations.first { it.externalId == "2033" }.bankHint shouldBe null
        parsed.warnings.size shouldBe 1
    }
}
