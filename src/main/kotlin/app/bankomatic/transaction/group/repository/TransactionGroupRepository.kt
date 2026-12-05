package app.bankomatic.transaction.group.repository

import app.bankomatic.db.tables.references.TRANSACTION_GROUP
import app.bankomatic.transaction.group.model.dto.TransactionGroupDto
import org.jooq.DSLContext
import org.jooq.Record
import org.springframework.stereotype.Repository
import java.time.LocalDateTime

@Repository
class TransactionGroupRepository(private val dsl: DSLContext) {

    fun insert(category: String?, merchant: String?, merchantKey: String?, note: String?): TransactionGroupDto =
        dsl.insertInto(TRANSACTION_GROUP)
            .set(TRANSACTION_GROUP.CATEGORY, category)
            .set(TRANSACTION_GROUP.MERCHANT, merchant)
            .set(TRANSACTION_GROUP.MERCHANT_KEY, merchantKey)
            .set(TRANSACTION_GROUP.NOTE, note)
            .set(TRANSACTION_GROUP.CREATED_AT, LocalDateTime.now())
            .returning()
            .fetchOne()!!
            .toDto()

    fun findById(id: Long): TransactionGroupDto? =
        dsl.selectFrom(TRANSACTION_GROUP)
            .where(TRANSACTION_GROUP.ID.eq(id))
            .fetchOne { it.toDto() }

    fun updateCategory(id: Long, category: String?): Int =
        dsl.update(TRANSACTION_GROUP)
            .set(TRANSACTION_GROUP.CATEGORY, category)
            .where(TRANSACTION_GROUP.ID.eq(id))
            .execute()

    fun updateNote(id: Long, note: String?): Int =
        dsl.update(TRANSACTION_GROUP)
            .set(TRANSACTION_GROUP.NOTE, note)
            .where(TRANSACTION_GROUP.ID.eq(id))
            .execute()

    /** Участники освобождаются сами: FK transaction.group_id — ON DELETE SET NULL. */
    fun delete(id: Long): Int =
        dsl.deleteFrom(TRANSACTION_GROUP).where(TRANSACTION_GROUP.ID.eq(id)).execute()

    private fun Record.toDto() = TransactionGroupDto(
        id = get(TRANSACTION_GROUP.ID)!!,
        category = get(TRANSACTION_GROUP.CATEGORY),
        merchant = get(TRANSACTION_GROUP.MERCHANT),
        note = get(TRANSACTION_GROUP.NOTE),
        createdAt = get(TRANSACTION_GROUP.CREATED_AT)!!
    )
}
