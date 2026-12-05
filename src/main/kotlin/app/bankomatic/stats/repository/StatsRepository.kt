package app.bankomatic.stats.repository

import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.Taxonomy
import app.bankomatic.db.tables.references.ACCOUNT
import app.bankomatic.db.tables.references.CARD
import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.db.tables.references.TRANSACTION_GROUP
import app.bankomatic.shared.Kind
import app.bankomatic.stats.model.dto.DailyExpenseDto
import app.bankomatic.stats.model.dto.Flow
import app.bankomatic.stats.model.dto.HeatmapCellDto
import app.bankomatic.stats.model.dto.HeatmapRequest
import app.bankomatic.stats.model.dto.MerchantPayment
import app.bankomatic.stats.model.dto.RecurringRequest
import app.bankomatic.stats.model.dto.StatsGranularity
import app.bankomatic.stats.model.dto.SummaryRequest
import app.bankomatic.stats.model.dto.TreemapCellDto
import app.bankomatic.stats.model.dto.TreemapRequest
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Table
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Read-only агрегации поверх «атомов» — по строке на операцию:
 *  - signed — рублёвая сумма со знаком (CREDIT +, DEBIT −);
 *  - kind — вид операции; перемещения (TRANSFER) в траты и доходы не попадают вообще;
 *  - cat/merchant — категория и получатель; у участника сплита — группы, поэтому общий счёт
 *    и возвраты друзей складываются в одну ячейку/плитку.
 *
 * Траты считаются нетто: возврат (CREDIT вида EXPENSE) уменьшает свою категорию. Ячейка,
 * ушедшая в ноль или минус, не показывается.
 */
@Repository
class StatsRepository(private val dsl: DSLContext) {

    private companion object {
        val ATOM_DT: Field<LocalDateTime> = DSL.field(DSL.name("atoms", "dt"), LocalDateTime::class.java)
        val ATOM_SIGNED: Field<BigDecimal> = DSL.field(DSL.name("atoms", "signed"), BigDecimal::class.java)
        val ATOM_KIND: Field<String> = DSL.field(DSL.name("atoms", "kind"), String::class.java)
        val ATOM_CAT: Field<String> = DSL.field(DSL.name("atoms", "cat"), String::class.java)
        val ATOM_MERCHANT: Field<String> = DSL.field(DSL.name("atoms", "merchant"), String::class.java)
        val ATOM_DISPLAY: Field<String> = DSL.field(DSL.name("atoms", "display"), String::class.java)
        val ZERO: BigDecimal = BigDecimal.ZERO
    }

    /**
     * Ячейки тепловой карты (категория, бакет) — только непустые, порядок собирает сервис.
     * EXPENSE/INCOME — положительные суммы; ALL — знаковое нетто (доход минус траты).
     */
    fun heatmapCells(request: HeatmapRequest): List<Pair<String?, HeatmapCellDto>> {
        val bucket = bucketField(request.granularity)
        val amount = flowAmount(request.flow)

        return dsl.select(ATOM_CAT, bucket, amount, DSL.count())
            .from(atomsTable(request.dateFrom, request.dateTo, request.bankIds))
            .where(flowKinds(request.flow))
            .groupBy(ATOM_CAT, bucket)
            .having(flowVisible(request.flow, amount))
            .orderBy(bucket.asc(), amount.desc())
            .fetch {
                it.value1() to HeatmapCellDto(
                    periodStart = it.value2()!!.toLocalDate(),
                    amount = it.value3() ?: ZERO,
                    count = it.value4()
                )
            }
    }

    /** Дневное нетто для темпа трат: возвраты и нулевые итоги не отбрасываются. */
    fun dailyExpenses(
        from: LocalDate, to: LocalDate, bankIds: List<String>?, excludedMerchants: Set<String> = emptySet()
    ): List<DailyExpenseDto> {
        val day = bucketField(StatsGranularity.DAY)
        val amount = flowAmount(Flow.EXPENSE)
        val merchants = if (excludedMerchants.isEmpty()) DSL.noCondition()
            else ATOM_MERCHANT.isNull.or(ATOM_MERCHANT.notIn(excludedMerchants))
        return dsl.select(day, ATOM_CAT, amount)
            .from(atomsTable(from, to, bankIds))
            .where(flowKinds(Flow.EXPENSE)).and(merchants)
            .groupBy(day, ATOM_CAT).orderBy(day.asc())
            .fetch { DailyExpenseDto(
                it.value1()!!.toLocalDate(), it.value2(), it.value3() ?: ZERO
            ) }
    }

