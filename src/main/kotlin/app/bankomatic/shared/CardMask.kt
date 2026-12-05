package app.bankomatic.shared

/**
 * Маска карты в одном виде для всех банков: первые 6 цифр, `******`, последние 4 (410011******8103).
 * Банки пишут по-разному: АТБ — «4100 12** **** 8109», БСПБ отдаёт номер целиком (его не храним),
 * Яндекс — только «•••• 8106»; без первых шести остаются последние 4: `******8106`.
 */
object CardMask {

    private const val HIDDEN = "******"

    fun of(raw: String?): String? {
        val s = raw?.filterNot(Char::isWhitespace) ?: return null
        val last4 = s.takeLastWhile(Char::isDigit).takeLast(4).takeIf { it.length == 4 } ?: return null
        val head = s.takeWhile(Char::isDigit)
        val first6 = head.take(6).takeIf { head.length >= 6 && s.length >= 12 }
        return (first6 ?: "") + HIDDEN + last4
    }

    /** Известны первые 6 цифр — маску можно сравнивать целиком. */
    fun hasBin(mask: String): Boolean = !mask.startsWith('*')

    fun last4(mask: String): String = mask.takeLast(4)
}
