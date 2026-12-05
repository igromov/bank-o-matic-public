package app.bankomatic.importer.service

import io.github.oshai.kotlinlogging.KotlinLogging
import app.bankomatic.account.model.Account
import app.bankomatic.account.model.AccountType
import app.bankomatic.account.service.AccountService
import app.bankomatic.card.model.Card
import app.bankomatic.card.service.CardMatcher
import app.bankomatic.card.service.CardService
import app.bankomatic.category.model.BankHint
import app.bankomatic.category.model.ClassSource
import app.bankomatic.category.model.Classification
import app.bankomatic.category.model.ClassifierFacts
import app.bankomatic.category.model.MerchantRule
import app.bankomatic.category.service.ClassificationService
import app.bankomatic.category.service.Classifier
import app.bankomatic.currency.service.CurrencyRates
import app.bankomatic.deposit.model.BankTerms
import app.bankomatic.deposit.model.InterestPayout
import app.bankomatic.deposit.service.DepositService
import app.bankomatic.importer.adapter.raiffeisen.RaiffeisenPdfAdapter
import app.bankomatic.importer.adapter.raiffeisen.RaiffeisenHistoryMerger
import app.bankomatic.importer.adapter.BankAdapter
import app.bankomatic.importer.adapter.ImportContext
import app.bankomatic.importer.model.ParsedAccount
import app.bankomatic.importer.model.ParsedBatch
import app.bankomatic.importer.model.ParsedOperation
import app.bankomatic.importer.model.ParsedTerms
import app.bankomatic.importer.model.accountTypes
import app.bankomatic.importer.model.dto.BalanceDto
import app.bankomatic.importer.model.dto.BankSyncDto
import app.bankomatic.importer.model.dto.ImportPreviewDto
import app.bankomatic.importer.model.dto.ImportResultDto
import app.bankomatic.importer.model.dto.PreviewOperationDto
import app.bankomatic.importer.model.dto.PreviewStatus
import app.bankomatic.importer.model.dto.TermsChangeDto
import app.bankomatic.shared.Direction
import app.bankomatic.shared.merchantKey
import app.bankomatic.transaction.model.BankFields
import app.bankomatic.transaction.model.ExistingTransaction
import app.bankomatic.transaction.pair.TransferPairService
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val log = KotlinLogging.logger {}

/**
 * Импорт JSON банка: банк определяется по содержимому, операции сверяются с базой по обоим id.
 *
 * Повторный импорт того же периода безопасен и полезен: банковские поля обновляются (банк мог
 * провести операцию или поменять ей категорию), а вид/категория пересчитываются — кроме
 * правленных вручную.
 *
 * Выгрузка расширением приносит ещё и список счетов банка: остатки (перезаписываются каждой
 * выгрузкой, рубли — по курсу ЦБ на дату снимка), условия вкладов и закрытые счета — те, что есть
 * в БД, но пропали из списка.
 */
