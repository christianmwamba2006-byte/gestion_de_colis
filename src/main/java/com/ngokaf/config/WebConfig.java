package com.ngokaf.config;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Value("${ngokaf.cors.allowed-origin:http://localhost:5173}")
    private String origineAutorisee;

    /**
     * Référence temporelle métier du backend.
     * <p>
     * Toutes les dates générées par les services doivent utiliser ce bean
     * configuré sur le fuseau {@code Africa/Lubumbashi}.
     * Aucune utilisation de {@code LocalDateTime.now()} sans argument n'est
     * autorisée dans le code de production.
     */
    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of("Africa/Lubumbashi"));
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(origineAutorisee)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("Content-Type", "Accept", "X-XSRF-TOKEN")
                .allowCredentials(true)
                .maxAge(1800);
    }
}
