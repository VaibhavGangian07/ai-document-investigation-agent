package com.northwind.investigator.retrieval;

import com.northwind.investigator.document.Classification;
import com.northwind.investigator.embedding.Vectors;
import com.northwind.investigator.retrieval.ReciprocalRankFusion.FusedChunk;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SearchComponentsTest {

    static IndexedChunk chunk(String id, String text, float... vector) {
        float[] v = vector.length == 0 ? new float[]{1, 0} : Vectors.normalize(vector);
        return IndexedChunk.of(id, "DOC-" + id, "Title", null, Classification.PUBLIC, 1, Set.of(), null, null,
                Set.of(), null, 0, text.length(), text, v);
    }

    @Nested
    class Analyzer {
        @Test
        void dropsStopWordsKeepsNumbersAndNormalizesPlurals() {
            assertThat(KeywordAnalyzer.terms("What are the Policies for 15 weeks of leave in L5?"))
                    .containsExactly("policy", "15", "week", "leave", "l5");
        }

        @Test
        void doesNotStripNonPluralEndings() {
            assertThat(KeywordAnalyzer.stem("process")).isEqualTo("process");
            assertThat(KeywordAnalyzer.stem("status")).isEqualTo("status");
            assertThat(KeywordAnalyzer.stem("days")).isEqualTo("day");
        }
    }

    @Nested
    class Keyword {
        private final KeywordSearch search = new KeywordSearch();

        @Test
        void ranksChunksWithMoreAndRarerQueryTermsHigher() {
            List<IndexedChunk> chunks = List.of(
                    chunk("a", "annual leave carry forward limit is ten days"),
                    chunk("b", "annual leave is twenty days"),
                    chunk("c", "remote work allowance"));
            List<ScoredChunk> result = search.search("carry forward annual leave", chunks, 10);
            assertThat(result).extracting(s -> s.chunk().chunkId()).containsExactly("a", "b");
        }

        @Test
        void chunksWithoutAnyQueryTermAreNotCandidates() {
            List<ScoredChunk> result = search.search("pension", List.of(chunk("a", "annual leave")), 10);
            assertThat(result).isEmpty();
        }

        @Test
        void stopWordOnlyQueryMatchesNothing() {
            assertThat(search.search("what is the", List.of(chunk("a", "what is the policy")), 10)).isEmpty();
        }

        @Test
        void limitIsApplied() {
            List<IndexedChunk> chunks = List.of(chunk("a", "leave"), chunk("b", "leave"), chunk("c", "leave"));
            assertThat(search.search("leave", chunks, 2)).hasSize(2);
        }
    }

    @Nested
    class Vector {
        private final VectorSearch search = new VectorSearch();

        @Test
        void ordersByCosineAndAppliesThreshold() {
            List<IndexedChunk> chunks = List.of(
                    chunk("far", "x", 0, 1),
                    chunk("near", "x", 1, 0.1f),
                    chunk("mid", "x", 1, 1));
            List<ScoredChunk> result = search.search(new float[]{1, 0}, chunks, 10, 0.5);
            assertThat(result).extracting(s -> s.chunk().chunkId()).containsExactly("near", "mid");
            assertThat(result.get(0).score()).isGreaterThan(result.get(1).score());
        }
    }

    @Nested
    class Fusion {
        private final ReciprocalRankFusion rrf = new ReciprocalRankFusion();

        @Test
        void sumsReciprocalRanksAcrossLists() {
            IndexedChunk a = chunk("a", "x");
            IndexedChunk b = chunk("b", "x");
            IndexedChunk c = chunk("c", "x");
            List<FusedChunk> fused = rrf.fuse(
                    List.of(new ScoredChunk(a, 0.9), new ScoredChunk(b, 0.8)),
                    List.of(new ScoredChunk(b, 7.0), new ScoredChunk(c, 3.0)),
                    60);
            // b: 1/62 + 1/61 ; a: 1/61 ; c: 1/62
            assertThat(fused).extracting(f -> f.chunk().chunkId()).containsExactly("b", "a", "c");
            FusedChunk top = fused.get(0);
            assertThat(top.fusedScore()).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-12));
            assertThat(top.vectorRank()).isEqualTo(2);
            assertThat(top.keywordRank()).isEqualTo(1);
            FusedChunk onlyVector = fused.get(1);
            assertThat(onlyVector.keywordRank()).isNull();
            assertThat(onlyVector.keywordScore()).isNull();
        }

        @Test
        void emptyListsFuseToNothing() {
            assertThat(rrf.fuse(List.of(), List.of(), 60)).isEmpty();
        }
    }
}
