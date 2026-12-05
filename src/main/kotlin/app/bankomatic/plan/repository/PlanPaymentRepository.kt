package app.bankomatic.plan.repository

import app.bankomatic.db.tables.references.PLAN_PAYMENT
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.LocalDateTime

/** Отметки «месяц оплачен» ежемесячных платежей. */
@Repository
class PlanPaymentRepository(private val dsl: DSLContext) {

    /** План → оплаченные месяцы (первые дни). */
    fun paidMonths(): Map<Long, Set<LocalDate>> =
        dsl.select(PLAN_PAYMENT.PLAN_ID, PLAN_PAYMENT.PAID_MONTH)
            .from(PLAN_PAYMENT)
            .fetch()
            .groupBy({ it.value1()!! }, { it.value2()!! })
            .mapValues { it.value.toSet() }

    fun setPaid(planId: Long, month: LocalDate, paid: Boolean) {
        if (paid) {
            dsl.insertInto(PLAN_PAYMENT)
                .set(PLAN_PAYMENT.PLAN_ID, planId)
                .set(PLAN_PAYMENT.PAID_MONTH, month)
                .set(PLAN_PAYMENT.PAID_AT, LocalDateTime.now())
                .onConflictDoNothing()
                .execute()
        } else {
            dsl.deleteFrom(PLAN_PAYMENT)
                .where(PLAN_PAYMENT.PLAN_ID.eq(planId).and(PLAN_PAYMENT.PAID_MONTH.eq(month)))
                .execute()
        }
    }
}
