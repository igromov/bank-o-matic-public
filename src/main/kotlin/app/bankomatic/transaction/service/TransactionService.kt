package app.bankomatic.transaction.service

import app.bankomatic.category.service.ClassificationService
import app.bankomatic.transaction.group.service.TransactionGroupService
import app.bankomatic.transaction.model.dto.ClassifyResultDto
import app.bankomatic.transaction.model.dto.TransactionRawDto
import app.bankomatic.transaction.model.dto.TransactionSearchRequest
import app.bankomatic.transaction.model.dto.TransactionSearchResponse
import app.bankomatic.transaction.model.dto.TransactionDto
import app.bankomatic.transaction.pair.TransferPairService
import app.bankomatic.transaction.repository.TransactionFeedRepository
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

/**
 * Строки ленты бывают двух видов: операция (id > 0) и сплит (id < 0, минус id группы).
 * Правки строки-сплита уходят в группу — пользователь видит одну строку и правит её как одну.
 */
@Service
class TransactionService(
    private val transactionRepository: TransactionRepository,
    private val feedRepository: TransactionFeedRepository,
    private val classificationService: ClassificationService,
    private val groupService: TransactionGroupService,
    private val transferPairService: TransferPairService
) {

    fun search(request: TransactionSearchRequest): TransactionSearchResponse = feedRepository.search(request)

    /** Строка ленты по id — например, встречная операция для карточки. */
    fun row(id: Long): TransactionDto =
        feedRepository.findRow(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)

    fun raw(id: Long): TransactionRawDto =
        transactionRepository.findRaw(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)

    @Transactional
    fun classify(id: Long, category: String, rememberMerchant: Boolean): ClassifyResultDto {
        val updated = if (id < 0) {
            groupService.updateCategory(-id, category)
            1
        } else {
            classificationService.classify(id, category, rememberMerchant)
        }
        return ClassifyResultDto(updated, feedRepository.findRow(id))
    }

    @Transactional
    fun classifyBulk(ids: List<Long>, category: String): Int {
        val (groups, singles) = ids.partition { it < 0 }
        groups.forEach { groupService.updateCategory(-it, category) }
        return groups.size + classificationService.classifyBulk(singles, category)
    }

    @Transactional
    fun resetClassification(id: Long): ClassifyResultDto {
        if (id < 0) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "У сплита категория задаётся группой")
        classificationService.reset(id)
        return ClassifyResultDto(1, feedRepository.findRow(id))
    }

    @Transactional
    fun updateNote(id: Long, note: String?) {
        val value = note?.trim()?.takeIf { it.isNotEmpty() }
        if (id < 0) {
            groupService.updateNote(-id, value)
        } else if (transactionRepository.updateNote(id, value) == 0) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND)
        }
    }

    /** Сплиты не удаляются отсюда — их разгруппировывают (DELETE /api/groups/{id}). */
    @Transactional
    fun delete(ids: List<Long>): Int =
        transactionRepository.deleteByIds(ids.filter { it > 0 }).also { transferPairService.rematch() }
}
