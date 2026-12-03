package com.northwind.investigator.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class InvestigatorPropertiesTest {

    private static final String[] VALID = {
            "investigator.documents.location=classpath:seed-docs/*.md",
            "investigator.chunking.size-tokens=200",
            "investigator.chunking.overlap-percent=20",
            "investigator.retrieval.vector-candidates=20",
            "investigator.retrieval.keyword-candidates=20",
            "investigator.retrieval.rrf-k=60",
            "investigator.retrieval.top-k=5",
            "investigator.retrieval.min-vector-similarity=0.2",
            "investigator.embedding.model-uri=file:model.onnx",
            "investigator.embedding.cache-directory=./data/model-cache",
            "investigator.embedding.max-input-tokens=256",
            "investigator.llm.provider=mock",
            "investigator.llm.timeout=30s",
            "investigator.llm.max-retries=1",
            "investigator.llm.requests-per-minute=10",
            "investigator.query.max-length=1000",
            "investigator.clarification.max-rounds=3"
    };

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ConfigurationPropertiesAutoConfiguration.class, ValidationAutoConfiguration.class))
            .withUserConfiguration(TestConfig.class);

    @Test
    void overlapTokensIsDerivedFromPercentage() {
        runner.withPropertyValues(VALID).run(ctx -> {
            InvestigatorProperties props = ctx.getBean(InvestigatorProperties.class);
            assertThat(props.chunking().overlapTokens()).isEqualTo(40);
        });
    }

    @Test
    void chunkSizeAboveEmbeddingModelLimitIsRejected() {
        runner.withPropertyValues(VALID)
                .withPropertyValues("investigator.chunking.size-tokens=512")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void negativeOverlapIsRejected() {
        runner.withPropertyValues(VALID)
                .withPropertyValues("investigator.chunking.overlap-percent=-5")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void clarificationRoundsMustBeBetweenOneAndTen() {
        runner.withPropertyValues(VALID).run(ctx ->
                assertThat(ctx.getBean(InvestigatorProperties.class).clarification().maxRounds()).isEqualTo(3));
        runner.withPropertyValues(VALID).withPropertyValues("investigator.clarification.max-rounds=0")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues(VALID).withPropertyValues("investigator.clarification.max-rounds=11")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(InvestigatorProperties.class)
    static class TestConfig {
    }
}
