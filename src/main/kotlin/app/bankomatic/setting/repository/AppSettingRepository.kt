package app.bankomatic.setting.repository

import app.bankomatic.db.tables.references.APP_SETTING
import org.jooq.DSLContext
import org.springframework.stereotype.Repository

/** Простое key/value-хранилище настроек приложения. */
@Repository
class AppSettingRepository(private val dsl: DSLContext) {

    fun get(key: String): String? =
        dsl.select(APP_SETTING.SETTING_VALUE)
            .from(APP_SETTING)
            .where(APP_SETTING.SETTING_KEY.eq(key))
            .fetchOne(APP_SETTING.SETTING_VALUE)

    fun set(key: String, value: String) {
        dsl.insertInto(APP_SETTING)
            .set(APP_SETTING.SETTING_KEY, key)
            .set(APP_SETTING.SETTING_VALUE, value)
            .onConflict(APP_SETTING.SETTING_KEY)
            .doUpdate()
            .set(APP_SETTING.SETTING_VALUE, value)
            .execute()
    }

    /** Снимает настройку: отсутствие ключа означает «значение не задано». */
    fun delete(key: String) {
        dsl.deleteFrom(APP_SETTING).where(APP_SETTING.SETTING_KEY.eq(key)).execute()
    }
}
