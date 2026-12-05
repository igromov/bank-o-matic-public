package app.bankomatic.account.service

import io.kotest.matchers.shouldBe
import app.bankomatic.account.repository.BalanceMovement
import app.bankomatic.account.repository.BalanceSnapshot
import org.junit.jupiter.api.Test
import java.time.LocalDate

class BalanceTimelineTest {
    private val day = LocalDate.of(2026, 10, 1)

    @Test
    fun `восстанавливает остаток до снимка и после него с учётом времени операции`() {
        val snapshotDay = day.plusDays(1)
        val timeline = BalanceTimeline(
            listOf(
                BalanceMovement(1, snapshotDay.atStartOfDay(), 40.toBigDecimal()),
                BalanceMovement(1, snapshotDay.atTime(12, 0), 10.toBigDecimal()),
                BalanceMovement(1, snapshotDay.atTime(16, 0), (-20).toBigDecimal()),
            ),
            listOf(BalanceSnapshot(1, snapshotDay.atTime(12, 0), 150.toBigDecimal())),
        )

        timeline.atEndOf(day) shouldBe BalanceTimeline.Balance(100.toBigDecimal(), true)
        timeline.atEndOf(snapshotDay) shouldBe BalanceTimeline.Balance(130.toBigDecimal(), true)
        timeline.atEndOf(snapshotDay.plusDays(1)) shouldBe BalanceTimeline.Balance(130.toBigDecimal(), true)
    }

    @Test
    fun `переходит к более близкому снимку и помечает оценку между снимками`() {
        val timeline = BalanceTimeline(
            emptyList(),
            listOf(
                BalanceSnapshot(1, day.atTime(18, 0), 100.toBigDecimal()),
                BalanceSnapshot(1, day.plusDays(3).atTime(18, 0), 120.toBigDecimal()),
            ),
        )

        timeline.atEndOf(day) shouldBe BalanceTimeline.Balance(100.toBigDecimal(), false)
        timeline.atEndOf(day.plusDays(1)) shouldBe BalanceTimeline.Balance(100.toBigDecimal(), true)
        timeline.atEndOf(day.plusDays(2)) shouldBe BalanceTimeline.Balance(120.toBigDecimal(), true)
        timeline.atEndOf(day.plusDays(3)) shouldBe BalanceTimeline.Balance(120.toBigDecimal(), false)
    }
}
