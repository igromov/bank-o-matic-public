package app.bankomatic.card.model.dto

import java.time.LocalDate

/** Карта для страницы «Счета». */
data class CardDto(
    val id: Long,
    val mask: String,
    val last4: String,
    val bankId: String,
    val bankLabel: String,
    /** null — счёт в банке, который не загружен. */
    val accountId: Long?,
    val holder: String?,
    val mine: Boolean,
    val paymentSystem: String?,
    val expiresOn: LocalDate?,
    val listed: Boolean,
    /** BANK / MANUAL */
    val source: String,
    /** Последняя операция этой картой; у карты другого банка — null. */
    val lastOperation: LocalDate?
)

/** «Это моя карта»: маска с той стороны перевода и банк карты. */
data class MarkCardRequest(val mask: String, val bankId: String)

data class BankOptionDto(val id: String, val label: String)
