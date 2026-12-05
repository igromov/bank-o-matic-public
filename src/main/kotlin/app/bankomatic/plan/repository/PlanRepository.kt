package app.bankomatic.plan.repository

import app.bankomatic.db.tables.references.PLAN
import app.bankomatic.plan.model.Plan
import app.bankomatic.plan.model.PlanKind
import org.jooq.DSLContext
import org.jooq.Record
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

@Repository
class PlanRepository(private val dsl: DSLContext) {

    fun findAll(): List<Plan> =
        dsl.selectFrom(PLAN).orderBy(PLAN.ID.asc()).fetch { it.toPlan() }

    fun findById(id: Long): Plan? =
        dsl.selectFrom(PLAN).where(PLAN.ID.eq(id)).fetchOne { it.toPlan() }

    fun insert(
        kind: PlanKind,
        name: String,
        month: LocalDate?,
        amount: BigDecimal,
        merchantKey: String?,
        coveredUntil: LocalDate?
    ): Plan {
        val now = LocalDateTime.now()
        return dsl.insertInto(PLAN)
            .set(PLAN.KIND, kind.name)
            .set(PLAN.NAME, name)
            .set(PLAN.PLANNED_MONTH, month)
            .set(PLAN.AMOUNT, amount)
            .set(PLAN.MERCHANT_KEY, merchantKey)
            .set(PLAN.COVERED_UNTIL, coveredUntil)
            .set(PLAN.COVERED_SET_AT, if (coveredUntil != null) now else null)
            .set(PLAN.CREATED_AT, now)
            .returning()
            .fetchOne()!!
            .toPlan()
    }

    /**
     * Правка полей плана. «Покрыто до» перезаписывается только если изменилось: дата отсчёта
     * пополнений ([PLAN.COVERED_SET_AT]) сдвигается вместе с ним.
     */
    fun update(
        id: Long,
        name: String,
        month: LocalDate?,
        amount: BigDecimal,
        merchantKey: String?,
        coveredUntil: LocalDate?,
        coveredChanged: Boolean
    ): Int {
        val step = dsl.update(PLAN)
            .set(PLAN.NAME, name)
            .set(PLAN.PLANNED_MONTH, month)
            .set(PLAN.AMOUNT, amount)
            .set(PLAN.MERCHANT_KEY, merchantKey)
        val withCovered = if (coveredChanged) {
            step.set(PLAN.COVERED_UNTIL, coveredUntil)
                .set(PLAN.COVERED_SET_AT, if (coveredUntil != null) LocalDateTime.now() else null)
        } else step
        return withCovered.where(PLAN.ID.eq(id)).execute()
    }

    fun setMonth(id: Long, month: LocalDate): Int =
        dsl.update(PLAN).set(PLAN.PLANNED_MONTH, month).where(PLAN.ID.eq(id)).execute()

    fun setClosed(id: Long, closedAt: LocalDateTime?): Int =
        dsl.update(PLAN).set(PLAN.CLOSED_AT, closedAt).where(PLAN.ID.eq(id)).execute()

    /** Операции освобождаются сами: FK transaction.plan_id — ON DELETE SET NULL. */
    fun delete(id: Long): Int = dsl.deleteFrom(PLAN).where(PLAN.ID.eq(id)).execute()

    private fun Record.toPlan() = Plan(
        id = get(PLAN.ID)!!,
        kind = PlanKind.valueOf(get(PLAN.KIND)!!),
        name = get(PLAN.NAME)!!,
        month = get(PLAN.PLANNED_MONTH),
        amount = get(PLAN.AMOUNT)!!,
        merchantKey = get(PLAN.MERCHANT_KEY),
        closedAt = get(PLAN.CLOSED_AT),
        coveredUntil = get(PLAN.COVERED_UNTIL),
        coveredSetAt = get(PLAN.COVERED_SET_AT),
        createdAt = get(PLAN.CREATED_AT)!!
    )
}
