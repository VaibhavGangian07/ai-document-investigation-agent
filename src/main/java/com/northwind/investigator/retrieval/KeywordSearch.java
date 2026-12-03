package com.northwind.investigator.retrieval;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Okapi BM25 keyword search. Corpus statistics (document frequency, average length)
 * are computed over the candidates the caller may see, so restricted documents never
 * influence an unauthorized caller's ranking.
 */
@Component
public class KeywordSearch {

    static final double K1 = 1.2;
    static final double B = 0.75;

    public List<ScoredChunk> search(String query, List<IndexedChunk> candidates, int limit) {
        Set<String> queryTerms = new LinkedHashSet<>(KeywordAnalyzer.terms(query));
        if (queryTerms.isEmpty() || candidates.isEmpty()) {
            return List.of();
        }
        int n = candidates.size();
        double avgLength = candidates.stream().mapToInt(IndexedChunk::length).average().orElse(1.0);
        if (avgLength == 0) {
            avgLength = 1.0;
        }

        List<ScoredChunk> scored = new ArrayList<>();
        for (IndexedChunk chunk : candidates) {
            double score = 0;
            for (String term : queryTerms) {
                Integer tf = chunk.termFrequencies().get(term);
                if (tf == null) {
                    continue;
                }
                long df = candidates.stream().filter(c -> c.termFrequencies().containsKey(term)).count();
                double idf = Math.log(1 + (n - df + 0.5) / (df + 0.5));
                double norm = tf * (K1 + 1) / (tf + K1 * (1 - B + B * chunk.length() / avgLength));
                score += idf * norm;
            }
            // Only chunks matching at least one query term are keyword candidates.
            if (score > 0) {
                scored.add(new ScoredChunk(chunk, score));
            }
        }
        return scored.stream()
                .sorted(Comparator.comparingDouble(ScoredChunk::score).reversed()
                        .thenComparing(s -> s.chunk().chunkId()))
                .limit(limit)
                .toList();
    }
}
