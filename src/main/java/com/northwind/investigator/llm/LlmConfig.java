package com.northwind.investigator.llm;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.llm.mock.MockLanguageModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.Map;

/**
 * Selects the language model by {@code investigator.llm.provider} and creates the
 * shared rate limiter. Unknown providers stop the application at startup.
 */
@Configuration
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

    @Bean
    RequestRateLimiter llmRateLimiter(InvestigatorProperties properties, Clock clock) {
        return new RequestRateLimiter(properties.llm().requestsPerMinute(), clock,
                duration -> Thread.sleep(duration.toMillis()));
    }
}
