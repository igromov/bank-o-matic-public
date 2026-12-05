package app.bankomatic.card.service

import io.kotest.matchers.shouldBe
import app.bankomatic.card.model.Card
import app.bankomatic.card.model.CardSource
import app.bankomatic.shared.CardMask
import org.junit.jupiter.api.Test

class CardMatcherTest {

    private fun card(id: Long, mask: String, bankId: String = "tbank", mine: Boolean = true) =
        Card(id, mask, bankId, null, null, mine, null, null, true, CardSource.BANK)

    @Test
    fun `маски разных банков приводятся к одному виду, полный номер не хранится`() {
        CardMask.of("410011******8103") shouldBe "410011******8103"
        CardMask.of("4100 12** **** 8109") shouldBe "410012******8109"
        CardMask.of("4000000000000002") shouldBe "400000******0002"
        CardMask.of("С карты •••• 8106") shouldBe "******8106"
        CardMask.of("****8110") shouldBe "******8110"
        CardMask.of("Перевод") shouldBe null
        CardMask.of(null) shouldBe null
    }

    @Test
    fun `полная маска сравнивается целиком, последние 4 — если такая своя карта одна`() {
        val cards = listOf(
            card(1, "410011******8103"),
            card(2, "410017******8101", bankId = "raiffeisen"),
            card(3, "410014******8108", mine = false),
            card(4, "410020******8106"),
            card(5, "410014******8106")
        )
        CardMatcher.ownCard("410017******8101", cards)?.id shouldBe 2
        CardMatcher.ownCard("410018******8101", cards) shouldBe null
        CardMatcher.ownCard("******8103", cards)?.id shouldBe 1
        // Две свои карты с такими последними цифрами — не угадываем.
        CardMatcher.ownCard("******8106", cards) shouldBe null
        // Карта второго владельца совместного счёта — не своя.
        CardMatcher.ownCard("410014******8108", cards) shouldBe null
        CardMatcher.ownCard(null, cards) shouldBe null
    }
}
