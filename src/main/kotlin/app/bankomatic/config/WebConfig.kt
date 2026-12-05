package app.bankomatic.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.Resource
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.resource.PathResourceResolver

/**
 * CORS для /api: dev-сервер фронта и расширение-выгрузчик (`app.cors-origins`).
 * В собранном образе фронт лежит в `static/`: путь без файла (`/overview` после F5) отдаёт
 * `index.html` — маршруты у Vue Router в history-режиме. В dev статики нет, отвечает Vite.
 */
@Configuration
class WebConfig(
    @Value("\${app.cors-origins}") private val origins: List<String>
) : WebMvcConfigurer {

    override fun addCorsMappings(registry: CorsRegistry) {
        registry.addMapping("/api/**")
            .allowedOrigins(*origins.toTypedArray())
            .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE")
    }

    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        registry.addResourceHandler("/**")
            .addResourceLocations("classpath:/static/")
            .resourceChain(true)
            .addResolver(SpaFallbackResolver())
    }

    private class SpaFallbackResolver : PathResourceResolver() {
        override fun getResource(resourcePath: String, location: Resource): Resource? =
            super.getResource(resourcePath, location)
                ?: if (resourcePath.startsWith("api/") || resourcePath.startsWith("actuator/")) null
                else location.createRelative("index.html").takeIf { it.exists() }
    }
}
