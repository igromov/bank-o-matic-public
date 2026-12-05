package app.bankomatic.importer

import app.bankomatic.importer.model.dto.PreviewStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import app.bankomatic.exampleStatement
import app.bankomatic.TestResources
import app.bankomatic.account.service.AccountService
import app.bankomatic.card.service.CardService
import app.bankomatic.category.service.ClassificationService
import app.bankomatic.db.tables.references.ACCOUNT
import app.bankomatic.db.tables.references.CARD
import app.bankomatic.db.tables.references.DEPOSIT
import app.bankomatic.db.tables.references.MERCHANT_RULE
import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.db.tables.references.TRANSACTION_GROUP
import app.bankomatic.deposit.model.dto.DepositTermsRequest
import app.bankomatic.deposit.service.DepositService
import app.bankomatic.importer.adapter.tbank.TBankCardsFixture
import app.bankomatic.importer.service.OzonOrderCacheService
import app.bankomatic.importer.service.ImportService
import app.bankomatic.shared.Kind
import app.bankomatic.stats.model.dto.Flow
import app.bankomatic.stats.model.dto.HeatmapRequest
import app.bankomatic.stats.model.dto.SummaryRequest
import app.bankomatic.stats.model.dto.TreemapRequest
import app.bankomatic.stats.service.StatsService
import app.bankomatic.transaction.group.service.TransactionGroupService
import app.bankomatic.transaction.model.dto.TransactionDto
import app.bankomatic.transaction.model.dto.TransactionFilters
import app.bankomatic.transaction.model.dto.TransactionSearchRequest
import app.bankomatic.transaction.service.TransactionService
import org.jooq.DSLContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import app.bankomatic.currency.service.CurrencyRates
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import tools.jackson.databind.node.ArrayNode
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Сквозной путь v2 на синтетическом JSON Т-Банка: импорт → лента → правки → статистика.
 * Проверяет то, ради чего v2 затевался: переводы себе и вклады не трата, возвраты и сплиты
 * считаются нетто, повторный импорт безопасен.
 */
@SpringBootTest
@Testcontainers
class ImportFlowTest {

    /** Курсы ЦБ без сети: доллар по 80. */
    @TestConfiguration
    class Rates {
        @Bean
        @Primary
        fun testRates() = CurrencyRates { currency, _ ->
            when (currency) {
                "RUB" -> BigDecimal.ONE
                "USD" -> BigDecimal("80")
                else -> null
            }
        }
    }

    companion object {
        @Container
        @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:16")
    }

    @Autowired lateinit var dsl: DSLContext
    @Autowired lateinit var importService: ImportService
    @Autowired lateinit var transactionService: TransactionService
    @Autowired lateinit var classificationService: ClassificationService
    @Autowired lateinit var groupService: TransactionGroupService
    @Autowired lateinit var statsService: StatsService
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var depositService: DepositService
    @Autowired lateinit var accountService: AccountService
    @Autowired lateinit var cardService: CardService
    @Autowired lateinit var ozonOrders: OzonOrderCacheService

    @Test
    fun `состав Озона из базы сохраняется в повторной выгрузке без изменений операций`() {
        val root = objectMapper.readTree(TestResources.fixture("ozon_feed.json")) as ObjectNode
        importService.import(objectMapper.writeValueAsBytes(root))
        val operations = root.get("operations").values().toList()
        val reused = ozonOrders.reusable(operations)
        reused.keys shouldBe setOf("70000031-0001", "70000031-0004")
        root.set("orders", objectMapper.valueToTree(reused))
        val preview = importService.preview(objectMapper.writeValueAsBytes(root))
        preview.newCount shouldBe 0
        preview.changedCount shouldBe 0
        val result = importService.import(objectMapper.writeValueAsBytes(root))
        result.inserted shouldBe 0
        result.updated shouldBe 0
        ozonOrders.reusable(operations) shouldBe reused
    }

    private val fixture = String(TestResources.fixture("tbank_feed.json"))

    @BeforeEach
    fun cleanup() {
        dsl.deleteFrom(TRANSACTION).execute()
        dsl.deleteFrom(TRANSACTION_GROUP).execute()
        dsl.deleteFrom(MERCHANT_RULE).execute()
        dsl.deleteFrom(DEPOSIT).execute()
        dsl.deleteFrom(CARD).execute()
        dsl.deleteFrom(ACCOUNT).execute()
    }

    private fun import(json: String = fixture) = importService.import(json.toByteArray())

