package app.bankomatic.category.controller

import app.bankomatic.category.model.CategoryGroup
import app.bankomatic.category.model.dto.MerchantRuleDto
import app.bankomatic.category.model.dto.UpdateMerchantRuleRequest
import app.bankomatic.category.service.ClassificationService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api")
class CategoryController(private val service: ClassificationService) {

    /** Справочник: группы → категории, у каждой группы свой вид (трата/доход/перемещение). */
    @GetMapping("/categories")
    fun categories(): List<CategoryGroup> = service.groups()

    @GetMapping("/merchant-rules")
    fun merchantRules(): List<MerchantRuleDto> = service.rulesWithStats()

    @PutMapping("/merchant-rules")
    fun updateRule(@RequestBody request: UpdateMerchantRuleRequest): ResponseEntity<Void> {
        service.updateRule(request.merchantKey, request.category)
        return ResponseEntity.noContent().build()
    }

    /** Ключ — в query: в нём бывают слэши и прочие символы, неудобные для пути. */
    @DeleteMapping("/merchant-rules")
    fun forget(@RequestParam merchantKey: String): ResponseEntity<Void> {
        service.forget(merchantKey)
        return ResponseEntity.noContent().build()
    }
}
