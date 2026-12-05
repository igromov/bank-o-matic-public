package app.bankomatic.importer.adapter.tbank

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import app.bankomatic.TestResources
import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.BankHint
import app.bankomatic.deposit.model.InterestPayout
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.model.ParsedTerms
import app.bankomatic.shared.Direction
import org.junit.jupiter.api.Test
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

class TBankJsonAdapterTest {

    private val mapper = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()
    private val adapter = TBankJsonAdapter("Europe/Moscow")
    private val root = mapper.readTree(TestResources.fixture("tbank_feed.json"))
    private val batch = adapter.parse(root)
    private val byId = batch.operations.associateBy { it.externalId }

    @Test
    fun `узнаёт свой формат и не узнаёт чужой`() {
        adapter.supports(root) shouldBe true
        adapter.supports(mapper.readTree("""{"operationsPerDates": []}""")) shouldBe false
        // голый ответ ленты (старый формат) больше не принимается
        adapter.supports(mapper.readTree("""{"resultCode": "OK", "payload": []}""")) shouldBe false
    }

    @Test
    fun `непроведённые операции пропускаются с причиной`() {
        byId.containsKey("100009") shouldBe false
        batch.skipped shouldBe mapOf("не проведена (статус FAILED)" to 1)
    }

    @Test
    fun `покупка — время в часовом поясе, бренд как получатель, точная сумма`() {
        val op = byId.getValue("100001")
        op.dateTime shouldBe LocalDateTime.of(2054, 9, 7, 12, 0)
        op.direction shouldBe Direction.DEBIT
        op.amount shouldBe BigDecimal("590.95")
        op.merchant shouldBe "Перекрёсток"
        op.authId shouldBe "900001"
        op.mcc shouldBe "5411"
        op.bankCategory shouldBe "Супермаркеты"
        op.bankHint shouldBe null
    }

    @Test
    fun `у переводов получатель — человек, а не его банк`() {
        byId.getValue("100003").merchant shouldBe "Пример А."
        byId.getValue("100003").mcc shouldBe null
        byId.getValue("100004").merchant shouldBe "Пример Б."
    }

    @Test
    fun `маркеры перемещений`() {
        byId.getValue("100005").bankHint shouldBe BankHint.SELF
        byId.getValue("100005").merchant shouldBe "Себе → Яндекс"
        byId.getValue("100006").bankHint shouldBe BankHint.SELF
        byId.getValue("100007").bankHint shouldBe BankHint.DEPOSIT
        // проценты по вкладу — доход, а не перемещение
        byId.getValue("100011").bankHint shouldBe null
    }

    @Test
    fun `перевод себе из другого банка — явный и старый без пометки`() {
        byId.getValue("100012").bankHint shouldBe BankHint.SELF
        byId.getValue("100012").merchant shouldBe "Себе ← Райффайзенбанк"
        // старый входящий: моё имя из банка, откуда я уже переводил себе
        byId.getValue("100013").bankHint shouldBe BankHint.SELF
        // старый исходящий: мой телефон из помеченного «Себе в другой банк»
        byId.getValue("100014").bankHint shouldBe BankHint.SELF
        byId.getValue("100014").merchant shouldBe "Себе → Озон Банк"
        // тёзка из другого банка — обычный перевод человека
        byId.getValue("100015").bankHint shouldBe null
        byId.getValue("100015").merchant shouldBe "Демо Д."
    }

    @Test
    fun `входящий от меня из банка, куда я переводил себе, — тоже перевод себе`() {
        // В Озон Банк я себе переводил (100014 — на свой телефон), обратных помеченных не было.
        val withReturn = root.deepCopy() as ObjectNode
        val ops = withReturn.get("operations") as ArrayNode
        val back = (ops.values().first { it.get("id").stringValue() == "100015" } as ObjectNode).deepCopy()
        back.put("id", "100099").put("authorizationId", "900099")
        (back.get("brand") as ObjectNode).put("name", "Озон Банк")
        ops.add(back)

        val op = adapter.parse(withReturn).operations.first { it.externalId == "100099" }
        op.bankHint shouldBe BankHint.SELF
        op.merchant shouldBe "Себе ← Озон Банк"
    }