    /** Фикстура, где у операций (по id) что-то поменял банк. */
    private fun edited(vararg changes: Pair<String, (ObjectNode) -> Unit>): String {
        val root = objectMapper.readTree(fixture)
        for ((id, change) in changes) {
            change(root.get("operations").values().first { it.get("id").stringValue() == id } as ObjectNode)
        }
        return objectMapper.writeValueAsString(root)
    }

    private fun ObjectNode.setBankCategory(name: String) {
        (get("categoryInfo").get("bankCategory") as ObjectNode).put("name", name)
    }

    private fun feed(filters: TransactionFilters? = null): List<TransactionDto> =
        transactionService.search(TransactionSearchRequest(filters = filters, limit = 500)).rows

    /** По базе, а не по ленте: встречная сторона пары своей строки в ленте не имеет. Свежая первой. */
    private fun row(externalMerchant: String, amount: String): TransactionDto {
        val id = dsl.select(TRANSACTION.ID).from(TRANSACTION)
            .where(TRANSACTION.MERCHANT.eq(externalMerchant))
            .and(TRANSACTION.AMOUNT_RUB.eq(BigDecimal(amount)))
            .orderBy(TRANSACTION.DATE_TIME.desc(), TRANSACTION.ID.desc())
            .limit(1)
            .fetchOne(TRANSACTION.ID)!!
        return transactionService.row(id)
    }

    /**
     * Итоги категорий по тепловой карте — нетто по всей категории. Строками без хвостовых
     * нулей: 2300.0000 и 2300 одно и то же.
     */
    private fun categories(flow: Flow): Map<String?, String> =
        statsService.heatmap(HeatmapRequest(flow = flow)).rows
            .associate { it.category to it.total.stripTrailingZeros().toPlainString() }

    /** Плитки — нетто по получателю: площадь не бывает отрицательной. */
    private fun tiles(flow: Flow): Map<String?, String> =
        statsService.treemap(TreemapRequest(flow = flow)).cells
            .associate { it.name to it.amount.stripTrailingZeros().toPlainString() }

    @Test
    fun `импорт раскладывает операции по видам`() {
        val result = import()
        result.inserted shouldBe 21
        result.skipped shouldBe mapOf("не проведена (статус FAILED)" to 1)

        // по базе: в ленте встречная сторона пары своей строки не имеет
        val byKind = dsl.select(TRANSACTION.KIND, TRANSACTION.MERCHANT).from(TRANSACTION).fetch()
            .groupBy({ it.value1() }, { it.value2() })
        byKind.getValue(Kind.TRANSFER.name) shouldContainExactlyInAnyOrder listOf(
            "Себе → Яндекс", "Между своими счетами", "Пополнение вклада", "Первичное пополнение вклада",
            // с долларового счёта, на долларовую часть вклада, со счёта, которого банк уже не показывает
            "Между своими счетами", "Пополнение вклада", "Между своими счетами",
            // явное «Себе из другого банка» и старый перевод себе без пометки — оба узнаны
            "Себе ← Райффайзенбанк", "Себе ← Райффайзенбанк", "Себе → Озон Банк"
        )
        byKind.getValue(Kind.INCOME.name) shouldContainExactlyInAnyOrder
            listOf("Кэшбэк", "Проценты по вкладу", "Пополнение через Сбербанк")
        row("Пример Б.", "700").category shouldBe "Переводы людям"
        // тёзка из банка, откуда я себе не переводил, — не я
        row("Демо Д.", "1500").category shouldBe "Переводы людям"
        row("Пополнение вклада", "500000").category shouldBe "Вклады"
        row("Пополнение через Сбербанк", "193070.86").category shouldBe "Пополнения"
    }

