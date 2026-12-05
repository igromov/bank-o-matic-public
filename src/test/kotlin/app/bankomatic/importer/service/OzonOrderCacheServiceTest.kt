package app.bankomatic.importer.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

class OzonOrderCacheServiceTest {
    private val mapper = JsonMapper.builder().build()
    private val purchase = mapper.readTree("""{"groupID":"purchase","ozonOrderNumber":"order-1","status":"GROUP_OPERATION_CONFIRMED","accountAmount":{"cents":100},"lastOperationTime":"2054-11-04T12:00:00Z"}""")
    private val order = mapper.readTree("""{"number":"order-1","shipments":[{"status":"Получен","items":[{"name":"Товар"}]}]}""")
    private fun saved() = (purchase.deepCopy() as ObjectNode).apply { set("order", order) }

    @Test
    fun `повторная выгрузка использует состав и не меняет снимки источника`() {
        val old = saved().apply { put("accountToken", "old-token") }
        val current = (purchase.deepCopy() as ObjectNode).apply { put("accountToken", "new-token") }
        OzonOrderCacheService.selectReusable(listOf(current), mapOf("purchase" to old)) shouldBe mapOf("order-1" to order)
        old.has("order") shouldBe true
        current.has("order") shouldBe false
    }

    @Test
    fun `новая покупка и покупка без состава требуют запроса`() {
        OzonOrderCacheService.selectReusable(listOf(purchase), emptyMap()) shouldBe emptyMap()
        OzonOrderCacheService.selectReusable(listOf(purchase), mapOf("purchase" to purchase)) shouldBe emptyMap()
        val empty = saved().apply { set("order", mapper.readTree("""{"shipments":[]}""")) }
        OzonOrderCacheService.selectReusable(listOf(purchase), mapOf("purchase" to empty)) shouldBe emptyMap()
    }

    @Test
    fun `изменение суммы статуса или времени обновляет состав`() {
        val changes = listOf(
            (purchase.deepCopy() as ObjectNode).apply { set("accountAmount", mapper.readTree("""{"cents":200}""")) },
            (purchase.deepCopy() as ObjectNode).apply { put("status", "GROUP_OPERATION_CANCELED") },
            (purchase.deepCopy() as ObjectNode).apply { put("lastOperationTime", "2054-11-05T12:00:00Z") }
        )
        for (changed in changes) {
            OzonOrderCacheService.selectReusable(listOf(changed), mapOf("purchase" to saved())) shouldBe emptyMap()
        }
    }

    @Test
    fun `новый возврат обновляет заказ даже если покупка осталась прежней`() {
        val refund = (purchase.deepCopy() as ObjectNode).apply { put("groupID", "refund") }
        OzonOrderCacheService.selectReusable(listOf(purchase, refund), mapOf("purchase" to saved())) shouldBe emptyMap()
        val oldRefund = (refund.deepCopy() as ObjectNode).apply { set("order", order) }
        OzonOrderCacheService.selectReusable(listOf(purchase, refund), mapOf("purchase" to saved(), "refund" to oldRefund)) shouldBe mapOf("order-1" to order)
    }

    @Test
    fun `изменение одного заказа не мешает повторно использовать другой`() {
        val other = (purchase.deepCopy() as ObjectNode).apply { put("groupID", "other"); put("ozonOrderNumber", "order-2") }
        OzonOrderCacheService.selectReusable(listOf(purchase, other), mapOf("purchase" to saved())) shouldBe mapOf("order-1" to order)
    }
}
