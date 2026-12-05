package app.bankomatic.account.repository

import app.bankomatic.db.tables.references.TRANSACTION
import app.bankomatic.db.tables.references.ACCOUNT_BALANCE_HISTORY
import app.bankomatic.shared.Direction
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.LocalDateTime

data class BalanceSnapshot(val accountId: Long, val at: LocalDateTime, val balance: BigDecimal)
data class BalanceMovement(val accountId: Long, val at: LocalDateTime, val amount: BigDecimal)

@Repository
class AccountHistoryRepository(private val dsl: DSLContext) {
    fun snapshots(ids: List<Long>, cutoff: LocalDateTime): List<BalanceSnapshot> = dsl
        .select(ACCOUNT_BALANCE_HISTORY.ACCOUNT_ID, ACCOUNT_BALANCE_HISTORY.BALANCE_AT, ACCOUNT_BALANCE_HISTORY.BALANCE)
        .from(ACCOUNT_BALANCE_HISTORY)
        .where(ACCOUNT_BALANCE_HISTORY.ACCOUNT_ID.`in`(ids), ACCOUNT_BALANCE_HISTORY.BALANCE_AT.lt(cutoff))
        .orderBy(ACCOUNT_BALANCE_HISTORY.BALANCE_AT)
        .fetch { BalanceSnapshot(it.value1()!!, it.value2()!!, it.value3()!!) }

    fun movements(ids: List<Long>, cutoff: LocalDateTime): List<BalanceMovement> = dsl
        .select(TRANSACTION.ACCOUNT_ID, TRANSACTION.DATE_TIME, TRANSACTION.DIRECTION, TRANSACTION.AMOUNT)
        .from(TRANSACTION)
        .where(TRANSACTION.ACCOUNT_ID.`in`(ids), TRANSACTION.DATE_TIME.lt(cutoff))
        .orderBy(TRANSACTION.DATE_TIME)
        .fetch {
            BalanceMovement(
                it.value1()!!, it.value2()!!,
                if (it.value3() == Direction.CREDIT.name) it.value4()!! else it.value4()!!.negate()
            )
        }
}
