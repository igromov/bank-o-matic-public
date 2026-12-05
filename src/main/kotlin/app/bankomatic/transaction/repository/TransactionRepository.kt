package app.bankomatic.transaction.repository

import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.ClassSource
import app.bankomatic.category.model.Classification
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.Taxonomy
import app.bankomatic.db.tables.references.ACCOUNT
import app.bankomatic.db.tables.references.CARD
import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import app.bankomatic.transaction.model.BankFields
import app.bankomatic.transaction.model.ExistingTransaction
import app.bankomatic.transaction.model.dto.TransactionRawDto
import app.bankomatic.transaction.pair.TransferCandidate
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.DatePart
import org.jooq.JSON
import org.jooq.Record
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** Вход классификатора, сохранённый на строке: пересчитать вид/категорию можно без файла банка. */
data class ClassifierInput(
    val id: Long,
    val facts: ClassifierFacts,
    val merchantKey: String?,
    val kind: Kind,
    val category: String?,
    val classSource: ClassSource
)

/** Карта на той стороне перевода и своя карта, с которой она связана сейчас. */
data class CounterpartyCardLink(val id: Long, val counterpartyCard: String?, val cardId: Long?)

/** Участник будущего сплита. */
data class GroupCandidate(
    val id: Long,
    val groupId: Long?,
    val direction: Direction,
    val amountRub: BigDecimal,
    val merchant: String?,
    val merchantKey: String?,
    val category: String?
)

/** Привязанное к плану нетто за месяц (первый день месяца). */
data class PlanSpending(val planId: Long, val month: LocalDate, val net: BigDecimal, val count: Int)

data class MerchantSpending(val merchantKey: String, val month: LocalDate, val net: BigDecimal)

data class TopUpOperation(val dateTime: LocalDateTime, val amountRub: BigDecimal)

/** Операция по счёту в его валюте — для расчётов по вкладам. */
data class AccountOperation(
    val id: Long,
    val accountId: Long,
    val dateTime: LocalDateTime,
    val direction: Direction,
    val amount: BigDecimal,
    val kind: Kind,
    val category: String?,
    val pairId: Long?,
    val description: String?,
    /** Проценты по другому счёту (вкладу), выплаченные на этот. */
    val interestAccountId: Long? = null
)