    @Test
    fun `вклад — ручное главнее банка, банк главнее вычисленного по операциям`() {
        import()
        val today = LocalDate.of(2054, 9, 20)
        val deposit = depositService.deposits(today).deposits.single { it.currency == "RUB" }
        // остаток — от банка (в фикстуре он не сходится с операциями: 500 000)
        deposit.balance.compareTo(BigDecimal("300000")) shouldBe 0
        // по операциям — первое пополнение, от банка — последнее переоформление
        deposit.termStartAuto shouldBe LocalDate.of(2054, 9, 13)
        deposit.termStart shouldBe LocalDate.of(2054, 8, 9)
        // Проценты фикстуры приходят на карту — по счёту вклада ставку не видно, есть только банковская.
        deposit.rateAuto shouldBe null
        deposit.rate!!.compareTo(BigDecimal("12")) shouldBe 0
        deposit.endsOn shouldBe LocalDate.of(2054, 11, 9)
        deposit.capitalization shouldBe true
        // начислений с 09.08 не видно — следующее после сегодняшнего дня
        deposit.forecast!!.nextInterestDate shouldBe LocalDate.of(2054, 10, 9)
        deposit.bank!!.interest!!.compareTo(BigDecimal("1200")) shouldBe 0
        depositService.deposits(today).unlinked shouldBe emptyList()

        depositService.updateTerms(
            deposit.accountId,
            DepositTermsRequest(rate = BigDecimal("15"), endsOn = LocalDate.of(2055, 3, 13), note = "  ")
        )
        val edited = depositService.deposits(today).deposits.single { it.currency == "RUB" }
        edited.rate!!.compareTo(BigDecimal("15")) shouldBe 0
        edited.daysLeft shouldBe 174L
        edited.note shouldBe null
        edited.bank!!.rate!!.compareTo(BigDecimal("12")) shouldBe 0

        // Повторная выгрузка условия банка перезаписывает, ручные — не трогает.
        import()
        val again = depositService.deposits(today).deposits.single { it.currency == "RUB" }
        again.rate!!.compareTo(BigDecimal("15")) shouldBe 0
        again.endsOn shouldBe LocalDate.of(2055, 3, 13)
        importService.preview(fixture.toByteArray()).terms shouldBe emptyList()

        // накопительный — отдельно, ставка от банка
        val saving = depositService.deposits(today).savings.single()
        saving.rate!!.compareTo(BigDecimal("9")) shouldBe 0
        saving.forecast shouldBe null

        val card = dsl.select(ACCOUNT.ID).from(ACCOUNT).where(ACCOUNT.TYPE.eq("CURRENT")).limit(1).fetchOne(ACCOUNT.ID)!!
        shouldThrow<ResponseStatusException> { depositService.updateTerms(card, DepositTermsRequest()) }
    }

    @Test
    fun `БСПБ — условия от банка, проценты закрытого вклада по договору, лимит АСВ по остаткам`() {
        val bspb = TestResources.fixture("bspb_feed.json")
        val preview = importService.preview(bspb)
        preview.terms.map { it.account } shouldContainExactlyInAnyOrder listOf(
            "БСПБ, накопительный ··0002", "БСПБ, вклад «Белые ночи» ··0003"
        )
        importService.import(bspb)
        importService.preview(bspb).terms shouldBe emptyList()

        val today = LocalDate.of(2054, 10, 1)
        val response = depositService.deposits(today)
        val nights = response.deposits.single { it.name == "БСПБ, вклад «Белые ночи» ··0003" }
        nights.rate!!.compareTo(BigDecimal("13")) shouldBe 0
        nights.endsOn shouldBe LocalDate.of(2055, 1, 30)
        nights.capitalization shouldBe false
        // проценты — одним начислением в конце срока
        nights.forecast!!.nextInterestDate shouldBe LocalDate.of(2055, 1, 30)
        nights.forecast!!.interestToEnd shouldBe BigDecimal("6446.58")

        // проценты «Летнего» частью пришли на накопительный — всё равно его проценты
        val summer = response.deposits.single { it.name == "БСПБ, вклад «Летний» ··0004" }
        summer.closed shouldBe true
        summer.interestTotal.compareTo(BigDecimal("370.75")) shouldBe 0
        summer.capitalizationAuto shouldBe false

        // а у накопительного — только свои, как и у банка
        val saving = response.savings.single()
        saving.interestTotal.compareTo(BigDecimal("41.1")) shouldBe 0
        saving.bank!!.interest!!.compareTo(BigDecimal("41.1")) shouldBe 0
        saving.rate!!.compareTo(BigDecimal("11.5")) shouldBe 0
        saving.rateAuto shouldBe null

        // АСВ: все открытые счета банка — карта, накопительный, вклад
        val bank = response.banks.single { it.bankId == "bspb" }
        bank.fromBalances shouldBe true
        bank.amount.compareTo(BigDecimal("121541.1")) shouldBe 0
        bank.deposits.compareTo(BigDecimal("120041.1")) shouldBe 0
        bank.count shouldBe 3
    }

    @Test
    fun `счёт закрывается руками и открывается обратно`() {
        importService.import(TestResources.fixture("yandex_feed.json"))
        val account = dsl.select(ACCOUNT.ID).from(ACCOUNT).limit(1).fetchOne(ACCOUNT.ID)!!
        val last = dsl.select(org.jooq.impl.DSL.max(TRANSACTION.DATE_TIME)).from(TRANSACTION)
            .where(TRANSACTION.ACCOUNT_ID.eq(account)).fetchOne()!!.value1()!!.toLocalDate()
        accountService.setClosed(account, true).closedOn shouldBe last
        accountService.setClosed(account, false).closedOn shouldBe null
    }

