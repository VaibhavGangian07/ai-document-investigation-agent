package com.northwind.investigator.retrieval;

import com.northwind.investigator.embedding.Vectors;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/**
 * Exact (brute-force) cosine-similarity search over the given candidates.
 */
@Component
public class VectorSearch {

    /**
     * @param queryVector   L2-normalized query embedding
     * @param candidates    chunks the caller may see
     * @param limit         maximum results
     * @param minSimilarity chunks below this cosine similarity are not returned
     */
    public List<ScoredChunk> search(float[] queryVector, List<IndexedChunk> candidates, int limit, double minSimilarity) {
        return candidates.stream()
                .map(c -> new ScoredChunk(c, Vectors.cosine(queryVector, c.embedding())))
                .filter(s -> s.score() >= minSimilarity)
                .sorted(Comparator.comparingDouble(ScoredChunk::score).reversed()
                        .thenComparing(s -> s.chunk().chunkId()))
                .limit(limit)
                .toList();
    }
}
