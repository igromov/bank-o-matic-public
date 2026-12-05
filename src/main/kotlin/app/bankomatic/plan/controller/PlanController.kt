package app.bankomatic.plan.controller

import app.bankomatic.plan.model.dto.AheadResponse
import app.bankomatic.plan.model.dto.PlanCreatedResponse
import app.bankomatic.plan.model.dto.PlanIdsRequest
import app.bankomatic.plan.model.dto.PlanLinkRequest
import app.bankomatic.plan.model.dto.PlanLinkResult
import app.bankomatic.plan.model.dto.PlanMonthRequest
import app.bankomatic.plan.model.dto.PlanOptionDto
import app.bankomatic.plan.model.dto.PlanPaidRequest
import app.bankomatic.plan.model.dto.PlanRequest
import app.bankomatic.plan.service.PlanService
import app.bankomatic.transaction.model.dto.TransactionDto
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/plans")
class PlanController(private val service: PlanService) {

    /** Блок «Впереди»: текущий месяц и пара следующих, просроченное, справка. */
    @GetMapping("/ahead")
    fun ahead(): AheadResponse = service.ahead()

    /** Планы для выбора «В план…». */
    @GetMapping("/options")
    fun options(): List<PlanOptionDto> = service.options()

    @PostMapping
    fun create(@RequestBody request: PlanRequest): PlanCreatedResponse {
        val plan = service.create(request)
        return PlanCreatedResponse(plan.id, service.ahead())
    }

    @PutMapping("/{id}")
    fun update(@PathVariable id: Long, @RequestBody request: PlanRequest): AheadResponse {
        service.update(id, request)
        return service.ahead()
    }

    @DeleteMapping("/{id}")
    fun delete(@PathVariable id: Long): AheadResponse {
        service.delete(id)
        return service.ahead()
    }

    @PostMapping("/{id}/close")
    fun close(@PathVariable id: Long): AheadResponse {
        service.setClosed(id, true)
        return service.ahead()
    }

    @PostMapping("/{id}/reopen")
    fun reopen(@PathVariable id: Long): AheadResponse {
        service.setClosed(id, false)
        return service.ahead()
    }

    /** Перенести разовую трату на другой месяц. */
    @PatchMapping("/{id}/month")
    fun move(@PathVariable id: Long, @RequestBody request: PlanMonthRequest): AheadResponse {
        service.moveToMonth(id, request.month)
        return service.ahead()
    }

    /** Отметить месяц ежемесячного платежа оплаченным / неоплаченным. */
    @PutMapping("/{id}/months/{month}/paid")
    fun paid(@PathVariable id: Long, @PathVariable month: String, @RequestBody request: PlanPaidRequest): AheadResponse {
        service.setPaid(id, month, request.paid)
        return service.ahead()
    }

    /** Привязать операции к плану или снять тег (planId = null). */
    @PostMapping("/link")
    fun link(@RequestBody request: PlanLinkRequest): PlanLinkResult = service.link(request.planId, request.ids)

    @GetMapping("/{id}/transactions")
    fun linked(@PathVariable id: Long): List<TransactionDto> = service.linkedRows(id)

    /** Состав плана целиком: выбранные привязываются, остальные освобождаются. */
    @PutMapping("/{id}/transactions")
    fun replaceLinked(@PathVariable id: Long, @RequestBody request: PlanIdsRequest): PlanLinkResult =
        service.replaceLinked(id, request.ids)
}
