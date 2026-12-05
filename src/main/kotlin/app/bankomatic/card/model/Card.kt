package app.bankomatic.card.model

import java.time.LocalDate

/** BANK — карта из выгрузки (списка карт или операций своего счёта), MANUAL — отмечена своей руками. */
enum class CardSource { BANK, MANUAL }

/**
 * Карта — своя или второго владельца совместного счёта. Нужна, чтобы узнавать переводы себе между
 * банками по номеру карты: «Перевод с карты 410017******8101» в Т-Банке — это мои деньги из
 * Райффайзена, а не доход.
 */
data class Card(
    val id: Long,
    /** Маска в виде [app.bankomatic.shared.CardMask]. */
    val mask: String,
    /** Банк-эмитент. */
    val bankId: String,
    /** Счёт карты; null — счёт в банке, который не загружен. */
    val accountId: Long?,
    val holder: String?,
    /** false — карта второго владельца совместного счёта. */
    val mine: Boolean,
    val paymentSystem: String?,
    val expiresOn: LocalDate?,
    /** Есть в последнем списке карт банка; false — старая (перевыпущена), видна только по операциям. */
    val listed: Boolean,
    val source: CardSource
)
