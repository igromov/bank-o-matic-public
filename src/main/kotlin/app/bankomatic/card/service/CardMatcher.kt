package app.bankomatic.card.service

import app.bankomatic.card.model.Card
import app.bankomatic.shared.CardMask

/** Своя карта по маске, которую банк показал на той стороне перевода. */
object CardMatcher {

    /**
     * Маска с первыми шестью цифрами сравнивается целиком; без них (Яндекс: «С карты •••• 8106») —
     * по последним 4, если такая своя карта одна. Карта второго владельца совместного счёта — не своя:
     * перевод с неё — от человека.
     */
    fun ownCard(mask: String?, cards: Collection<Card>): Card? {
        if (mask == null) return null
        val mine = cards.filter { it.mine }
        if (CardMask.hasBin(mask)) return mine.firstOrNull { it.mask == mask }
        return mine.filter { CardMask.last4(it.mask) == CardMask.last4(mask) }.singleOrNull()
    }
}
