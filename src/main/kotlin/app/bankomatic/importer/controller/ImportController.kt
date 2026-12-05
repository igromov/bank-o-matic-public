package app.bankomatic.importer.controller

import app.bankomatic.importer.model.dto.BankSyncDto
import app.bankomatic.importer.model.dto.ImportPreviewDto
import app.bankomatic.importer.model.dto.ImportResultDto
import app.bankomatic.importer.service.ImportService
import app.bankomatic.importer.service.OzonOrderCacheService
import tools.jackson.databind.JsonNode
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/** Загрузка JSON банка. Банк определяется по содержимому — выбирать его не нужно. */
@RestController
@RequestMapping("/api/import")
class ImportController(
    private val service: ImportService,
    private val ozonOrders: OzonOrderCacheService
) {

    /** Готовый состав неизменившихся заказов — расширение не запрашивает его у Озона повторно. */
    @PostMapping("/ozon/orders/reuse")
    fun reusableOzonOrders(@RequestBody operations: List<JsonNode>): Map<String, JsonNode> =
        ozonOrders.reusable(operations)

    /** Что изменится, без записи в БД. */
    @PostMapping("/preview")
    fun preview(@RequestParam file: MultipartFile): ImportPreviewDto = service.preview(file.bytes)

    /** Докуда загружен каждый банк — расширение берёт отсюда период следующей выгрузки. */
    @GetMapping("/status")
    fun status(): List<BankSyncDto> = service.status()

    @PostMapping
    fun import(@RequestParam file: MultipartFile): ImportResultDto = service.import(file.bytes)
}