    /**
     * Листья карты плиток: сумма по паре (категория, получатель) за окно целиком.
     * Операции без получателя собираются в лист с merchant = NULL: площадь категории обязана
     * сходиться с её итогом, иначе карта соврёт про долю от дохода.
     */
    fun treemapCells(request: TreemapRequest): List<TreemapCellDto> {
        val flow = if (request.flow == Flow.INCOME) Flow.INCOME else Flow.EXPENSE
        val amount = flowAmount(flow)

        return dsl.select(ATOM_CAT, ATOM_MERCHANT, DSL.max(ATOM_DISPLAY), amount, DSL.count())
            .from(atomsTable(request.dateFrom, request.dateTo, request.bankIds))
            .where(flowKinds(flow))
            .groupBy(ATOM_CAT, ATOM_MERCHANT)
            .having(flowVisible(flow, amount))
            .orderBy(amount.desc())
            .fetch {
                TreemapCellDto(
                    category = it.value1(),
                    merchant = it.value2()?.takeIf { key -> key.isNotBlank() },
                    name = it.value3(),
                    amount = it.value4() ?: ZERO,
                    count = it.value5()
                )
            }
    }

    /** Все списания-траты с известным получателем — сырьё для детектора регулярных платежей. */
    fun merchantPayments(request: RecurringRequest): List<MerchantPayment> =
        dsl.select(ATOM_MERCHANT, ATOM_DISPLAY, ATOM_CAT, ATOM_DT, DSL.abs(ATOM_SIGNED))
            .from(atomsTable(request.dateFrom, request.dateTo, request.bankIds))
            .where(ATOM_KIND.eq(Kind.EXPENSE.name))
            .and(ATOM_SIGNED.lt(ZERO))
            .and(ATOM_MERCHANT.isNotNull)
            .orderBy(ATOM_MERCHANT.asc(), ATOM_DT.asc())
            .fetch {
                MerchantPayment(
                    merchantKey = it.value1()!!,
                    displayName = it.value2() ?: it.value1()!!,
                    category = it.value3(),
                    dateTime = it.value4()!!,
                    amount = it.value5() ?: ZERO
                )
            }

    /** Траты по категориям за окно — нетто, как итог строки карты (может уйти в минус возвратами). */
    fun expenseByCategory(dateFrom: LocalDate, dateTo: LocalDate, bankIds: List<String>?): Map<String?, BigDecimal> =
        dsl.select(ATOM_CAT, flowAmount(Flow.EXPENSE))
            .from(atomsTable(dateFrom, dateTo, bankIds))
            .where(flowKinds(Flow.EXPENSE))
            .groupBy(ATOM_CAT)
            .fetch()
            .associate { it.value1() to (it.value2() ?: ZERO) }

    /**
     * Из чего сложена трата категории за окно: число списаний (возвраты не в счёт) и крупнейшее.
     * Участник сплита — своей суммой, как и в итоге категории.
     */
    fun expenseCompositionByCategory(dateFrom: LocalDate, dateTo: LocalDate, bankIds: List<String>?): Map<String?, Pair<Int, BigDecimal?>> =
        dsl.select(ATOM_CAT, DSL.count(), DSL.max(ATOM_SIGNED.neg()))
            .from(atomsTable(dateFrom, dateTo, bankIds))
            .where(ATOM_KIND.eq(Kind.EXPENSE.name))
            .and(ATOM_SIGNED.lt(ZERO))
            .groupBy(ATOM_CAT)
            .fetch()
            .associate { it.value1() to (it.value2() to it.value3()) }

