package app.bankomatic.shared

private val WHITESPACE = Regex("\\s+")

/**
 * Ключ получателя: по нему группируются плитки и работают запомненные получатели.
 * Регистр, ё/е и пробелы не различаются — «Перекрёсток» и «ПЕРЕКРЕСТОК » один получатель.
 */
fun merchantKey(name: String?): String? =
    name?.trim()
        ?.lowercase()
        ?.replace('ё', 'е')
        ?.replace(WHITESPACE, " ")
        ?.takeIf { it.isNotEmpty() }
