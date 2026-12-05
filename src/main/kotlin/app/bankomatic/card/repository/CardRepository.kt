package app.bankomatic.card.repository

import app.bankomatic.card.model.Card
import app.bankomatic.card.model.CardSource
import app.bankomatic.db.tables.references.CARD
import org.jooq.DSLContext
import org.jooq.Record
import org.springframework.stereotype.Repository
import java.time.LocalDateTime

@Repository
class CardRepository(private val dsl: DSLContext) {

    fun findAll(): List<Card> =
        dsl.selectFrom(CARD)
            .orderBy(CARD.BANK_ID, CARD.MASK)
            .fetch { it.toCard() }

    fun findById(id: Long): Card? =
        dsl.selectFrom(CARD).where(CARD.ID.eq(id)).fetchOne { it.toCard() }

    fun insert(card: Card): Card =
        dsl.insertInto(CARD)
            .set(CARD.MASK, card.mask)
            .set(CARD.BANK_ID, card.bankId)
            .set(CARD.ACCOUNT_ID, card.accountId)
            .set(CARD.HOLDER, card.holder)
            .set(CARD.MINE, card.mine)
            .set(CARD.PAYMENT_SYSTEM, card.paymentSystem)
            .set(CARD.EXPIRES_ON, card.expiresOn)
            .set(CARD.LISTED, card.listed)
            .set(CARD.SOURCE, card.source.name)
            .set(CARD.CREATED_AT, LocalDateTime.now())
            .returning()
            .fetchOne()!!
            .toCard()

    fun update(card: Card): Int =
        dsl.update(CARD)
            .set(CARD.BANK_ID, card.bankId)
            .set(CARD.ACCOUNT_ID, card.accountId)
            .set(CARD.HOLDER, card.holder)
            .set(CARD.MINE, card.mine)
            .set(CARD.PAYMENT_SYSTEM, card.paymentSystem)
            .set(CARD.EXPIRES_ON, card.expiresOn)
            .set(CARD.LISTED, card.listed)
            .set(CARD.SOURCE, card.source.name)
            .where(CARD.ID.eq(card.id))
            .execute()

    fun delete(id: Long): Int = dsl.deleteFrom(CARD).where(CARD.ID.eq(id)).execute()

    private fun Record.toCard() = Card(
        id = get(CARD.ID)!!,
        mask = get(CARD.MASK)!!,
        bankId = get(CARD.BANK_ID)!!,
        accountId = get(CARD.ACCOUNT_ID),
        holder = get(CARD.HOLDER),
        mine = get(CARD.MINE)!!,
        paymentSystem = get(CARD.PAYMENT_SYSTEM),
        expiresOn = get(CARD.EXPIRES_ON),
        listed = get(CARD.LISTED)!!,
        source = CardSource.valueOf(get(CARD.SOURCE)!!)
    )
}