@Repository
class TransactionRepository(
    private val dsl: DSLContext,
    private val objectMapper: ObjectMapper
) {

    /** Операции банка, у которых любой из двух id совпадает с любым из [keys]. */
    fun findExisting(bankId: String, keys: Collection<String>): List<ExistingTransaction> {
        if (keys.isEmpty()) return emptyList()
        return dsl.select(BANK_COLUMNS + TRANSACTION.ID + TRANSACTION.KIND + TRANSACTION.CATEGORY + TRANSACTION.CLASS_SOURCE)
            .from(TRANSACTION)
            .where(
                TRANSACTION.BANK_ID.eq(bankId)
                    .and(TRANSACTION.EXTERNAL_ID.`in`(keys).or(TRANSACTION.AUTH_ID.`in`(keys)))
            )
            .fetch {
                ExistingTransaction(
                    id = it.get(TRANSACTION.ID)!!,
                    bank = it.toBankFields(),
                    kind = Kind.valueOf(it.get(TRANSACTION.KIND)!!),
                    category = it.get(TRANSACTION.CATEGORY),
                    classSource = ClassSource.valueOf(it.get(TRANSACTION.CLASS_SOURCE)!!)
                )
            }
    }

    /** Снимки источника для повторного использования уже загруженных деталей. */
    fun findRawByExternalIds(bankId: String, ids: Collection<String>): Map<String, JsonNode> =
        ids.chunked(500).flatMap { chunk ->
            dsl.select(TRANSACTION.EXTERNAL_ID, TRANSACTION.RAW_DATA)
                .from(TRANSACTION)
                .where(TRANSACTION.BANK_ID.eq(bankId))
                .and(TRANSACTION.EXTERNAL_ID.`in`(chunk))
                .and(TRANSACTION.RAW_DATA.isNotNull)
                .fetch { it.value1()!! to objectMapper.readTree(it.value2()!!.data()) }
        }.toMap()

    fun insert(bankId: String, bank: BankFields, cls: Classification, raw: Any?, now: LocalDateTime): Long =
        dsl.insertInto(TRANSACTION)
            .setBankFields(bank)
            .set(TRANSACTION.BANK_ID, bankId)
            .set(TRANSACTION.KIND, cls.kind.name)
            .set(TRANSACTION.CATEGORY, cls.category)
            .set(TRANSACTION.CLASS_SOURCE, cls.source.name)
            .set(TRANSACTION.RAW_DATA, raw?.let { JSON.json(objectMapper.writeValueAsString(it)) })
            .set(TRANSACTION.IMPORTED_AT, now)
            .set(TRANSACTION.UPDATED_AT, now)
            .returningResult(TRANSACTION.ID)
            .fetchOne()!!
            .value1()!!

    /** Обновляет банковские поля; [cls] = null — вид и категорию не трогать (правка вручную). */
    fun updateBankFields(id: Long, bank: BankFields, cls: Classification?, raw: Any?, now: LocalDateTime) {
        var step = dsl.update(TRANSACTION)
            .setBankFields(bank)
            .set(TRANSACTION.RAW_DATA, raw?.let { JSON.json(objectMapper.writeValueAsString(it)) })
            .set(TRANSACTION.UPDATED_AT, now)
        if (cls != null) {
            step = step
                .set(TRANSACTION.KIND, cls.kind.name)
                .set(TRANSACTION.CATEGORY, cls.category)
                .set(TRANSACTION.CLASS_SOURCE, cls.source.name)
        }
        step.where(TRANSACTION.ID.eq(id)).execute()
    }

    fun updateClassification(ids: Collection<Long>, kind: Kind, category: String?, source: ClassSource): Int {
        if (ids.isEmpty()) return 0
        return dsl.update(TRANSACTION)
            .set(TRANSACTION.KIND, kind.name)
            .set(TRANSACTION.CATEGORY, category)
            .set(TRANSACTION.CLASS_SOURCE, source.name)
            .set(TRANSACTION.UPDATED_AT, LocalDateTime.now())
            .where(TRANSACTION.ID.`in`(ids))
            .execute()
    }

    /**
     * Все операции получателя, кроме правленных вручную и операций совместного счёта: те — не мои
     * траты при любом получателе.
     */
    fun updateClassificationByMerchant(merchantKey: String, kind: Kind, category: String?, source: ClassSource): Int =
        dsl.update(TRANSACTION)
            .set(TRANSACTION.KIND, kind.name)
            .set(TRANSACTION.CATEGORY, category)
            .set(TRANSACTION.CLASS_SOURCE, source.name)
            .set(TRANSACTION.UPDATED_AT, LocalDateTime.now())
            .where(TRANSACTION.MERCHANT_KEY.eq(merchantKey))
            .and(TRANSACTION.CLASS_SOURCE.ne(ClassSource.MANUAL.name))
            .and(TRANSACTION.ACCOUNT_ID.notIn(DSL.select(ACCOUNT.ID).from(ACCOUNT).where(ACCOUNT.TYPE.eq(AccountType.JOINT.name))))
            .execute()

    fun findClassifierInput(id: Long): ClassifierInput? =
        classifierSelect(TRANSACTION.ID.eq(id)).fetchOne { it.toClassifierInput() }

    fun findClassifierInputs(ids: Collection<Long>): List<ClassifierInput> {
        if (ids.isEmpty()) return emptyList()
        return classifierSelect(TRANSACTION.ID.`in`(ids)).fetch { it.toClassifierInput() }
    }

    fun findClassifierInputsByMerchant(merchantKey: String, source: ClassSource): List<ClassifierInput> =
        classifierSelect(TRANSACTION.MERCHANT_KEY.eq(merchantKey).and(TRANSACTION.CLASS_SOURCE.eq(source.name)))
            .fetch { it.toClassifierInput() }

    /**
     * Тип счёта операции и своего счёта на той стороне (read-only JOIN): от них зависит совместный
     * счёт. Счёт той стороны банк называет своим внешним id — ищем его среди счетов того же банка.
     */
    private fun classifierSelect(condition: Condition) =
        dsl.select(CLASSIFIER_COLUMNS + ACCOUNT.TYPE + COUNTERPARTY_ACCOUNT.TYPE)
            .from(TRANSACTION)
            .join(ACCOUNT).on(ACCOUNT.ID.eq(TRANSACTION.ACCOUNT_ID))
            .leftJoin(COUNTERPARTY_ACCOUNT).on(
                COUNTERPARTY_ACCOUNT.BANK_ID.eq(TRANSACTION.BANK_ID)
                    .and(COUNTERPARTY_ACCOUNT.EXTERNAL_ID.eq(TRANSACTION.COUNTERPARTY_ACCOUNT))
            )
            .where(condition)

    /** Операции с картой на той стороне — и те, у которых связь с картой уже есть. */
    fun findCounterpartyCardLinks(): List<CounterpartyCardLink> =
        dsl.select(TRANSACTION.ID, TRANSACTION.COUNTERPARTY_CARD, TRANSACTION.COUNTERPARTY_CARD_ID)
            .from(TRANSACTION)
            .where(TRANSACTION.COUNTERPARTY_CARD.isNotNull.or(TRANSACTION.COUNTERPARTY_CARD_ID.isNotNull))
            .fetch { CounterpartyCardLink(it.value1()!!, it.value2(), it.value3()) }

    /** Своя карта на той стороне по id операции: значение null — снять связь. */
    fun updateCounterpartyCards(changes: Map<Long, Long?>) {
        if (changes.isEmpty()) return
        dsl.batch(
            changes.map { (id, cardId) ->
                dsl.update(TRANSACTION).set(TRANSACTION.COUNTERPARTY_CARD_ID, cardId).where(TRANSACTION.ID.eq(id))
            }
        ).execute()
    }

    /** Последняя операция каждой своей карты (по маске). */
    fun lastOperationByCard(): Map<String, LocalDate> =
        dsl.select(TRANSACTION.CARD, DSL.max(TRANSACTION.DATE_TIME))
            .from(TRANSACTION)
            .where(TRANSACTION.CARD.isNotNull)
            .groupBy(TRANSACTION.CARD)
            .fetchMap({ it.value1()!! }, { it.value2()!!.toLocalDate() })

    fun findGroupCandidates(ids: Collection<Long>): List<GroupCandidate> =
        dsl.select(
            TRANSACTION.ID, TRANSACTION.GROUP_ID, TRANSACTION.DIRECTION, TRANSACTION.AMOUNT_RUB,
            TRANSACTION.MERCHANT, TRANSACTION.MERCHANT_KEY, TRANSACTION.CATEGORY
        )
            .from(TRANSACTION)
            .where(TRANSACTION.ID.`in`(ids))
            .fetch {
                GroupCandidate(
                    id = it.get(TRANSACTION.ID)!!,
                    groupId = it.get(TRANSACTION.GROUP_ID),
                    direction = Direction.valueOf(it.get(TRANSACTION.DIRECTION)!!),
                    amountRub = it.get(TRANSACTION.AMOUNT_RUB)!!,
                    merchant = it.get(TRANSACTION.MERCHANT),
                    merchantKey = it.get(TRANSACTION.MERCHANT_KEY),
                    category = it.get(TRANSACTION.CATEGORY)
                )
            }

    fun assignGroup(ids: Collection<Long>, groupId: Long): Int =
        dsl.update(TRANSACTION)
            .set(TRANSACTION.GROUP_ID, groupId)
            .where(TRANSACTION.ID.`in`(ids))
            .execute()

    fun updateNote(id: Long, note: String?): Int =
        dsl.update(TRANSACTION)
            .set(TRANSACTION.NOTE, note)
            .where(TRANSACTION.ID.eq(id))
            .execute()

    fun findRaw(id: Long): TransactionRawDto? =
        dsl.select(TRANSACTION.ID, TRANSACTION.BANK_ID, TRANSACTION.EXTERNAL_ID, TRANSACTION.RAW_DATA)
            .from(TRANSACTION)
            .where(TRANSACTION.ID.eq(id))
            .fetchOne {
                TransactionRawDto(
                    id = it.value1()!!,
                    bankId = it.value2()!!,
                    externalId = it.value3()!!,
                    raw = it.value4()?.let { json -> objectMapper.readTree(json.data()) }
                )
            }

    /**
     * Перемещения и переводы на совместный счёт (это трата, но у неё есть встречная сторона на самом
     * счёте). Банк той стороны — названный банком, иначе банк своей карты на той стороне.
     */
    fun findTransferCandidates(): List<TransferCandidate> =
        dsl.select(
            TRANSACTION.ID, TRANSACTION.ACCOUNT_ID, TRANSACTION.BANK_ID, TRANSACTION.DIRECTION,
            TRANSACTION.AMOUNT_RUB, TRANSACTION.DATE_TIME, counterpartyBank()
        )
            .from(TRANSACTION)
            .leftJoin(CARD).on(CARD.ID.eq(TRANSACTION.COUNTERPARTY_CARD_ID))
            .where(TRANSACTION.KIND.eq(Kind.TRANSFER.name).or(TRANSACTION.CATEGORY.eq(Taxonomy.SHARED_ACCOUNT)))
            .fetch {
                TransferCandidate(
                    id = it.get(TRANSACTION.ID)!!,
                    accountId = it.get(TRANSACTION.ACCOUNT_ID)!!,
                    bankId = it.get(TRANSACTION.BANK_ID)!!,
                    direction = Direction.valueOf(it.get(TRANSACTION.DIRECTION)!!),
                    amountRub = it.get(TRANSACTION.AMOUNT_RUB)!!,
                    dateTime = it.get(TRANSACTION.DATE_TIME)!!,
                    counterpartyBank = it.value7()
                )
            }

    /** Текущие пары: id → id встречной. */
    fun findPairs(): Map<Long, Long> =
        dsl.select(TRANSACTION.ID, TRANSACTION.PAIR_ID)
            .from(TRANSACTION)
            .where(TRANSACTION.PAIR_ID.isNotNull)
            .fetchMap({ it.value1()!! }, { it.value2()!! })

    /** Пары по id: значение null — снять пару. */
    fun updatePairs(changes: Map<Long, Long?>) {
        if (changes.isEmpty()) return
        dsl.batch(
            changes.map { (id, pairId) ->
                dsl.update(TRANSACTION).set(TRANSACTION.PAIR_ID, pairId).where(TRANSACTION.ID.eq(id))
            }
        ).execute()
    }

    fun findAccountOperations(accountIds: Collection<Long>): List<AccountOperation> {
        if (accountIds.isEmpty()) return emptyList()
        return fetchAccountOperations(TRANSACTION.ACCOUNT_ID.`in`(accountIds))
    }

    /** Проценты по счетам [accountIds], выплаченные на другие счета. */
    fun findInterestPaidElsewhere(accountIds: Collection<Long>): List<AccountOperation> {
        if (accountIds.isEmpty()) return emptyList()
        return fetchAccountOperations(TRANSACTION.INTEREST_ACCOUNT_ID.`in`(accountIds))
    }

    /** Перемещения категории [category] на счетах [accountIds] без встречной стороны. */
    fun findUnpaired(accountIds: Collection<Long>, category: String): List<AccountOperation> {
        if (accountIds.isEmpty()) return emptyList()
        return fetchAccountOperations(
            TRANSACTION.ACCOUNT_ID.`in`(accountIds)
                .and(TRANSACTION.CATEGORY.eq(category))
                .and(TRANSACTION.PAIR_ID.isNull)
        )
    }

    /** Сумма операций категории по годам, в рублях со знаком. */
    fun sumByYear(category: String): Map<Int, BigDecimal> {
        val year = DSL.extract(TRANSACTION.DATE_TIME, DatePart.YEAR)
        val signed = DSL.`when`(TRANSACTION.DIRECTION.eq(Direction.CREDIT.name), TRANSACTION.AMOUNT_RUB)
            .otherwise(TRANSACTION.AMOUNT_RUB.neg())
        return dsl.select(year, DSL.sum(signed))
            .from(TRANSACTION)
            .where(TRANSACTION.CATEGORY.eq(category))
            .groupBy(year)
            .fetchMap({ it.value1()!! }, { it.value2() ?: BigDecimal.ZERO })
    }

    private fun fetchAccountOperations(condition: Condition): List<AccountOperation> =
        dsl.select(
            TRANSACTION.ID, TRANSACTION.ACCOUNT_ID, TRANSACTION.DATE_TIME, TRANSACTION.DIRECTION,
            TRANSACTION.AMOUNT, TRANSACTION.KIND, TRANSACTION.CATEGORY, TRANSACTION.PAIR_ID, TRANSACTION.DESCRIPTION,
            TRANSACTION.INTEREST_ACCOUNT_ID
        )
            .from(TRANSACTION)
            .where(condition)
            .orderBy(TRANSACTION.DATE_TIME, TRANSACTION.ID)
            .fetch {
                AccountOperation(
                    id = it.get(TRANSACTION.ID)!!,
                    accountId = it.get(TRANSACTION.ACCOUNT_ID)!!,
                    dateTime = it.get(TRANSACTION.DATE_TIME)!!,
                    direction = Direction.valueOf(it.get(TRANSACTION.DIRECTION)!!),
                    amount = it.get(TRANSACTION.AMOUNT)!!,
                    kind = Kind.valueOf(it.get(TRANSACTION.KIND)!!),
                    category = it.get(TRANSACTION.CATEGORY),
                    pairId = it.get(TRANSACTION.PAIR_ID),
                    description = it.get(TRANSACTION.DESCRIPTION),
                    interestAccountId = it.get(TRANSACTION.INTEREST_ACCOUNT_ID)
                )
            }

    /** Сохранённые операции банка с маркером [hint], исходный JSON банка — адаптеру для «кто я». */
    fun findRawByHint(bankId: String, hint: BankHint): List<JsonNode> =
        dsl.select(TRANSACTION.RAW_DATA)
            .from(TRANSACTION)
            .where(TRANSACTION.BANK_ID.eq(bankId).and(TRANSACTION.BANK_HINT.eq(hint.name)))
            .and(TRANSACTION.RAW_DATA.isNotNull)
            .fetch { objectMapper.readTree(it.value1()!!.data()) }

    /** История банка для сопоставления PDF с API; метаданные и аннотации здесь не меняются. */
    fun findBankOperations(bankId: String): List<ParsedOperation> =
        dsl.select(BANK_COLUMNS + TRANSACTION.RAW_DATA + ACCOUNT.EXTERNAL_ID)
            .from(TRANSACTION).join(ACCOUNT).on(ACCOUNT.ID.eq(TRANSACTION.ACCOUNT_ID))
            .where(TRANSACTION.BANK_ID.eq(bankId))
            .orderBy(TRANSACTION.ID)
            .fetch {
                val bank = it.toBankFields()
                ParsedOperation(
                    externalId = bank.externalId, authId = bank.authId,
                    accountExternalId = it.get(ACCOUNT.EXTERNAL_ID)!!,
                    dateTime = bank.dateTime, direction = bank.direction, amount = bank.amount,
                    currency = bank.currency, amountRub = bank.amountRub, merchant = bank.merchant,
                    description = bank.description, mcc = bank.mcc, bankCategory = bank.bankCategory,
                    bankHint = bank.bankHint, counterpartyBank = bank.counterpartyBank,
                    raw = it.get(TRANSACTION.RAW_DATA)?.let { raw -> objectMapper.readTree(raw.data()) }
                        ?: objectMapper.createObjectNode(),
                    card = bank.card, counterpartyCard = bank.counterpartyCard,
                    counterpartyAccount = bank.counterpartyAccount
                )
            }

    /** Дата последней операции каждого счёта (у счёта без операций — нет записи). */
    fun lastOperationDates(accountIds: Collection<Long>): Map<Long, LocalDate> {
        if (accountIds.isEmpty()) return emptyMap()
        return dsl.select(TRANSACTION.ACCOUNT_ID, DSL.max(TRANSACTION.DATE_TIME))
            .from(TRANSACTION)
            .where(TRANSACTION.ACCOUNT_ID.`in`(accountIds))
            .groupBy(TRANSACTION.ACCOUNT_ID)
            .fetchMap({ it.value1()!! }, { it.value2()!!.toLocalDate() })
    }

    /** Сумма операций каждого счёта в его валюте (зачисления − списания). */
    fun balancesByAccount(): Map<Long, BigDecimal> {
        val signed = DSL.`when`(TRANSACTION.DIRECTION.eq(Direction.CREDIT.name), TRANSACTION.AMOUNT)
            .otherwise(TRANSACTION.AMOUNT.neg())
        return dsl.select(TRANSACTION.ACCOUNT_ID, DSL.sum(signed))
            .from(TRANSACTION)
            .groupBy(TRANSACTION.ACCOUNT_ID)
            .fetchMap({ it.value1()!! }, { it.value2() ?: BigDecimal.ZERO })
    }

    /** Дата последней операции каждого банка. */
    fun lastOperationDatesByBank(): Map<String, LocalDate> =
        dsl.select(TRANSACTION.BANK_ID, DSL.max(TRANSACTION.DATE_TIME))
            .from(TRANSACTION)
            .groupBy(TRANSACTION.BANK_ID)
            .fetchMap({ it.value1()!! }, { it.value2()!!.toLocalDate() })

    /** Движение по счёту в его валюте (зачисления − списания) за (from, to]. */
    fun accountMovement(accountId: Long, from: LocalDateTime, to: LocalDateTime): BigDecimal {
        val signed = DSL.`when`(TRANSACTION.DIRECTION.eq(Direction.CREDIT.name), TRANSACTION.AMOUNT)
            .otherwise(TRANSACTION.AMOUNT.neg())
        return dsl.select(DSL.sum(signed))
            .from(TRANSACTION)
            .where(TRANSACTION.ACCOUNT_ID.eq(accountId))
            .and(TRANSACTION.DATE_TIME.gt(from))
            .and(TRANSACTION.DATE_TIME.le(to))
            .fetchOne()?.value1() ?: BigDecimal.ZERO
    }

    fun deleteByIds(ids: Collection<Long>): Int {
        if (ids.isEmpty()) return 0
        return dsl.deleteFrom(TRANSACTION).where(TRANSACTION.ID.`in`(ids)).execute()
    }

    // ─── Планы («Впереди») ─────────────────────────────────────

    /** Привязать операции к плану ([planId] = null — снять тег). */
    fun assignPlan(ids: Collection<Long>, planId: Long?): Int {
        if (ids.isEmpty()) return 0
        return dsl.update(TRANSACTION)
            .set(TRANSACTION.PLAN_ID, planId)
            .where(TRANSACTION.ID.`in`(ids))
            .execute()
    }

    /** Снять тег плана со всех операций, кроме [keepIds]. */
    fun clearPlanExcept(planId: Long, keepIds: Collection<Long>): Int =
        dsl.update(TRANSACTION)
            .set(TRANSACTION.PLAN_ID, null as Long?)
            .where(TRANSACTION.PLAN_ID.eq(planId))
            .let { if (keepIds.isEmpty()) it else it.and(TRANSACTION.ID.notIn(keepIds)) }
            .execute()

    fun existingIds(ids: Collection<Long>): Set<Long> {
        if (ids.isEmpty()) return emptySet()
        return dsl.select(TRANSACTION.ID).from(TRANSACTION).where(TRANSACTION.ID.`in`(ids)).fetchSet(TRANSACTION.ID).filterNotNull().toSet()
    }

    /** Нетто (траты − возвраты) и число привязанных к плану операций по месяцам. */
    fun planSpending(): List<PlanSpending> {
        val month = DSL.trunc(TRANSACTION.DATE_TIME, DatePart.MONTH)
        val net = DSL.sum(
            DSL.`when`(TRANSACTION.DIRECTION.eq(Direction.CREDIT.name), TRANSACTION.AMOUNT_RUB.neg())
                .otherwise(TRANSACTION.AMOUNT_RUB)
        )
        return dsl.select(TRANSACTION.PLAN_ID, month, net, DSL.count())
            .from(TRANSACTION)
            .where(TRANSACTION.PLAN_ID.isNotNull)
            .groupBy(TRANSACTION.PLAN_ID, month)
            .fetch {
                PlanSpending(
                    planId = it.value1()!!,
                    month = it.value2()!!.toLocalDate().withDayOfMonth(1),
                    net = it.value3() ?: BigDecimal.ZERO,
                    count = it.value4()
                )
            }
    }

    /** Траты по получателю за месяцы окна [from, to) — подсказка «в этом месяце уже прошло». */
    fun merchantSpending(keys: Collection<String>, from: LocalDate, to: LocalDate): List<MerchantSpending> {
        if (keys.isEmpty()) return emptyList()
        val month = DSL.trunc(TRANSACTION.DATE_TIME, DatePart.MONTH)
        val net = DSL.sum(
            DSL.`when`(TRANSACTION.DIRECTION.eq(Direction.CREDIT.name), TRANSACTION.AMOUNT_RUB.neg())
                .otherwise(TRANSACTION.AMOUNT_RUB)
        )
        return dsl.select(TRANSACTION.MERCHANT_KEY, month, net)
            .from(TRANSACTION)
            .where(TRANSACTION.MERCHANT_KEY.`in`(keys))
            .and(TRANSACTION.KIND.eq(Kind.EXPENSE.name))
            .and(TRANSACTION.DATE_TIME.ge(from.atStartOfDay()))
            .and(TRANSACTION.DATE_TIME.lt(to.atStartOfDay()))
            .groupBy(TRANSACTION.MERCHANT_KEY, month)
            .fetch {
                MerchantSpending(
                    merchantKey = it.value1()!!,
                    month = it.value2()!!.toLocalDate().withDayOfMonth(1),
                    net = it.value3() ?: BigDecimal.ZERO
                )
            }
    }

    /** Пополнения предоплаченного сервиса: траты у получателя, по порядку, не раньше [after]. */
    fun topUps(merchantKey: String, after: LocalDateTime?): List<TopUpOperation> =
        dsl.select(TRANSACTION.DATE_TIME, TRANSACTION.AMOUNT_RUB)
            .from(TRANSACTION)
            .where(TRANSACTION.MERCHANT_KEY.eq(merchantKey))
            .and(TRANSACTION.KIND.eq(Kind.EXPENSE.name))
            .and(TRANSACTION.DIRECTION.eq(Direction.DEBIT.name))
            .let { if (after == null) it else it.and(TRANSACTION.DATE_TIME.gt(after)) }
            .orderBy(TRANSACTION.DATE_TIME.asc())
            .fetch { TopUpOperation(it.value1()!!, it.value2()!!) }

    private fun <R : Record> org.jooq.InsertSetStep<R>.setBankFields(bank: BankFields) =
        set(TRANSACTION.ACCOUNT_ID, bank.accountId)
            .set(TRANSACTION.EXTERNAL_ID, bank.externalId)
            .set(TRANSACTION.AUTH_ID, bank.authId)
            .set(TRANSACTION.DATE_TIME, bank.dateTime)
            .set(TRANSACTION.DIRECTION, bank.direction.name)
            .set(TRANSACTION.AMOUNT, bank.amount)
            .set(TRANSACTION.CURRENCY, bank.currency)
            .set(TRANSACTION.AMOUNT_RUB, bank.amountRub)
            .set(TRANSACTION.MERCHANT, bank.merchant)
            .set(TRANSACTION.MERCHANT_KEY, bank.merchantKey)
            .set(TRANSACTION.DESCRIPTION, bank.description)
            .set(TRANSACTION.MCC, bank.mcc)
            .set(TRANSACTION.BANK_CATEGORY, bank.bankCategory)
            .set(TRANSACTION.BANK_HINT, bank.bankHint?.name)
            .set(TRANSACTION.COUNTERPARTY_BANK, bank.counterpartyBank)
            .set(TRANSACTION.INTEREST_ACCOUNT_ID, bank.interestAccountId)
            .set(TRANSACTION.CARD, bank.card)
            .set(TRANSACTION.COUNTERPARTY_CARD, bank.counterpartyCard)
            .set(TRANSACTION.COUNTERPARTY_ACCOUNT, bank.counterpartyAccount)

    private fun <R : Record> org.jooq.UpdateSetFirstStep<R>.setBankFields(bank: BankFields) =
        set(TRANSACTION.ACCOUNT_ID, bank.accountId)
            .set(TRANSACTION.EXTERNAL_ID, bank.externalId)
            .set(TRANSACTION.AUTH_ID, bank.authId)
            .set(TRANSACTION.DATE_TIME, bank.dateTime)
            .set(TRANSACTION.DIRECTION, bank.direction.name)
            .set(TRANSACTION.AMOUNT, bank.amount)
            .set(TRANSACTION.CURRENCY, bank.currency)
            .set(TRANSACTION.AMOUNT_RUB, bank.amountRub)
            .set(TRANSACTION.MERCHANT, bank.merchant)
            .set(TRANSACTION.MERCHANT_KEY, bank.merchantKey)
            .set(TRANSACTION.DESCRIPTION, bank.description)
            .set(TRANSACTION.MCC, bank.mcc)
            .set(TRANSACTION.BANK_CATEGORY, bank.bankCategory)
            .set(TRANSACTION.BANK_HINT, bank.bankHint?.name)
            .set(TRANSACTION.COUNTERPARTY_BANK, bank.counterpartyBank)
            .set(TRANSACTION.INTEREST_ACCOUNT_ID, bank.interestAccountId)
            .set(TRANSACTION.CARD, bank.card)
            .set(TRANSACTION.COUNTERPARTY_CARD, bank.counterpartyCard)
            .set(TRANSACTION.COUNTERPARTY_ACCOUNT, bank.counterpartyAccount)

    private fun Record.toBankFields() = BankFields(
        accountId = get(TRANSACTION.ACCOUNT_ID)!!,
        externalId = get(TRANSACTION.EXTERNAL_ID)!!,
        authId = get(TRANSACTION.AUTH_ID),
        dateTime = get(TRANSACTION.DATE_TIME)!!,
        direction = Direction.valueOf(get(TRANSACTION.DIRECTION)!!),
        amount = get(TRANSACTION.AMOUNT)!!,
        currency = get(TRANSACTION.CURRENCY)!!,
        amountRub = get(TRANSACTION.AMOUNT_RUB)!!,
        merchant = get(TRANSACTION.MERCHANT),
        merchantKey = get(TRANSACTION.MERCHANT_KEY),
        description = get(TRANSACTION.DESCRIPTION),
        mcc = get(TRANSACTION.MCC),
        bankCategory = get(TRANSACTION.BANK_CATEGORY),
        bankHint = get(TRANSACTION.BANK_HINT)?.let { BankHint.valueOf(it) },
        counterpartyBank = get(TRANSACTION.COUNTERPARTY_BANK),
        interestAccountId = get(TRANSACTION.INTEREST_ACCOUNT_ID),
        card = get(TRANSACTION.CARD),
        counterpartyCard = get(TRANSACTION.COUNTERPARTY_CARD),
        counterpartyAccount = get(TRANSACTION.COUNTERPARTY_ACCOUNT)
    )

    private fun Record.toClassifierInput() = ClassifierInput(
        id = get(TRANSACTION.ID)!!,
        facts = ClassifierFacts(
            direction = Direction.valueOf(get(TRANSACTION.DIRECTION)!!),
            bankCategory = get(TRANSACTION.BANK_CATEGORY),
            bankHint = get(TRANSACTION.BANK_HINT)?.let { BankHint.valueOf(it) },
            accountType = AccountType.valueOf(get(ACCOUNT.TYPE)!!),
            counterpartyAccountType = get(COUNTERPARTY_ACCOUNT.TYPE)?.let { AccountType.valueOf(it) },
            ownCard = get(TRANSACTION.COUNTERPARTY_CARD_ID) != null
        ),
        merchantKey = get(TRANSACTION.MERCHANT_KEY),
        kind = Kind.valueOf(get(TRANSACTION.KIND)!!),
        category = get(TRANSACTION.CATEGORY),
        classSource = ClassSource.valueOf(get(TRANSACTION.CLASS_SOURCE)!!)
    )

    private companion object {
        val BANK_COLUMNS = listOf(
            TRANSACTION.ACCOUNT_ID, TRANSACTION.EXTERNAL_ID, TRANSACTION.AUTH_ID, TRANSACTION.DATE_TIME,
            TRANSACTION.DIRECTION, TRANSACTION.AMOUNT, TRANSACTION.CURRENCY, TRANSACTION.AMOUNT_RUB,
            TRANSACTION.MERCHANT, TRANSACTION.MERCHANT_KEY, TRANSACTION.DESCRIPTION, TRANSACTION.MCC,
            TRANSACTION.BANK_CATEGORY, TRANSACTION.BANK_HINT, TRANSACTION.COUNTERPARTY_BANK,
            TRANSACTION.INTEREST_ACCOUNT_ID, TRANSACTION.CARD, TRANSACTION.COUNTERPARTY_CARD,
            TRANSACTION.COUNTERPARTY_ACCOUNT
        )
        val CLASSIFIER_COLUMNS = listOf(
            TRANSACTION.ID, TRANSACTION.DIRECTION, TRANSACTION.BANK_CATEGORY, TRANSACTION.BANK_HINT,
            TRANSACTION.MERCHANT_KEY, TRANSACTION.KIND, TRANSACTION.CATEGORY, TRANSACTION.CLASS_SOURCE,
            TRANSACTION.COUNTERPARTY_CARD_ID
        )
        val COUNTERPARTY_ACCOUNT = ACCOUNT.`as`("counterparty_account")
    }
}

/**
 * Банк на той стороне: названный банком, иначе банк своей карты на той стороне (запросу нужен
 * LEFT JOIN [CARD] по counterparty_card_id).
 */
internal fun counterpartyBank() = DSL.coalesce(TRANSACTION.COUNTERPARTY_BANK, CARD.BANK_ID)
