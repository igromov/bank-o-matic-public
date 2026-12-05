package app.bankomatic.config

import org.jooq.conf.RenderNameCase
import org.springframework.boot.jooq.autoconfigure.DefaultConfigurationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class JooqConfig {

    @Bean
    fun jooqConfigurationCustomizer() = DefaultConfigurationCustomizer { config ->
        config.settings().withRenderNameCase(RenderNameCase.LOWER)
    }
}
