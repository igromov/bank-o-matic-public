package app.bankomatic.category.repository

import app.bankomatic.category.model.MerchantRule
import app.bankomatic.category.model.dto.MerchantRuleDto
import app.bankomatic.db.tables.references.MERCHANT_RULE
import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.shared.Kind
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import java.math.BigDecimal
import org.springframework.stereotype.Repository
import java.time.LocalDateTime

@Repository
class MerchantRuleRepository(private val dsl: DSLContext) {

    fun findAll(): List<MerchantRule> =
        dsl.selectFrom(MERCHANT_RULE)
            .orderBy(MERCHANT_RULE.CREATED_AT.desc())
            .fetch { it.toRule() }

    /** Правила со сводкой по операциям получателя (read-only JOIN), свежие сверху. */
    fun findAllWithStats(): List<MerchantRuleDto> {
        val count = DSL.count(TRANSACTION.ID)
        val amount = DSL.sum(TRANSACTION.AMOUNT_RUB)
        val last = DSL.max(TRANSACTION.DATE_TIME)
        val name = DSL.max(TRANSACTION.MERCHANT)
        return dsl.select(MERCHANT_RULE.MERCHANT_KEY, MERCHANT_RULE.KIND, MERCHANT_RULE.CATEGORY, MERCHANT_RULE.CREATED_AT, name, count, amount, last)
            .from(MERCHANT_RULE)
            .leftJoin(TRANSACTION).on(TRANSACTION.MERCHANT_KEY.eq(MERCHANT_RULE.MERCHANT_KEY))
            .groupBy(MERCHANT_RULE.MERCHANT_KEY, MERCHANT_RULE.KIND, MERCHANT_RULE.CATEGORY, MERCHANT_RULE.CREATED_AT)
            .orderBy(MERCHANT_RULE.CREATED_AT.desc())
            .fetch {
                MerchantRuleDto(
                    merchantKey = it.value1()!!,
                    name = it.value5() ?: it.value1()!!,
                    kind = it.value2()!!,
                    category = it.value3(),
                    createdAt = it.value4()!!,
                    count = it.value6(),
                    amount = it.value7() ?: BigDecimal.ZERO,
                    lastDate = it.value8()
                )
            }
    }

    fun upsert(merchantKey: String, kind: Kind, category: String?) {
        dsl.insertInto(MERCHANT_RULE)
            .set(MERCHANT_RULE.MERCHANT_KEY, merchantKey)
            .set(MERCHANT_RULE.KIND, kind.name)
            .set(MERCHANT_RULE.CATEGORY, category)
            .set(MERCHANT_RULE.CREATED_AT, LocalDateTime.now())
            .onConflict(MERCHANT_RULE.MERCHANT_KEY)
            .doUpdate()
            .set(MERCHANT_RULE.KIND, kind.name)
            .set(MERCHANT_RULE.CATEGORY, category)
            .execute()
    }

    fun delete(merchantKey: String): Int =
        dsl.deleteFrom(MERCHANT_RULE).where(MERCHANT_RULE.MERCHANT_KEY.eq(merchantKey)).execute()

    private fun Record.toRule() = MerchantRule(
        merchantKey = get(MERCHANT_RULE.MERCHANT_KEY)!!,
        kind = Kind.valueOf(get(MERCHANT_RULE.KIND)!!),
        category = get(MERCHANT_RULE.CATEGORY),
        createdAt = get(MERCHANT_RULE.CREATED_AT)!!
    )
}
