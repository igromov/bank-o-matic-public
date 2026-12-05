package app.bankomatic.transaction.model.dto

import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * Строка ленты. Сплит показывается одной строкой-агрегатом (isAggregate = true): id у неё —
 * минус id группы, сумма — нетто участников в рублях, участники в ленту не попадают.
 * Перевод себе с найденной парой — одной строкой (pairMerged = true): строка — списание, встречное
 * поступление в ленту не попадает, его банк и счёт — в pairBankId / pairAccountName.
 */
data class TransactionDto(
    val id: Long,
    /** null у строки-сплита: у группы нет одного банка. */
    val bankId: String?,
    val accountName: String?,
    val dateTime: LocalDateTime,
    val direction: String,
    /** В валюте счёта. */
    val amount: BigDecimal,
    val currency: String,
    val amountRub: BigDecimal,
    val merchant: String?,
    val merchantKey: String?,
    val description: String?,
    val mcc: String?,
    val bankCategory: String?,
    /** EXPENSE / INCOME / TRANSFER */
    val kind: String,
    val category: String?,
    /** Группа категории верхнего уровня (Еда, Авто, …). */
    val categoryGroup: String?,
    /** BANK / RULE / MANUAL; у строки-сплита — GROUP. */
    val classSource: String,
    val groupId: Long?,
    val note: String?,
    val isAggregate: Boolean = false,
    val memberCount: Int? = null,
    /** Встречная операция перемещения (другая сторона перевода себе, пополнения вклада). */
    val pairId: Long? = null,
    /**
     * Перемещение в банк, который загружен, а встречной нет: не загружен период или счёт той
     * стороны (или перевод ушёл на счёт, который банк не выгружает).
     */
    val pairMissing: Boolean = false,
    /** Своя карта операции (маска). */
    val card: String? = null,
    /** Карта на той стороне перевода — маска или только последние 4 цифры. */
    val counterpartyCard: String? = null,
    /** Банк своей карты на той стороне; null — карта не своя (или не карта). */
    val counterpartyCardBank: String? = null,
    /** Тег «входит в план»: запланированная трата, к которой привязана операция (ДР, ЖКХ). */
    val planId: Long? = null,
    val planName: String? = null,
    /** Строка-пара: эта операция (списание) и встречная ([pairId]) одной строкой «Т-Банк → Яндекс». */
    val pairMerged: Boolean = false,
    val pairBankId: String? = null,
    val pairAccountName: String? = null
)
