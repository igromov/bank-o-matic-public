package app.bankomatic.deposit.repository

import app.bankomatic.db.tables.references.DEPOSIT
import app.bankomatic.deposit.model.BankTerms
import app.bankomatic.deposit.model.DepositTerms
import app.bankomatic.deposit.model.InterestPayout
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.LocalDateTime

@Repository
class DepositRepository(private val dsl: DSLContext) {

    fun findAll(): List<DepositTerms> =
        dsl.selectFrom(DEPOSIT).fetch {
            DepositTerms(
                accountId = it.accountId,
                rate = it.rate,
                openedOn = it.openedOn,
                endsOn = it.endsOn,
                capitalization = it.capitalization,
                note = it.note
            )
        }

    fun findBankTerms(): Map<Long, BankTerms> =
        dsl.selectFrom(DEPOSIT)
            .where(DEPOSIT.BANK_UPDATED_AT.isNotNull)
            .fetchMap({ it.accountId }) {
                BankTerms(
                    rate = it.bankRate,
                    openedOn = it.bankOpenedOn,
                    endsOn = it.bankEndsOn,
                    capitalization = it.bankCapitalization,
                    payout = it.bankPayout?.let { p -> InterestPayout.valueOf(p) },
                    payoutAccountId = it.bankPayoutAccountId,
                    interest = it.bankInterest
                )
            }

    /** Условия от банка целиком; ручные поля не трогает (у новой строки они пустые). */
    fun upsertBankTerms(accountId: Long, terms: BankTerms, now: LocalDateTime) {
        dsl.insertInto(DEPOSIT)
            .set(DEPOSIT.ACCOUNT_ID, accountId)
            .set(DEPOSIT.UPDATED_AT, now)
            .set(DEPOSIT.BANK_RATE, terms.rate)
            .set(DEPOSIT.BANK_OPENED_ON, terms.openedOn)
            .set(DEPOSIT.BANK_ENDS_ON, terms.endsOn)
            .set(DEPOSIT.BANK_CAPITALIZATION, terms.capitalization)
            .set(DEPOSIT.BANK_PAYOUT, terms.payout?.name)
            .set(DEPOSIT.BANK_PAYOUT_ACCOUNT_ID, terms.payoutAccountId)
            .set(DEPOSIT.BANK_INTEREST, terms.interest)
            .set(DEPOSIT.BANK_UPDATED_AT, now)
            .onConflict(DEPOSIT.ACCOUNT_ID)
            .doUpdate()
            .set(DEPOSIT.BANK_RATE, terms.rate)
            .set(DEPOSIT.BANK_OPENED_ON, terms.openedOn)
            .set(DEPOSIT.BANK_ENDS_ON, terms.endsOn)
            .set(DEPOSIT.BANK_CAPITALIZATION, terms.capitalization)
            .set(DEPOSIT.BANK_PAYOUT, terms.payout?.name)
            .set(DEPOSIT.BANK_PAYOUT_ACCOUNT_ID, terms.payoutAccountId)
            .set(DEPOSIT.BANK_INTEREST, terms.interest)
            .set(DEPOSIT.BANK_UPDATED_AT, now)
            .execute()
    }

    fun upsert(terms: DepositTerms, now: LocalDateTime) {
        dsl.insertInto(DEPOSIT)
            .set(DEPOSIT.ACCOUNT_ID, terms.accountId)
            .set(DEPOSIT.RATE, terms.rate)
            .set(DEPOSIT.OPENED_ON, terms.openedOn)
            .set(DEPOSIT.ENDS_ON, terms.endsOn)
            .set(DEPOSIT.CAPITALIZATION, terms.capitalization)
            .set(DEPOSIT.NOTE, terms.note)
            .set(DEPOSIT.UPDATED_AT, now)
            .onConflict(DEPOSIT.ACCOUNT_ID)
            .doUpdate()
            .set(DEPOSIT.RATE, terms.rate)
            .set(DEPOSIT.OPENED_ON, terms.openedOn)
            .set(DEPOSIT.ENDS_ON, terms.endsOn)
            .set(DEPOSIT.CAPITALIZATION, terms.capitalization)
            .set(DEPOSIT.NOTE, terms.note)
            .set(DEPOSIT.UPDATED_AT, now)
            .execute()
    }
}
