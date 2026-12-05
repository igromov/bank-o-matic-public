package app.bankomatic.deposit.controller

import app.bankomatic.deposit.model.dto.DepositTermsRequest
import app.bankomatic.deposit.model.dto.DepositsResponse
import app.bankomatic.deposit.service.DepositService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/deposits")
class DepositController(private val service: DepositService) {

    @GetMapping
    fun list(): DepositsResponse = service.deposits()

    /** Ручные условия вклада целиком; null в поле — снять. */
    @PutMapping("/{accountId}")
    fun updateTerms(@PathVariable accountId: Long, @RequestBody request: DepositTermsRequest): DepositsResponse {
        service.updateTerms(accountId, request)
        return service.deposits()
    }
}
