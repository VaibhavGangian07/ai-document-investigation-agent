package com.northwind.investigator.ingestion;

import com.northwind.investigator.document.Classification;
import com.northwind.investigator.document.Document;
import com.northwind.investigator.document.DocumentChunk;
import com.northwind.investigator.document.DocumentChunkRepository;
import com.northwind.investigator.document.DocumentRepository;
import com.northwind.investigator.ingestion.DocumentIngestionService.IngestionReport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Ingests the real seed collection with the real MiniLM tokenizer.
 * Each test runs in a rolled-back transaction, so the startup ingestion is the baseline.
 */
@SpringBootTest
@Transactional
class DocumentIngestionIntegrationTest {

    @Autowired DocumentCollectionLoader loader;
    @Autowired DocumentIngestionService ingestion;
    @Autowired DocumentRepository documents;
    @Autowired DocumentChunkRepository chunks;

    @Test
    void seedCollectionIsLoadedAtStartup() {
        assertThat(documents.count()).isEqualTo(10);
        assertThat(documents.findAll()).filteredOn(d -> d.getClassification() == Classification.RESTRICTED)
                .extracting(Document::getId)
                .containsExactlyInAnyOrder("COMP-FRAMEWORK", "PROC-SEPARATION");
        assertThat(documents.findById("HB-V4")).get()
                .satisfies(d -> assertThat(d.getSupersedes()).containsExactly("HB-V3"))
                .satisfies(d -> assertThat(d.getIndexSignature()).isEqualTo("size=200;overlap=20;embedding=all-MiniLM-L6-v2"));
    }

    @Test
    void everyChunkIsAnExactSliceOfItsDocumentWithinTheTokenLimit() {
        for (Document doc : documents.findAll()) {
            List<DocumentChunk> docChunks = chunks.findByDocumentIdOrderByChunkIndex(doc.getId());
            assertThat(docChunks).as(doc.getId()).isNotEmpty();
            for (DocumentChunk chunk : docChunks) {
                assertThat(chunk.getText())
                        .isEqualTo(doc.getContent().substring(chunk.getStartOffset(), chunk.getEndOffset()));
                assertThat(chunk.getTokenCount()).isBetween(1, 200);
                assertThat(chunk.getId()).isEqualTo(DocumentChunk.idFor(doc.getId(), chunk.getChunkIndex()));
            }
            // Last chunk reaches the end of the (trimmed) content.
            assertThat(docChunks.get(docChunks.size() - 1).getEndOffset())
                    .isEqualTo(doc.getContent().stripTrailing().length());
        }
    }

    @Test
    void chunksCarryTheirSectionHeading() {
        List<DocumentChunk> handbook = chunks.findByDocumentIdOrderByChunkIndex("HB-V4");
        assertThat(handbook.get(0).getSectionHeading()).startsWith("Northwind Systems Global Employee Handbook");
        assertThat(handbook).anySatisfy(c -> assertThat(c.getSectionHeading()).isNotNull().contains("."));
    }

    @Test
    void reIngestingUnchangedCollectionSkipsEveryDocument() {
        IngestionReport report = ingestion.ingest(loader.readCollection(), 200, 20, false);
        assertThat(report.ingested()).isZero();
        assertThat(report.skipped()).isEqualTo(10);
        assertThat(report.chunks()).isEqualTo(chunks.count());
    }

    @Test
    void changingChunkingParametersReChunksEveryDocument() {
        long before = chunks.count();
        IngestionReport report = ingestion.ingest(loader.readCollection(), 100, 0, false);
        assertThat(report.ingested()).isEqualTo(10);
        assertThat(report.indexSignature()).isEqualTo("size=100;overlap=0;embedding=all-MiniLM-L6-v2");
        assertThat(chunks.count()).isEqualTo(report.chunks()).isGreaterThan(before);
        assertThat(chunks.findAll()).allSatisfy(c -> assertThat(c.getTokenCount()).isLessThanOrEqualTo(100));
    }

    @Test
    void documentsMissingFromTheCollectionAreRemoved() {
        List<SourceDocument> withoutNotes = new ArrayList<>(loader.readCollection());
        withoutNotes.removeIf(d -> d.id().equals("NOTES-OFFSITE"));
        IngestionReport report = ingestion.ingest(withoutNotes, 200, 20, false);
        assertThat(report.removed()).isEqualTo(1);
        assertThat(documents.existsById("NOTES-OFFSITE")).isFalse();
        assertThat(chunks.countByDocumentId("NOTES-OFFSITE")).isZero();
    }

    @Test
    void duplicateIdsAreRejected() {
        List<SourceDocument> collection = new ArrayList<>(loader.readCollection());
        collection.add(collection.get(0));
        assertThatThrownBy(() -> ingestion.ingest(collection, 200, 20, false))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("Duplicate");
    }

    @Test
    void supersedingAnUnknownDocumentIsRejected() {
        List<SourceDocument> collection = new ArrayList<>(loader.readCollection());
        collection.removeIf(d -> d.id().equals("HB-V3"));
        assertThatThrownBy(() -> ingestion.ingest(collection, 200, 20, false))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("HB-V3");
    }
}
