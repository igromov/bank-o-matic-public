package app.bankomatic.setting.controller

import app.bankomatic.setting.model.dto.SettingsDto
import app.bankomatic.setting.service.AppSettingService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/settings")
class SettingsController(private val appSettingService: AppSettingService) {

    @GetMapping
    fun get(): SettingsDto = appSettingService.getSettings()

    @PutMapping
    fun update(@RequestBody settings: SettingsDto): SettingsDto {
        appSettingService.updateSettings(settings)
        return appSettingService.getSettings()
    }
}
