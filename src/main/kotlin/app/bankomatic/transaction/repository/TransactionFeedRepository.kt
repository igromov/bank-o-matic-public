package app.bankomatic.transaction.repository

import app.bankomatic.category.model.Taxonomy
import app.bankomatic.db.tables.references.ACCOUNT
import app.bankomatic.db.tables.references.CARD
import app.bankomatic.db.tables.references.PLAN
import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.db.tables.references.TRANSACTION_GROUP
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import app.bankomatic.transaction.model.dto.FeedCursor
import app.bankomatic.transaction.model.dto.FeedSortField
import app.bankomatic.transaction.model.dto.FeedSortOrder
import app.bankomatic.transaction.model.dto.TransactionDto
import app.bankomatic.transaction.model.dto.TransactionFilters
import app.bankomatic.transaction.model.dto.TransactionSearchRequest
import app.bankomatic.transaction.model.dto.TransactionSearchResponse
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record
import org.jooq.SelectField
import org.jooq.Table
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * Лента операций с keyset-пагинацией (seek method).
 *
 * Лента — производная таблица `feed`: одиночные операции + по строке на сплит. Строка сплита
 * собирается на лету (нетто участников, дата первого, категория и получатель группы), id у неё —
 * минус id группы; участники в ленту не попадают. Без материализации: сплитов единицы, а
 * агрегат, посчитанный при чтении, не может разойтись с участниками.
 *
 * Перевод себе с найденной парой — тоже одна строка: списание с полями встречной (банк, счёт),
 * само встречное поступление в ленту не идёт. Фильтры у такой строки срабатывают по любой из
 * сторон: «Яндекс» в банках найдёт и «Т-Банк → Яндекс».
 *
 * Порядок (sort_key, id) уникален — курсор режет ленту без OFFSET.
 */
@Repository
class TransactionFeedRepository(private val dsl: DSLContext) {

    fun search(request: TransactionSearchRequest): TransactionSearchResponse {
        val limit = request.limit.coerceIn(1, MAX_LIMIT)
        val predicate = filtersPredicate(request.filters)
        val asc = request.sortOrder == FeedSortOrder.ASC
        val sortKey: Field<*> = if (request.sortField == FeedSortField.AMOUNT) F_AMOUNT_RUB else F_DATE_TIME

        val page = dsl.select(FEED_FIELDS)
            .from(feedTable())
            .where(predicate.and(cursorPredicate(request)))
            .orderBy(if (asc) sortKey.asc() else sortKey.desc(), F_ID.desc())
            .limit(limit + 1)
            .fetch { it.toDto() }

        val hasMore = page.size > limit
        val rows = if (hasMore) page.take(limit) else page
        val nextCursor = rows.lastOrNull()?.takeIf { hasMore }?.let {
            FeedCursor(dateTime = it.dateTime, amount = it.amountRub, id = it.id)
        }

        val firstPage = request.cursor == null
        return TransactionSearchResponse(
            rows = rows,
            nextCursor = nextCursor,
            total = if (firstPage) count(predicate) else null,
            totalUncategorized = if (firstPage) {
                count(predicate.and(F_CATEGORY.isNull).and(F_KIND.ne(Kind.TRANSFER.name)))
            } else null
        )
    }

    /**
     * Строка ленты по id (у сплита — отрицательный). Для ответа на правку без перезагрузки ленты и
     * для карточки — в том числе встречной стороны пары, которой в ленте нет.
     */
    fun findRow(id: Long): TransactionDto? =
        dsl.select(FEED_FIELDS)
            .from(feedTable(mergePairs = false))
            .where(F_ID.eq(id))
            .fetchOne { it.toDto() }

    /** Участники сплита — для popup группы. */
    fun findMembers(groupId: Long): List<TransactionDto> =
        selectSingles()
            .where(TRANSACTION.GROUP_ID.eq(groupId))
            .orderBy(TRANSACTION.DATE_TIME.asc(), TRANSACTION.ID.asc())
            .fetch { it.toDto() }

