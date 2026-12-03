package com.northwind.investigator.retrieval;

import com.northwind.investigator.document.Document;
import com.northwind.investigator.document.DocumentChunk;
import com.northwind.investigator.document.DocumentChunkRepository;
import com.northwind.investigator.embedding.Vectors;
import com.northwind.investigator.ingestion.DocumentIngestionService.CorpusChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

/**
 * In-memory snapshot of all chunks used by vector and keyword search.
 * Rebuilt from the database after every committed ingestion, so searches never see
 * a half-written corpus. Adequate for small and medium collections; a dedicated
 * vector store would replace it at larger scale.
 */
@Component
public class ChunkIndex {

    private static final Logger log = LoggerFactory.getLogger(ChunkIndex.class);

    private final DocumentChunkRepository chunks;
    private volatile List<IndexedChunk> snapshot = List.of();

    public ChunkIndex(DocumentChunkRepository chunks) {
        this.chunks = chunks;
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onCorpusChanged(CorpusChangedEvent event) {
        rebuild();
    }

    @Transactional(readOnly = true)
    public void rebuild() {
        List<IndexedChunk> built = chunks.findAllWithDocument().stream().map(ChunkIndex::toIndexed).toList();
        snapshot = built;
        log.info("Chunk index rebuilt: {} chunks", built.size());
    }

    public List<IndexedChunk> all() {
        return snapshot;
    }

    private static IndexedChunk toIndexed(DocumentChunk c) {
        Document d = c.getDocument();
        return IndexedChunk.of(c.getId(), d.getId(), d.getTitle(), d.getVersion(), d.getClassification(),
                d.getAuthority(), d.getScopeTags(), d.getEffectiveFrom(), d.getEffectiveTo(), d.getSupersedes(),
                c.getSectionHeading(), c.getStartOffset(), c.getEndOffset(), c.getText(),
                Vectors.fromBytes(c.getEmbedding()));
    }
}
