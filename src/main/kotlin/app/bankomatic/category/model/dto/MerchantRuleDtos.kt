package app.bankomatic.category.model.dto

import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * Запомненный получатель для страницы «Запомненные»: правило + что под него попадает — чтобы
 * было видно, ради чего оно живёт.
 */
data class MerchantRuleDto(
    val merchantKey: String,
    /** Как получатель называется в операциях (ключ — в нижнем регистре). */
    val name: String,
    val kind: String,
    val category: String?,
    val createdAt: LocalDateTime,
    val count: Int,
    /** Сумма операций по модулю, в рублях. */
    val amount: BigDecimal,
    val lastDate: LocalDateTime?
)

data class UpdateMerchantRuleRequest(val merchantKey: String, val category: String)