    /**
     * Траты (по виду) не в сплитах за окно — кандидаты помощника сплита: другие чеки того же
     * места ([merchantKey]) или возвраты от людей ([category]).
     */
    fun findUngroupedExpenses(
        from: LocalDateTime,
        to: LocalDateTime,
        direction: Direction,
        excludeId: Long,
        merchantKey: String? = null,
        category: String? = null
    ): List<TransactionDto> {
        var where = TRANSACTION.GROUP_ID.isNull
            .and(TRANSACTION.ID.ne(excludeId))
            .and(TRANSACTION.KIND.eq(Kind.EXPENSE.name))
            .and(TRANSACTION.DIRECTION.eq(direction.name))
            .and(TRANSACTION.DATE_TIME.between(from, to))
        if (merchantKey != null) where = where.and(TRANSACTION.MERCHANT_KEY.eq(merchantKey))
        if (category != null) where = where.and(TRANSACTION.CATEGORY.eq(category))
        return selectSingles()
            .where(where)
            .orderBy(TRANSACTION.DATE_TIME.asc(), TRANSACTION.ID.asc())
            .fetch { it.toDto() }
    }

    private fun count(predicate: Condition): Int =
        dsl.fetchCount(dsl.select(F_ID).from(feedTable()).where(predicate))

    /**
     * Одиночные операции со всем, что нужно [singleFields]: счёт, своя карта той стороны, границы её
     * банка, встречная сторона перемещения и её счёт.
     */
    private fun selectSingles() =
        dsl.select(singleFields())
            .from(TRANSACTION)
            .join(ACCOUNT).on(ACCOUNT.ID.eq(TRANSACTION.ACCOUNT_ID))
            .leftJoin(PAIR_T).on(PAIR_T.ID.eq(TRANSACTION.PAIR_ID).and(PAIR_T.GROUP_ID.isNull))
            .leftJoin(PAIR_ACCOUNT).on(PAIR_ACCOUNT.ID.eq(PAIR_T.ACCOUNT_ID))
            .leftJoin(CARD).on(CARD.ID.eq(TRANSACTION.COUNTERPARTY_CARD_ID))
            .leftJoin(PLAN).on(PLAN.ID.eq(TRANSACTION.PLAN_ID))
            .leftJoin(loadedPeriods()).on(LOADED_BANK_ID.eq(counterpartyBank()))

    /**
     * Загруженный период каждого банка — первая и последняя операция. Один проход по таблице
     * вместо двух EXISTS на каждую строку ленты (на 25 тыс. операций — 4 с против миллисекунд).
     */
    private fun loadedPeriods(): Table<*> {
        val t = TRANSACTION.`as`("loaded_t")
        return dsl.select(
            t.BANK_ID.`as`(LOADED_BANK_ID.name),
            DSL.min(t.DATE_TIME).`as`(LOADED_FROM.name),
            DSL.max(t.DATE_TIME).`as`(LOADED_TO.name)
        )
            .from(t)
            .groupBy(t.BANK_ID)
            .asTable(LOADED)
    }

