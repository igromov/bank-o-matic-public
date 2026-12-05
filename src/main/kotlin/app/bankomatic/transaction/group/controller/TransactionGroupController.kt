package app.bankomatic.transaction.group.controller

import app.bankomatic.transaction.group.model.dto.CreateGroupRequest
import app.bankomatic.transaction.group.model.dto.GroupDetailDto
import app.bankomatic.transaction.group.model.dto.SplitSuggestionDto
import app.bankomatic.transaction.group.model.dto.TransactionGroupDto
import app.bankomatic.transaction.group.service.TransactionGroupService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/groups")
class TransactionGroupController(private val service: TransactionGroupService) {

    @PostMapping
    fun create(@RequestBody request: CreateGroupRequest): ResponseEntity<TransactionGroupDto> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(service.create(request.transactionIds, request.category, request.note))

    /** Помощник сплита: кандидаты в сплит вокруг траты. */
    @GetMapping("/suggest/{transactionId}")
    fun suggest(@PathVariable transactionId: Long): SplitSuggestionDto = service.suggest(transactionId)

    @GetMapping("/{id}")
    fun detail(@PathVariable id: Long): GroupDetailDto = service.detail(id)

    @DeleteMapping("/{id}")
    fun delete(@PathVariable id: Long): ResponseEntity<Void> {
        service.delete(id)
        return ResponseEntity.noContent().build()
    }
}
