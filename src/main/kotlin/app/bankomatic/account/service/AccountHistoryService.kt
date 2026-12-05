package app.bankomatic.account.service

import app.bankomatic.account.model.AccountType
import app.bankomatic.account.repository.AccountHistoryRepository
import app.bankomatic.account.repository.BalanceMovement
import app.bankomatic.account.repository.BalanceSnapshot
import app.bankomatic.currency.service.CurrencyRates
import app.bankomatic.shared.Banks
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

data class BankBalancePoint(val bankId: String, val label: String, val amountRub: BigDecimal)
data class BalanceHistoryPoint(val date: LocalDate, val totalRub: BigDecimal, val banks: List<BankBalancePoint>, val approximate: Boolean, val missing: Int)

@Service
class AccountHistoryService(
    private val accounts: AccountService,
    private val history: AccountHistoryRepository,
    private val rates: CurrencyRates,
    @Value("\${app.timezone}") timezone: String
) {
    private val zone = ZoneId.of(timezone)

    /** months = 0 — вся история. */
    fun daily(months: Long, from: LocalDate?, to: LocalDate?): List<BalanceHistoryPoint> {
        val today = LocalDate.now(zone)
        val cutoff = today.plusDays(1).atStartOfDay()
        val requestedStart = from ?: if (months == 0L) LocalDate.MIN else today.plusDays(1).minusMonths(months)
        val requestedEnd = minOf(to ?: today, today)
        if (requestedStart.isAfter(requestedEnd)) return emptyList()
        val all = accounts.findAll().filter {
            it.type != AccountType.JOINT && it.closedOn?.isBefore(requestedStart) != true &&
                it.openedOn?.isAfter(requestedEnd) != true
        }
        if (all.isEmpty()) return emptyList()
        val ids = all.map { it.id }
        val snapshots = history.snapshots(ids, cutoff).groupBy { it.accountId }
        val movements = history.movements(ids, cutoff).groupBy { it.accountId }
        val histories = all.mapNotNull { account ->
            val accountSnapshots = snapshots[account.id].orEmpty()
            val accountMovements = movements[account.id].orEmpty()
            val first = listOfNotNull(accountSnapshots.firstOrNull()?.at, accountMovements.firstOrNull()?.at)
                .minOrNull()?.toLocalDate() ?: return@mapNotNull null
            val start = maxOf(requestedStart, account.openedOn ?: first)
            val end = minOf(requestedEnd, account.closedOn ?: today)
            if (start.isAfter(end)) return@mapNotNull null
            Triple(account, start..end, BalanceTimeline(accountMovements, accountSnapshots))
        }
        val first = histories.minOfOrNull { it.second.start } ?: return emptyList()
        val currencyRates = histories.groupBy { it.first.currency }
            .filterKeys { it != "RUB" }
            .mapValues { (currency, rows) ->
                rates.dailyRubPerUnit(currency, rows.minOf { it.second.start }, rows.maxOf { it.second.endInclusive })
            }

        return generateSequence(first) { it.plusDays(1).takeUnless { next -> next.isAfter(requestedEnd) } }.map { date ->
            val byBank = linkedMapOf<String, BigDecimal>()
            var approximate = false
            var missing = 0
            for ((account, dates, timeline) in histories) {
                if (date !in dates) continue
                val balance = timeline.atEndOf(date)
                approximate = approximate || balance.approximate
                val rate = if (account.currency == "RUB") BigDecimal.ONE else currencyRates[account.currency]?.get(date)
                if (rate == null && balance.amount.signum() != 0) {
                    missing++
                    continue
                }
                byBank.merge(account.bankId, balance.amount.multiply(rate ?: BigDecimal.ZERO), BigDecimal::add)
            }
            BalanceHistoryPoint(
                date,
                byBank.values.fold(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP),
                byBank.map { (bank, amount) -> BankBalancePoint(bank, Banks.label(bank), amount.setScale(2, RoundingMode.HALF_UP)) },
                approximate, missing
            )
        }.toList()
    }
}

/** Точки запрашиваются в порядке дат. Каждый список операций проходится последовательно. */
internal class BalanceTimeline(
    private val movements: List<BalanceMovement>,
    snapshots: List<BalanceSnapshot>
) {
    private data class Anchor(val snapshot: BalanceSnapshot, val correction: BigDecimal)
    data class Balance(val amount: BigDecimal, val approximate: Boolean)

    private var movementIndex = 0
    private var anchorIndex = 0
    private var running = BigDecimal.ZERO
    private val anchors = run {
        var index = 0
        var sum = BigDecimal.ZERO
        snapshots.map { snapshot ->
            while (index < movements.size && movements[index].at <= snapshot.at) sum += movements[index++].amount
            Anchor(snapshot, snapshot.balance - sum)
        }
    }

    fun atEndOf(date: LocalDate): Balance {
        val end = date.plusDays(1).atStartOfDay()
        while (movementIndex < movements.size && movements[movementIndex].at < end) running += movements[movementIndex++].amount
        while (anchorIndex + 1 < anchors.size && distance(anchors[anchorIndex + 1], end) < distance(anchors[anchorIndex], end)) {
            anchorIndex++
        }
        val anchor = anchors.getOrNull(anchorIndex) ?: return Balance(running, true)
        val lastMovement = movements.getOrNull(movementIndex - 1)
        val exact = anchor.snapshot.at.toLocalDate() == date && (lastMovement == null || lastMovement.at <= anchor.snapshot.at)
        return Balance(running + anchor.correction, !exact)
    }

    private fun distance(anchor: Anchor, end: LocalDateTime): Duration = Duration.between(anchor.snapshot.at, end).abs()
}
