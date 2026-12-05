package app.bankomatic.stats.service

import app.bankomatic.category.model.Taxonomy
import app.bankomatic.shared.Banks
import app.bankomatic.stats.model.dto.HeatmapRequest
import app.bankomatic.stats.model.dto.HeatmapResponse
import app.bankomatic.stats.model.dto.HeatmapRowDto
import app.bankomatic.stats.model.dto.OwnBankFlowDto
import app.bankomatic.stats.model.dto.RecurringRequest
import app.bankomatic.stats.model.dto.RecurringResponse
import app.bankomatic.stats.model.dto.SummaryRequest
import app.bankomatic.stats.model.dto.SummaryResponse
import app.bankomatic.stats.model.dto.TreemapRequest
import app.bankomatic.stats.model.dto.TreemapResponse
import app.bankomatic.stats.repository.StatsRepository
import org.springframework.stereotype.Service
import java.time.LocalDate

@Service
class StatsService(private val repository: StatsRepository) {

    fun heatmap(request: HeatmapRequest): HeatmapResponse {
        val rows = repository.heatmapCells(request)
            .groupBy({ it.first }, { it.second })
            .map { (category, cells) ->
                HeatmapRowDto(
                    category = category,
                    group = Taxonomy.find(category)?.group,
                    total = cells.sumOf { it.amount },
                    count = cells.sumOf { it.count },
                    cells = cells
                )
            }
            // по модулю: в режиме ALL total знаковый, и обычный desc увёл бы крупные траты вниз
            .sortedByDescending { it.total.abs() }
        return HeatmapResponse(rows)
    }

    fun treemap(request: TreemapRequest): TreemapResponse {
        val cells = repository.treemapCells(request).map { it.copy(group = Taxonomy.find(it.category)?.group) }
        return TreemapResponse(cells = cells, total = cells.sumOf { it.amount })
    }

    /** Куда делись деньги за окно — см. [SummaryResponse]. */
    fun summary(request: SummaryRequest): SummaryResponse {
        val (income, expense) = repository.incomeAndExpense(request)
        val ownBanks = repository.ownBankFlows(request)
            .map { (bank, flow) -> OwnBankFlowDto(bank, Banks.label(bank), flow.first, flow.second) }
            .sortedByDescending { it.inflow + it.outflow }
        val ownInflow = ownBanks.sumOf { it.inflow }
        val ownOutflow = ownBanks.sumOf { it.outflow }
        return SummaryResponse(
            income = income,
            expense = expense,
            ownInflow = ownInflow,
            ownOutflow = ownOutflow,
            ownBanks = ownBanks,
            toDeposits = repository.toDeposits(request),
            balanceChange = income + ownInflow - expense - ownOutflow
        )
    }

    fun recurring(request: RecurringRequest): RecurringResponse {
        // без явного периода анализируем последние 12 месяцев
        val effective =
            if (request.dateFrom != null) request
            else request.copy(dateFrom = LocalDate.now().minusMonths(12))
        val payments = repository.merchantPayments(effective)
        return RecurringResponse(RecurringDetector.detect(payments, LocalDate.now()))
    }
}
