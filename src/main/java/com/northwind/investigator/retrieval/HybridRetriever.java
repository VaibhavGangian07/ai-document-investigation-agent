package com.northwind.investigator.retrieval;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.embedding.TextEmbedder;
import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;
import com.northwind.investigator.retrieval.ReciprocalRankFusion.FusedChunk;
import com.northwind.investigator.security.AccessScope;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Single-pass hybrid retrieval:
 * <ol>
 *   <li>Access filter: only chunks of classifications in the caller's scope (the only pre-filter).</li>
 *   <li>Vector search (MiniLM, cosine) and BM25 keyword search on the original query.</li>
 *   <li>Reciprocal Rank Fusion of both candidate lists; the best {@code topK} are returned.</li>
 * </ol>
 */
@Service
public class HybridRetriever implements Retriever {

    private final ChunkIndex index;
    private final TextEmbedder embedder;
    private final VectorSearch vectorSearch;
    private final KeywordSearch keywordSearch;
    private final ReciprocalRankFusion fusion;
    private final InvestigatorProperties.Retrieval config;

    public HybridRetriever(ChunkIndex index, TextEmbedder embedder, VectorSearch vectorSearch,
                           KeywordSearch keywordSearch, ReciprocalRankFusion fusion,
                           InvestigatorProperties properties) {
        this.index = index;
        this.embedder = embedder;
        this.vectorSearch = vectorSearch;
        this.keywordSearch = keywordSearch;
        this.fusion = fusion;
        this.config = properties.retrieval();
    }

    /** Retrieval with the configured Top-K. */
    public RetrievalResult retrieve(String query, AccessScope scope) {
        return retrieve(query, scope, config.topK());
    }

    @Override
    public RetrievalResult retrieve(String query, AccessScope scope, int topK) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Query must not be blank");
        }
        if (topK < 1) {
            throw new IllegalArgumentException("topK must be positive");
        }
        long started = System.nanoTime();

        List<IndexedChunk> accessible = index.all().stream()
                .filter(c -> scope.canRead(c.classification()))
                .toList();

        List<ScoredChunk> vector = vectorSearch.search(embedder.embed(query), accessible,
                config.vectorCandidates(), config.minVectorSimilarity());
        List<ScoredChunk> keyword = keywordSearch.search(query, accessible, config.keywordCandidates());
        List<FusedChunk> fused = fusion.fuse(vector, keyword, config.rrfK());

        List<RetrievedChunk> top = new ArrayList<>();
        for (int i = 0; i < Math.min(topK, fused.size()); i++) {
            top.add(toRetrieved(i + 1, fused.get(i)));
        }
        long latency = (System.nanoTime() - started) / 1_000_000;
        return new RetrievalResult(query, topK, accessible.size(), vector.size(), keyword.size(), top, latency);
    }

    private static RetrievedChunk toRetrieved(int rank, FusedChunk f) {
        IndexedChunk c = f.chunk();
        return new RetrievedChunk(rank, c.chunkId(), c.documentId(), c.documentTitle(), c.documentVersion(),
                c.classification(), c.authority(), c.scopeTags(), c.effectiveFrom(), c.effectiveTo(),
                c.supersedes(), c.sectionHeading(), c.startOffset(), c.endOffset(), c.text(),
                f.fusedScore(), f.vectorRank(), f.vectorScore(), f.keywordRank(), f.keywordScore());
    }
}
