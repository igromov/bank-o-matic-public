package app.bankomatic.plan.model.dto

import app.bankomatic.plan.model.PlanKind
import java.math.BigDecimal
import java.time.LocalDate

/** Создание и правка плана. Вид при правке не меняется. */
data class PlanRequest(
    val kind: PlanKind? = null,
    val name: String = "",
    /** ONCE: месяц `yyyy-MM`. */
    val month: String? = null,
    val amount: BigDecimal = BigDecimal.ZERO,
    /** MONTHLY: подсказка; PREPAID: по нему узнаются пополнения. */
    val merchantKey: String? = null,
    /** PREPAID: «покрыто до» руками; null — считать по пополнениям. */
    val coveredUntil: LocalDate? = null
)

/** Ответ на создание: id нового плана (чтобы сразу привязать к нему операции) и свежий блок «Впереди». */
data class PlanCreatedResponse(val id: Long, val ahead: AheadResponse)

data class PlanMonthRequest(val month: String)

data class PlanPaidRequest(val paid: Boolean)

/** Привязка операций к плану; planId = null — снять тег. */
data class PlanLinkRequest(val planId: Long? = null, val ids: List<Long> = emptyList())

data class PlanIdsRequest(val ids: List<Long> = emptyList())

data class PlanLinkResult(
    /** Сколько операций привязано (или освобождено). */
    val linked: Int,
    /** Сколько пропущено: строки-сплиты к плану не привязываются. */
    val skipped: Int
)

/** План в выпадающем списке «В план…». */
data class PlanOptionDto(
    val id: Long,
    val name: String,
    val kind: PlanKind,
    /** ONCE: месяц `yyyy-MM`. */
    val month: String?
)

/**
 * Строка блока «Впереди». ONCE — одна на план; MONTHLY — по строке на месяц; PREPAID — одна, в месяце,
 * где кончается покрытие.
 */
data class AheadItem(
    val planId: Long,
    val kind: PlanKind,
    val name: String,
    /** Месяц строки `yyyy-MM`. */
    val month: String,
    /** Исходная сумма: оценка, платёж или цена в месяц. */
    val amount: BigDecimal,
    /** Нетто привязанных операций (ONCE — все, MONTHLY — за месяц строки). */
    val spent: BigDecimal,
    /** Сколько ещё предстоит: 0, если закрыто; не уходит в минус при перерасходе. */
    val remaining: BigDecimal,
    val linkedCount: Int,
    /** ONCE: закрыт; MONTHLY: месяц оплачен. */
    val done: Boolean,
    val overdue: Boolean,
    val merchantKey: String?,
    /** MONTHLY с получателем: по нему в этом месяце уже прошло (подсказка, не закрывает). */
    val seen: BigDecimal?,
    /** PREPAID: хватит до; null — пополнений не видно и дата не задана. */
    val coveredUntil: LocalDate?,
    /** PREPAID: «покрыто до» задано руками. */
    val coveredManual: Boolean = false
)

data class AheadMonth(
    val month: String,
    val items: List<AheadItem>,
    /** Сколько ещё предстоит заплатить в месяце (без просроченного). */
    val total: BigDecimal
)

data class AheadResponse(
    val today: LocalDate,
    /** Текущий месяц `yyyy-MM`. */
    val month: String,
    /** Текущий месяц и пара следующих. */
    val months: List<AheadMonth>,
    /** Просроченное: незакрытые планы прошлых месяцев, неоплаченные платежи, кончившаяся предоплата. */
    val overdue: List<AheadItem>,
    val overdueTotal: BigDecimal,
    /** Что дальше горизонта (и предоплата без даты): справка, в суммы не входит. */
    val later: List<AheadItem>,
    /** Текущий месяц + просроченное. */
    val currentTotal: BigDecimal
)