    /** Первая и последняя дата операций — границы, в которых вообще есть данные. */
    fun dataBounds(bankIds: List<String>?): Pair<LocalDate, LocalDate>? {
        var where = DSL.noCondition()
        if (!bankIds.isNullOrEmpty()) where = where.and(TRANSACTION.BANK_ID.`in`(bankIds))
        val row = dsl.select(DSL.min(TRANSACTION.DATE_TIME), DSL.max(TRANSACTION.DATE_TIME))
            .from(TRANSACTION)
            .where(where)
            .fetchOne() ?: return null
        val first = row.value1() ?: return null
        return first.toLocalDate() to row.value2()!!.toLocalDate()
    }

    /** Доходы и траты за окно (нетто, как в итогах карты) — первая пара строк сводки. */
    fun incomeAndExpense(request: SummaryRequest): Pair<BigDecimal, BigDecimal> {
        val income = DSL.sum(ATOM_SIGNED).filterWhere(ATOM_KIND.eq(Kind.INCOME.name))
        val expense = DSL.sum(ATOM_SIGNED.neg()).filterWhere(ATOM_KIND.eq(Kind.EXPENSE.name))
        val row = dsl.select(income, expense)
            .from(atomsTable(request.dateFrom, request.dateTo, request.bankIds))
            .fetchOne()
        return (row?.value1() ?: ZERO) to (row?.value2() ?: ZERO)
    }

    /**
     * Переводы себе с банками вне учёта: банк на той стороне не загружен (нет его счетов).
     * Считается при чтении — загрузили банк, и его переводы сами стали внутренними. Банк той
     * стороны — названный банком, иначе банк своей карты (пополнения с карты Райффайзена).
     * @return банк → (пришло оттуда, ушло туда)
     */
    fun ownBankFlows(request: SummaryRequest): Map<String, Pair<BigDecimal, BigDecimal>> {
        val tracked = dsl.selectDistinct(ACCOUNT.BANK_ID).from(ACCOUNT)
        val bank = DSL.coalesce(TRANSACTION.COUNTERPARTY_BANK, CARD.BANK_ID)
        val inflow = DSL.sum(TRANSACTION.AMOUNT_RUB).filterWhere(TRANSACTION.DIRECTION.eq("CREDIT"))
        val outflow = DSL.sum(TRANSACTION.AMOUNT_RUB).filterWhere(TRANSACTION.DIRECTION.eq("DEBIT"))
        return dsl.select(bank, inflow, outflow)
            .from(TRANSACTION)
            .leftJoin(CARD).on(CARD.ID.eq(TRANSACTION.COUNTERPARTY_CARD_ID))
            .where(window(request))
            .and(TRANSACTION.KIND.eq(Kind.TRANSFER.name))
            .and(bank.isNotNull)
            .and(bank.notIn(tracked))
            .groupBy(bank)
            .fetch()
            .associate { it.value1()!! to ((it.value2() ?: ZERO) to (it.value3() ?: ZERO)) }
    }

    /**
     * Чистое движение с карт на вклады и накопительные: списание «Пополнение вклада» — плюс,
     * «Закрытие вклада» на карту — минус. Смотрим со стороны карт (и кредитки): у самого вклада те
     * же деньги видны зачислением. Перевод на накопительный банк вкладом не называет — его узнаём
     * по встречной стороне на счёте SAVING.
     */
    fun toDeposits(request: SummaryRequest): BigDecimal {
        val pair = TRANSACTION.`as`("pair")
        val pairAccount = ACCOUNT.`as`("pair_account")
        return dsl.select(DSL.sum(DSL.`when`(TRANSACTION.DIRECTION.eq("DEBIT"), TRANSACTION.AMOUNT_RUB).otherwise(TRANSACTION.AMOUNT_RUB.neg())))
            .from(TRANSACTION)
            .join(ACCOUNT).on(ACCOUNT.ID.eq(TRANSACTION.ACCOUNT_ID))
            .leftJoin(pair).on(pair.ID.eq(TRANSACTION.PAIR_ID))
            .leftJoin(pairAccount).on(pairAccount.ID.eq(pair.ACCOUNT_ID))
            .where(window(request))
            .and(ACCOUNT.TYPE.`in`(AccountType.CURRENT.name, AccountType.CREDIT.name))
            .and(TRANSACTION.KIND.eq(Kind.TRANSFER.name))
            .and(TRANSACTION.CATEGORY.eq(Taxonomy.DEPOSITS).or(pairAccount.TYPE.eq(AccountType.SAVING.name)))
            .fetchOne()?.value1() ?: ZERO
    }

