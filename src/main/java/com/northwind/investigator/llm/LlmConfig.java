package com.northwind.investigator.llm;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.llm.gemini.GeminiLanguageModel;
import com.northwind.investigator.llm.gemini.GeminiProperties;
import com.northwind.investigator.llm.mock.MockLanguageModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Map;

/**
 * Selects the language model by {@code investigator.llm.provider} and creates the
 * shared rate limiter. Unknown providers stop the application at startup.
 */
@Configuration
@EnableConfigurationProperties(GeminiProperties.class)
public class LlmConfig {

    @Bean
    LanguageModel languageModel(InvestigatorProperties properties, Map<String, LanguageModel.Provider> providers) {
        String name = properties.llm().provider();
        LanguageModel.Provider provider = providers.values().stream()
                .filter(p -> p.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Unknown LLM provider '" + name + "'. Available: "
                        + providers.values().stream().map(LanguageModel.Provider::name).sorted().toList()));
        return provider.create();
    }

    @Bean
    LanguageModel.Provider mockProvider() {
        return new LanguageModel.Provider() {
            @Override
            public String name() {
                return MockLanguageModel.NAME;
            }

            @Override
            public LanguageModel create() {
                return new MockLanguageModel();
            }
        };
    }

    /** Gemini API; created only when selected, so the mock needs no key. */
    @Bean
    LanguageModel.Provider geminiProvider(GeminiProperties gemini, InvestigatorProperties properties,
                                          ObjectMapper json) {
        return new LanguageModel.Provider() {
            @Override
            public String name() {
                return GeminiLanguageModel.NAME;
            }

            @Override
            public LanguageModel create() {
                return new GeminiLanguageModel(gemini, json, properties.llm().timeout());
            }
        };
    }

    @Bean
    RequestRateLimiter llmRateLimiter(InvestigatorProperties properties, Clock clock) {
        return new RequestRateLimiter(properties.llm().requestsPerMinute(), clock,
                duration -> Thread.sleep(duration.toMillis()));
    }
}
