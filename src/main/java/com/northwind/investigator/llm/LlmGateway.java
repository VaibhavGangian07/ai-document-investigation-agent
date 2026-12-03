package com.northwind.investigator.llm;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.llm.LlmException.Kind;
import com.northwind.investigator.llm.contract.ClaimValidation;
import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Extraction;
import com.northwind.investigator.llm.contract.Understanding;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The only way the workflow talks to a {@link LanguageModel}. For every call it:
 * <ol>
 *   <li>takes a rate-limit permit (every attempt counts, so retries never exceed the limit);</li>
 *   <li>runs the call with a timeout;</li>
 *   <li>validates the result structure (Bean Validation on the contract records);</li>
 *   <li>retries once (configurable) after a timeout, invalid response or provider error;</li>
 *   <li>otherwise throws {@link LlmException} so the investigation fails closed.</li>
 * </ol>
 * Metrics: {@code investigator.llm.calls} times each call including retries (tags operation,
 * provider, outcome) and {@code investigator.llm.attempt.failures} counts failed attempts (tags
 * operation, provider, kind).
 */
@Component
public class LlmGateway {

    private static final Logger log = LoggerFactory.getLogger(LlmGateway.class);

    private final LanguageModel model;
    private final Validator validator;
    private final RequestRateLimiter rateLimiter;
    private final Duration timeout;
    private final int maxRetries;
    private final Clock clock;
    private final MeterRegistry meters;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public LlmGateway(LanguageModel model, Validator validator, RequestRateLimiter rateLimiter,
                      InvestigatorProperties properties, Clock clock, MeterRegistry meters) {
        this.model = model;
        this.validator = validator;
        this.rateLimiter = rateLimiter;
        this.timeout = properties.llm().timeout();
        this.maxRetries = properties.llm().maxRetries();
        this.clock = clock;
        this.meters = meters;
    }

    public String provider() {
        return model.name();
    }

    public LlmCallResult<Understanding.Result> understand(Understanding.Request request) {
        return call(LlmOperation.QUERY_UNDERSTANDING, () -> model.understand(request));
    }

    public LlmCallResult<Extraction.Result> extract(Extraction.Request request) {
        return call(LlmOperation.EVIDENCE_EXTRACTION, () -> model.extract(request));
    }

    public LlmCallResult<Comparison.Result> compare(Comparison.Request request) {
        return call(LlmOperation.EVIDENCE_COMPARISON, () -> model.compare(request));
    }

    public LlmCallResult<Composition.Result> compose(Composition.Request request) {
        return call(LlmOperation.ANSWER_COMPOSITION, () -> model.compose(request));
    }

    public LlmCallResult<ClaimValidation.Result> validateClaims(ClaimValidation.Request request) {
        return call(LlmOperation.SEMANTIC_VALIDATION, () -> model.validateClaims(request));
    }

    <T> LlmCallResult<T> call(LlmOperation operation, Supplier<T> invocation) {
        long started = clock.millis();
        int maxAttempts = maxRetries + 1;
        LlmException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                T value = attemptOnce(operation, attempt, invocation);
                long duration = clock.millis() - started;
                record(operation, "success", duration);
                return new LlmCallResult<>(value, operation, model.name(), attempt, duration);
            } catch (LlmException e) {
                last = e;
                meters.counter("investigator.llm.attempt.failures", "operation", operation.name(),
                        "provider", model.name(), "kind", e.kind().name()).increment();
                log.warn("LLM {} attempt {}/{} failed: {} - {}", operation, attempt, maxAttempts, e.kind(), e.getMessage());
            }
        }
        record(operation, "failure", clock.millis() - started);
        throw new LlmException(last.kind(), operation, maxAttempts,
                operation + " failed after " + maxAttempts + " attempt(s): " + last.getMessage(), last.getCause());
    }

    private <T> T attemptOnce(LlmOperation operation, int attempt, Supplier<T> invocation) {
        try {
            if (!rateLimiter.acquire(timeout)) {
                throw new LlmException(Kind.UNAVAILABLE, operation, attempt,
                        "rate limit of " + rateLimiter.requestsPerMinute() + " requests/minute reached", null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(Kind.UNAVAILABLE, operation, attempt, "interrupted while waiting for rate limit", e);
        }

        Future<T> future = executor.submit(invocation::get);
        T value;
        try {
            value = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new LlmException(Kind.TIMEOUT, operation, attempt, "no response within " + timeout, e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new LlmException(Kind.UNAVAILABLE, operation, attempt, "interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof LlmException llm) {
                // Providers report unparseable output as INVALID_RESPONSE.
                throw new LlmException(llm.kind(), operation, attempt, llm.getMessage(), llm);
            }
            throw new LlmException(Kind.UNAVAILABLE, operation, attempt, "provider error: " + cause, cause);
        }

        if (value == null) {
            throw new LlmException(Kind.INVALID_RESPONSE, operation, attempt, "empty response", null);
        }
        Set<ConstraintViolation<T>> violations = validator.validate(value);
        if (!violations.isEmpty()) {
            String details = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            throw new LlmException(Kind.INVALID_RESPONSE, operation, attempt, "invalid structure: " + details, null);
        }
        return value;
    }

    private void record(LlmOperation operation, String outcome, long durationMillis) {
        meters.timer("investigator.llm.calls", "operation", operation.name(), "provider", model.name(),
                "outcome", outcome).record(Duration.ofMillis(durationMillis));
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
