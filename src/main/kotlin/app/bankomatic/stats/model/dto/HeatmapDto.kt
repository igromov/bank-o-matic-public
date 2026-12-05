package app.bankomatic.stats.model.dto

import java.math.BigDecimal
import java.time.LocalDate

/** Тепловая карта «категория × период». */
data class HeatmapRequest(
    val dateFrom: LocalDate? = null,
    val dateTo: LocalDate? = null,
    val bankIds: List<String>? = null,
    /**
     * EXPENSE — траты (по умолчанию), INCOME — доходы, ALL — нетто (доход − траты): суммы
     * ячеек знаковые, клиент рисует их дивергентной шкалой.
     */
    val flow: Flow = Flow.EXPENSE,
    val granularity: StatsGranularity = StatsGranularity.MONTH
)

/**
 * Ячейка строки; periodStart — начало дня/ISO-недели/месяца. Пустые бакеты не присылаются.
 * amount положительна в режимах EXPENSE/INCOME и знаковая в режиме ALL.
 */
data class HeatmapCellDto(
    val periodStart: LocalDate,
    val amount: BigDecimal,
    val count: Int
)

/**
 * Строка карты; category == null — операции без категории. Сортировка — по |total| по убыванию.
 * group — группа категории верхнего уровня (Еда, Авто, …).
 */
data class HeatmapRowDto(
    val category: String?,
    val group: String?,
    val total: BigDecimal,
    val count: Int,
    val cells: List<HeatmapCellDto>
)

data class HeatmapResponse(val rows: List<HeatmapRowDto>)
