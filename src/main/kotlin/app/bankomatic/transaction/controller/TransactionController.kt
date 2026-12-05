package app.bankomatic.transaction.controller

import app.bankomatic.transaction.model.dto.BulkClassifyRequest
import app.bankomatic.transaction.model.dto.ClassifyRequest
import app.bankomatic.transaction.model.dto.ClassifyResultDto
import app.bankomatic.transaction.model.dto.DeleteTransactionsRequest
import app.bankomatic.transaction.model.dto.TransactionDto
import app.bankomatic.transaction.model.dto.TransactionRawDto
import app.bankomatic.transaction.model.dto.TransactionSearchRequest
import app.bankomatic.transaction.model.dto.TransactionSearchResponse
import app.bankomatic.transaction.model.dto.UpdateNoteRequest
import app.bankomatic.transaction.service.TransactionService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/transactions")
class TransactionController(private val service: TransactionService) {

    @PostMapping("/search")
    fun search(@RequestBody request: TransactionSearchRequest): TransactionSearchResponse = service.search(request)

    @GetMapping("/{id}")
    fun row(@PathVariable id: Long): TransactionDto = service.row(id)

    /** Операция ровно в том виде, в каком её отдал банк, — для карточки по клику. */
    @GetMapping("/{id}/raw")
    fun raw(@PathVariable id: Long): TransactionRawDto = service.raw(id)

    @PatchMapping("/{id}/category")
    fun classify(@PathVariable id: Long, @RequestBody request: ClassifyRequest): ClassifyResultDto =
        service.classify(id, request.category, request.rememberMerchant)

    /** Вернуть категорию банка (или запомненного получателя) вместо ручной. */
    @DeleteMapping("/{id}/category")
    fun resetCategory(@PathVariable id: Long): ClassifyResultDto = service.resetClassification(id)

    @PatchMapping("/category/bulk")
    fun classifyBulk(@RequestBody request: BulkClassifyRequest): Map<String, Int> =
        mapOf("updated" to service.classifyBulk(request.ids, request.category))

    @PatchMapping("/{id}/note")
    fun updateNote(@PathVariable id: Long, @RequestBody request: UpdateNoteRequest): ResponseEntity<Void> {
        service.updateNote(id, request.note)
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping
    fun delete(@RequestBody request: DeleteTransactionsRequest): Map<String, Int> =
        mapOf("deleted" to service.delete(request.ids))
}
