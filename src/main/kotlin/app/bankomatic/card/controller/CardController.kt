package app.bankomatic.card.controller

import app.bankomatic.card.model.dto.BankOptionDto
import app.bankomatic.card.model.dto.CardDto
import app.bankomatic.card.model.dto.MarkCardRequest
import app.bankomatic.card.service.CardService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/cards")
class CardController(private val service: CardService) {

    /** Все карты — страница «Счета» раскладывает их по счетам. */
    @GetMapping
    fun list(): List<CardDto> = service.list()

    /** «Это моя карта» — карта другого банка с той стороны перевода. */
    @PostMapping
    fun markMine(@RequestBody request: MarkCardRequest): CardDto = service.markMine(request.mask, request.bankId)

    /** Убрать карту, отмеченную руками. */
    @DeleteMapping("/{id}")
    fun delete(@PathVariable id: Long): ResponseEntity<Void> {
        service.delete(id)
        return ResponseEntity.noContent().build()
    }

    /** Банки справочника — выбор банка карты. */
    @GetMapping("/banks")
    fun banks(): List<BankOptionDto> = service.banks()
}