    @Test
    fun `банк на той стороне перевода себе`() {
        byId.getValue("100005").counterpartyBank shouldBe "yandex"
        byId.getValue("100012").counterpartyBank shouldBe "raiffeisen"
        byId.getValue("100013").counterpartyBank shouldBe "raiffeisen"
        byId.getValue("100014").counterpartyBank shouldBe "ozon"
        // между своими счетами — внутри самого Т-Банка
        byId.getValue("100006").counterpartyBank shouldBe "tbank"
        // вклад и обычный перевод человеку — не про чужой банк
        byId.getValue("100007").counterpartyBank shouldBe null
        byId.getValue("100015").counterpartyBank shouldBe null
    }

    @Test
    fun `пополнение с карты другого банка — доход, даже если банк назвал его переводом`() {
        byId.getValue("100016").bankHint shouldBe BankHint.TOP_UP
        // у перевода человека бывает та же подгруппа «Пополнения» — это не пополнение
        byId.getValue("100019").bankHint shouldBe null
    }

    @Test
    fun `isInner у оплаты — это не перевод себе`() {
        byId.getValue("100018").bankHint shouldBe null
        byId.getValue("100018").merchant shouldBe "Т-Мобайл"
    }

    @Test
    fun `сумма в валюте счёта, рубли зафиксированы, неразрывные пробелы вычищены`() {
        val op = byId.getValue("100010")
        op.currency shouldBe "RUB"
        op.amount shouldBe BigDecimal("1150.25")
        op.amountRub shouldBe BigDecimal("1150.25")
        op.bankCategory shouldBe "Ремонт и мебель"
    }

    @Test
    fun `счета — из списка банка, с остатками и типами`() {
        batch.accountList shouldBe true
        batch.exportedAt shouldBe Instant.parse("2054-10-01T09:00:00Z")
        // чужая привязанная карта — не наш счёт; мультивклад — по счёту на валюту;
        // ··0009 есть только в операциях — банк его уже не показывает
        batch.accounts.map { it.externalId } shouldContainExactlyInAnyOrder listOf(
            "5000000001", "5000000002", "5000000003", "5000000003:USD", "5000000004", "5000000005", "5000000009"
        )
        val card = account("5000000001")
        card.name shouldBe "Т-Банк, Black ··0001"
        card.type shouldBe AccountType.CURRENT
        card.listed shouldBe true
        card.balance shouldBe BigDecimal("50000")
        card.openedOn shouldBe LocalDate.of(2041, 9, 10)

        account("5000000004").type shouldBe AccountType.SAVING
        account("5000000005").currency shouldBe "USD"
        account("5000000005").balance shouldBe BigDecimal("13.99")
    }

    @Test
    fun `кредитка — долг со знаком минус и лимит`() {
        val credit = account("5000000002")
        credit.type shouldBe AccountType.CREDIT
        credit.balance shouldBe BigDecimal("-1150.25")
        credit.creditLimit shouldBe BigDecimal("100000")
    }

    @Test
    fun `мультивклад — рублёвый под id вклада, валютный отдельным счётом`() {
        val rub = account("5000000003")
        rub.type shouldBe AccountType.DEPOSIT
        rub.name shouldBe "Т-Банк, вклад ··0003"
        rub.balance shouldBe BigDecimal("300000")
        rub.openedOn shouldBe LocalDate.of(2054, 2, 9)
        val usd = account("5000000003:USD")
        usd.currency shouldBe "USD"
        usd.name shouldBe "Т-Банк, вклад ··0003 USD"
        // операция в долларах на вкладе — на долларовый счёт
        byId.getValue("100021").accountExternalId shouldBe "5000000003:USD"
        byId.getValue("100017").accountExternalId shouldBe "5000000003"
    }

    @Test
    fun `условия мультивклада — у каждого подсчёта своя ставка, срок общий с последнего переоформления`() {
        account("5000000003").terms shouldBe ParsedTerms(
            rate = BigDecimal("12"),
            openedOn = LocalDate.of(2054, 8, 9),
            endsOn = LocalDate.of(2054, 11, 9),
            capitalization = true,
            payout = InterestPayout.MONTHLY,
            payoutAccountExternalId = null,
            interest = BigDecimal("1200")
        )
        val usd = account("5000000003:USD").terms!!
        usd.rate shouldBe BigDecimal("2")
        usd.capitalization shouldBe false
        usd.payoutAccountExternalId shouldBe "5000000001"
        // у накопительного — только ставка
        account("5000000004").terms shouldBe ParsedTerms(rate = BigDecimal("9"))
        account("5000000001").terms shouldBe null
    }

