package app.bankomatic.deposit.service

import app.bankomatic.account.model.Account
import app.bankomatic.account.model.AccountType
import app.bankomatic.account.service.AccountService
import app.bankomatic.category.model.Taxonomy
import app.bankomatic.deposit.model.BankTerms
import app.bankomatic.deposit.model.DepositTerms
import app.bankomatic.deposit.model.InterestPayout
import app.bankomatic.deposit.model.dto.BankDepositsDto
import app.bankomatic.deposit.model.dto.BankTermsDto
import app.bankomatic.deposit.model.dto.DepositDto
import app.bankomatic.deposit.model.dto.DepositTermsRequest
import app.bankomatic.deposit.model.dto.DepositsResponse
import app.bankomatic.deposit.model.dto.UnlinkedOperationDto
import app.bankomatic.deposit.model.dto.YearAmountDto
import app.bankomatic.deposit.repository.DepositRepository
import app.bankomatic.shared.Banks
import app.bankomatic.transaction.repository.AccountOperation
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * Вклады и накопительные: счета типа DEPOSIT и SAVING заводятся импортом сами, остаток, ставка и
 * проценты считаются из их операций ([DepositCalculator]). Условия от банка ([BankTerms]) пишет
 * импорт; срок, ставку и прочее можно поправить руками ([DepositTerms]). Действует ручное > банк >
 * вычисленное.
 */
