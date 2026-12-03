package com.northwind.investigator.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * All tunable parameters of the investigation engine, bound from {@code investigator.*}.
 * <p>
 * Chunking and retrieval values are generic starting defaults, not tuned values.
 * Overlap and final Top-K are chosen later through the retrieval evaluation.
 */
@Validated
@ConfigurationProperties(prefix = "investigator")
public record InvestigatorProperties(
        @Valid @NotNull Documents documents,
        @Valid @NotNull Chunking chunking,
        @Valid @NotNull Embedding embedding,
        @Valid @NotNull Retrieval retrieval,
        @Valid @NotNull Llm llm,
        @Valid @NotNull Query query,
        @Valid @NotNull Clarification clarification) {

    /**
     * @param location Spring resource pattern for the document collection to ingest,
     *                 e.g. {@code classpath:seed-docs/*.md}. Swapping this points the
     *                 same engine at a different collection.
     */
    public record Documents(@NotBlank String location) {
    }

    /**
     * @param sizeTokens    chunk size, measured in embedding-model (MiniLM) tokens
     * @param overlapPercent overlap between consecutive chunks, as a percentage of the chunk size
     */
    public record Chunking(
            @Min(16) @Max(256) int sizeTokens,
            @Min(0) @Max(50) int overlapPercent) {

        /** Overlap expressed in tokens, derived from the configured percentage. */
        public int overlapTokens() {
            return Math.round(sizeTokens * overlapPercent / 100f);
        }
    }

    /**
     * @param modelUri       location of the all-MiniLM-L6-v2 ONNX model (downloaded once, then cached)
     * @param cacheDirectory local directory for the downloaded model
     * @param maxInputTokens embedding input limit; the model supports at most 256 tokens
     */
    public record Embedding(
            @NotBlank String modelUri,
            @NotBlank String cacheDirectory,
            @Min(16) @Max(256) int maxInputTokens) {
    }

    /**
     * @param vectorCandidates    candidates taken from vector search before fusion
     * @param keywordCandidates   candidates taken from keyword search before fusion
     * @param rrfK                reciprocal rank fusion constant
     * @param topK                chunks passed on to evidence extraction after fusion
     * @param minVectorSimilarity cosine similarity below which a chunk is not a vector candidate;
     *                            keyword candidates must match at least one query term
     */
    public record Retrieval(
            @Min(1) int vectorCandidates,
            @Min(1) int keywordCandidates,
            @Min(1) int rrfK,
            @Min(1) int topK,
            @DecimalMin("-1.0") @DecimalMax("1.0") double minVectorSimilarity) {
    }

    /**
     * @param provider          {@code mock} (default, deterministic) or a real provider
     * @param timeout           per-call timeout
     * @param maxRetries        retries after a timeout or malformed response
     * @param requestsPerMinute client-side cap so a provider's rate limit is never exceeded
     */
    public record Llm(
            @NotBlank String provider,
            @NotNull Duration timeout,
            @Min(0) @Max(3) int maxRetries,
            @Min(1) int requestsPerMinute) {
    }

    /**
     * @param maxLength maximum accepted question length, in characters
     */
    public record Query(@Min(1) int maxLength) {
    }

    /**
     * @param maxRounds clarifications a user may give to one investigation; when the question is still
     *                  ambiguous after the last one, the investigation ends and cannot be resumed
     */
    public record Clarification(@Min(1) @Max(10) int maxRounds) {
    }
}