    private fun window(request: SummaryRequest): Condition {
        var where = DSL.noCondition()
        if (request.dateFrom != null) where = where.and(TRANSACTION.DATE_TIME.ge(request.dateFrom.atStartOfDay()))
        if (request.dateTo != null) where = where.and(TRANSACTION.DATE_TIME.lt(request.dateTo.plusDays(1).atStartOfDay()))
        if (!request.bankIds.isNullOrEmpty()) where = where.and(TRANSACTION.BANK_ID.`in`(request.bankIds))
        return where
    }

    /** Траты — с минусом (списание даёт плюс к тратам), доходы и нетто — как есть. */
    private fun flowAmount(flow: Flow): Field<BigDecimal> =
        if (flow == Flow.EXPENSE) DSL.sum(ATOM_SIGNED.neg()) else DSL.sum(ATOM_SIGNED)

    private fun flowKinds(flow: Flow): Condition = when (flow) {
        Flow.EXPENSE -> ATOM_KIND.eq(Kind.EXPENSE.name)
        Flow.INCOME -> ATOM_KIND.eq(Kind.INCOME.name)
        Flow.ALL -> ATOM_KIND.`in`(Kind.EXPENSE.name, Kind.INCOME.name)
    }

    private fun flowVisible(flow: Flow, amount: Field<BigDecimal>): Condition =
        if (flow == Flow.ALL) amount.ne(DSL.inline(ZERO)) else amount.gt(DSL.inline(ZERO))

    private fun bucketField(granularity: StatsGranularity): Field<LocalDateTime> = DSL.field(
        "date_trunc({0}, {1})",
        LocalDateTime::class.java,
        DSL.inline(granularity.name.lowercase()),
        ATOM_DT
    )

    private fun atomsTable(dateFrom: LocalDate?, dateTo: LocalDate?, bankIds: List<String>?): Table<*> {
        val grouped = TRANSACTION.GROUP_ID.isNotNull
        val signed = DSL.`when`(TRANSACTION.DIRECTION.eq("CREDIT"), TRANSACTION.AMOUNT_RUB)
            .otherwise(TRANSACTION.AMOUNT_RUB.neg())
        // Сплит — это трата по определению: возврат друга внутри него не доход.
        val kind = DSL.`when`(grouped, DSL.inline(Kind.EXPENSE.name)).otherwise(TRANSACTION.KIND)
        val cat = DSL.`when`(grouped, TRANSACTION_GROUP.CATEGORY).otherwise(TRANSACTION.CATEGORY)
        val display = DSL.`when`(grouped, TRANSACTION_GROUP.MERCHANT).otherwise(TRANSACTION.MERCHANT)
        val merchant = DSL.`when`(grouped, TRANSACTION_GROUP.MERCHANT_KEY).otherwise(TRANSACTION.MERCHANT_KEY)

        var where = DSL.noCondition()
        if (dateFrom != null) where = where.and(TRANSACTION.DATE_TIME.ge(dateFrom.atStartOfDay()))
        if (dateTo != null) where = where.and(TRANSACTION.DATE_TIME.lt(dateTo.plusDays(1).atStartOfDay()))
        if (!bankIds.isNullOrEmpty()) where = where.and(TRANSACTION.BANK_ID.`in`(bankIds))

        return dsl.select(
            TRANSACTION.DATE_TIME.`as`("dt"),
            signed.`as`("signed"),
            kind.`as`("kind"),
            cat.`as`("cat"),
            display.`as`("display"),
            merchant.`as`("merchant")
        )
            .from(TRANSACTION)
            .leftJoin(TRANSACTION_GROUP).on(TRANSACTION_GROUP.ID.eq(TRANSACTION.GROUP_ID))
            .where(where)
            .asTable("atoms")
    }
}
