package app.bankomatic.account.model.dto

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** Счёт для страницы «Счета». */
data class AccountDto(
    val id: Long,
    val bankId: String,
    val bankLabel: String,
    val name: String,
    val currency: String,
    val type: String,
    val openedOn: LocalDate?,
    val closedOn: LocalDate?,
    /** Остаток от банка (последняя выгрузка со списком счетов); null — банк остатков не отдаёт. */
    val balance: BigDecimal?,
    val balanceRub: BigDecimal?,
    val creditLimit: BigDecimal?,
    val balanceAt: LocalDateTime?,
    /**
     * Сумма всех операций счёта в его валюте. Без остатка от банка это единственная оценка —
     * верная, если загружена вся история счёта (у Яндекса и Озона так и есть).
     */
    val computedBalance: BigDecimal,
    val lastOperation: LocalDate?
)

data class AccountClosedRequest(val closed: Boolean)