    @Test
    fun `операция валютного счёта — рубли от банка, а не номинал`() {
        val op = byId.getValue("100020")
        op.currency shouldBe "USD"
        op.amount shouldBe BigDecimal("100")
        op.amountRub shouldBe BigDecimal("8150.5")
        batch.warnings shouldBe emptyList()
    }

    @Test
    fun `счёт только в операциях — угадан, не из списка`() {
        val closed = account("5000000009")
        closed.listed shouldBe false
        closed.balance shouldBe null
        closed.name shouldBe "Т-Банк ··0009"
    }

    @Test
    fun `часть выгрузки без списка — счета по операциям, «кто я» из сохранённых переводов`() {
        // Старый год: помеченных переводов себе в файле нет, списка счетов тоже.
        val old = root.deepCopy() as ObjectNode
        old.remove("accountsFlat")
        val ops = old.get("operations") as ArrayNode
        val marked = ops.values().filter { it.get("subcategory")?.stringValue() in setOf("Себе в другой банк", "Себе из другого банка") }
        ops.removeAll { it.get("subcategory")?.stringValue() in setOf("Себе в другой банк", "Себе из другого банка") }

        val alone = adapter.parse(old)
        alone.accountList shouldBe false
        alone.accounts.all { !it.listed && it.balance == null } shouldBe true
        alone.accounts.first { it.externalId == "5000000003" }.type shouldBe AccountType.DEPOSIT
        alone.operations.first { it.externalId == "100014" }.bankHint shouldBe null

        val withHistory = adapter.parse(old, ImportContext(lazyOf(marked)))
        withHistory.operations.first { it.externalId == "100014" }.bankHint shouldBe BankHint.SELF
        withHistory.operations.first { it.externalId == "100013" }.bankHint shouldBe BankHint.SELF
    }

    @Test
    fun `карты — своих счетов, привязанная карта другого банка и старые из операций`() {
        batch.cards.map { Triple(it.mask, it.bankId, it.accountExternalId) } shouldContainExactlyInAnyOrder listOf(
            Triple("410011******1234", "tbank", "5000000001"),
            Triple("410019******2222", "tbank", "5000000002"),
            // ExternalAccount «Райффайзен Банк *8101» — своя карта Райффайзена, счёта у неё нет
            Triple("410017******8101", "raiffeisen", null)
        )
        batch.cards.first { it.mask == "410011******1234" }.expiresOn shouldBe LocalDate.of(2058, 12, 31)
        // перевыпущенная карта есть только в операциях — её заведёт импорт
        byId.getValue("100003").card shouldBe "410013******3333"
        byId.getValue("100001").counterpartyCard shouldBe null
    }

    @Test
    fun `совместный счёт — по карте второго владельца, у перевода видны счёт и карта той стороны`() {
        val extended = adapter.parse(mapper.readTree(TBankCardsFixture.extend(root, mapper)))
        val ops = extended.operations.associateBy { it.externalId }

        extended.accounts.first { it.externalId == TBankCardsFixture.JOINT }.type shouldBe AccountType.JOINT
        extended.cards.filter { it.accountExternalId == TBankCardsFixture.JOINT }
            .map { Triple(it.mask, it.holder, it.mine) } shouldContainExactlyInAnyOrder listOf(
                Triple("410014******8105", "Демо Д.", true),
                Triple("410014******8108", "Пример А.", false)
            )

        // перевод между счетами: куда — bankContract, откуда — bankAccountId
        ops.getValue("200001").counterpartyAccount shouldBe TBankCardsFixture.JOINT
        ops.getValue("200002").counterpartyAccount shouldBe "5000000001"
        // перевод с карты: карта отправителя — в payment.cardNumber
        ops.getValue("200005").counterpartyCard shouldBe "410017******8101"
        ops.getValue("200005").bankHint shouldBe null
        ops.getValue("200006").counterpartyCard shouldBe TBankCardsFixture.OLD_RAIFFEISEN_CARD
        // перевод человеку по шаблону с другой своей карты: в платеже — источник, а не другая сторона
        ops.getValue("200007").counterpartyCard shouldBe null
        ops.getValue("200007").counterpartyAccount shouldBe null
        // возврат покупки по QR: в платеже — своя карта покупки, это не перевод
        ops.getValue("200008").counterpartyCard shouldBe null
        // покупке карта той стороны не нужна
        ops.getValue("200003").counterpartyCard shouldBe null
        ops.getValue("200003").card shouldBe "410014******8105"
    }

    private fun account(id: String) = batch.accounts.first { it.externalId == id }
}
