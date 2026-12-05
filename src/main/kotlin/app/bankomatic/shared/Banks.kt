package app.bankomatic.shared

/**
 * Справочник банков: id (как `bank_id` у адаптеров) ↔ человеческое название. Нужен, чтобы
 * «Себе → Яндекс» в Т-Банке и счета, загруженные из Яндекса, говорили об одном банке.
 */
object Banks {

    private class Bank(val id: String, val label: String, val aliases: List<String>)

    private val all = listOf(
        Bank("tbank", "Т-Банк", listOf("т-банк", "тинькофф", "тинькофф банк", "т-банк (тинькофф)")),
        Bank("yandex", "Яндекс Банк", listOf("яндекс", "яндекс банк")),
        Bank("ozon", "Озон Банк", listOf("озон банк", "ozon банк", "озон", "озон банк (ozon)", "озон (еком банк)", "озон счёт (еком банк)")),
        Bank("atb", "АТБ", listOf("азиатско-тихоокеанский банк", "атб")),
        Bank("raiffeisen", "Райффайзен", listOf("райффайзенбанк", "райффайзен банк", "райффайзен")),
        Bank("sber", "Сбер", listOf("сбербанк", "сбер")),
        Bank("wb", "Вайлдберриз Банк", listOf("вайлдберриз банк", "wb банк")),
        Bank("rshb", "Россельхозбанк", listOf("россельхозбанк")),
        Bank("alfa", "Альфа-Банк", listOf("альфа-банк", "альфа банк")),
        Bank("vtb", "ВТБ", listOf("втб", "банк втб")),
        Bank("bspb", "Банк Санкт-Петербург", listOf("банк санкт-петербург", "бспб"))
    )

    private val byAlias = all.flatMap { bank -> bank.aliases.map { it.replace('ё', 'е') to bank } }.toMap()
    private val byId = all.associateBy { it.id }

    /** id банка по названию из выписки; неизвестный банк остаётся своим названием. */
    fun idByName(name: String): String = byAlias[name.trim().lowercase().replace('ё', 'е')]?.id ?: name.trim()

    fun label(id: String): String = byId[id]?.label ?: id

    /** Все банки справочника: id → название. */
    fun list(): List<Pair<String, String>> = all.map { it.id to it.label }
}
