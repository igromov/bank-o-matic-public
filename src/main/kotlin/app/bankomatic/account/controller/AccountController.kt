package app.bankomatic.account.controller

import app.bankomatic.account.model.dto.AccountClosedRequest
import app.bankomatic.account.model.dto.AccountDto
import app.bankomatic.account.service.AccountService
import app.bankomatic.account.service.AccountHistoryService
import app.bankomatic.account.service.BalanceHistoryPoint
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.http.HttpStatus
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate

@RestController
@RequestMapping("/api/accounts")
class AccountController(private val service: AccountService, private val history: AccountHistoryService) {

    /** Все счета с остатками — страница «Счета». */
    @GetMapping
    fun list(): List<AccountDto> = service.overview()

    @GetMapping("/history")
    fun history(
        @RequestParam(defaultValue = "12") months: Long,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?
    ): List<BalanceHistoryPoint> {
        if (months !in 0L..60L) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "months: 0–60")
        if ((from == null) != (to == null) || (from != null && to != null && from.isAfter(to))) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Укажите корректные даты начала и конца периода")
        }
        return history.daily(months, from, to)
    }

    /** Закрыть счёт руками или открыть обратно. */
    @PatchMapping("/{id}/closed")
    fun setClosed(@PathVariable id: Long, @RequestBody request: AccountClosedRequest): AccountDto =
        service.setClosed(id, request.closed)

    /** Банки, по которым есть данные — для фильтра «банк». */
    @GetMapping("/banks")
    fun banks(): List<String> = service.bankIds()
}