    /** [mergePairs] — пара перевода себе одной строкой; без него — обе стороны (findRow). */
    private fun feedTable(mergePairs: Boolean = true): Table<*> {
        var singlesWhere = TRANSACTION.GROUP_ID.isNull
        if (mergePairs) singlesWhere = singlesWhere.andNot(pairSide(Direction.CREDIT))
        val singles = selectSingles()
            .where(singlesWhere)

        val signed = DSL.`when`(TRANSACTION.DIRECTION.eq("CREDIT"), TRANSACTION.AMOUNT_RUB)
            .otherwise(TRANSACTION.AMOUNT_RUB.neg())
        val net = DSL.sum(signed)
        val groups = dsl.select(
            TRANSACTION_GROUP.ID.neg().`as`("id"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("bank_id"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("account_name"),
            DSL.min(TRANSACTION.DATE_TIME).`as`("date_time"),
            DSL.`when`(net.ge(DSL.inline(BigDecimal.ZERO)), DSL.inline("CREDIT")).otherwise(DSL.inline("DEBIT")).`as`("direction"),
            DSL.abs(net).`as`("amount"),
            DSL.inline("RUB").`as`("currency"),
            DSL.abs(net).`as`("amount_rub"),
            TRANSACTION_GROUP.MERCHANT.`as`("merchant"),
            TRANSACTION_GROUP.MERCHANT_KEY.`as`("merchant_key"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("description"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("mcc"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("bank_category"),
            DSL.inline(Kind.EXPENSE.name).`as`("kind"),
            TRANSACTION_GROUP.CATEGORY.`as`("category"),
            DSL.inline(GROUP_SOURCE).`as`("class_source"),
            TRANSACTION_GROUP.ID.`as`("group_id"),
            TRANSACTION_GROUP.NOTE.`as`("note"),
            DSL.inline(true).`as`("is_aggregate"),
            DSL.count().`as`("member_count"),
            DSL.castNull(SQLDataType.BIGINT).`as`("pair_id"),
            DSL.inline(false).`as`("pair_missing"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("card"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("counterparty_card"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("counterparty_card_bank"),
            DSL.castNull(SQLDataType.BIGINT).`as`("plan_id"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("plan_name"),
            DSL.inline(false).`as`("pair_merged"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("pair_bank_id"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("pair_account_name"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("pair_merchant"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("pair_merchant_key"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("pair_description"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("pair_note"),
            DSL.castNull(SQLDataType.VARCHAR).`as`("pair_category"),
            DSL.castNull(SQLDataType.BIGINT).`as`("pair_plan_id")
        )
            .from(TRANSACTION_GROUP)
            .join(TRANSACTION).on(TRANSACTION.GROUP_ID.eq(TRANSACTION_GROUP.ID))
            .groupBy(
                TRANSACTION_GROUP.ID, TRANSACTION_GROUP.MERCHANT, TRANSACTION_GROUP.MERCHANT_KEY,
                TRANSACTION_GROUP.CATEGORY, TRANSACTION_GROUP.NOTE
            )

        return singles.unionAll(groups).asTable(FEED)
    }

    /** Колонки одиночной операции под именами производной таблицы. */
    private fun singleFields(): List<SelectField<*>> = listOf(
        TRANSACTION.ID.`as`("id"),
        TRANSACTION.BANK_ID.`as`("bank_id"),
        ACCOUNT.NAME.`as`("account_name"),
        TRANSACTION.DATE_TIME.`as`("date_time"),
        TRANSACTION.DIRECTION.`as`("direction"),
        TRANSACTION.AMOUNT.`as`("amount"),
        TRANSACTION.CURRENCY.`as`("currency"),
        TRANSACTION.AMOUNT_RUB.`as`("amount_rub"),
        TRANSACTION.MERCHANT.`as`("merchant"),
        TRANSACTION.MERCHANT_KEY.`as`("merchant_key"),
        TRANSACTION.DESCRIPTION.`as`("description"),
        TRANSACTION.MCC.`as`("mcc"),
        TRANSACTION.BANK_CATEGORY.`as`("bank_category"),
        TRANSACTION.KIND.`as`("kind"),
        TRANSACTION.CATEGORY.`as`("category"),
        TRANSACTION.CLASS_SOURCE.`as`("class_source"),
        TRANSACTION.GROUP_ID.`as`("group_id"),
        TRANSACTION.NOTE.`as`("note"),
        DSL.inline(false).`as`("is_aggregate"),
        DSL.castNull(SQLDataType.INTEGER).`as`("member_count"),
        TRANSACTION.PAIR_ID.`as`("pair_id"),
        pairMissing().`as`("pair_missing"),
        TRANSACTION.CARD.`as`("card"),
        TRANSACTION.COUNTERPARTY_CARD.`as`("counterparty_card"),
        CARD.BANK_ID.`as`("counterparty_card_bank"),
        TRANSACTION.PLAN_ID.`as`("plan_id"),
        PLAN.NAME.`as`("plan_name"),
        DSL.field(pairSide(Direction.DEBIT)).`as`("pair_merged"),
        pairField(PAIR_T.BANK_ID).`as`("pair_bank_id"),
        pairField(PAIR_ACCOUNT.NAME).`as`("pair_account_name"),
        pairField(PAIR_T.MERCHANT).`as`("pair_merchant"),
        pairField(PAIR_T.MERCHANT_KEY).`as`("pair_merchant_key"),
        pairField(PAIR_T.DESCRIPTION).`as`("pair_description"),
        pairField(PAIR_T.NOTE).`as`("pair_note"),
        pairField(PAIR_T.CATEGORY).`as`("pair_category"),
        pairField(PAIR_T.PLAN_ID).`as`("pair_plan_id")
    )

    /**
     * Сторона перевода себе с найденной встречной: [Direction.DEBIT] — строка-пара в ленте,
     * [Direction.CREDIT] — встречная, которая в ленту не идёт. Встречная в сплите — не пара.
     * Только перемещение с обеих сторон: взнос на совместный счёт — трата, у него своя строка.
     */
    private fun pairSide(direction: Direction): Condition =
        PAIR_T.ID.isNotNull
            .and(TRANSACTION.KIND.eq(Kind.TRANSFER.name))
            .and(PAIR_T.KIND.eq(Kind.TRANSFER.name))
            .and(TRANSACTION.DIRECTION.eq(direction.name))
            .and(PAIR_T.DIRECTION.ne(direction.name))

    /** Поле встречной — только у строки-пары, иначе null. */
    private fun <T> pairField(field: Field<T>): Field<T> =
        DSL.`when`(pairSide(Direction.DEBIT), field).otherwise(DSL.castNull(field.dataType))

    /**
     * Перемещение без пары, хотя банк той стороны загружен за это время. Вне загруженного
     * периода пары и не может быть — это не сигнал (Т-Банк выгружен за год, Яндекс — за три).
     * Банк той стороны — названный банком или банк своей карты; его период — LEFT JOIN
     * [loadedPeriods] в [selectSingles] (банк не загружен — границ нет, условие не выполняется).
     */
    private fun pairMissing(): Field<Boolean> {
        val loaded = TRANSACTION.DATE_TIME.between(LOADED_FROM, LOADED_TO)
        return DSL.field(TRANSACTION.KIND.eq(Kind.TRANSFER.name).and(TRANSACTION.PAIR_ID.isNull).and(loaded))
    }

    /**
     * Условие на поле — у строки-пары срабатывает и по полю встречной: под фильтр подходит любая
     * из сторон. У остальных строк поля встречной — null, `in`/`eq` по ним не срабатывают;
     * «пусто у встречной» — только у строки-пары.
     */
    private fun <T> eitherSide(own: Field<T>, pair: Field<T>, test: (Field<T>) -> Condition): Condition =
        test(own).or(test(pair))

    private fun <T> eitherSideNull(own: Field<T>, pair: Field<T>): Condition =
        own.isNull.or(F_PAIR_MERGED.isTrue.and(pair.isNull))

    private fun filtersPredicate(f: TransactionFilters?): Condition {
        if (f == null) return DSL.noCondition()
        var c = DSL.noCondition()
        if (!f.searchText.isNullOrBlank()) {
            val q = f.searchText.trim()
            val text = { field: Field<String> -> field.containsIgnoreCase(q) }
            c = c.and(
                eitherSide(F_MERCHANT, F_PAIR_MERCHANT, text)
                    .or(eitherSide(F_DESCRIPTION, F_PAIR_DESCRIPTION, text))
                    .or(eitherSide(F_NOTE, F_PAIR_NOTE, text))
            )
        }
        if (!f.bankIds.isNullOrEmpty()) c = c.and(eitherSide(F_BANK_ID, F_PAIR_BANK_ID) { it.`in`(f.bankIds) })
        if (!f.kinds.isNullOrEmpty()) c = c.and(F_KIND.`in`(f.kinds.map { it.name }))
        if (f.dateFrom != null) c = c.and(F_DATE_TIME.ge(f.dateFrom.atStartOfDay()))
        if (f.dateTo != null) c = c.and(F_DATE_TIME.lt(f.dateTo.plusDays(1).atStartOfDay()))
        if (f.amountMin != null) c = c.and(F_AMOUNT_RUB.ge(f.amountMin))
        if (f.amountMax != null) c = c.and(F_AMOUNT_RUB.le(f.amountMax))
        if (f.noCategory == true) c = c.and(eitherSideNull(F_CATEGORY, F_PAIR_CATEGORY))
        else if (!f.categories.isNullOrEmpty()) c = c.and(eitherSide(F_CATEGORY, F_PAIR_CATEGORY) { it.`in`(f.categories) })
        if (!f.merchant.isNullOrBlank()) c = c.and(eitherSide(F_MERCHANT_KEY, F_PAIR_MERCHANT_KEY) { it.eq(f.merchant) })
        if (f.planId != null) c = c.and(eitherSide(F_PLAN_ID, F_PAIR_PLAN_ID) { it.eq(f.planId) })
        else if (f.noPlan == true) c = c.and(eitherSideNull(F_PLAN_ID, F_PAIR_PLAN_ID))
        return c
    }

    /** «После курсора» для порядка (sort_key ASC|DESC, id DESC). */
    private fun cursorPredicate(request: TransactionSearchRequest): Condition {
        val cursor = request.cursor ?: return DSL.noCondition()
        val asc = request.sortOrder == FeedSortOrder.ASC
        val (after, same) = if (request.sortField == FeedSortField.AMOUNT) {
            val last = cursor.amount ?: return DSL.noCondition()
            (if (asc) F_AMOUNT_RUB.gt(last) else F_AMOUNT_RUB.lt(last)) to F_AMOUNT_RUB.eq(last)
        } else {
            val last = cursor.dateTime ?: return DSL.noCondition()
            (if (asc) F_DATE_TIME.gt(last) else F_DATE_TIME.lt(last)) to F_DATE_TIME.eq(last)
        }
        return after.or(same.and(F_ID.lt(cursor.id)))
    }

    private fun Record.toDto(): TransactionDto {
        val category = get(F_CATEGORY)
        return TransactionDto(
            id = get(F_ID)!!,
            bankId = get(F_BANK_ID),
            accountName = get(F_ACCOUNT_NAME),
            dateTime = get(F_DATE_TIME)!!,
            direction = get(F_DIRECTION)!!,
            amount = get(F_AMOUNT)!!,
            currency = get(F_CURRENCY)!!,
            amountRub = get(F_AMOUNT_RUB)!!,
            merchant = get(F_MERCHANT),
            merchantKey = get(F_MERCHANT_KEY),
            description = get(F_DESCRIPTION),
            mcc = get(F_MCC),
            bankCategory = get(F_BANK_CATEGORY),
            kind = get(F_KIND)!!,
            category = category,
            categoryGroup = Taxonomy.find(category)?.group,
            classSource = get(F_CLASS_SOURCE)!!,
            groupId = get(F_GROUP_ID),
            note = get(F_NOTE),
            isAggregate = get(F_IS_AGGREGATE) == true,
            memberCount = get(F_MEMBER_COUNT),
            pairId = get(F_PAIR_ID),
            pairMissing = get(F_PAIR_MISSING) == true,
            card = get(F_CARD),
            counterpartyCard = get(F_COUNTERPARTY_CARD),
            counterpartyCardBank = get(F_COUNTERPARTY_CARD_BANK),
            planId = get(F_PLAN_ID),
            planName = get(F_PLAN_NAME),
            pairMerged = get(F_PAIR_MERGED) == true,
            pairBankId = get(F_PAIR_BANK_ID),
            pairAccountName = get(F_PAIR_ACCOUNT_NAME)
        )
    }

    private companion object {
        const val MAX_LIMIT = 500
        const val FEED = "feed"
        const val GROUP_SOURCE = "GROUP"
        const val LOADED = "loaded"

        val LOADED_BANK_ID = DSL.field(DSL.name(LOADED, "bank_id"), String::class.java)
        val LOADED_FROM = DSL.field(DSL.name(LOADED, "loaded_from"), LocalDateTime::class.java)
        val LOADED_TO = DSL.field(DSL.name(LOADED, "loaded_to"), LocalDateTime::class.java)

        /** Встречная сторона перемещения и её счёт. */
        val PAIR_T = TRANSACTION.`as`("pair_t")
        val PAIR_ACCOUNT = ACCOUNT.`as`("pair_account")

        fun <T> f(name: String, type: Class<T>): Field<T> = DSL.field(DSL.name(name), type)

        // Без квалификатора таблицы: одни и те же поля читают и производную ленту, и прямой
        // select участников (findMembers) — колонки там названы так же через alias.
        val F_ID = f("id", Long::class.javaObjectType)
        val F_BANK_ID = f("bank_id", String::class.java)
        val F_ACCOUNT_NAME = f("account_name", String::class.java)
        val F_DATE_TIME = f("date_time", LocalDateTime::class.java)
        val F_DIRECTION = f("direction", String::class.java)
        val F_AMOUNT = f("amount", BigDecimal::class.java)
        val F_CURRENCY = f("currency", String::class.java)
        val F_AMOUNT_RUB = f("amount_rub", BigDecimal::class.java)
        val F_MERCHANT = f("merchant", String::class.java)
        val F_MERCHANT_KEY = f("merchant_key", String::class.java)
        val F_DESCRIPTION = f("description", String::class.java)
        val F_MCC = f("mcc", String::class.java)
        val F_BANK_CATEGORY = f("bank_category", String::class.java)
        val F_KIND = f("kind", String::class.java)
        val F_CATEGORY = f("category", String::class.java)
        val F_CLASS_SOURCE = f("class_source", String::class.java)
        val F_GROUP_ID = f("group_id", Long::class.javaObjectType)
        val F_NOTE = f("note", String::class.java)
        val F_IS_AGGREGATE = f("is_aggregate", Boolean::class.javaObjectType)
        val F_MEMBER_COUNT = f("member_count", Int::class.javaObjectType)
        val F_PAIR_ID = f("pair_id", Long::class.javaObjectType)
        val F_PAIR_MISSING = f("pair_missing", Boolean::class.javaObjectType)
        val F_CARD = f("card", String::class.java)
        val F_COUNTERPARTY_CARD = f("counterparty_card", String::class.java)
        val F_COUNTERPARTY_CARD_BANK = f("counterparty_card_bank", String::class.java)
        val F_PLAN_ID = f("plan_id", Long::class.javaObjectType)
        val F_PLAN_NAME = f("plan_name", String::class.java)
        val F_PAIR_MERGED = f("pair_merged", Boolean::class.javaObjectType)
        val F_PAIR_BANK_ID = f("pair_bank_id", String::class.java)
        val F_PAIR_ACCOUNT_NAME = f("pair_account_name", String::class.java)
        val F_PAIR_MERCHANT = f("pair_merchant", String::class.java)
        val F_PAIR_MERCHANT_KEY = f("pair_merchant_key", String::class.java)
        val F_PAIR_DESCRIPTION = f("pair_description", String::class.java)
        val F_PAIR_NOTE = f("pair_note", String::class.java)
        val F_PAIR_CATEGORY = f("pair_category", String::class.java)
        val F_PAIR_PLAN_ID = f("pair_plan_id", Long::class.javaObjectType)

        val FEED_FIELDS = listOf(
            F_ID, F_BANK_ID, F_ACCOUNT_NAME, F_DATE_TIME, F_DIRECTION, F_AMOUNT, F_CURRENCY, F_AMOUNT_RUB,
            F_MERCHANT, F_MERCHANT_KEY, F_DESCRIPTION, F_MCC, F_BANK_CATEGORY, F_KIND, F_CATEGORY,
            F_CLASS_SOURCE, F_GROUP_ID, F_NOTE, F_IS_AGGREGATE, F_MEMBER_COUNT, F_PAIR_ID, F_PAIR_MISSING,
            F_CARD, F_COUNTERPARTY_CARD, F_COUNTERPARTY_CARD_BANK, F_PLAN_ID, F_PLAN_NAME,
            F_PAIR_MERGED, F_PAIR_BANK_ID, F_PAIR_ACCOUNT_NAME
        )
    }
}
