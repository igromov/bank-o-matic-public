package app.bankomatic.stats.model.dto

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Запрос детекции регулярных платежей (подписки, связь, ЖКХ и т.п.).
 * Анализируются траты (списания вида EXPENSE) по получателям за период; дефолтный период задаёт сервис.
 */
data class RecurringRequest(
    val dateFrom: LocalDate? = null,
    val dateTo: LocalDate? = null,
    val bankIds: List<String>? = null
)

/** Один платёж получателю — сырьё для детектора периодичности. */
data class MerchantPayment(
    /** Нормализованный ключ получателя (lower/trim). */
    val merchantKey: String,
    val displayName: String,
    val category: String?,
    val dateTime: LocalDateTime,
    val amount: BigDecimal
)

data class RecurringItemDto(
    /** Ключ получателя — как у плиток и фильтра ленты. */
    val merchantKey: String,
    val name: String,
    val category: String?,
    /** Типичная (медианная) сумма одного платежа. */
    val amount: BigDecimal,
    /** Медианный интервал между платежами в днях. */
    val periodDays: Int,
    val count: Int,
    val firstDate: LocalDate,
    val lastDate: LocalDate,
    /** Ожидаемая дата следующего платежа (lastDate + periodDays). */
    val nextExpected: LocalDate,
    /** Оценка нагрузки в месяц: amount × 30.44 / periodDays. */
    val monthlyAmount: BigDecimal,
    /** false — платежи, судя по всему, прекратились (следующий сильно просрочен). */
    val active: Boolean
)

data class RecurringResponse(val items: List<RecurringItemDto>)
