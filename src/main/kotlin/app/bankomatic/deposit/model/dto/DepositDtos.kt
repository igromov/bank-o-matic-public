package app.bankomatic.deposit.model.dto

import app.bankomatic.deposit.service.DepositForecast
import app.bankomatic.deposit.service.RatePeriod
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Страница вкладов: реестр вкладов и накопительных, деньги по банкам против лимита АСВ, проценты
 * по годам и операции с вкладами, у которых нет второй стороны (вклад вне загруженных данных).
 */
data class DepositsResponse(
    /** Срочные вклады: открытые — по дате окончания (без неё — в конце), затем закрытые. */
    val deposits: List<DepositDto>,
    /** Накопительные счета: без срока и прогноза, ставка — от банка или вручную. */
    val savings: List<DepositDto>,
    val banks: List<BankDepositsDto>,
    /** Лимит страхового возмещения АСВ на один банк. */
    val insuranceLimit: BigDecimal,
    /** Все проценты (вклады и остатки на счетах) по годам — для порога НДФЛ. */
    val interestByYear: List<YearAmountDto>,
    val unlinked: List<UnlinkedOperationDto>
)

/**
 * Вклад или накопительный. Поля «…Auto» — как видно по операциям, [bank] — как говорит банк; без
 * суффикса — что действует: ручное > банк > по операциям. Суммы — в валюте вклада.
 */
data class DepositDto(
    val accountId: Long,
    /** DEPOSIT или SAVING. */
    val type: String,
    val bankId: String,
    val bankLabel: String,
    val name: String,
    val currency: String,
    /** Остаток от банка, а без него — сумма операций. */
    val balance: BigDecimal,
    val closed: Boolean,
    val closedOn: LocalDate?,
    val firstDate: LocalDate,
    val lastDate: LocalDate,
    val termStart: LocalDate,
    val termStartAuto: LocalDate,
    val rate: BigDecimal?,
    val rateAuto: BigDecimal?,
    val ratePeriods: List<RatePeriod>,
    val capitalization: Boolean?,
    val capitalizationAuto: Boolean?,
    val interestTotal: BigDecimal,
    val interestThisYear: BigDecimal,
    val lastInterestDate: LocalDate?,
    val endsOn: LocalDate?,
    val daysLeft: Long?,
    val forecast: DepositForecast?,
    val note: String?,
    /** Ручные значения как есть — для формы правки. */
    val manual: DepositTermsRequest,
    /** Условия от банка (последняя выгрузка); null — банк их не отдаёт. */
    val bank: BankTermsDto?
)

/** Условия вклада от банка. */
data class BankTermsDto(
    val rate: BigDecimal?,
    val openedOn: LocalDate?,
    val endsOn: LocalDate?,
    val capitalization: Boolean?,
    /** MONTHLY / END / OTHER. */
    val payout: String?,
    /** Счёт, куда выплачиваются проценты, если не на сам вклад. */
    val payoutAccount: String?,
    /** Выплачено процентов за всё время, по данным банка. */
    val interest: BigDecimal?
)

/** Деньги в банке против лимита АСВ. */
data class BankDepositsDto(
    val bankId: String,
    val label: String,
    /**
     * Под страховкой: остатки всех открытых счетов банка в рублях (карты, накопительные, вклады;
     * долг по кредитке не вычитается). У банка без остатков — рублёвые вклады и накопительные по операциям.
     */
    val amount: BigDecimal,
    /** Из них на вкладах и накопительных. */
    val deposits: BigDecimal,
    /** Сколько счетов вошло в [amount]. */
    val count: Int,
    /** [amount] — по остаткам от банка; false — только вклады по операциям. */
    val fromBalances: Boolean
)

data class YearAmountDto(val year: Int, val amount: BigDecimal)

/** Пополнение или закрытие вклада, которого нет в данных (не выгружен счёт или период). */
data class UnlinkedOperationDto(
    val transactionId: Long,
    val date: LocalDate,
    /** CREDIT — деньги пришли с вклада (закрытие), DEBIT — ушли на вклад. */
    val direction: String,
    val amount: BigDecimal,
    val description: String?
)

/** Ручные условия: PUT заменяет их целиком, null — не задано. */
data class DepositTermsRequest(
    val rate: BigDecimal? = null,
    val openedOn: LocalDate? = null,
    val endsOn: LocalDate? = null,
    val capitalization: Boolean? = null,
    val note: String? = null
)
