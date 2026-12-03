package com.northwind.investigator.llm;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.llm.LlmException.Kind;
import com.northwind.investigator.llm.contract.Understanding;
import com.northwind.investigator.llm.mock.MockLanguageModel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class LlmGatewayTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
    private static final Understanding.Result VALID = new Understanding.Result("intent",
            List.of(new Understanding.RequiredInformation("R1", "What?")), List.of(), false, List.of(), false, null);
    private static final Understanding.Result INVALID = new Understanding.Result(" ",
            List.of(), List.of(), false, List.of(), false, null);

    private LlmGateway gateway;
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private LlmGateway gateway(Duration timeout, int retries, int rpm) {
        InvestigatorProperties props = new InvestigatorProperties(
                new InvestigatorProperties.Documents("classpath:x"),
                new InvestigatorProperties.Chunking(200, 10),
                new InvestigatorProperties.Embedding("file:x", "./x", 256),
                new InvestigatorProperties.Retrieval(20, 20, 60, 5, 0.2),
                new InvestigatorProperties.Llm("mock", timeout, retries, rpm),
                new InvestigatorProperties.Query(1000),
                new InvestigatorProperties.Clarification(3));
        gateway = new LlmGateway(new MockLanguageModel(), VALIDATOR,
                new RequestRateLimiter(rpm, Clock.systemUTC(), d -> Thread.sleep(d.toMillis())),
                props, Clock.systemUTC(), meters);
        return gateway;
    }

    @AfterEach
    void shutdown() {
        if (gateway != null) {
            gateway.shutdown();
        }
    }

    private static Supplier<Understanding.Result> sequence(AtomicInteger calls, List<Supplier<Understanding.Result>> steps) {
        return () -> steps.get(Math.min(calls.getAndIncrement(), steps.size() - 1)).get();
    }

    @Test
    void validResultIsReturnedWithCallDetails() {
        LlmCallResult<Understanding.Result> result = gateway(Duration.ofSeconds(2), 1, 100)
                .call(LlmOperation.QUERY_UNDERSTANDING, () -> VALID);
        assertThat(result.value()).isEqualTo(VALID);
        assertThat(result.attempts()).isEqualTo(1);
        assertThat(result.provider()).isEqualTo("mock");
        assertThat(result.operation()).isEqualTo(LlmOperation.QUERY_UNDERSTANDING);
        assertThat(meters.get("investigator.llm.calls").tags("operation", "QUERY_UNDERSTANDING",
                "provider", "mock", "outcome", "success").timer().count()).isEqualTo(1);
    }

    @Test
    void timeoutIsRetriedOnceAndThenSucceeds() {
        AtomicInteger calls = new AtomicInteger();
        LlmCallResult<Understanding.Result> result = gateway(Duration.ofMillis(200), 1, 100)
                .call(LlmOperation.QUERY_UNDERSTANDING, sequence(calls, List.of(
                        () -> { sleep(2_000); return VALID; },
                        () -> VALID)));
        assertThat(result.attempts()).isEqualTo(2);
        assertThat(calls).hasValue(2);
        assertThat(meters.get("investigator.llm.attempt.failures").tag("kind", "TIMEOUT").counter().count())
                .isEqualTo(1);
    }

    @Test
    void persistentTimeoutFailsClosed() {
        LlmException e = catchThrowableOfType(LlmException.class, () -> gateway(Duration.ofMillis(100), 1, 100)
                .call(LlmOperation.EVIDENCE_EXTRACTION, () -> { sleep(2_000); return VALID; }));
        assertThat(e.kind()).isEqualTo(Kind.TIMEOUT);
        assertThat(e.attempts()).isEqualTo(2);
        assertThat(e.operation()).isEqualTo(LlmOperation.EVIDENCE_EXTRACTION);
        assertThat(meters.get("investigator.llm.calls").tag("outcome", "failure").timer().count()).isEqualTo(1);
        assertThat(meters.get("investigator.llm.attempt.failures").counter().count()).isEqualTo(2);
    }

    @Test
    void structurallyInvalidResponseIsRetriedThenRejected() {
        AtomicInteger calls = new AtomicInteger();
        LlmException e = catchThrowableOfType(LlmException.class, () -> gateway(Duration.ofSeconds(2), 1, 100)
                .call(LlmOperation.QUERY_UNDERSTANDING, sequence(calls, List.of(() -> INVALID))));
        assertThat(e.kind()).isEqualTo(Kind.INVALID_RESPONSE);
        assertThat(e.getMessage()).contains("intent");
        assertThat(calls).hasValue(2);
    }

    @Test
    void crossFieldRulesAreValidated() {
        Understanding.Result ambiguousWithoutQuestions = new Understanding.Result("intent", List.of(), List.of(),
                true, List.of(), false, null);
        LlmException e = catchThrowableOfType(LlmException.class, () -> gateway(Duration.ofSeconds(2), 0, 100)
                .call(LlmOperation.QUERY_UNDERSTANDING, () -> ambiguousWithoutQuestions));
        assertThat(e.kind()).isEqualTo(Kind.INVALID_RESPONSE);
        assertThat(e.getMessage()).contains("clarification");
    }

    @Test
    void invalidFirstResponseIsRecoveredByRetry() {
        AtomicInteger calls = new AtomicInteger();
        LlmCallResult<Understanding.Result> result = gateway(Duration.ofSeconds(2), 1, 100)
                .call(LlmOperation.QUERY_UNDERSTANDING, sequence(calls, List.of(() -> INVALID, () -> VALID)));
        assertThat(result.attempts()).isEqualTo(2);
    }

    @Test
    void nullResponseIsInvalid() {
        LlmException e = catchThrowableOfType(LlmException.class, () -> gateway(Duration.ofSeconds(2), 0, 100)
                .call(LlmOperation.ANSWER_COMPOSITION, () -> null));
        assertThat(e.kind()).isEqualTo(Kind.INVALID_RESPONSE);
    }

    @Test
    void providerErrorIsUnavailable() {
        LlmException e = catchThrowableOfType(LlmException.class, () -> gateway(Duration.ofSeconds(2), 1, 100)
                .call(LlmOperation.QUERY_UNDERSTANDING, () -> { throw new IllegalStateException("HTTP 500"); }));
        assertThat(e.kind()).isEqualTo(Kind.UNAVAILABLE);
        assertThat(e.attempts()).isEqualTo(2);
    }

    @Test
    void providerReportedInvalidResponseKeepsItsKind() {
        LlmException e = catchThrowableOfType(LlmException.class, () -> gateway(Duration.ofSeconds(2), 0, 100)
                .call(LlmOperation.QUERY_UNDERSTANDING, () -> {
                    throw new LlmException(Kind.INVALID_RESPONSE, LlmOperation.QUERY_UNDERSTANDING, 1, "not JSON", null);
                }));
        assertThat(e.kind()).isEqualTo(Kind.INVALID_RESPONSE);
    }

    @Test
    void retriesConsumeRateLimitPermitsAndFailInsteadOfExceedingTheLimit() {
        // 1 request/minute: the retry would need a second permit within the same minute.
        AtomicInteger calls = new AtomicInteger();
        LlmException e = catchThrowableOfType(LlmException.class, () -> gateway(Duration.ofMillis(300), 1, 1)
                .call(LlmOperation.QUERY_UNDERSTANDING, sequence(calls, List.of(() -> INVALID, () -> VALID))));
        assertThat(calls).hasValue(1);
        assertThat(e.kind()).isEqualTo(Kind.UNAVAILABLE);
        assertThat(e.getMessage()).contains("rate limit");
    }

    @Test
    void unknownProviderStopsStartup() {
        InvestigatorProperties props = new InvestigatorProperties(
                new InvestigatorProperties.Documents("classpath:x"),
                new InvestigatorProperties.Chunking(200, 10),
                new InvestigatorProperties.Embedding("file:x", "./x", 256),
                new InvestigatorProperties.Retrieval(20, 20, 60, 5, 0.2),
                new InvestigatorProperties.Llm("gemini", Duration.ofSeconds(1), 1, 10),
                new InvestigatorProperties.Query(1000),
                new InvestigatorProperties.Clarification(3));
        LlmConfig config = new LlmConfig();
        assertThatThrownBy(() -> config.languageModel(props, java.util.Map.of("mock", config.mockProvider())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("gemini").hasMessageContaining("mock");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