@Service
class ImportService(
    private val adapters: List<BankAdapter>,
    private val raiffeisenPdf: RaiffeisenPdfAdapter,
    private val raiffeisenMerger: RaiffeisenHistoryMerger,
    private val objectMapper: ObjectMapper,
    private val accountService: AccountService,
    private val classificationService: ClassificationService,
    private val transactionRepository: TransactionRepository,
    private val transferPairService: TransferPairService,
    private val currencyRates: CurrencyRates,
    private val depositService: DepositService,
    private val cardService: CardService,
    @Value("\${app.timezone}") timezone: String
) {

    private val zone: ZoneId = ZoneId.of(timezone)

    fun preview(content: ByteArray): ImportPreviewDto {
        val (adapter, batch) = parse(content)
        val known = accountService.findByBank(adapter.bankId)
        val byExternal = known.associateBy { it.externalId }
        val plan = plan(adapter, batch, byExternal, cardService.preview(adapter.bankId, batch, byExternal))
        val at = exportMoment(batch)
        val incoming = plan.filter { it.status == PreviewStatus.NEW }.map { it.op }

        return ImportPreviewDto(
            bankId = adapter.bankId,
            bankLabel = adapter.label,
            dateFrom = batch.operations.minOfOrNull { it.dateTime }?.toLocalDate(),
            dateTo = batch.operations.maxOfOrNull { it.dateTime }?.toLocalDate(),
            newCount = plan.count { it.status == PreviewStatus.NEW },
            changedCount = plan.count { it.status == PreviewStatus.CHANGED },
            sameCount = plan.count { it.status == PreviewStatus.SAME },
            newAccounts = batch.accounts.filter { it.externalId !in byExternal }.map { it.name },
            closingAccounts = closing(batch, known).map { it.name },
            balances = batch.accounts.mapNotNull { acc ->
                val balance = acc.balance ?: return@mapNotNull null
                val previous = byExternal[acc.externalId]
                BalanceDto(
                    account = acc.name,
                    type = acc.type.name,
                    currency = acc.currency,
                    balance = balance,
                    creditLimit = acc.creditLimit,
                    previous = previous?.balance,
                    mismatch = previous?.let { mismatch(it, balance, at, incoming.filter { op -> op.accountExternalId == acc.externalId }) }
                )
            },
            terms = termChanges(batch, byExternal),
            skipped = batch.skipped,
            warnings = batch.warnings,
            operations = plan.map { it.toPreview() }.sortedByDescending { it.dateTime }
        )
    }

    @Transactional
    fun import(content: ByteArray): ImportResultDto {
        val (adapter, batch) = parse(content)
        val before = accountService.findByBank(adapter.bankId)
        val accounts = accountService.ensureAccounts(adapter.bankId, batch.accounts.map { it.toNewAccount() })
        cardService.save(adapter.bankId, batch, accounts)
        val plan = plan(adapter, batch, accounts, cardService.findAll())
        val now = LocalDateTime.now()

        var inserted = 0
        var updated = 0
        for (item in plan) {
            val bank = item.bank ?: error("Счёт ${item.op.accountExternalId} не заведён")
            when (item.status) {
                PreviewStatus.NEW -> {
                    transactionRepository.insert(adapter.bankId, bank, item.classification, item.op.raw, now)
                    inserted++
                }
                PreviewStatus.CHANGED -> {
                    val keep = item.existing!!.classSource == ClassSource.MANUAL
                    transactionRepository.updateBankFields(
                        item.existing.id, bank, item.classification.takeUnless { keep }, item.op.raw, now
                    )
                    updated++
                }
                PreviewStatus.SAME -> Unit
            }
        }
        val warnings = batch.warnings.toMutableList()
        val closed = closeAccounts(batch, before, accounts.values)
        val balances = writeBalances(batch, accounts, warnings)
        writeTerms(batch, accounts)
        // Новые карты могли сделать переводом себе операции, загруженные раньше (и другие банки).
        cardService.relink()
        // Новый банк или период могли дать встречные стороны переводам, загруженным раньше.
        transferPairService.rematch()
        log.info { "Импорт ${adapter.label}: +$inserted, обновлено $updated, без изменений ${plan.size - inserted - updated}, остатков $balances, закрыто ${closed.size}" }

        return ImportResultDto(
            bankId = adapter.bankId,
            bankLabel = adapter.label,
            dateFrom = batch.operations.minOfOrNull { it.dateTime }?.toLocalDate(),
            dateTo = batch.operations.maxOfOrNull { it.dateTime }?.toLocalDate(),
            inserted = inserted,
            updated = updated,
            unchanged = plan.size - inserted - updated,
            closedAccounts = closed.map { it.name },
            balances = balances,
            skipped = batch.skipped,
            warnings = warnings
        )
    }

    fun status(): List<BankSyncDto> {
        val lastOperations = transactionRepository.lastOperationDatesByBank()
        val accounts = accountService.findAll().groupBy { it.bankId }
        return (lastOperations.keys + accounts.keys).sorted().map { bankId ->
            BankSyncDto(
                bankId = bankId,
                lastOperation = lastOperations[bankId],
                balanceAt = accounts[bankId].orEmpty().mapNotNull { it.balanceAt }.maxOrNull(),
                active = accounts[bankId].orEmpty().any { it.closedOn == null }
            )
        }
    }

    private fun parse(content: ByteArray): Pair<BankAdapter, ParsedBatch> {
        if (content.take(5).toByteArray().contentEquals("%PDF-".toByteArray())) {
            val context = context(raiffeisenPdf.bankId)
            val batch = try {
                raiffeisenMerger.merge(raiffeisenPdf.parse(content, context), context, pdf = true)
            } catch (e: java.io.IOException) {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Не удалось прочитать PDF: ${e.message}", e)
            } catch (e: IllegalArgumentException) {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, e.message, e)
            } catch (e: IllegalStateException) {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, e.message, e)
            }
            return raiffeisenPdf to batch
        }
        val root: JsonNode = try {
            objectMapper.readTree(content)
        } catch (e: JacksonException) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Файл не похож на JSON: ${e.originalMessage}")
        }
        val adapter = adapters.firstOrNull { it.supports(root) }
            ?: throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Не узнаю банк по содержимому файла. Поддерживаются: ${adapters.joinToString { it.label }}"
            )
        // Переводы себе из БД нужны только адаптерам, которые учат по ним «кто я», — грузим лениво.
        val context = context(adapter.bankId)
        val batch = adapter.parse(root, context)
        return adapter to if (adapter.bankId == "raiffeisen") raiffeisenMerger.merge(batch, context, pdf = false) else batch
    }

    private fun context(bankId: String) = ImportContext(
        selfTransfers = lazy { transactionRepository.findRawByHint(bankId, BankHint.SELF) },
        knownAccounts = lazy { accountService.findByBank(bankId) },
        bankOperations = lazy { transactionRepository.findBankOperations(bankId) }
    )

    /**
     * Действующие счета банка, которые выгрузка со списком закроет: их нет в списке (или банк сам
     * отдал дату закрытия). Без списка закрывать нечем.
     */
    private fun closing(batch: ParsedBatch, known: Collection<Account>): List<Account> {
        if (!batch.accountList) return emptyList()
        val open = batch.accounts.filter { it.listed && it.closedOn == null }.map { it.externalId }.toSet()
        return known.filter { it.closedOn == null && it.externalId !in open }
    }

    /**
     * Закрытие по отсутствию в списке — датой последней операции счёта (у счёта без операций —
     * датой выгрузки). Дату закрытия от банка уже записал [AccountService.ensureAccounts].
     *
     * Выгрузка без списка (Т-Банк за старые годы идёт частями, список — только в самой свежей) может
     * завести счёт, которого банк давно не показывает: если список этого банка уже приходил, а
     * счёта в БД не было, — он закрыт.
     */
    private fun closeAccounts(batch: ParsedBatch, before: List<Account>, after: Collection<Account>): List<Account> {
        val toClose = if (batch.accountList) {
            closing(batch, after)
        } else {
            val existed = before.map { it.id }.toSet()
            if (before.any { it.balanceAt != null }) after.filter { it.id !in existed && it.closedOn == null } else emptyList()
        }
        if (toClose.isEmpty()) return emptyList()
        val lastDates = transactionRepository.lastOperationDates(toClose.map { it.id })
        val fallback = exportMoment(batch).toLocalDate()
        for (account in toClose) accountService.close(account.id, lastDates[account.id] ?: fallback)
        return toClose
    }

    /** Остатки из списка счетов, в рублях — по курсу ЦБ на дату выгрузки. Возвращает, сколько записано. */
    private fun writeBalances(batch: ParsedBatch, accounts: Map<String, Account>, warnings: MutableList<String>): Int {
        val at = exportMoment(batch)
        var written = 0
        for (parsed in batch.accounts) {
            val balance = parsed.balance ?: continue
            val account = accounts[parsed.externalId] ?: continue
            mismatch(account, balance, at, emptyList())?.let {
                warnings += "${account.name}: остаток банка расходится с операциями на ${it.stripTrailingZeros().toPlainString()} ${account.currency}"
            }
            val rate = currencyRates.rubPerUnit(account.currency, at.toLocalDate())
            if (rate == null) warnings += "Нет курса ЦБ для ${account.currency} на ${at.toLocalDate()}: остаток «${account.name}» без рублей"
            val rub = rate?.let { (balance * it).setScale(SCALE, RoundingMode.HALF_UP) }
            accountService.updateBalance(account.id, balance, rub, parsed.creditLimit, at)
            written++
        }
        return written
    }

    /** Условия вкладов от банка — перезаписываются каждой выгрузкой. */
    private fun writeTerms(batch: ParsedBatch, accounts: Map<String, Account>) {
        for (parsed in batch.accounts) {
            val terms = parsed.terms ?: continue
            val account = accounts[parsed.externalId] ?: continue
            depositService.saveBankTerms(account.id, terms.resolve(accounts))
        }
    }

    /** Чем условия вкладов из файла отличаются от сохранённых — по-человечески. */
    private fun termChanges(batch: ParsedBatch, known: Map<String, Account>): List<TermsChangeDto> {
        val stored = depositService.bankTerms()
        val names = known.values.associate { it.id to it.name }
        return batch.accounts.mapNotNull { parsed ->
            val terms = parsed.terms?.resolve(known) ?: return@mapNotNull null
            val old = known[parsed.externalId]?.let { stored[it.id] }
            describeTerms(old, terms, names).takeIf { it.isNotEmpty() }?.let { TermsChangeDto(parsed.name, it) }
        }
    }

    private fun describeTerms(old: BankTerms?, new: BankTerms, names: Map<Long, String>): List<String> = buildList {
        fun <T> change(label: String, before: T?, after: T?, same: (T, T) -> Boolean = { a, b -> a == b }, show: (T) -> String) {
            if (after == null || before != null && same(before, after)) return
            add(if (before == null) "$label ${show(after)}" else "$label ${show(before)} → ${show(after)}")
        }
        val sameNumber = { a: BigDecimal, b: BigDecimal -> a.compareTo(b) == 0 }
        val percent = { v: BigDecimal -> "${v.stripTrailingZeros().toPlainString().replace('.', ',')} %" }
        val date = { d: LocalDate -> d.format(DATE) }
        change("ставка", old?.rate, new.rate, sameNumber, percent)
        change("начало срока", old?.openedOn, new.openedOn, show = date)
        change("окончание", old?.endsOn, new.endsOn, show = date)
        change("капитализация", old?.capitalization, new.capitalization) { if (it) "да" else "нет" }
        change("выплата процентов", old?.payout, new.payout) {
            when (it) {
                InterestPayout.MONTHLY -> "ежемесячно"
                InterestPayout.END -> "в конце срока"
                InterestPayout.OTHER -> "по-другому"
            }
        }
        change("проценты на", old?.payoutAccountId, new.payoutAccountId) { names[it] ?: "другой счёт" }
    }

    private fun ParsedTerms.resolve(accounts: Map<String, Account>) = BankTerms(
        rate = rate,
        openedOn = openedOn,
        endsOn = endsOn,
        capitalization = capitalization,
        payout = payout,
        payoutAccountId = payoutAccountExternalId?.let { accounts[it]?.id },
        interest = interest
    )

    /**
     * Сверка снимков: прошлый остаток + операции после него (в БД и [incoming] из файла) должны дать
     * новый. Расхождение — пропущенные операции или ещё не проведённые (банк считает остаток с ними).
     */
    private fun mismatch(account: Account, balance: BigDecimal, at: LocalDateTime, incoming: List<ParsedOperation>): BigDecimal? {
        val previous = account.balance ?: return null
        val since = account.balanceAt ?: return null
        if (!at.isAfter(since)) return null
        val fromFile = incoming.filter { it.dateTime.isAfter(since) && !it.dateTime.isAfter(at) }
            .sumOf { if (it.direction == Direction.CREDIT) it.amount else it.amount.negate() }
        val expected = previous + transactionRepository.accountMovement(account.id, since, at) + fromFile
        return (balance - expected).takeIf { it.abs() >= CENT }
    }

    /** Момент выгрузки в поясе приложения; у файлов без него — сейчас. */
    private fun exportMoment(batch: ParsedBatch): LocalDateTime =
        batch.exportedAt?.let { LocalDateTime.ofInstant(it, zone) } ?: LocalDateTime.now(zone)

    private fun ParsedAccount.toNewAccount() = AccountService.NewAccount(
        externalId = externalId,
        name = name,
        currency = currency,
        type = type,
        openedOn = openedOn,
        closedOn = closedOn,
        fromBankList = listed
    )

    private class PlanItem(
        val op: ParsedOperation,
        /** null — счёта ещё нет (только в превью: при импорте счета заводятся заранее). */
        val bank: BankFields?,
        val existing: ExistingTransaction?,
        val status: PreviewStatus,
        val classification: Classification
    )

    /**
     * Что будет с каждой операцией файла. [accounts] — уже заведённые счета банка; в превью операции
     * на новых счетах — заведомо новые. [cards] — карты после этого файла.
     *
     * Сохранённая операция, у которой банковские поля те же, но вид или категория по нынешним правилам
     * другие (новый тип счёта, своя карта, поправленный код), — тоже «изменится»: повторный импорт
     * догоняет базу до кода. Правленные вручную не трогаются.
     */
    private fun plan(
        adapter: BankAdapter,
        batch: ParsedBatch,
        accounts: Map<String, Account>,
        cards: List<Card>
    ): List<PlanItem> {
        // Один и тот же id в файле дважды — берём последнюю версию.
        val operations = batch.operations.associateBy { it.externalId }.values
        val keys = operations.flatMap { listOfNotNull(it.externalId, it.authId) }.toSet()
        val existing = transactionRepository.findExisting(adapter.bankId, keys)
        val byExternal = existing.associateBy { it.bank.externalId }
        // Строка, которая есть в файле под своим id, — отдельная операция, а не прежняя версия другой.
        val fileIds = operations.map { it.externalId }.toSet()
        val byAuth = existing.filter { it.bank.authId != null && it.bank.externalId !in fileIds }.groupBy { it.bank.authId!! }
        val claimed = mutableSetOf<Long>()
        val rules = classificationService.rulesByMerchant()
        val types = batch.accountTypes(accounts)

        return operations.map { op ->
            // Пока операция не проведена, банк может отдавать её под id авторизации — ищем по обоим.
            // Но один id авторизации бывает и у разных операций: у Т-Банка возврат несёт id авторизации
            // покупки, заказ списывается частями. Поэтому прежняя версия — с тем же направлением и
            // суммой, и одна строка — только одной операции файла.
            val match = byExternal[op.externalId]
                ?: (listOfNotNull(op.authId?.let { byExternal[it] }?.takeIf { it.bank.externalId !in fileIds }) +
                    op.authId?.let { byAuth[it] }.orEmpty() + byAuth[op.externalId].orEmpty())
                    .firstOrNull { it.id !in claimed && it.bank.direction == op.direction && it.bank.amount.compareTo(op.amount) == 0 }
            match?.let { claimed += it.id }
            val bank = accounts[op.accountExternalId]?.let { op.toBankFields(it.id, op.interestAccountExternalId?.let { id -> accounts[id]?.id }) }
            val classification = classify(op, types, cards, rules)
            val status = when {
                match == null -> PreviewStatus.NEW
                bank == match.bank && !match.reclassifiedBy(classification) -> PreviewStatus.SAME
                else -> PreviewStatus.CHANGED
            }
            PlanItem(op, bank, match, status, classification)
        }
    }

    private fun classify(
        op: ParsedOperation,
        types: Map<String, AccountType>,
        cards: List<Card>,
        rules: Map<String, MerchantRule>
    ): Classification {
        val facts = ClassifierFacts(
            direction = op.direction,
            bankCategory = op.bankCategory,
            bankHint = op.bankHint,
            accountType = types[op.accountExternalId] ?: AccountType.CURRENT,
            counterpartyAccountType = op.counterpartyAccount?.let { types[it] },
            ownCard = CardMatcher.ownCard(op.counterpartyCard, cards) != null
        )
        return Classifier.classify(facts, merchantKey(op.merchant)?.let { rules[it] })
    }

    /** Вид или категория по нынешним правилам не те, что сохранены (ручную правку не трогаем). */
    private fun ExistingTransaction.reclassifiedBy(cls: Classification): Boolean =
        classSource != ClassSource.MANUAL && (kind != cls.kind || category != cls.category || classSource != cls.source)

    private fun ParsedOperation.toBankFields(accountId: Long, interestAccountId: Long?) = BankFields(
        accountId = accountId,
        externalId = externalId,
        authId = authId,
        dateTime = dateTime,
        direction = direction,
        amount = amount.setScale(SCALE, RoundingMode.HALF_UP),
        currency = currency,
        amountRub = amountRub.setScale(SCALE, RoundingMode.HALF_UP),
        merchant = merchant,
        merchantKey = merchantKey(merchant),
        description = description,
        mcc = mcc,
        bankCategory = bankCategory,
        bankHint = bankHint,
        counterpartyBank = counterpartyBank,
        interestAccountId = interestAccountId,
        card = card,
        counterpartyCard = counterpartyCard,
        counterpartyAccount = counterpartyAccount
    )

    private fun PlanItem.toPreview(): PreviewOperationDto {
        // У правленной вручную операции категория останется прежней — превью не должно врать.
        val manual = existing?.takeIf { it.classSource == ClassSource.MANUAL }
        return PreviewOperationDto(
            externalId = op.externalId,
            dateTime = op.dateTime,
            direction = op.direction.name,
            amount = op.amount,
            currency = op.currency,
            amountRub = op.amountRub,
            merchant = op.merchant,
            description = op.description,
            bankCategory = op.bankCategory,
            kind = (manual?.kind ?: classification.kind).name,
            category = if (manual != null) manual.category else classification.category,
            status = status,
            changes = if (status == PreviewStatus.CHANGED && bank != null && existing != null) {
                describeChanges(existing.bank, bank) + listOfNotNull(
                    existing.takeIf { it.reclassifiedBy(classification) }
                        ?.let { "категория: ${it.category ?: "—"} → ${classification.category ?: "—"}" }
                )
            } else emptyList()
        )
    }

    /**
     * Чем новая версия операции отличается от сохранённой. Чаще всего это смена id: пока операция
     * не проведена, банк отдаёт её под id авторизации, после проведения — под постоянным.
     */
    private fun describeChanges(old: BankFields, new: BankFields): List<String> = buildList {
        fun money(v: BigDecimal) = v.stripTrailingZeros().toPlainString()
        if (old.externalId != new.externalId || old.authId != new.authId) add("банк провёл операцию")
        if (old.accountId != new.accountId) add("счёт")
        if (old.dateTime != new.dateTime) add("время")
        if (old.direction != new.direction) add("направление")
        if (old.amount.compareTo(new.amount) != 0 || old.currency != new.currency) {
            add("сумма ${money(old.amount)} → ${money(new.amount)} ${new.currency}")
        } else if (old.amountRub.compareTo(new.amountRub) != 0) {
            add("в рублях ${money(old.amountRub)} → ${money(new.amountRub)}")
        }
        if (old.merchant != new.merchant) add("получатель: ${old.merchant ?: "—"} → ${new.merchant ?: "—"}")
        if (old.description != new.description) add("описание")
        if (old.bankCategory != new.bankCategory) add("категория банка: ${old.bankCategory ?: "—"} → ${new.bankCategory ?: "—"}")
        if (old.mcc != new.mcc) add("MCC")
        if (old.bankHint != new.bankHint || old.counterpartyBank != new.counterpartyBank) add("признак перевода себе")
        if (old.interestAccountId != new.interestAccountId) add("проценты по другому вкладу")
        if (old.card != new.card || old.counterpartyCard != new.counterpartyCard) add("карта")
        if (old.counterpartyAccount != new.counterpartyAccount) add("счёт на той стороне")
    }

    private companion object {
        const val SCALE = 4
        val CENT = BigDecimal("0.01")
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }
}