    @Test
    fun `повторный импорт ничего не дублирует`() {
        import()
        val again = import()
        again.inserted shouldBe 0
        again.updated shouldBe 0
        again.unchanged shouldBe 21
    }

    @Test
    fun `проведённая операция находится по id авторизации`() {
        import()
        // Банк провёл операцию: основной id сменился, id авторизации прежний.
        val posted = fixture.replace("\"id\": \"100001\"", "\"id\": \"555001\"")
        val preview = importService.preview(posted.toByteArray())
        preview.operations.single { it.status == PreviewStatus.CHANGED }.changes shouldBe listOf("банк провёл операцию")
        val result = import(posted)
        result.inserted shouldBe 0
        result.updated shouldBe 1
        feed().count { it.merchant == "Перекрёсток" } shouldBe 2
    }

    @Test
    fun `возврат с id авторизации покупки — отдельная операция, покупку не перезаписывает`() {
        import()
        // Следующая выгрузка: только возврат части покупки 100001 — у Т-Банка он несёт её authorizationId.
        val root = objectMapper.readTree(fixture) as ObjectNode
        val refund = root.get("operations").values().first { it.get("id").stringValue() == "100001" }.deepCopy() as ObjectNode
        refund.put("id", "777001").put("type", "Credit")
        (refund.get("accountAmount") as ObjectNode).put("value", BigDecimal("100"))
        (refund.get("amount") as ObjectNode).put("value", BigDecimal("100"))
        root.putArray("operations").add(refund)
        val later = objectMapper.writeValueAsString(root)

        importService.preview(later.toByteArray()).newCount shouldBe 1
        val result = import(later)
        result.inserted shouldBe 1
        result.updated shouldBe 0
        val rows = feed().filter { it.merchant == "Перекрёсток" }
        rows.size shouldBe 3
        rows.count { it.direction == "CREDIT" && it.amountRub.compareTo(BigDecimal("100")) == 0 } shouldBe 1
    }

    @Test
    fun `банк сменил категорию — обновляем, ручную правку не трогаем`() {
        import()
        val manual = row("Перекрёсток", "590.95")
        transactionService.classify(manual.id, "Рестораны", rememberMerchant = false)

        val recategorized = edited(
            "100011" to { op -> op.setBankCategory("Бонусы") },
            "100001" to { op -> op.setBankCategory("Фастфуд") }
        )
        val result = import(recategorized)
        result.updated shouldBe 2

        row("Проценты по вкладу", "81655.4").category shouldBe "Бонусы"
        row("Перекрёсток", "590.95").category shouldBe "Рестораны"
    }

    @Test
    fun `запомненный получатель применяется к прошлым и будущим операциям`() {
        import()
        val parking = row("Пример А.", "3000")
        transactionService.classify(parking.id, "Парковки", rememberMerchant = true).updated shouldBe 1

        // новая операция того же получателя
        val next = fixture.replace("\"id\": \"100003\"", "\"id\": \"100099\"")
        import(next)
        feed().filter { it.merchant == "Пример А." }.map { it.category } shouldBe listOf("Парковки", "Парковки")

        // страница «Запомненные»: сводка по получателю и смена категории правила
        val rule = classificationService.rulesWithStats().single()
        rule.name shouldBe "Пример А."
        rule.count shouldBe 2
        rule.amount.compareTo(BigDecimal("6000")) shouldBe 0
        classificationService.updateRule("пример а.", "Рестораны")
        feed().filter { it.merchant == "Пример А." }.map { it.category } shouldBe listOf("Рестораны", "Рестораны")

        classificationService.forget("пример а.")
        feed().filter { it.merchant == "Пример А." }.map { it.category } shouldBe listOf("Переводы людям", "Переводы людям")
    }

    @Test
    fun `траты нетто возвратов, перемещения в статистику не попадают`() {
        import()
        val expenses = categories(Flow.EXPENSE)
        expenses["Супермаркеты"] shouldBe "390.95"
        // 3000 Юлии − 700 от Натальи − 1500 от тёзки − 300 от Анны
        expenses["Переводы людям"] shouldBe "500"
        expenses.containsKey("Вклады") shouldBe false
        expenses.containsKey("Переводы себе") shouldBe false

        categories(Flow.INCOME) shouldBe
            mapOf("Бонусы" to "723.8", "Проценты" to "81655.4", "Пополнения" to "193070.86")

        // В плитке возврат того же магазина вычитается, а деньги от другого человека — нет.
        val leaves = tiles(Flow.EXPENSE)
        leaves["Перекрёсток"] shouldBe "390.95"
        leaves["Пример А."] shouldBe "3000"
        leaves.containsKey("Пример Б.") shouldBe false
    }

