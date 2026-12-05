package app.bankomatic.transaction.pair

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import app.bankomatic.shared.Direction
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class TransferPairingTest {

    private val t0 = LocalDateTime.of(2026, 9, 11, 12, 0, 0)

    private fun op(
        id: Long,
        direction: Direction,
        amount: String,
        seconds: Long,
        bank: String = if (direction == Direction.DEBIT) "tbank" else "yandex",
        account: Long = if (bank == "tbank") 1 else 2,
        counterparty: String? = if (bank == "tbank") "yandex" else "tbank"
    ) = TransferCandidate(id, account, bank, direction, BigDecimal(amount), t0.plusSeconds(seconds), counterparty)

    @Test
    fun `перевод себе в другой банк — пара по сумме и времени`() {
        TransferPairing.match(
            listOf(op(1, Direction.DEBIT, "5000.0000", 0), op(2, Direction.CREDIT, "5000.00", 3))
        ) shouldBe listOf(1L to 2L)
    }

    @Test
    fun `две одинаковые суммы подряд расходятся по ближайшему времени`() {
        TransferPairing.match(
            listOf(
                op(1, Direction.DEBIT, "5000", 0), op(2, Direction.DEBIT, "5000", 120),
                op(3, Direction.CREDIT, "5000", 124), op(4, Direction.CREDIT, "5000", 4)
            )
        ) shouldContainExactlyInAnyOrder listOf(1L to 4L, 2L to 3L)
    }

    @Test
    fun `не пара — другая сумма, далеко по времени, тот же счёт, чужой банк на той стороне`() {
        TransferPairing.match(
            listOf(
                op(1, Direction.DEBIT, "5000", 0), op(2, Direction.CREDIT, "4999", 3),
                op(3, Direction.DEBIT, "700", 0), op(4, Direction.CREDIT, "700", 11 * 60),
                op(5, Direction.DEBIT, "300", 0, bank = "tbank", account = 1, counterparty = "tbank"),
                op(6, Direction.CREDIT, "300", 0, bank = "tbank", account = 1, counterparty = "tbank"),
                // «Себе → Озон» не сойдётся с зачислением в Яндексе той же суммы
                op(7, Direction.DEBIT, "1000", 0, counterparty = "ozon"), op(8, Direction.CREDIT, "1000", 2)
            )
        ) shouldBe emptyList()
    }

    @Test
    fun `банк не назвал сторону — пара по сумме и времени (пополнение вклада, с карты)`() {
        TransferPairing.match(
            listOf(
                op(1, Direction.DEBIT, "500000", 0, bank = "tbank", account = 1, counterparty = null),
                op(2, Direction.CREDIT, "500000", 0, bank = "tbank", account = 3, counterparty = null)
            )
        ) shouldBe listOf(1L to 2L)
    }

    @Test
    fun `Райффайзен без времени — встречная сторона того же дня с явным банком`() {
        val debit = op(1, Direction.DEBIT, "45000", 0, "raiffeisen", 10, "raiffeisen")
            .copy(dateTime = t0.toLocalDate().atStartOfDay())
        val credit = op(2, Direction.CREDIT, "45000", 0, "raiffeisen", 11, "raiffeisen")
        TransferPairing.match(listOf(debit, credit)) shouldBe listOf(1L to 2L)
        TransferPairing.match(listOf(debit, credit.copy(dateTime = credit.dateTime.plusDays(1)))) shouldBe emptyList()
        TransferPairing.match(listOf(debit.copy(counterpartyBank = null), credit.copy(counterpartyBank = null))) shouldBe emptyList()
    }

    @Test
    fun `точное время имеет приоритет над датой без времени`() {
        val legacy = op(1, Direction.DEBIT, "5000", 0, "raiffeisen", 10, "tbank")
            .copy(dateTime = t0.toLocalDate().atStartOfDay())
        val precise = legacy.copy(id = 2, dateTime = t0)
        val credit = op(3, Direction.CREDIT, "5000", 3, "tbank", 1, "raiffeisen")
        TransferPairing.match(listOf(legacy, precise, credit)) shouldBe listOf(2L to 3L)
    }
}
