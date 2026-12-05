package app.bankomatic.setting.service

import app.bankomatic.setting.model.dto.SettingsDto
import app.bankomatic.setting.repository.AppSettingRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

@Service
class AppSettingService(private val repository: AppSettingRepository) {

    fun getSettings(): SettingsDto = SettingsDto(
        expectedMonthlyIncome = decimal(EXPECTED_MONTHLY_INCOME)
    )

    @Transactional
    fun updateSettings(settings: SettingsDto) {
        // Ноль и отрицательное значение равносильны «не задан»: делить на них всё равно нельзя.
        val income = settings.expectedMonthlyIncome?.takeIf { it > BigDecimal.ZERO }
        if (income == null) repository.delete(EXPECTED_MONTHLY_INCOME)
        else repository.set(EXPECTED_MONTHLY_INCOME, income.toPlainString())
    }

    private fun decimal(key: String): BigDecimal? =
        repository.get(key)?.let { runCatching { BigDecimal(it) }.getOrNull() }

    private companion object {
        const val EXPECTED_MONTHLY_INCOME = "expected_monthly_income"
    }
}
