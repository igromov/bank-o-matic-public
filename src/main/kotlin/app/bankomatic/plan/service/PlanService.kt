package app.bankomatic.plan.service

import app.bankomatic.plan.model.Plan
import app.bankomatic.plan.model.PlanKind
import app.bankomatic.plan.model.dto.AheadItem
import app.bankomatic.plan.model.dto.AheadMonth
import app.bankomatic.plan.model.dto.AheadResponse
import app.bankomatic.plan.model.dto.PlanLinkResult
import app.bankomatic.plan.model.dto.PlanOptionDto
import app.bankomatic.plan.model.dto.PlanRequest
import app.bankomatic.plan.repository.PlanPaymentRepository
import app.bankomatic.plan.repository.PlanRepository
import app.bankomatic.transaction.model.dto.TransactionDto
import app.bankomatic.transaction.model.dto.TransactionFilters
import app.bankomatic.transaction.model.dto.TransactionSearchRequest
import app.bankomatic.transaction.repository.TransactionFeedRepository
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeParseException

/**
 * «Впереди»: напоминания о предстоящих тратах. Никак не влияют на статистику — операция
 * привязывается к плану тегом, а не переносится. Закрываются руками (ONCE, платёж месяца);
 * единственное выводимое состояние — «покрыто до» у предоплаты.
 */
