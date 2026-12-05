package app.bankomatic.setting.model.dto

import java.math.BigDecimal

/** Пользовательские настройки приложения (key/value под капотом). */
data class SettingsDto(
    /**
     * Ожидаемый среднемесячный доход — знаменатель карты плиток: площадь холста равна
     * этой сумме, растянутой на длину окна. null — не задан, плитки нормируются на траты.
     */
    val expectedMonthlyIncome: BigDecimal? = null
)
