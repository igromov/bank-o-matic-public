package app.bankomatic.importer.service

import app.bankomatic.transaction.repository.TransactionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

/** Состав заказа можно взять из БД, только если все его операции остались прежними. */
@Service
class OzonOrderCacheService(private val transactions: TransactionRepository) {

    @Transactional(readOnly = true)
    fun reusable(operations: List<JsonNode>): Map<String, JsonNode> {
        val ids = operations.mapNotNull { it.get("groupID")?.stringValue() }.distinct()
        return selectReusable(operations, transactions.findRawByExternalIds("ozon", ids))
    }

    companion object {
        internal fun selectReusable(operations: List<JsonNode>, saved: Map<String, JsonNode>): Map<String, JsonNode> =
            operations.filter { it.get("ozonOrderNumber")?.isString == true }
                .groupBy { it.get("ozonOrderNumber").stringValue() }
                .mapNotNull { (number, current) ->
                    // Новая операция (в том числе возврат) или любое изменение банка — обновить заказ.
                    val previous = current.map { saved[it.get("groupID")?.stringValue()] }
                    if (current.zip(previous).any { (now, old) -> old == null || source(now) != source(old) }) {
                        return@mapNotNull null
                    }
                    val order = previous.firstNotNullOfOrNull { it?.get("order")?.takeIf { node ->
                        node.isObject && node.get("shipments")?.isArray == true && !node.get("shipments").isEmpty
                    } } ?: return@mapNotNull null
                    number to order
                }.toMap()

        private fun source(node: JsonNode): JsonNode = (node.deepCopy() as ObjectNode).apply {
            remove("order")
            remove("accountToken")
        }
    }
}
