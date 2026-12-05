package app.bankomatic.transaction.model

import app.bankomatic.category.model.ClassSource
import app.bankomatic.category.model.BankHint
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * Поля строки, которые принадлежат банку: при повторном импорте они перезаписываются
 * из источника. Наши аннотации (вид, категория, группа, заметка) сюда не входят.
 *
 * Суммы хранятся в масштабе 4 (как колонка) — тогда data-class равенство сравнивает
 * «из файла» и «из БД» без ложных отличий 1732.2 ≠ 1732.2000.
 */
data class BankFields(
    val accountId: Long,
    val externalId: String,
    val authId: String?,
    val dateTime: LocalDateTime,
    val direction: Direction,
    val amount: BigDecimal,
    val currency: String,
    val amountRub: BigDecimal,
    val merchant: String?,
    val merchantKey: String?,
    val description: String?,
    val mcc: String?,
    val bankCategory: String?,
    val bankHint: BankHint?,
    val counterpartyBank: String?,
    /** Проценты по другому своему счёту (вкладу); null — не такие проценты. */
    val interestAccountId: Long? = null,
    /** Своя карта операции и карта на той стороне перевода (маски). */
    val card: String? = null,
    val counterpartyCard: String? = null,
    /** Счёт на той стороне в этом же банке (внешний id). */
    val counterpartyAccount: String? = null
)

/** Уже сохранённая операция — для дедупликации и решения «обновить или не трогать». */
data class ExistingTransaction(
    val id: Long,
    val bank: BankFields,
    val kind: Kind,
    val category: String?,
    val classSource: ClassSource
)
