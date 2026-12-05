package app.bankomatic.account.service

import app.bankomatic.account.model.Account
import app.bankomatic.account.model.AccountType
import app.bankomatic.account.model.dto.AccountDto
import app.bankomatic.account.repository.AccountRepository
import app.bankomatic.shared.Banks
import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

@Service
class AccountService(
    private val repository: AccountRepository,
    private val transactionRepository: TransactionRepository
) {

    fun findAll(): List<Account> = repository.findAll()

    /** Счета с остатком от банка и посчитанным по операциям. */
    fun overview(): List<AccountDto> {
        val accounts = repository.findAll()
        val ids = accounts.map { it.id }
        val sums = transactionRepository.balancesByAccount()
        val lastDates = transactionRepository.lastOperationDates(ids)
        return accounts.map {
            AccountDto(
                id = it.id,
                bankId = it.bankId,
                bankLabel = Banks.label(it.bankId),
                name = it.name,
                currency = it.currency,
                type = it.type.name,
                openedOn = it.openedOn,
                closedOn = it.closedOn,
                balance = it.balance,
                balanceRub = it.balanceRub,
                creditLimit = it.creditLimit,
                balanceAt = it.balanceAt,
                computedBalance = sums[it.id] ?: BigDecimal.ZERO,
                lastOperation = lastDates[it.id]
            )
        }
    }

    fun findByBank(bankId: String): List<Account> = repository.findByBank(bankId)

    fun bankIds(): List<String> = repository.distinctBankIds()

    /**
     * Счета банка по внешнему id; недостающие заводятся. Импорт зовёт это до вставки операций —
     * им нужен account_id.
     *
     * [NewAccount.fromBankList] — счёт пришёл из списка счетов банка: название, тип и даты берутся
     * из него. Иначе счёт угадан по операциям (Яндекс, Озон, старые годы Т-Банка без списка) — тогда
     * существующий не трогаем, разве что стало видно, что он вклад (банк положил на него
     * «Пополнение вклада»); обратно в CURRENT не откатываем: в коротком файле может просто не
     * оказаться операций, по которым вклад узнаётся.
     */
    fun ensureAccounts(bankId: String, accounts: List<NewAccount>): Map<String, Account> {
        val existing = repository.findByBank(bankId).associateBy { it.externalId }.toMutableMap()
        for (account in accounts) {
            val current = existing[account.externalId]
            existing[account.externalId] = when {
                current == null -> repository.insert(
                    bankId, account.externalId, account.name, account.currency, account.type,
                    account.openedOn, account.closedOn
                )
                account.fromBankList -> {
                    repository.updateFromBank(current.id, account.name, account.type, account.openedOn, account.closedOn)
                    current.copy(
                        name = account.name, type = account.type,
                        openedOn = account.openedOn, closedOn = account.closedOn
                    )
                }
                current.type == AccountType.CURRENT && account.type != AccountType.CURRENT -> {
                    repository.updateTypeAndName(current.id, account.type, account.name)
                    current.copy(type = account.type, name = account.name)
                }
                else -> current
            }
        }
        return existing
    }

    fun close(accountId: Long, closedOn: LocalDate) {
        repository.close(accountId, closedOn)
    }

    /**
     * Закрыть счёт руками — у банков, которые списка счетов не отдают (Озон, Яндекс), иначе его не
     * закрыть. Дата — последняя операция счёта (без операций — сегодня). У банка со списком следующая
     * выгрузка поставит то, что говорит банк.
     */
    @Transactional
    fun setClosed(accountId: Long, closed: Boolean): AccountDto {
        repository.findAll().find { it.id == accountId } ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        val closedOn = if (closed) transactionRepository.lastOperationDates(listOf(accountId))[accountId] ?: LocalDate.now() else null
        repository.close(accountId, closedOn)
        return overview().first { it.id == accountId }
    }

    fun updateBalance(accountId: Long, balance: BigDecimal, balanceRub: BigDecimal?, creditLimit: BigDecimal?, at: LocalDateTime) {
        repository.updateBalance(accountId, balance, balanceRub, creditLimit, at)
    }

    /** Счета банка, которых ещё нет в БД, — для превью импорта. */
    fun unknownExternalIds(bankId: String, externalIds: Collection<String>): List<String> {
        val known = repository.findByBank(bankId).map { it.externalId }.toSet()
        return externalIds.filter { it !in known }
    }

    data class NewAccount(
        val externalId: String,
        val name: String,
        val currency: String,
        val type: AccountType,
        val openedOn: LocalDate? = null,
        val closedOn: LocalDate? = null,
        val fromBankList: Boolean = false
    )
}
