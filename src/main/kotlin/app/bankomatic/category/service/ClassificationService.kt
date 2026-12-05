package app.bankomatic.category.service

import app.bankomatic.account.model.AccountType
import app.bankomatic.category.model.CategoryGroup
import app.bankomatic.category.model.ClassSource
import app.bankomatic.category.model.CategoryInfo
import app.bankomatic.category.model.MerchantRule
import app.bankomatic.category.model.Taxonomy
import app.bankomatic.category.model.dto.MerchantRuleDto
import app.bankomatic.category.repository.MerchantRuleRepository
import app.bankomatic.transaction.pair.TransferPairService
import app.bankomatic.transaction.repository.ClassifierInput
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

/**
 * Ручная категоризация и запомненные получатели. Автоматическая (по данным банка) идёт при
 * импорте через [Classifier]; здесь — то, что делает пользователь, и откаты его решений.
 */
@Service
class ClassificationService(
    private val merchantRuleRepository: MerchantRuleRepository,
    private val transactionRepository: TransactionRepository,
    private val transferPairService: TransferPairService
) {

    fun groups(): List<CategoryGroup> = Taxonomy.GROUPS

    fun rules(): List<MerchantRule> = merchantRuleRepository.findAll()

    fun rulesWithStats(): List<MerchantRuleDto> = merchantRuleRepository.findAllWithStats()

    /** Новая категория запомненного получателя — для всех его операций, кроме правленных вручную. */
    @Transactional
    fun updateRule(merchantKey: String, category: String) {
        val info = requireCategory(category)
        if (merchantRuleRepository.findAll().none { it.merchantKey == merchantKey }) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND)
        }
        merchantRuleRepository.upsert(merchantKey, info.kind, info.name)
        transactionRepository.updateClassificationByMerchant(merchantKey, info.kind, info.name, ClassSource.RULE)
        transferPairService.rematch()
    }

    /** Правила по ключу получателя — импорту нужен один снимок на весь файл. */
    fun rulesByMerchant(): Map<String, MerchantRule> = rules().associateBy { it.merchantKey }

    /**
     * Категория одной операции. С [rememberMerchant] — для всех операций получателя (кроме
     * правленных вручную) и всех будущих: получатель запоминается.
     * @return сколько операций получили категорию
     */
    @Transactional
    fun classify(id: Long, category: String, rememberMerchant: Boolean): Int {
        val info = requireCategory(category)
        val input = transactionRepository.findClassifierInput(id)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)

        val merchantKey = input.merchantKey
        val updated = if (!rememberMerchant || merchantKey == null) {
            transactionRepository.updateClassification(listOf(id), info.kind, info.name, ClassSource.MANUAL)
        } else {
            merchantRuleRepository.upsert(merchantKey, info.kind, info.name)
            // Эта операция могла быть правлена вручную раньше — раз «для всех», она тоже по правилу.
            // Операции совместного счёта правило не трогает (см. Classifier), но выбор для этой — в силе.
            val joint = input.facts.accountType == AccountType.JOINT
            transactionRepository.updateClassification(listOf(id), info.kind, info.name, if (joint) ClassSource.MANUAL else ClassSource.RULE)
            transactionRepository.updateClassificationByMerchant(merchantKey, info.kind, info.name, ClassSource.RULE) +
                (if (joint) 1 else 0)
        }
        // Вид мог смениться: перевод, отмеченный тратой, выпадает из пары, и наоборот.
        transferPairService.rematch()
        return updated
    }

    @Transactional
    fun classifyBulk(ids: List<Long>, category: String): Int {
        val info = requireCategory(category)
        return transactionRepository.updateClassification(ids, info.kind, info.name, ClassSource.MANUAL)
            .also { transferPairService.rematch() }
    }

    /** Снимает ручную правку: категория снова по данным банка (или запомненному получателю). */
    @Transactional
    fun reset(id: Long) {
        val input = transactionRepository.findClassifierInput(id)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        val rule = input.merchantKey?.let { rulesByMerchant()[it] }
        reclassify(input, rule)
        transferPairService.rematch()
    }

    /** Забывает получателя: его операции по правилу возвращаются к данным банка. */
    @Transactional
    fun forget(merchantKey: String) {
        if (merchantRuleRepository.delete(merchantKey) == 0) return
        transactionRepository.findClassifierInputsByMerchant(merchantKey, ClassSource.RULE)
            .forEach { reclassify(it, rule = null) }
        transferPairService.rematch()
    }

    /**
     * Пересчитывает вид и категорию операций по сохранённым данным (у них поменялась своя карта на той
     * стороне или тип счёта) — кроме правленных вручную.
     * @return сколько операций поменяли вид или категорию
     */
    fun refresh(ids: Collection<Long>): Int {
        val rules = rulesByMerchant()
        var changed = 0
        for (input in transactionRepository.findClassifierInputs(ids)) {
            if (input.classSource == ClassSource.MANUAL) continue
            val cls = Classifier.classify(input.facts, input.merchantKey?.let { rules[it] })
            if (cls.kind != input.kind || cls.category != input.category || cls.source != input.classSource) {
                transactionRepository.updateClassification(listOf(input.id), cls.kind, cls.category, cls.source)
                changed++
            }
        }
        return changed
    }

    private fun reclassify(input: ClassifierInput, rule: MerchantRule?) {
        val cls = Classifier.classify(input.facts, rule)
        transactionRepository.updateClassification(listOf(input.id), cls.kind, cls.category, cls.source)
    }

    private fun requireCategory(category: String): CategoryInfo =
        Taxonomy.find(category)
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Неизвестная категория: $category")
}