@Service
class DepositService(
    private val accountService: AccountService,
    private val depositRepository: DepositRepository,
    private val transactionRepository: TransactionRepository
) {

    fun deposits(today: LocalDate = LocalDate.now()): DepositsResponse {
        val accounts = accountService.findAll()
        val names = accounts.associate { it.id to it.name }
        val deposits = accounts.filter { it.type == AccountType.DEPOSIT || it.type == AccountType.SAVING }
        val ids = deposits.map { it.id }
        val terms = depositRepository.findAll().associateBy { it.accountId }
        val bankTerms = depositRepository.findBankTerms()
        val operations = transactionRepository.findAccountOperations(ids).groupBy { it.accountId }
        val elsewhere = transactionRepository.findInterestPaidElsewhere(ids).groupBy { it.interestAccountId!! }

        val dtos = deposits.mapNotNull { account ->
            toDto(
                account, operations[account.id].orEmpty(), elsewhere[account.id].orEmpty(),
                terms[account.id], bankTerms[account.id], names, today
            )
        }.sortedWith(compareBy<DepositDto> { it.closed }.thenBy(nullsLast()) { it.endsOn }.thenBy { it.name })

        // Пополнение/закрытие без встречной стороны — вклад, которого нет в данных.
        val current = accounts.filter { it.type != AccountType.DEPOSIT }.map { it.id }
        val unlinked = transactionRepository.findUnpaired(current, Taxonomy.DEPOSITS).map {
            UnlinkedOperationDto(it.id, it.dateTime.toLocalDate(), it.direction.name, it.amount, it.description)
        }

        return DepositsResponse(
            deposits = dtos.filter { it.type == AccountType.DEPOSIT.name },
            savings = dtos.filter { it.type == AccountType.SAVING.name },
            banks = insured(accounts, dtos),
            insuranceLimit = INSURANCE_LIMIT,
            interestByYear = transactionRepository.sumByYear(Taxonomy.INTEREST)
                .map { (year, amount) -> YearAmountDto(year, amount) }
                .sortedByDescending { it.year },
            unlinked = unlinked
        )
    }

    /** Условия от банка из выгрузки — пишет импорт; ручные поля не трогаются. */
    @Transactional
    fun saveBankTerms(accountId: Long, terms: BankTerms) {
        depositRepository.upsertBankTerms(accountId, terms, LocalDateTime.now())
    }

    fun bankTerms(): Map<Long, BankTerms> = depositRepository.findBankTerms()

    @Transactional
    fun updateTerms(accountId: Long, request: DepositTermsRequest) {
        val account = accountService.findAll().find { it.id == accountId }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        if (account.type != AccountType.DEPOSIT && account.type != AccountType.SAVING)
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "${account.name} — не вклад")
        if (request.rate != null && request.rate.signum() < 0)
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Ставка не может быть отрицательной")
        val terms = DepositTerms(
            accountId = accountId,
            rate = request.rate?.setScale(3, RoundingMode.HALF_UP),
            openedOn = request.openedOn,
            endsOn = request.endsOn,
            capitalization = request.capitalization,
            note = request.note?.trim()?.takeIf { it.isNotEmpty() }
        )
        depositRepository.upsert(terms, LocalDateTime.now())
    }

    /**
     * Деньги по банкам против лимита АСВ. Где банк отдаёт остатки — все открытые счета (валютные по
     * курсу ЦБ на дату выгрузки, долг по кредитке не вычитается) плюс вклады без остатка от банка;
     * иначе — рублёвые вклады и накопительные по операциям, как раньше.
     */
    private fun insured(accounts: List<Account>, dtos: List<DepositDto>): List<BankDepositsDto> {
        val savings = dtos.filter { !it.closed && it.currency == RUB }.associateBy { it.accountId }
        val depositIds = dtos.filter { !it.closed }.map { it.accountId }.toSet()
        return accounts.filter { it.closedOn == null }.groupBy { it.bankId }.mapNotNull { (bankId, list) ->
            val fromBalances = list.any { it.balanceRub != null }
            val parts = list.mapNotNull { account ->
                val amount = if (fromBalances && account.balanceRub != null) account.balanceRub
                else savings[account.id]?.balance
                amount?.takeIf { it.signum() > 0 }?.let { account.id to it }
            }
            if (parts.isEmpty()) return@mapNotNull null
            BankDepositsDto(
                bankId = bankId,
                label = Banks.label(bankId),
                amount = parts.fold(BigDecimal.ZERO) { acc, (_, a) -> acc + a },
                deposits = parts.filter { (id, _) -> id in depositIds }.fold(BigDecimal.ZERO) { acc, (_, a) -> acc + a },
                count = parts.size,
                fromBalances = fromBalances
            )
        }.sortedByDescending { it.amount }
    }

    private fun toDto(
        account: Account,
        ops: List<AccountOperation>,
        elsewhere: List<AccountOperation>,
        terms: DepositTerms?,
        bank: BankTerms?,
        names: Map<Long, String>,
        today: LocalDate
    ): DepositDto? {
        // Проценты чужого вклада, пришедшие на этот счёт, — не его проценты, а просто зачисление.
        val facts = DepositCalculator.facts(
            ops.map { DepositOperation(it.dateTime.toLocalDate(), it.direction, it.amount, it.isInterest() && it.interestAccountId == null) } +
                elsewhere.map { DepositOperation(it.dateTime.toLocalDate(), it.direction, it.amount, interest = true, elsewhere = true) }
        ) ?: account.balance?.let { DepositCalculator.empty(account.openedOn ?: today) } ?: return null
        val saving = account.type == AccountType.SAVING
        // У накопительного вычисленная ставка врёт: БСПБ платит на минимальный остаток за месяц.
        val rateAuto = if (saving) null else facts.ratePeriods.lastOrNull()?.rate
        val rate = terms?.rate ?: bank?.rate ?: rateAuto
        val termStart = terms?.openedOn ?: bank?.openedOn ?: facts.termStart
        val capitalization = terms?.capitalization ?: bank?.capitalization ?: facts.capitalized
        val endsOn = if (saving) null else terms?.endsOn ?: bank?.endsOn
        val balance = account.balance ?: facts.balance
        // Закрытие — по списку счетов банка; у банков без списка (Яндекс, Озон) — по нулевому остатку.
        val closed = account.closedOn != null || account.balance == null && facts.closed
        val endOfTerm = bank?.payout == InterestPayout.END
        // Последняя выплата; начисления, которых не видно (уходят на карту, не загружены), — раз в
        // месяц от начала срока до сегодня: прогноз — про будущее.
        val paid = maxOf(facts.lastInterestDate ?: termStart, termStart)
        var months = 0L
        while (!endOfTerm && paid.plusMonths(months + 1) <= today) months++
        val forecast = if (saving || closed || rate == null) null else DepositCalculator.forecast(
            balance = balance,
            rate = rate,
            lastPayment = paid.plusMonths(months),
            endsOn = endsOn,
            capitalization = capitalization ?: false,
            endOfTerm = endOfTerm
        )
        return DepositDto(
            accountId = account.id,
            type = account.type.name,
            bankId = account.bankId,
            bankLabel = Banks.label(account.bankId),
            name = account.name,
            currency = account.currency,
            balance = balance,
            closed = closed,
            closedOn = account.closedOn,
            firstDate = facts.firstDate,
            lastDate = facts.lastDate,
            termStart = termStart,
            termStartAuto = facts.termStart,
            rate = rate,
            rateAuto = rateAuto,
            ratePeriods = if (saving) emptyList() else facts.ratePeriods,
            capitalization = capitalization,
            capitalizationAuto = facts.capitalized,
            interestTotal = facts.interestTotal,
            interestThisYear = facts.interestByYear[today.year] ?: BigDecimal.ZERO,
            lastInterestDate = facts.lastInterestDate,
            endsOn = endsOn,
            daysLeft = endsOn?.let { ChronoUnit.DAYS.between(today, it) },
            forecast = forecast,
            note = terms?.note,
            manual = DepositTermsRequest(terms?.rate, terms?.openedOn, terms?.endsOn, terms?.capitalization, terms?.note),
            bank = bank?.let {
                BankTermsDto(
                    rate = it.rate,
                    openedOn = it.openedOn,
                    endsOn = it.endsOn,
                    capitalization = it.capitalization,
                    payout = it.payout?.name,
                    payoutAccount = it.payoutAccountId?.let { id -> names[id] },
                    interest = it.interest
                )
            }
        )
    }

    private fun AccountOperation.isInterest() = category == Taxonomy.INTEREST

    private companion object {
        const val RUB = "RUB"
        val INSURANCE_LIMIT = BigDecimal(1_400_000)
    }
}
