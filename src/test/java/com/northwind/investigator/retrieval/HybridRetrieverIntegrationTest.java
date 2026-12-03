package com.northwind.investigator.retrieval;

import com.northwind.investigator.document.Classification;
import com.northwind.investigator.document.DocumentRepository;
import com.northwind.investigator.ingestion.DocumentCollectionLoader;
import com.northwind.investigator.ingestion.DocumentIngestionService;
import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;
import com.northwind.investigator.security.AccessScope;
import com.northwind.investigator.security.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Hybrid retrieval over the real seed corpus with the real MiniLM model.
 */
@SpringBootTest
class HybridRetrieverIntegrationTest {

    private static final AccessScope EMPLOYEE = AccessScope.of("employee", Role.EMPLOYEE);
    private static final AccessScope HR = AccessScope.of("hr", Role.HR);

    @Autowired HybridRetriever retriever;
    @Autowired ChunkIndex index;
    @Autowired DocumentRepository documents;
    @Autowired DocumentIngestionService ingestion;
    @Autowired DocumentCollectionLoader loader;

    @Test
    void indexHoldsEveryChunkAfterStartup() {
        assertThat(index.all()).isNotEmpty();
        assertThat(index.all()).extracting(IndexedChunk::documentId).contains("HB-V4", "COMP-FRAMEWORK");
    }

    @Test
    void directQuestionRanksTheAnsweringDocumentFirst() {
        RetrievalResult result = retriever.retrieve("What is the maternity leave entitlement in India?", EMPLOYEE, 5);
        assertThat(result.chunks().get(0).documentId()).isEqualTo("ADD-IN");
    }

    @Test
    void paraphraseWithoutSharedKeywordsIsFoundByVectorSearch() {
        RetrievalResult result = retriever.retrieve("time off after having a baby", EMPLOYEE, 5);
        assertThat(result.chunks()).anySatisfy(c -> {
            assertThat(c.text()).containsIgnoringCase("leave");
            assertThat(c.vectorRank()).isNotNull();
        });
    }

    @Test
    void exactValuesAreFoundByKeywordSearch() {
        RetrievalResult result = retriever.retrieve("INR 25,000 equipment allowance", EMPLOYEE, 5);
        RetrievedChunk top = result.chunks().get(0);
        assertThat(top.documentId()).isEqualTo("POL-REMOTE");
        assertThat(top.keywordRank()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "What is the salary band for grade L4?",
            "How is severance calculated when a role is eliminated?",
            "annual bonus target percentage",
            "garden leave notice period"})
    void employeeNeverReceivesRestrictedChunks(String query) {
        RetrievalResult result = retriever.retrieve(query, EMPLOYEE, 10);
        assertThat(result.chunks()).allSatisfy(c -> assertThat(c.classification()).isEqualTo(Classification.PUBLIC));
        assertThat(result.accessibleChunks()).isLessThan(index.all().size());
    }

    @Test
    void hrReceivesRestrictedChunksForTheSameQuery() {
        RetrievalResult result = retriever.retrieve("What is the salary band for grade L4?", HR, 5);
        assertThat(result.chunks().get(0).documentId()).isEqualTo("COMP-FRAMEWORK");
        assertThat(result.accessibleChunks()).isEqualTo(index.all().size());
    }

    @Test
    void resultsAreRankedLimitedAndCarryExactOffsets() {
        RetrievalResult result = retriever.retrieve("carry forward unused leave", HR, 3);
        assertThat(result.chunks()).hasSizeLessThanOrEqualTo(3);
        for (int i = 0; i < result.chunks().size(); i++) {
            RetrievedChunk c = result.chunks().get(i);
            assertThat(c.rank()).isEqualTo(i + 1);
            String content = documents.findById(c.documentId()).orElseThrow().getContent();
            assertThat(content.substring(c.startOffset(), c.endOffset())).isEqualTo(c.text());
            if (i > 0) {
                assertThat(c.fusedScore()).isLessThanOrEqualTo(result.chunks().get(i - 1).fusedScore());
            }
        }
    }

    @Test
    void retrievalCarriesGenericMetadataForLaterComparison() {
        RetrievalResult result = retriever.retrieve("parental leave weeks primary caregiver", EMPLOYEE, 10);
        assertThat(result.chunks()).anySatisfy(c -> {
            assertThat(c.documentId()).isEqualTo("HB-V4");
            assertThat(c.supersedes()).containsExactly("HB-V3");
            assertThat(c.authority()).isEqualTo(3);
            assertThat(c.effectiveFrom()).isNotNull();
        });
    }

    @Test
    void unrelatedGibberishRetrievesNothing() {
        RetrievalResult result = retriever.retrieve("zxqv blorf wuggle", EMPLOYEE, 5);
        assertThat(result.isEmpty()).isTrue();
    }

    @Test
    void blankQueryIsRejected() {
        assertThatThrownBy(() -> retriever.retrieve(" ", EMPLOYEE, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void indexIsRebuiltAfterACommittedReIngestion() {
        int before = index.all().size();
        try {
            ingestion.ingest(loader.readCollection(), 100, 0, false);
            assertThat(index.all().size()).isGreaterThan(before);
            assertThat(index.all()).allSatisfy(c -> assertThat(c.length()).isPositive());
        } finally {
            ingestion.ingest(loader.readCollection(), 200, 20, false);
        }
        assertThat(index.all()).hasSize(before);
    }
}
