package app.bankomatic.stats.controller

import app.bankomatic.stats.model.dto.HeatmapRequest
import app.bankomatic.stats.model.dto.HeatmapResponse
import app.bankomatic.stats.model.dto.RecurringRequest
import app.bankomatic.stats.model.dto.RecurringResponse
import app.bankomatic.stats.model.dto.SummaryRequest
import app.bankomatic.stats.model.dto.SummaryResponse
import app.bankomatic.stats.model.dto.TreemapRequest
import app.bankomatic.stats.model.dto.TreemapResponse
import app.bankomatic.stats.service.StatsService
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/stats")
class StatsController(private val service: StatsService) {

    @PostMapping("/heatmap")
    fun heatmap(@RequestBody request: HeatmapRequest): HeatmapResponse = service.heatmap(request)

    @PostMapping("/treemap")
    fun treemap(@RequestBody request: TreemapRequest): TreemapResponse = service.treemap(request)

    /** Сводка «куда делись деньги» за окно: доходы, траты, свои счета вне учёта, вклады. */
    @PostMapping("/summary")
    fun summary(@RequestBody request: SummaryRequest): SummaryResponse = service.summary(request)

    @PostMapping("/recurring")
    fun recurring(@RequestBody request: RecurringRequest): RecurringResponse = service.recurring(request)
}