    @Test
    fun `сводка — свои счета вне учёта не доход и не пропажа`() {
        import()
        fun plain(x: BigDecimal) = x.stripTrailingZeros().toPlainString()

        val summary = statsService.summary(SummaryRequest())
        plain(summary.income) shouldBe "275450.06"
        plain(summary.expense) shouldBe "2240.2"
        // из Райффайзена — явный «Себе из другого банка» и старый без пометки
        summary.ownBanks.associate { it.bank to (plain(it.inflow) to plain(it.outflow)) } shouldBe mapOf(
            "raiffeisen" to ("135000" to "0"),
            "yandex" to ("0" to "5000"),
            "ozon" to ("0" to "4000")
        )
        // «Между своими счетами» внутри Т-Банка в сводку не попадает, вклад виден отдельно
        plain(summary.toDeposits) shouldBe "500000"
        plain(summary.balanceChange) shouldBe "399209.86"

        // Загрузили Яндекс — переводы туда стали внутренними сами, без переимпорта.
        dsl.insertInto(ACCOUNT)
            .set(ACCOUNT.BANK_ID, "yandex").set(ACCOUNT.EXTERNAL_ID, "y1").set(ACCOUNT.NAME, "Яндекс")
            .set(ACCOUNT.CURRENCY, "RUB").set(ACCOUNT.TYPE, "CURRENT").set(ACCOUNT.CREATED_AT, LocalDateTime.now())
            .execute()
        statsService.summary(SummaryRequest()).ownBanks.map { it.bank } shouldContainExactlyInAnyOrder
            listOf("raiffeisen", "ozon")
    }

    @Test
    fun `Яндекс узнаётся по файлу, переводы между загруженными банками — внутренние`() {
        import()
        val yandex = String(TestResources.fixture("yandex_feed.json"))
        val result = import(yandex)
        result.bankId shouldBe "yandex"
        result.inserted shouldBe 9
        import(yandex).unchanged shouldBe 9

        row("Себе ← Т-Банк", "5000").kind shouldBe Kind.TRANSFER.name
        row("Пример Б.", "1500").category shouldBe "Переводы людям"
        // возврат Лавки вычитается из её плитки
        tiles(Flow.EXPENSE)["Яндекс Лавка"] shouldBe "1074.2"
        // оба банка загружены — ни Т-Банк, ни Яндекс не «вне учёта»
        statsService.summary(SummaryRequest()).ownBanks.map { it.bank } shouldContainExactlyInAnyOrder
            listOf("raiffeisen", "ozon")
    }

    @Test
    fun `встречные стороны перемещений связываются парой`() {
        import()
        val toYandex = row("Себе → Яндекс", "5000")
        // Яндекс ещё не загружен — пары нет, но и «нет пары» не жалуемся: банк вне учёта
        toYandex.pairId shouldBe null
        toYandex.pairMissing shouldBe false
        // пополнение вклада — обе стороны в одном файле
        row("Пополнение вклада", "500000").pairId shouldBe row("Первичное пополнение вклада", "500000").id
        // перевод между своими счетами без зачисления в выгрузке — сигнал
        row("Между своими счетами", "15000").pairMissing shouldBe true

        import(String(TestResources.fixture("yandex_feed.json")))
        val fromTbank = row("Себе ← Т-Банк", "5000")
        row("Себе → Яндекс", "5000").pairId shouldBe fromTbank.id
        fromTbank.pairId shouldBe toYandex.id
        transactionService.row(fromTbank.id).pairId shouldBe toYandex.id

        // в ленте пара — одна строка: списание с банком встречной, поступления своей строкой нет
        val merged = feed().single { it.id == toYandex.id }
        merged.pairMerged shouldBe true
        merged.pairBankId shouldBe "yandex"
        feed().none { it.id == fromTbank.id } shouldBe true
        // фильтры — по любой стороне: банк встречной, её получатель
        feed(TransactionFilters(bankIds = listOf("yandex"))).map { it.id } shouldContain toYandex.id
        feed(TransactionFilters(searchText = "Себе ← Т-Банк")).map { it.id } shouldContain toYandex.id
        // перевод без пары — своей строкой
        row("Между своими счетами", "15000").pairMerged shouldBe false

        // отмеченный тратой перевод выпадает из пары, а сброс правки возвращает её
        transactionService.classify(toYandex.id, "Рестораны", rememberMerchant = false)
        row("Себе ← Т-Банк", "5000").pairId shouldBe null
        feed().any { it.id == fromTbank.id } shouldBe true
        transactionService.resetClassification(toYandex.id)
        row("Себе ← Т-Банк", "5000").pairId shouldBe toYandex.id
    }

