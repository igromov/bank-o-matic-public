package app.bankomatic.importer.adapter.bspb

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import app.bankomatic.TestResources
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.service.Classifier
import app.bankomatic.deposit.model.InterestPayout
import app.bankomatic.importer.model.ParsedTerms
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import org.junit.jupiter.api.Test
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class BspbJsonAdapterTest {

    private val mapper = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()
    private val adapter = BspbJsonAdapter("Europe/Moscow")
    private val root = mapper.readTree(TestResources.fixture("bspb_feed.json"))
    private val batch = adapter.parse(root)
    private val byId = batch.operations.associateBy { it.externalId }

    private fun op(ref: String) = byId.getValue(ref)
    private fun account(id: String) = batch.accounts.first { it.externalId == id }
    private fun kind(ref: String) = op(ref).let { Classifier.classify(ClassifierFacts(it.direction, it.bankCategory, it.bankHint), null) }

    @Test
    fun `узнаёт свой формат и не узнаёт чужой`() {
        adapter.supports(root) shouldBe true
        adapter.supports(mapper.readTree("""{"format": "bank-o-matic/atb-feed"}""")) shouldBe false
    }

    @Test
    fun `счета — текущий, накопительный и вклад из списков, закрытый вклад — по операциям`() {
        batch.accountList shouldBe true
        batch.accounts.map { Triple(it.externalId, it.name, it.listed) } shouldContainExactlyInAnyOrder listOf(
            Triple("100000000001", "БСПБ, счёт ··0001", true),
            Triple("100000000002", "БСПБ, накопительный ··0002", true),
            Triple("100000000003", "БСПБ, вклад «Белые ночи» ··0003", true),
            Triple("100000000004", "БСПБ, вклад «Летний» ··0004", false)
        )
        account("100000000002").type shouldBe AccountType.SAVING
        account("100000000003").type shouldBe AccountType.DEPOSIT
        account("100000000004").type shouldBe AccountType.DEPOSIT
    }

    @Test
    fun `остатки и даты открытия`() {
        account("100000000001").balance shouldBe BigDecimal("1500")
        account("100000000002").balance shouldBe BigDecimal("20041.1")
        account("100000000003").balance shouldBe BigDecimal("100000")
        account("100000000003").openedOn shouldBe LocalDate.of(2054, 8, 2)
        account("100000000004").balance shouldBe null
    }

    @Test
    fun `платёжный документ — дубль проводки отсекается, без проводки остаётся`() {
        // документ с другим operationCode, но тот же счёт, сумма и минута
        byId.containsKey("PAYMENT_SERVICE:2001") shouldBe false
        // открытие вклада: списания с текущего счёта кабинет проводкой не показывает
        op("PAYMENT_SERVICE:2002").direction shouldBe Direction.DEBIT
        op("PAYMENT_SERVICE:2002").accountExternalId shouldBe "100000000001"
        batch.skipped shouldBe mapOf("дубль платёжного документа" to 1, "не проведена (статус REJECTED)" to 1)
    }

    @Test
    fun `списание в полночь получает время встречной стороны`() {
        op("STATEMENT_SERVICE:1003").dateTime shouldBe LocalDateTime.of(2053, 8, 11, 18, 51, 35)
        op("STATEMENT_SERVICE:1004").dateTime shouldBe LocalDateTime.of(2053, 8, 11, 18, 51, 35)
    }

    @Test
    fun `переводы между своими — на вклад и накопительный это «Вклады»`() {
        val toSavings = op("STATEMENT_SERVICE:1003")
        toSavings.bankHint shouldBe BankHint.DEPOSIT
        toSavings.merchant shouldBe "Себе → накопительный ··0002"
        toSavings.amount shouldBe BigDecimal("20000")
        op("STATEMENT_SERVICE:1004").merchant shouldBe "Себе ← счёт ··0001"
        op("STATEMENT_SERVICE:1007").bankHint shouldBe BankHint.DEPOSIT
        kind("STATEMENT_SERVICE:1003").kind shouldBe Kind.TRANSFER
        kind("STATEMENT_SERVICE:1003").category shouldBe "Вклады"
    }

    @Test
    fun `СБП от себя — перемещение с банком отправителя, от человека — перевод людей`() {
        val self = op("STATEMENT_SERVICE:1001")
        self.bankHint shouldBe BankHint.SELF
        self.merchant shouldBe "Себе ← Райффайзен"
        self.counterpartyBank shouldBe "raiffeisen"

        val person = op("STATEMENT_SERVICE:1002")
        person.bankHint shouldBe null
        person.merchant shouldBe "Пример Тестовна Б"
        kind("STATEMENT_SERVICE:1002").category shouldBe "Переводы людям"
    }

    @Test
    fun `проценты — доход, хвосты кабинета из описания убраны`() {
        val interest = op("STATEMENT_SERVICE:1005")
        interest.merchant shouldBe "БСПБ"
        interest.description shouldBe "Перечисление процентов по договору № 00/0000/0000-00000001 от 11.08.2053"
        kind("STATEMENT_SERVICE:1005").kind shouldBe Kind.INCOME
        kind("STATEMENT_SERVICE:1005").category shouldBe "Проценты"
        op("STATEMENT_SERVICE:1007").description shouldBe "Перевод денежных средств"
    }

    @Test
    fun `условия вклада и накопительного — из списка вкладов`() {
        account("100000000003").terms shouldBe ParsedTerms(
            rate = BigDecimal("13"),
            openedOn = LocalDate.of(2054, 8, 2),
            endsOn = LocalDate.of(2055, 1, 30),
            // проценты на сам вклад, но в конце срока — не капитализация
            capitalization = false,
            payout = InterestPayout.END,
            payoutAccountExternalId = null,
            interest = null
        )
        // у накопительного срока нет; выплачено за всё время — от банка
        account("100000000002").terms shouldBe ParsedTerms(
            rate = BigDecimal("11.5"),
            capitalization = true,
            payout = InterestPayout.MONTHLY,
            interest = BigDecimal("41.1")
        )
        account("100000000004").terms shouldBe null
    }

    @Test
    fun `проценты закрытого вклада на накопительном — привязаны к вкладу по номеру договора`() {
        // договор закрытого вклада узнаётся по его собственным операциям
        op("STATEMENT_SERVICE:1009").accountExternalId shouldBe "100000000002"
        op("STATEMENT_SERVICE:1009").interestAccountExternalId shouldBe "100000000004"
        op("STATEMENT_SERVICE:1009").bankCategory shouldBe "Проценты"
        // свои проценты — без привязки
        op("STATEMENT_SERVICE:1010").interestAccountExternalId shouldBe null
        op("STATEMENT_SERVICE:1005").interestAccountExternalId shouldBe null
    }

    @Test
    fun `документ и проводка одной операции связаны ключом авторизации`() {
        op("PAYMENT_SERVICE:2002").authId shouldBe "2000000000004:100000000001"
        op("STATEMENT_SERVICE:1008").authId shouldBe "2000000000004:100000000003"
    }

    @Test
    fun `без владельца — предупреждение, СБП от себя не узнать`() {
        val noOwner = root.deepCopy() as ObjectNode
        noOwner.remove("customer")
        val parsed = adapter.parse(noOwner)
        parsed.warnings.size shouldBe 1
        parsed.operations.first { it.externalId == "STATEMENT_SERVICE:1001" }.bankHint shouldBe null
    }
}
