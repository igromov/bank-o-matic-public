package app.bankomatic.stats.model.dto

import java.math.BigDecimal
import java.time.LocalDate

/**
 * Карта плиток «категория → получатель» за окно [dateFrom, dateTo] целиком, без разреза по
 * времени.
 */
data class TreemapRequest(
    val dateFrom: LocalDate? = null,
    val dateTo: LocalDate? = null,
    val bankIds: List<String>? = null,
    /** EXPENSE (по умолчанию) или INCOME. Нетто у плиток нет: площадь беззнаковая. */
    val flow: Flow = Flow.EXPENSE
)

/**
 * Лист карты — пара (категория, получатель).
 *
 * @param category  null — операции без категории
 * @param group     группа категории верхнего уровня
 * @param merchant  ключ получателя; null — получателя у операции нет
 * @param name      отображаемое имя получателя
 */
data class TreemapCellDto(
    val category: String?,
    val merchant: String?,
    val name: String?,
    val amount: BigDecimal,
    val count: Int,
    val group: String? = null
)

/**
 * @param cells  листья по убыванию суммы; группировку по категориям собирает клиент
 * @param total  сумма всех листьев — знаменатель, когда ожидаемый доход не задан
 */
data class TreemapResponse(
    val cells: List<TreemapCellDto>,
    val total: BigDecimal
)