    @Test
    fun `помощник сплита — переводы людей рядом со счётом, вероятные отмечены`() {
        import()
        val bill = row("Пример А.", "3000")
        val suggestion = groupService.suggest(bill.id)
        // Наталья скинула через сутки — отмечена; Анна — через 9 дней, за окном
        suggestion.transfers.map { it.merchant } shouldBe listOf("Пример Б.")
        suggestion.preselected shouldBe listOf(row("Пример Б.", "700").id)

        groupService.create(listOf(bill.id) + suggestion.preselected, category = "Рестораны", note = null)
        // уже в сплите — ни сам счёт, ни его участники больше не предлагаются
        shouldThrow<ResponseStatusException> { groupService.suggest(bill.id) }
        groupService.suggest(row("Перекрёсток", "590.95").id).transfers shouldBe emptyList()
    }

    @Test
    fun `сплит — одна строка в ленте и одна трата в статистике`() {
        import()
        val bill = row("Пример А.", "3000")
        val refund = row("Пример Б.", "700")
        groupService.create(listOf(bill.id, refund.id), category = "Рестораны", note = "квиз")

        val split = feed().single { it.isAggregate }
        split.amountRub.compareTo(BigDecimal("2300")) shouldBe 0
        split.direction shouldBe "DEBIT"
        split.category shouldBe "Рестораны"
        split.memberCount shouldBe 2
        feed().none { it.id == bill.id || it.id == refund.id } shouldBe true

        categories(Flow.EXPENSE)["Рестораны"] shouldBe "2300"
        // в «Переводах людям» остались только деньги от тёзки — категория в минусе и не видна
        categories(Flow.EXPENSE).containsKey("Переводы людям") shouldBe false
        // сплит в плитке — одна плитка главного получателя на нетто-сумму
        tiles(Flow.EXPENSE)["Пример А."] shouldBe "2300"

        // фильтр ленты видит сплит по его категории — drill-down плитки сойдётся
        feed(TransactionFilters(categories = listOf("Рестораны"))).map { it.id } shouldBe listOf(split.id)

        groupService.delete(split.groupId!!)
        feed().none { it.isAggregate } shouldBe true
        categories(Flow.EXPENSE)["Переводы людям"] shouldBe "500"
    }

    private val withCards: String get() = TBankCardsFixture.extend(objectMapper.readTree(fixture), objectMapper)

    private fun byExternal(externalId: String): TransactionDto {
        val id = dsl.select(TRANSACTION.ID).from(TRANSACTION).where(TRANSACTION.EXTERNAL_ID.eq(externalId)).fetchOne(TRANSACTION.ID)!!
        return transactionService.row(id)
    }

    @Test
    fun `совместный счёт — взнос на него трата, операции самого счёта в траты не идут`() {
        import(withCards).inserted shouldBe 29
        account(TBankCardsFixture.JOINT).type shouldBe "JOINT"

        val contribution = byExternal("200001")
        contribution.kind shouldBe Kind.EXPENSE.name
        contribution.category shouldBe "Общий счёт"
        // встречная сторона на самом счёте — пара, как у перемещения
        contribution.pairId shouldBe byExternal("200002").id
        // но не строка-пара: взнос — трата, а не перемещение, обе стороны видны в ленте
        feed().map { it.id } shouldContainAll listOf(contribution.id, byExternal("200002").id)
        for (id in listOf("200002", "200003", "200004")) {
            byExternal(id).kind shouldBe Kind.TRANSFER.name
            byExternal(id).category shouldBe "Движение по общему счёту"
            byExternal(id).pairMissing shouldBe false
        }
        val expenses = categories(Flow.EXPENSE)
        expenses["Общий счёт"] shouldBe "15000"
        // «Пятёрочка» с общего счёта не попала в мои супермаркеты (390.95 − возврат «Ленты» 300)
        expenses["Супермаркеты"] shouldBe "90.95"

        // карта второго владельца — не моя; карты из операций общего счёта не заводятся
        val cards = cardService.list().associateBy { it.mask }
        cards.getValue("410014******8108").mine shouldBe false
        cards.getValue("410014******8108").holder shouldBe "Пример А."
        // перевыпущенная карта — из операций, «старая»
        cards.getValue("410013******3333").listed shouldBe false
        cards.getValue("410011******1234").lastOperation shouldBe LocalDate.of(2054, 9, 13)

        // запомненная «Пятёрочка» не делает тратой покупку с общего счёта
        transactionService.classify(byExternal("200003").id, "Супермаркеты", rememberMerchant = true)
        byExternal("200004").category shouldBe "Движение по общему счёту"
        import(withCards).updated shouldBe 0
    }

