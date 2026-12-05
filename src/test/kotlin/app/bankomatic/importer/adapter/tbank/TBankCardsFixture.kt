package app.bankomatic.importer.adapter.tbank

import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/**
 * Дополнение к `tbank_feed.json`: совместный счёт (взнос на него, покупки обоими владельцами) и
 * переводы с карт Райффайзена — привязанной в Т-Банке (··8101) и старой, которой банк не знает (··8102).
 * Отдельно от фикстуры, чтобы не менять итоги остальных тестов.
 */
object TBankCardsFixture {

    const val JOINT = "5000000006"
    const val OLD_RAIFFEISEN_CARD = "410016******8102"

    fun extend(root: JsonNode, mapper: ObjectMapper): String {
        val copy = root.deepCopy() as ObjectNode
        (copy.get("accountsFlat") as ArrayNode).add(mapper.readTree(JOINT_ACCOUNT))
        val ops = copy.get("operations") as ArrayNode
        mapper.readTree(OPERATIONS).values().forEach { ops.add(it) }
        return mapper.writeValueAsString(copy)
    }

    private val JOINT_ACCOUNT = """
        {
          "id": "$JOINT", "name": "Совместный счет", "accountType": "Current",
          "currency": {"name": "RUB"},
          "moneyAmount": {"value": 13000, "currency": {"name": "RUB"}},
          "accountBalance": {"value": 13000, "currency": {"name": "RUB"}},
          "creationDate": {"milliseconds": 2654812800000},
          "cardNumbers": [
            {"id": "900006", "name": "Демо Д.", "value": "410014******8105", "primary": true, "paymentSystem": "MR"},
            {"id": "900007", "name": "Пример А.", "value": "410014******8108", "primary": false, "paymentSystem": "MR",
             "sharedResourceId": "00000001-0000-0000-0000-000000000000"}
          ]
        }
    """.trimIndent()

    private val OPERATIONS = """
        [
          {
            "id": "200001", "account": "5000000001", "status": "OK", "type": "Debit",
            "operationTime": {"milliseconds": 2672902800000},
            "amount": {"value": 15000, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 15000, "currency": {"name": "RUB"}},
            "description": "Между своими счетами", "mcc": 1, "group": "TRANSFER", "isInner": true,
            "categoryInfo": {"bankCategory": {"name": "Переводы"}},
            "cardNumber": "410011******1234",
            "payment": {"paymentType": "Transfer", "providerId": "transfer-inner", "bankAccountId": "5000000001", "cardNumber": "410011******1234",
                        "fieldsValues": {"bankContract": "$JOINT"}}
          },
          {
            "id": "200002", "account": "$JOINT", "status": "OK", "type": "Credit",
            "operationTime": {"milliseconds": 2672902800000},
            "amount": {"value": 15000, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 15000, "currency": {"name": "RUB"}},
            "description": "Между своими счетами", "mcc": 1, "group": "TRANSFER", "isInner": true,
            "categoryInfo": {"bankCategory": {"name": "Переводы"}},
            "cardNumber": "410014******8105",
            "payment": {"paymentType": "Transfer", "providerId": "transfer-inner", "bankAccountId": "5000000001", "cardNumber": "410011******1234",
                        "fieldsValues": {"bankContract": "$JOINT"}}
          },
          {
            "id": "200003", "account": "$JOINT", "status": "OK", "type": "Debit",
            "operationTime": {"milliseconds": 2672906400000},
            "amount": {"value": 1200, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 1200, "currency": {"name": "RUB"}},
            "description": "PYATEROCHKA", "mcc": 5411, "group": "PAY", "brand": {"name": "Пятёрочка"},
            "categoryInfo": {"bankCategory": {"name": "Супермаркеты"}},
            "cardNumber": "410014******8105"
          },
          {
            "id": "200004", "account": "$JOINT", "status": "OK", "type": "Debit",
            "operationTime": {"milliseconds": 2672910000000},
            "amount": {"value": 800, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 800, "currency": {"name": "RUB"}},
            "description": "PYATEROCHKA", "mcc": 5411, "group": "PAY", "brand": {"name": "Пятёрочка"},
            "categoryInfo": {"bankCategory": {"name": "Супермаркеты"}},
            "cardNumber": "410014******8108"
          },
          {
            "id": "200005", "account": "5000000001", "status": "OK", "type": "Credit",
            "operationTime": {"milliseconds": 2672913600000},
            "amount": {"value": 40000, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 40000, "currency": {"name": "RUB"}},
            "description": "Перевод с карты", "mcc": 0, "group": "INCOME", "subcategory": "Перевод с карты",
            "categoryInfo": {"bankCategory": {"name": "Пополнения"}},
            "cardNumber": "410011******1234",
            "payment": {"paymentType": "Transfer", "providerId": "c2c-in-new", "bankAccountId": "70000031", "cardNumber": "410017******8101",
                        "fieldsValues": {"agreement": "5000000001"}}
          },
          {
            "id": "200006", "account": "5000000001", "status": "OK", "type": "Credit",
            "operationTime": {"milliseconds": 2672917200000},
            "amount": {"value": 20000, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 20000, "currency": {"name": "RUB"}},
            "description": "Перевод с карты", "mcc": 0, "group": "INCOME", "subcategory": "Перевод с карты",
            "categoryInfo": {"bankCategory": {"name": "Пополнения"}},
            "cardNumber": "410011******1234",
            "payment": {"paymentType": "Transfer", "providerId": "c2c-in-new", "cardNumber": "$OLD_RAIFFEISEN_CARD",
                        "fieldsValues": {"agreement": "5000000001"}}
          },
          {
            "id": "200007", "account": "5000000001", "status": "OK", "type": "Debit",
            "operationTime": {"milliseconds": 2672920800000},
            "amount": {"value": 2500, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 2500, "currency": {"name": "RUB"}},
            "description": "Пример Г.", "mcc": 1, "group": "TRANSFER", "subcategory": "Пример Г.",
            "categoryInfo": {"bankCategory": {"name": "Переводы"}},
            "cardNumber": "410011******1234",
            "payment": {"paymentType": "Transfer", "providerId": "p2p-anybank", "bankAccountId": "5000000002", "cardNumber": "410019******2222",
                        "fieldsValues": {"maskedFIO": "Пример Г.", "pointer": "+79990000000"}}
          },
          {
            "id": "200008", "account": "5000000001", "status": "OK", "type": "Credit",
            "operationTime": {"milliseconds": 2672924400000},
            "amount": {"value": 300, "currency": {"name": "RUB"}},
            "accountAmount": {"value": 300, "currency": {"name": "RUB"}},
            "description": "Лента", "mcc": 5411, "group": "INCOME", "brand": {"name": "Лента"},
            "categoryInfo": {"bankCategory": {"name": "Супермаркеты"}},
            "payment": {"paymentType": "Payment", "providerId": "qr-pay", "bankAccountId": "5000000001",
                        "cardNumber": "410011******1234"}
          }
        ]
    """.trimIndent()
}