@Service
class PlanService(
    private val planRepository: PlanRepository,
    private val paymentRepository: PlanPaymentRepository,
    private val transactionRepository: TransactionRepository,
    private val feedRepository: TransactionFeedRepository,
    @Value("\${app.timezone}") timezone: String
) {
    private val zone: ZoneId = ZoneId.of(timezone)

    /** [todayOverride] — для тестов; значение по умолчанию нельзя считать в параметре: на прокси `zone` пуст. */
    fun ahead(todayOverride: LocalDate? = null): AheadResponse {
        val today = todayOverride ?: LocalDate.now(zone)
        val current = today.withDayOfMonth(1)
        val horizon = (0 until HORIZON_MONTHS).map { current.plusMonths(it.toLong()) }
        val horizonEnd = current.plusMonths(HORIZON_MONTHS.toLong())
        val plans = planRepository.findAll()

        val paid = paymentRepository.paidMonths()
        val spending = transactionRepository.planSpending().groupBy { it.planId }
        val seenKeys = plans.filter { it.kind == PlanKind.MONTHLY }.mapNotNull { it.merchantKey }
        val seen = transactionRepository
            .merchantSpending(seenKeys, current.minusMonths(OVERDUE_LOOKBACK.toLong()), horizonEnd)
            .associate { (it.merchantKey to it.month) to it.net }

        val perMonth = horizon.associateWith { mutableListOf<AheadItem>() }
        val overdue = mutableListOf<AheadItem>()
        val later = mutableListOf<AheadItem>()

        for (plan in plans) {
            when (plan.kind) {
                PlanKind.ONCE -> {
                    val month = plan.month ?: current
                    val rows = spending[plan.id].orEmpty()
                    val spent = rows.fold(BigDecimal.ZERO) { a, r -> a + r.net }
                    val done = plan.closedAt != null
                    val item = item(plan, month, spent, rows.sumOf { it.count }, done, overdue = !done && month < current)
                    when {
                        item.overdue -> overdue += item
                        month in perMonth -> if (!done || month == current) perMonth.getValue(month) += item
                        month >= horizonEnd && !done -> later += item
                    }
                }
                PlanKind.MONTHLY -> {
                    val firstMonth = plan.createdAt.toLocalDate().withDayOfMonth(1)
                    val paidMonths = paid[plan.id].orEmpty()
                    val rows = spending[plan.id].orEmpty().associateBy { it.month }
                    fun monthly(month: LocalDate, isOverdue: Boolean): AheadItem {
                        val row = rows[month]
                        return item(
                            plan, month, row?.net ?: BigDecimal.ZERO, row?.count ?: 0,
                            done = month in paidMonths, overdue = isOverdue,
                            seen = plan.merchantKey?.let { seen[it to month] }
                        )
                    }
                    for (month in horizon) if (month >= firstMonth) perMonth.getValue(month) += monthly(month, false)
                    for (back in 1..OVERDUE_LOOKBACK) {
                        val month = current.minusMonths(back.toLong())
                        if (month >= firstMonth && month !in paidMonths) overdue += monthly(month, true)
                    }
                }
                PlanKind.PREPAID -> {
                    val until = prepaidCoveredUntil(plan)
                    val base = item(plan, until?.withDayOfMonth(1) ?: current, BigDecimal.ZERO, 0, done = false, overdue = false)
                    val untilMonth = until?.withDayOfMonth(1)
                    when {
                        until == null -> later += base
                        until < today -> overdue += base.copy(overdue = true)
                        untilMonth in perMonth -> perMonth.getValue(untilMonth!!) += base
                        else -> later += base
                    }
                }
            }
        }

        val months = horizon.map { month ->
            val items = perMonth.getValue(month).sortedWith(compareBy({ it.done }, { it.kind.ordinal }, { it.name }))
            AheadMonth(month.toYm(), items, items.sumRemaining())
        }
        val overdueSorted = overdue.sortedWith(compareBy({ it.month }, { it.name }))
        val overdueTotal = overdueSorted.sumRemaining()
        return AheadResponse(
            today = today,
            month = current.toYm(),
            months = months,
            overdue = overdueSorted,
            overdueTotal = overdueTotal,
            later = later.sortedWith(compareBy({ it.coveredUntil ?: LocalDate.MAX }, { it.month }, { it.name })),
            currentTotal = months.first().total + overdueTotal
        )
    }

    /** Планы, к которым можно привязать операцию: разовые незакрытые и ежемесячные. */
    fun options(): List<PlanOptionDto> =
        planRepository.findAll()
            .filter { it.kind == PlanKind.MONTHLY || (it.kind == PlanKind.ONCE && it.closedAt == null) }
            .sortedWith(compareBy({ it.kind.ordinal }, { it.month }, { it.name }))
            .map { PlanOptionDto(it.id, it.name, it.kind, it.month?.toYm()) }

    @Transactional
    fun create(request: PlanRequest, todayOverride: LocalDate? = null): Plan {
        val today = todayOverride ?: LocalDate.now(zone)
        val kind = request.kind ?: throw badRequest("Не указан вид")
        val fields = validated(kind, request, today)
        val covered = request.coveredUntil.takeIf { kind == PlanKind.PREPAID }
        return planRepository.insert(kind, fields.name, fields.month, fields.amount, fields.merchantKey, covered)
    }

    @Transactional
    fun update(id: Long, request: PlanRequest, todayOverride: LocalDate? = null) {
        val today = todayOverride ?: LocalDate.now(zone)
        val plan = find(id)
        val fields = validated(plan.kind, request, today)
        val covered = request.coveredUntil.takeIf { plan.kind == PlanKind.PREPAID }
        planRepository.update(
            id, fields.name, fields.month ?: plan.month.takeIf { plan.kind == PlanKind.ONCE },
            fields.amount, fields.merchantKey, covered, coveredChanged = covered != plan.coveredUntil
        )
    }

    @Transactional
    fun delete(id: Long) {
        if (planRepository.delete(id) == 0) throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }

    @Transactional
    fun setClosed(id: Long, closed: Boolean) {
        val plan = find(id)
        if (plan.kind != PlanKind.ONCE) throw badRequest("Закрывается только разовая трата")
        planRepository.setClosed(id, if (closed) LocalDateTime.now() else null)
    }

    @Transactional
    fun moveToMonth(id: Long, month: String) {
        val plan = find(id)
        if (plan.kind != PlanKind.ONCE) throw badRequest("Переносится только разовая трата")
        planRepository.setMonth(id, parseMonth(month))
    }

    @Transactional
    fun setPaid(id: Long, month: String, paid: Boolean) {
        val plan = find(id)
        if (plan.kind != PlanKind.MONTHLY) throw badRequest("Месяц отмечается только у ежемесячного платежа")
        paymentRepository.setPaid(id, parseMonth(month), paid)
    }

    // ─── Теги операций ────────────────────────────────────────

    /** Привязать операции к плану ([planId] = null — снять). Строки-сплиты (id < 0) пропускаются. */
    @Transactional
    fun link(planId: Long?, ids: List<Long>): PlanLinkResult {
        if (planId != null) requireLinkable(find(planId))
        val wanted = ids.distinct()
        val real = transactionRepository.existingIds(wanted.filter { it > 0 })
        transactionRepository.assignPlan(real, planId)
        return PlanLinkResult(linked = real.size, skipped = wanted.size - real.size)
    }

    /** Состав плана целиком: выбранные привязываются, остальные освобождаются. */
    @Transactional
    fun replaceLinked(planId: Long, ids: List<Long>): PlanLinkResult {
        requireLinkable(find(planId))
        val wanted = ids.distinct()
        val real = transactionRepository.existingIds(wanted.filter { it > 0 })
        transactionRepository.clearPlanExcept(planId, real)
        transactionRepository.assignPlan(real, planId)
        return PlanLinkResult(linked = real.size, skipped = wanted.size - real.size)
    }

    fun linkedRows(planId: Long): List<TransactionDto> {
        find(planId)
        return feedRepository.search(
            TransactionSearchRequest(filters = TransactionFilters(planId = planId), limit = LINKED_LIMIT)
        ).rows
    }

    // ─── Внутреннее ───────────────────────────────────────────

    private fun item(
        plan: Plan,
        month: LocalDate,
        spent: BigDecimal,
        count: Int,
        done: Boolean,
        overdue: Boolean,
        seen: BigDecimal? = null
    ): AheadItem {
        val prepaid = plan.kind == PlanKind.PREPAID
        // возвратов больше, чем трат (друзья скинули с запасом) — остаток не растёт выше начальной суммы
        val remaining = if (done) BigDecimal.ZERO else (plan.amount - spent.max(BigDecimal.ZERO)).max(BigDecimal.ZERO)
        return AheadItem(
            planId = plan.id, kind = plan.kind, name = plan.name, month = month.toYm(),
            amount = plan.amount,
            spent = spent,
            // у предоплаты привязанных операций нет: пополнения узнаются по получателю
            remaining = if (prepaid) plan.amount else remaining,
            linkedCount = count, done = done, overdue = overdue,
            merchantKey = plan.merchantKey, seen = seen,
            coveredUntil = if (prepaid) prepaidCoveredUntil(plan) else null,
            coveredManual = prepaid && plan.coveredUntil != null
        )
    }

    private fun prepaidCoveredUntil(plan: Plan): LocalDate? {
        val topUps = plan.merchantKey
            ?.let { transactionRepository.topUps(it, plan.coveredSetAt) }
            .orEmpty()
            .map { TopUp(it.dateTime.toLocalDate(), it.amountRub) }
        return PrepaidCalculator.coveredUntil(plan.amount, topUps, plan.coveredUntil)
    }

    private fun List<AheadItem>.sumRemaining(): BigDecimal = fold(BigDecimal.ZERO) { a, i -> a + i.remaining }

    private data class Fields(val name: String, val month: LocalDate?, val amount: BigDecimal, val merchantKey: String?)

    private fun validated(kind: PlanKind, r: PlanRequest, today: LocalDate): Fields {
        val name = r.name.trim()
        if (name.isEmpty()) throw badRequest("Нужно название")
        if (name.length > 100) throw badRequest("Название длиннее 100 символов")
        if (r.amount.signum() <= 0) throw badRequest("Сумма должна быть больше нуля")
        val key = r.merchantKey?.trim()?.takeIf { it.isNotEmpty() }
        if (kind == PlanKind.PREPAID && key == null) {
            throw badRequest("Для предоплаты нужен получатель: по нему узнаются пополнения")
        }
        val month = if (kind == PlanKind.ONCE) r.month?.let(::parseMonth) ?: today.withDayOfMonth(1) else null
        return Fields(name, month, r.amount, key)
    }

    private fun requireLinkable(plan: Plan) {
        if (plan.kind == PlanKind.PREPAID) {
            throw badRequest("К предоплате операции не привязываются: пополнения узнаются по получателю")
        }
    }

    private fun find(id: Long): Plan =
        planRepository.findById(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)

    private fun parseMonth(value: String): LocalDate =
        try {
            YearMonth.parse(value).atDay(1)
        } catch (e: DateTimeParseException) {
            throw badRequest("Месяц должен быть в виде ГГГГ-ММ")
        }

    private fun LocalDate.toYm(): String = YearMonth.from(this).toString()

    private fun badRequest(message: String) = ResponseStatusException(HttpStatus.BAD_REQUEST, message)

    private companion object {
        /** Текущий месяц и два следующих. */
        const val HORIZON_MONTHS = 3
        /** Неоплаченные платежи прошлых месяцев помним столько месяцев назад. */
        const val OVERDUE_LOOKBACK = 3
        const val LINKED_LIMIT = 500
    }
}
