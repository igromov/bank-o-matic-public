package app.bankomatic.plan.model

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

data class Plan(
    val id: Long,
    val kind: PlanKind,
    val name: String,
    /** ONCE: первый день месяца, в котором ждём трату. */
    val month: LocalDate?,
    /** ONCE — оценка; MONTHLY — ожидаемый платёж; PREPAID — цена в месяц. */
    val amount: BigDecimal,
    val merchantKey: String?,
    val closedAt: LocalDateTime?,
    /** PREPAID: «покрыто до», заданное руками; пополнения считаются от [coveredSetAt]. */
    val coveredUntil: LocalDate?,
    val coveredSetAt: LocalDateTime?,
    val createdAt: LocalDateTime
)
