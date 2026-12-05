package app.bankomatic.transaction.pair

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val log = KotlinLogging.logger {}

/**
 * Пары встречных перемещений пересчитываются целиком — перемещений сотни, а частичный пересчёт
 * легко разошёлся бы с данными: пара зависит и от импорта второго банка, и от правки вида
 * (перевод, отмеченный тратой, из пары выпадает). На старте — тоже: правила сопоставления живут
 * в коде, и после их правки пары в базе должны догнать код без переимпорта.
 */
@Service
class TransferPairService(private val transactionRepository: TransactionRepository) {

    @EventListener(ApplicationReadyEvent::class)
    @Transactional
    fun onStartup() = rematch()

    @Transactional
    fun rematch() {
        val desired = buildMap {
            for ((debit, credit) in TransferPairing.match(transactionRepository.findTransferCandidates())) {
                put(debit, credit)
                put(credit, debit)
            }
        }
        val current = transactionRepository.findPairs()

        val changes = buildMap<Long, Long?> {
            desired.forEach { (id, pairId) -> if (current[id] != pairId) put(id, pairId) }
            current.keys.forEach { id -> if (id !in desired) put(id, null) }
        }
        transactionRepository.updatePairs(changes)
        if (changes.isNotEmpty()) log.info { "Пары перемещений: ${desired.size / 2}, изменено ${changes.size}" }
    }
}