    @Test
    fun `перевод со своей карты другого банка — перевод себе, карту можно отметить своей руками`() {
        import(withCards)
        fun plain(x: BigDecimal) = x.stripTrailingZeros().toPlainString()
        fun raiffeisenInflow() = statsService.summary(SummaryRequest()).ownBanks.single { it.bank == "raiffeisen" }.inflow.let(::plain)

        // привязанная в Т-Банке карта Райффайзена — свои деньги из банка вне учёта
        val linked = byExternal("200005")
        linked.kind shouldBe Kind.TRANSFER.name
        linked.category shouldBe "Переводы себе"
        linked.counterpartyCardBank shouldBe "raiffeisen"
        raiffeisenInflow() shouldBe "175000"

        // старой карты банк не знает — пока это доход
        byExternal("200006").category shouldBe "Пополнения"
        val card = cardService.markMine(TBankCardsFixture.OLD_RAIFFEISEN_CARD, "raiffeisen")
        card.source shouldBe "MANUAL"
        byExternal("200006").category shouldBe "Переводы себе"
        raiffeisenInflow() shouldBe "195000"
        // повторный импорт отметку не теряет
        import(withCards).updated shouldBe 0
        byExternal("200006").category shouldBe "Переводы себе"

        // карту второго владельца своей не отметить
        shouldThrow<ResponseStatusException> { cardService.markMine("410014******8108", "tbank") }

        cardService.delete(card.id)
        byExternal("200006").category shouldBe "Пополнения"
        raiffeisenInflow() shouldBe "175000"
    }

    @Test
    fun `пополнение Яндекса с карты Т-Банка знает банк той стороны по карте`() {
        import()
        import(String(TestResources.fixture("yandex_feed.json")))
        feed().single { it.counterpartyCard == "******1234" }.counterpartyCardBank shouldBe "tbank"
    }

    private fun account(externalId: String) =
        dsl.selectFrom(ACCOUNT).where(ACCOUNT.EXTERNAL_ID.eq(externalId)).fetchOne()!!

    /** Следующая выгрузка: позже, с правками в списке счетов. */
    private fun nextExport(exportedAt: String, change: (ArrayNode) -> Unit): String {
        val root = objectMapper.readTree(fixture) as ObjectNode
        root.put("exportedAt", exportedAt)
        change(root.get("accountsFlat") as ArrayNode)
        return objectMapper.writeValueAsString(root)
    }

    @Test
    fun `остатки из списка счетов, рубли по курсу ЦБ`() {
        val result = import()
        result.balances shouldBe 6

        val card = account("5000000001")
        card.balance!!.compareTo(BigDecimal("50000")) shouldBe 0
        card.balanceRub!!.compareTo(BigDecimal("50000")) shouldBe 0
        card.balanceAt shouldBe LocalDateTime.of(2054, 10, 1, 12, 0)
        card.name shouldBe "Т-Банк, Black ··0001"
        card.openedOn shouldBe LocalDate.of(2041, 9, 10)

        account("5000000005").balanceRub!!.compareTo(BigDecimal("1119.2")) shouldBe 0
        val credit = account("5000000002")
        credit.type shouldBe "CREDIT"
        credit.balance!!.compareTo(BigDecimal("-1150.25")) shouldBe 0
        credit.creditLimit!!.compareTo(BigDecimal("100000")) shouldBe 0
        account("5000000004").type shouldBe "SAVING"
    }

    @Test
    fun `счёт, которого банк не показывает, закрыт датой последней операции`() {
        val result = import()
        result.closedAccounts shouldBe listOf("Т-Банк ··0009")
        account("5000000009").closedOn shouldBe LocalDate.of(2054, 3, 5)
        account("5000000001").closedOn shouldBe null
    }

    @Test
    fun `пропал из списка — закрыт, вернулся — открыт`() {
        import()
        val without = nextExport("2054-10-02T09:00:00Z") { list -> list.removeAll { it.get("id").stringValue() == "5000000004" } }
        importService.preview(without.toByteArray()).closingAccounts shouldBe listOf("Т-Банк, Накопительный ··0004")
        import(without)
        // операций нет — закрыт датой выгрузки
        account("5000000004").closedOn shouldBe LocalDate.of(2054, 10, 2)

        import(nextExport("2054-10-03T09:00:00Z") { })
        account("5000000004").closedOn shouldBe null
    }

