package app.bankomatic.account.repository

import app.bankomatic.account.model.Account
import app.bankomatic.account.model.AccountType
import app.bankomatic.db.tables.references.ACCOUNT
import app.bankomatic.db.tables.references.ACCOUNT_BALANCE_HISTORY
import org.jooq.DSLContext
import org.jooq.Record
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

@Repository
class AccountRepository(private val dsl: DSLContext) {

    fun findAll(): List<Account> =
        dsl.selectFrom(ACCOUNT)
            .orderBy(ACCOUNT.BANK_ID, ACCOUNT.NAME)
            .fetch { it.toAccount() }

    fun findByBank(bankId: String): List<Account> =
        dsl.selectFrom(ACCOUNT)
            .where(ACCOUNT.BANK_ID.eq(bankId))
            .fetch { it.toAccount() }

    fun insert(
        bankId: String, externalId: String, name: String, currency: String, type: AccountType,
        openedOn: LocalDate?, closedOn: LocalDate?
    ): Account =
        dsl.insertInto(ACCOUNT)
            .set(ACCOUNT.BANK_ID, bankId)
            .set(ACCOUNT.EXTERNAL_ID, externalId)
            .set(ACCOUNT.NAME, name)
            .set(ACCOUNT.CURRENCY, currency)
            .set(ACCOUNT.TYPE, type.name)
            .set(ACCOUNT.OPENED_ON, openedOn)
            .set(ACCOUNT.CLOSED_ON, closedOn)
            .set(ACCOUNT.CREATED_AT, LocalDateTime.now())
            .returning()
            .fetchOne()!!
            .toAccount()

    fun updateTypeAndName(id: Long, type: AccountType, name: String): Int =
        dsl.update(ACCOUNT)
            .set(ACCOUNT.TYPE, type.name)
            .set(ACCOUNT.NAME, name)
            .where(ACCOUNT.ID.eq(id))
            .execute()

    /** Счёт по списку банка: список главнее того, что угадано по операциям. */
    fun updateFromBank(id: Long, name: String, type: AccountType, openedOn: LocalDate?, closedOn: LocalDate?): Int =
        dsl.update(ACCOUNT)
            .set(ACCOUNT.NAME, name)
            .set(ACCOUNT.TYPE, type.name)
            .set(ACCOUNT.OPENED_ON, openedOn)
            .set(ACCOUNT.CLOSED_ON, closedOn)
            .where(ACCOUNT.ID.eq(id))
            .execute()

    /** [closedOn] = null — счёт снова открыт. */
    fun close(id: Long, closedOn: LocalDate?): Int =
        dsl.update(ACCOUNT)
            .set(ACCOUNT.CLOSED_ON, closedOn)
            .where(ACCOUNT.ID.eq(id))
            .execute()

    fun updateBalance(id: Long, balance: BigDecimal, balanceRub: BigDecimal?, creditLimit: BigDecimal?, at: LocalDateTime): Int {
        dsl.insertInto(ACCOUNT_BALANCE_HISTORY)
            .columns(ACCOUNT_BALANCE_HISTORY.ACCOUNT_ID, ACCOUNT_BALANCE_HISTORY.BALANCE_AT, ACCOUNT_BALANCE_HISTORY.BALANCE)
            .values(id, at, balance)
            .onConflict(ACCOUNT_BALANCE_HISTORY.ACCOUNT_ID, ACCOUNT_BALANCE_HISTORY.BALANCE_AT)
            .doUpdate()
            .set(ACCOUNT_BALANCE_HISTORY.BALANCE, balance)
            .execute()
        return dsl.update(ACCOUNT)
            .set(ACCOUNT.BALANCE, balance)
            .set(ACCOUNT.BALANCE_RUB, balanceRub)
            .set(ACCOUNT.CREDIT_LIMIT, creditLimit)
            .set(ACCOUNT.BALANCE_AT, at)
            .where(ACCOUNT.ID.eq(id))
            .execute()
    }

    fun distinctBankIds(): List<String> =
        dsl.selectDistinct(ACCOUNT.BANK_ID)
            .from(ACCOUNT)
            .orderBy(ACCOUNT.BANK_ID)
            .fetch(ACCOUNT.BANK_ID)
            .filterNotNull()

    private fun Record.toAccount() = Account(
        id = get(ACCOUNT.ID)!!,
        bankId = get(ACCOUNT.BANK_ID)!!,
        externalId = get(ACCOUNT.EXTERNAL_ID)!!,
        name = get(ACCOUNT.NAME)!!,
        currency = get(ACCOUNT.CURRENCY)!!,
        type = AccountType.valueOf(get(ACCOUNT.TYPE)!!),
        openedOn = get(ACCOUNT.OPENED_ON),
        closedOn = get(ACCOUNT.CLOSED_ON),
        balance = get(ACCOUNT.BALANCE),
        balanceRub = get(ACCOUNT.BALANCE_RUB),
        creditLimit = get(ACCOUNT.CREDIT_LIMIT),
        balanceAt = get(ACCOUNT.BALANCE_AT)
    )
}
