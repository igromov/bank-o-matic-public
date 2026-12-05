package app.bankomatic.card.service

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.Account
import app.bankomatic.account.model.AccountType
import app.bankomatic.card.model.Card
import app.bankomatic.card.model.CardSource
import app.bankomatic.card.model.dto.BankOptionDto
import app.bankomatic.card.model.dto.CardDto
import app.bankomatic.card.repository.CardRepository
import app.bankomatic.category.service.ClassificationService
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.accountTypes
import app.bankomatic.shared.Banks
import app.bankomatic.shared.CardMask
import app.bankomatic.transaction.pair.TransferPairService
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

private val log = KotlinLogging.logger {}

/**
 * Карты: заводятся импортом (список карт банка и карты, видные в операциях своих счетов) и руками —
 * «это моя карта» для карты другого банка, которой ни один загруженный банк не знает.
 *
 * Своя карта на той стороне перевода делает его переводом себе. Связь операции с картой
 * (`counterparty_card_id`) пересчитывается целиком ([relink]) — после импорта и правок карт.
 */
@Service
class CardService(
    private val repository: CardRepository,
    private val transactionRepository: TransactionRepository,
    private val classificationService: ClassificationService,
    private val transferPairService: TransferPairService
) {

    fun findAll(): List<Card> = repository.findAll()

    fun list(): List<CardDto> {
        val lastOperations = transactionRepository.lastOperationByCard()
        return repository.findAll().map {
            CardDto(
                id = it.id,
                mask = it.mask,
                last4 = CardMask.last4(it.mask),
                bankId = it.bankId,
                bankLabel = Banks.label(it.bankId),
                accountId = it.accountId,
                holder = it.holder,
                mine = it.mine,
                paymentSystem = it.paymentSystem,
                expiresOn = it.expiresOn,
                listed = it.listed,
                source = it.source.name,
                lastOperation = lastOperations[it.mask]
            )
        }
    }

    fun banks(): List<BankOptionDto> = Banks.list().map { (id, label) -> BankOptionDto(id, label) }

    /** Карты, которые будут после этого файла, — для превью: в БД ничего не пишется. */
    fun preview(bankId: String, batch: ParsedBatch, accounts: Map<String, Account>): List<Card> {
        val existing = repository.findAll().associateBy { it.mask }
        return (existing + fromBatch(bankId, batch, accounts).associateBy { it.mask }).values.toList()
    }

    /**
     * Карты из файла: из списка банка — как есть, видные только в операциях — добавляются, но карту из
     * списка не перезаписывают (о ней там знают больше). Карты счетов этого банка, которых нет в его
     * списке, — старые (перевыпущены или закрыты).
     */
    fun save(bankId: String, batch: ParsedBatch, accounts: Map<String, Account>) {
        val existing = repository.findAll().associateBy { it.mask }
        for (card in fromBatch(bankId, batch, accounts)) {
            val old = existing[card.mask]
            when {
                old == null -> repository.insert(card)
                !card.listed && old.listed -> Unit
                else -> repository.update(
                    card.copy(
                        id = old.id,
                        accountId = card.accountId ?: old.accountId,
                        holder = card.holder ?: old.holder,
                        paymentSystem = card.paymentSystem ?: old.paymentSystem,
                        expiresOn = card.expiresOn ?: old.expiresOn
                    )
                )
            }
        }
        if (batch.accountList) {
            val bankAccounts = accounts.values.map { it.id }.toSet()
            val listed = batch.cards.map { it.mask }.toSet()
            existing.values
                .filter { it.listed && it.accountId in bankAccounts && it.mask !in listed }
                .forEach { repository.update(it.copy(listed = false)) }
        }
    }

    /**
     * Связь «своя карта на той стороне перевода» для всех операций; где она поменялась — вид и
     * категория пересчитываются. Пары перемещений после этого пересчитывает вызывающий.
     * @return сколько операций поменяли связь
     */
    fun relink(): Int {
        val cards = repository.findAll()
        val changes = transactionRepository.findCounterpartyCardLinks().mapNotNull { link ->
            val desired = CardMatcher.ownCard(link.counterpartyCard, cards)?.id
            if (desired != link.cardId) link.id to desired else null
        }.toMap()
        transactionRepository.updateCounterpartyCards(changes)
        val reclassified = classificationService.refresh(changes.keys)
        if (changes.isNotEmpty()) log.info { "Карты на той стороне: изменено связей ${changes.size}, пересчитано ${reclassified}" }
        return changes.size
    }

    /**
     * «Это моя карта»: карта другого банка с той стороны перевода. Переводы с неё и на неё становятся
     * переводами себе (кроме правленных вручную).
     */
    @Transactional
    fun markMine(rawMask: String, bankId: String): CardDto {
        val mask = CardMask.of(rawMask)?.takeIf { CardMask.hasBin(it) }
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Нужна маска карты с первыми 6 и последними 4 цифрами")
        val existing = repository.findAll().firstOrNull { it.mask == mask }
        if (existing != null && !existing.mine) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Это карта второго владельца совместного счёта")
        }
        if (existing == null) {
            repository.insert(
                Card(
                    id = 0, mask = mask, bankId = Banks.idByName(bankId), accountId = null, holder = null,
                    mine = true, paymentSystem = null, expiresOn = null, listed = false, source = CardSource.MANUAL
                )
            )
            relink()
            transferPairService.rematch()
        }
        return list().first { it.mask == mask }
    }

    /** Убирает карту, отмеченную руками; её переводы снова считаются по данным банка. */
    @Transactional
    fun delete(id: Long) {
        val card = repository.findById(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        if (card.source != CardSource.MANUAL) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Карту из выгрузки банка не убрать — следующая выгрузка заведёт её снова")
        }
        val linked = transactionRepository.findCounterpartyCardLinks().filter { it.cardId == id }.map { it.id }
        repository.delete(id)
        classificationService.refresh(linked)
        transferPairService.rematch()
    }

    /**
     * Карты из файла. Из операций — только с полной маской и не на совместном счёте: чья там карта,
     * по операциям не понять (а перевод с карты второго владельца — не перевод себе).
     */
    private fun fromBatch(bankId: String, batch: ParsedBatch, accounts: Map<String, Account>): List<Card> {
        val listed = batch.cards.map {
            Card(
                id = 0, mask = it.mask, bankId = it.bankId,
                accountId = it.accountExternalId?.let { ext -> accounts[ext]?.id },
                holder = it.holder, mine = it.mine, paymentSystem = it.paymentSystem, expiresOn = it.expiresOn,
                listed = true, source = CardSource.BANK
            )
        }
        val known = listed.map { it.mask }.toSet()
        val types = batch.accountTypes(accounts)
        val fromOperations = batch.operations
            .filter { it.card != null && it.card !in known && CardMask.hasBin(it.card) }
            .groupBy { it.card!! }
            .mapNotNull { (mask, ops) ->
                // Мультивалютная карта ходит по нескольким счетам — её счёт тот, где операций больше.
                val accountExt = ops.groupingBy { it.accountExternalId }.eachCount().maxBy { it.value }.key
                if (types[accountExt] == AccountType.JOINT) return@mapNotNull null
                Card(
                    id = 0, mask = mask, bankId = bankId, accountId = accounts[accountExt]?.id, holder = null,
                    mine = true, paymentSystem = null, expiresOn = null, listed = false, source = CardSource.BANK
                )
            }
        return listed + fromOperations
    }
}
