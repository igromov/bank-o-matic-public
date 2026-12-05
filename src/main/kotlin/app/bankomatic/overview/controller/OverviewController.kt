package app.bankomatic.overview.controller

import app.bankomatic.overview.model.dto.OverviewRequest
import app.bankomatic.overview.model.dto.OverviewResponse
import app.bankomatic.overview.model.dto.PaceResponse
import app.bankomatic.overview.service.OverviewService
import app.bankomatic.overview.service.PaceService
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/overview")
class OverviewController(private val service: OverviewService, private val paceService: PaceService) {

    @PostMapping("/pace")
    fun pace(@RequestBody request: OverviewRequest): PaceResponse = paceService.pace(request)

    @PostMapping
    fun overview(@RequestBody request: OverviewRequest): OverviewResponse = service.overview(request)
}
