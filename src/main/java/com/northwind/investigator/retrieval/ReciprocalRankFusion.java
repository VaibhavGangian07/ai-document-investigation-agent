package com.northwind.investigator.retrieval;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion: {@code score(d) = sum over lists of 1 / (k + rank(d))},
 * with 1-based ranks. Uses ranks only, so the differently scaled cosine and BM25
 * scores never need to be normalized against each other.
 */
@Component
public class ReciprocalRankFusion {

    public List<FusedChunk> fuse(List<ScoredChunk> vector, List<ScoredChunk> keyword, int k) {
        Map<String, Builder> byId = new LinkedHashMap<>();
        for (int i = 0; i < vector.size(); i++) {
            ScoredChunk s = vector.get(i);
            Builder b = byId.computeIfAbsent(s.chunk().chunkId(), id -> new Builder(s.chunk()));
            b.vectorRank = i + 1;
            b.vectorScore = s.score();
            b.fused += 1.0 / (k + i + 1);
        }
        for (int i = 0; i < keyword.size(); i++) {
            ScoredChunk s = keyword.get(i);
            Builder b = byId.computeIfAbsent(s.chunk().chunkId(), id -> new Builder(s.chunk()));
            b.keywordRank = i + 1;
            b.keywordScore = s.score();
            b.fused += 1.0 / (k + i + 1);
        }
        List<FusedChunk> fused = new ArrayList<>();
        for (Builder b : byId.values()) {
            fused.add(new FusedChunk(b.chunk, b.fused, b.vectorRank, b.vectorScore, b.keywordRank, b.keywordScore));
        }
        fused.sort(Comparator.comparingDouble(FusedChunk::fusedScore).reversed()
                .thenComparing(f -> f.chunk().chunkId()));
        return fused;
    }

    /**
     * @param vectorRank  1-based rank in the vector list, or null if absent
     * @param keywordRank 1-based rank in the keyword list, or null if absent
     */
    public record FusedChunk(IndexedChunk chunk, double fusedScore,
                             Integer vectorRank, Double vectorScore,
                             Integer keywordRank, Double keywordScore) {
    }

    private static final class Builder {
        final IndexedChunk chunk;
        double fused;
        Integer vectorRank;
        Double vectorScore;
        Integer keywordRank;
        Double keywordScore;

        Builder(IndexedChunk chunk) {
            this.chunk = chunk;
        }
    }
}
