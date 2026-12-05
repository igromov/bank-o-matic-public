package app.bankomatic.transaction.group.service

import app.bankomatic.category.model.Taxonomy
import app.bankomatic.shared.Direction
import app.bankomatic.shared.Kind
import app.bankomatic.transaction.group.model.dto.GroupDetailDto
import app.bankomatic.transaction.group.model.dto.SplitSuggestionDto
import app.bankomatic.transaction.group.model.dto.TransactionGroupDto
import app.bankomatic.transaction.group.repository.TransactionGroupRepository
import app.bankomatic.transaction.repository.TransactionFeedRepository
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Duration

/**
 * Сплит: общий счёт + возвраты от друзей → одна трата с нетто-суммой. Участники не меняются —
 * группа только перекрывает их категорию и получателя при чтении (лента, статистика), поэтому
 * разгруппировка возвращает всё как было.
 */
@Service
class TransactionGroupService(
    private val groupRepository: TransactionGroupRepository,
    private val transactionRepository: TransactionRepository,
    private val feedRepository: TransactionFeedRepository
) {

    @Transactional
    fun create(transactionIds: List<Long>, category: String?, note: String?): TransactionGroupDto {
        val ids = transactionIds.distinct()
        if (ids.size < 2) throw badRequest("В сплите должно быть минимум две операции")
        val members = transactionRepository.findGroupCandidates(ids)
        if (members.size != ids.size) throw badRequest("Часть операций не найдена")
        if (members.any { it.groupId != null }) throw badRequest("Операция уже в другом сплите")

        if (category != null) {
            val info = Taxonomy.find(category) ?: throw badRequest("Неизвестная категория: $category")
            if (info.kind != Kind.EXPENSE) throw badRequest("Сплит — это трата: категория «$category» не подходит")
        }

        // Главная операция — самая крупная трата; её получатель и категория становятся групповыми.
        val main = members.filter { it.direction == Direction.DEBIT }.maxByOrNull { it.amountRub }
            ?: members.maxBy { it.amountRub }
        val group = groupRepository.insert(
            category = category ?: main.category,
            merchant = main.merchant,
            merchantKey = main.merchantKey,
            note = note?.trim()?.takeIf { it.isNotEmpty() }
        )
        transactionRepository.assignGroup(ids, group.id)
        return group
    }

    @Transactional
    fun delete(id: Long) {
        if (groupRepository.delete(id) == 0) throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }

    /**
     * Помощник сплита: автоматом счёт с переводами друзей не склеить — переводы за разные счета
     * одного вечера идут вперемешку, — но собрать кандидатов можно.
     */
    fun suggest(billId: Long): SplitSuggestionDto {
        val bill = feedRepository.findRow(billId) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        if (bill.isAggregate || bill.groupId != null) throw badRequest("Операция уже в сплите")
        if (bill.direction != Direction.DEBIT.name || bill.kind != Kind.EXPENSE.name) {
            throw badRequest("Сплит собирается вокруг траты")
        }
        val at = bill.dateTime
        val sameMerchant = bill.merchantKey?.let {
            feedRepository.findUngroupedExpenses(
                at.minus(SAME_PLACE), at.plus(SAME_PLACE), Direction.DEBIT, billId, merchantKey = it
            )
        }.orEmpty()
        val transfers = feedRepository.findUngroupedExpenses(
            at.minus(TRANSFERS_BEFORE), at.plus(TRANSFERS_AFTER), Direction.CREDIT, billId, category = Taxonomy.PEOPLE
        )
        val preselected = sameMerchant.map { it.id } +
            transfers.filter { it.dateTime <= at.plus(LIKELY_WINDOW) }.map { it.id }
        return SplitSuggestionDto(bill, sameMerchant, transfers, preselected)
    }

    fun detail(id: Long): GroupDetailDto {
        val group = groupRepository.findById(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        return GroupDetailDto(group, feedRepository.findMembers(id))
    }

    @Transactional
    fun updateCategory(id: Long, category: String) {
        val info = Taxonomy.find(category) ?: throw badRequest("Неизвестная категория: $category")
        if (info.kind != Kind.EXPENSE) throw badRequest("Сплит — это трата: категория «$category» не подходит")
        if (groupRepository.updateCategory(id, category) == 0) throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }

    @Transactional
    fun updateNote(id: Long, note: String?) {
        if (groupRepository.updateNote(id, note) == 0) throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }

    private fun badRequest(message: String) = ResponseStatusException(HttpStatus.BAD_REQUEST, message)

    private companion object {
        /** Второй чек того же места — тот же вечер. */
        val SAME_PLACE: Duration = Duration.ofHours(12)
        /** Друг мог скинуть заранее (предоплата, бронь). */
        val TRANSFERS_BEFORE: Duration = Duration.ofHours(2)
        val TRANSFERS_AFTER: Duration = Duration.ofDays(3)
        /** Переводы в первые сутки — скорее всего за этот счёт: их отмечаем сразу. */
        val LIKELY_WINDOW: Duration = Duration.ofHours(24)
    }
}
