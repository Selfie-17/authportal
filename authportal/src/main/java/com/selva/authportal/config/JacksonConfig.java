package com.selva.authportal.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.MapperFeature;

/**
 * Provides an ObjectMapper bean for Jackson serialization across the application and tests.
 */
@Configuration
public class JacksonConfig {

    /** Request bodies are filled through setters, so fields a client leaves out keep their documented defaults. */
    @Bean
    public JsonMapperBuilderCustomizer keepRequestDefaults() {
        return builder -> builder.disable(MapperFeature.DETECT_PARAMETER_NAMES);
    }

    @Bean
    public ObjectMapper objectMapper() {
        return new ObjectMapper();
    }
}