    @Test
    fun `остаток, который не сходится с операциями, — предупреждение`() {
        import()
        val next = nextExport("2054-10-02T09:00:00Z") { list ->
            val card = list.values().first { it.get("id").stringValue() == "5000000001" } as ObjectNode
            (card.get("accountBalance") as ObjectNode).put("value", 49000)
        }
        val preview = importService.preview(next.toByteArray())
        val balance = preview.balances.single { it.account == "Т-Банк, Black ··0001" }
        balance.previous!!.compareTo(BigDecimal("50000")) shouldBe 0
        balance.mismatch!!.compareTo(BigDecimal("-1000")) shouldBe 0
        preview.balances.single { it.account == "Т-Банк, Накопительный ··0004" }.mismatch shouldBe null

        import(next).warnings shouldBe listOf("Т-Банк, Black ··0001: остаток банка расходится с операциями на -1000 RUB")
    }

    @Test
    fun `PDF Райффайзена и API в обоих порядках сохраняют ручную категорию заметку и остаток`() {
        val root = objectMapper.readTree("""{
          "format":"bank-o-matic/raiffeisen-feed", "exportedAt":"2054-10-01T09:00:00Z",
          "productList":[{"id":"1001","cba":"40817810000000001111","openDate":"2048-01-01",
            "accountType":{"value":"CURRENT","name":"Текущий"},"currency":{"id":"RUB"},"balance":{"available":90}}],
          "operations":[]
        }""") as ObjectNode
        importService.import(objectMapper.writeValueAsBytes(root))
        val pdf = TestResources.exampleStatement()
        importService.preview(pdf).newCount shouldBe 2
        importService.import(pdf).inserted shouldBe 2
        importService.preview(pdf).let { it.newCount shouldBe 0; it.changedCount shouldBe 0; it.sameCount shouldBe 2 }
        val id = dsl.select(TRANSACTION.ID).from(TRANSACTION).where(TRANSACTION.DIRECTION.eq("CREDIT")).fetchSingle().value1()!!
        transactionService.classify(id, "Рестораны", rememberMerchant = false)
        transactionService.updateNote(id, "Сохранить после слияния")
        val ops = root.get("operations") as ArrayNode
        for ((external, amount, date) in listOf(
            Triple("api-salary", 100, "2049-01-11T15:00 +03:00"),
            Triple("api-fee", -10, "2049-01-12T12:00 +03:00")
        )) ops.addObject().apply {
            putObject("primaryId").put("value", external)
            put("status", "COMPLETE"); put("date", date); put("operationType", "ACCOUNT"); put("operationSubtype", "UNKNOWN")
            put("title", if (amount > 0) "Заработная плата" else "Комиссия")
            putObject("accountAmount").putObject("amount").put("value", amount).put("currencyId", "RUR")
            putArray("accounts").addObject().put("accountId", "1001")
        }
        val api = objectMapper.writeValueAsBytes(root)
        importService.preview(api).newCount shouldBe 0
        importService.import(api).updated shouldBe 2
        importService.preview(api).let { it.newCount shouldBe 0; it.changedCount shouldBe 0 }
        importService.preview(pdf).let { it.newCount shouldBe 0; it.changedCount shouldBe 0 }
        importService.import(pdf).inserted shouldBe 0
        dsl.fetchCount(TRANSACTION) shouldBe 2
        val saved = transactionService.row(id)
        saved.category shouldBe "Рестораны"
        saved.note shouldBe "Сохранить после слияния"
        accountService.findByBank("raiffeisen").single().let {
            it.balance!!.compareTo(BigDecimal("90")) shouldBe 0
            it.openedOn shouldBe LocalDate.of(2048, 1, 1)
            it.closedOn shouldBe null
        }
    }

    @Test
    fun `старая часть без списка заводит закрытый счёт`() {
        import()
        val root = objectMapper.readTree(fixture) as ObjectNode
        root.remove("accountsFlat")
        val ops = root.get("operations") as ArrayNode
        val old = (ops.get(0) as ObjectNode).deepCopy()
        old.put("id", "700001").put("authorizationId", "700001").put("account", "5000000077")
        ops.removeAll()
        ops.add(old)

        val result = import(objectMapper.writeValueAsString(root))
        result.closedAccounts shouldBe listOf("Т-Банк ··0077")
        account("5000000077").closedOn shouldBe LocalDate.of(2054, 9, 7)
        // остальные счета часть без списка не трогает
        account("5000000001").name shouldBe "Т-Банк, Black ··0001"
        account("5000000001").closedOn shouldBe null
    }
}
