package com.northwind.investigator.ingestion;

import com.northwind.investigator.document.Document;
import com.northwind.investigator.document.DocumentChunk;
import com.northwind.investigator.document.DocumentChunkRepository;
import com.northwind.investigator.document.DocumentRepository;
import com.northwind.investigator.embedding.TextEmbedder;
import com.northwind.investigator.embedding.Vectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stores a document collection and its chunks.
 * <p>
 * Ingestion is idempotent: a document whose content, metadata and chunking parameters
 * are unchanged is skipped. Documents no longer present in the collection are removed.
 */
@Service
public class DocumentIngestionService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestionService.class);
    private static final Pattern HEADING = Pattern.compile("(?m)^#{1,6}\\s+(.+?)\\s*#*\\s*$");

    private final DocumentRepository documents;
    private final DocumentChunkRepository chunks;
    private final Chunker chunker;
    private final TextEmbedder embedder;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public DocumentIngestionService(DocumentRepository documents, DocumentChunkRepository chunks,
                                    Chunker chunker, TextEmbedder embedder,
                                    ApplicationEventPublisher events, Clock clock) {
        this.documents = documents;
        this.chunks = chunks;
        this.chunker = chunker;
        this.embedder = embedder;
        this.events = events;
        this.clock = clock;
    }

    /**
     * @param sources       the complete collection; documents not in it are removed
     * @param sizeTokens    chunk size in tokens
     * @param overlapTokens overlap between consecutive chunks in tokens
     * @param force         re-chunk every document even if unchanged
     */
    @Transactional
    public IngestionReport ingest(List<SourceDocument> sources, int sizeTokens, int overlapTokens, boolean force) {
        validateCollection(sources);
        String signature = "size=%d;overlap=%d;embedding=%s".formatted(sizeTokens, overlapTokens, embedder.modelId());
        int ingested = 0;
        int skipped = 0;
        int chunkCount = 0;

        for (SourceDocument source : sources) {
            String hash = hash(source);
            Document existing = documents.findById(source.id()).orElse(null);
            if (!force && existing != null && existing.getContentHash().equals(hash)
                    && existing.getIndexSignature().equals(signature)) {
                skipped++;
                chunkCount += (int) chunks.countByDocumentId(source.id());
                continue;
            }
            if (existing != null) {
                chunks.deleteByDocumentId(source.id());
                chunks.flush();
            }
            Document document = existing != null ? existing : new Document(source.id());
            apply(document, source, hash, signature);
            documents.save(document);
            List<DocumentChunk> created = buildChunks(document, sizeTokens, overlapTokens);
            chunks.saveAll(created);
            chunkCount += created.size();
            ingested++;
        }

        Set<String> keep = new HashSet<>();
        sources.forEach(s -> keep.add(s.id()));
        int removed = 0;
        for (Document stale : documents.findAll()) {
            if (!keep.contains(stale.getId())) {
                chunks.deleteByDocumentId(stale.getId());
                documents.delete(stale);
                removed++;
            }
        }

        IngestionReport report = new IngestionReport(sources.size(), ingested, skipped, removed, chunkCount, signature);
        log.info("Document ingestion finished: {}", report);
        // Search indexes rebuild from the committed state (see ChunkIndex).
        events.publishEvent(new CorpusChangedEvent(report));
        return report;
    }

    private List<DocumentChunk> buildChunks(Document document, int sizeTokens, int overlapTokens) {
        String content = document.getContent();
        TreeMap<Integer, String> headings = headings(content);
        List<DocumentChunk> result = new ArrayList<>();
        int index = 0;
        for (Chunker.ChunkSpan span : chunker.chunk(content, sizeTokens, overlapTokens)) {
            Map.Entry<Integer, String> heading = headings.floorEntry(span.start());
            String text = content.substring(span.start(), span.end());
            result.add(new DocumentChunk(document, index++, span.start(), span.end(), span.tokenCount(),
                    heading == null ? null : heading.getValue(),
                    text, Vectors.toBytes(embedder.embed(text))));
        }
        return result;
    }

    private static TreeMap<Integer, String> headings(String content) {
        TreeMap<Integer, String> headings = new TreeMap<>();
        Matcher m = HEADING.matcher(content);
        while (m.find()) {
            headings.put(m.start(), m.group(1));
        }
        return headings;
    }

    private void apply(Document document, SourceDocument source, String hash, String signature) {
        document.setTitle(source.title());
        document.setVersion(source.version());
        document.setClassification(source.classification());
        document.setAuthority(source.authority());
        document.setScopeTags(new HashSet<>(source.scopeTags()));
        document.setEffectiveFrom(source.effectiveFrom());
        document.setEffectiveTo(source.effectiveTo());
        document.setSupersedes(new HashSet<>(source.supersedes()));
        document.setSourceName(source.sourceName());
        document.setContent(source.body());
        document.setContentHash(hash);
        document.setIndexSignature(signature);
        document.setIngestedAt(Instant.now(clock));
    }

    private static void validateCollection(List<SourceDocument> sources) {
        Set<String> ids = new HashSet<>();
        for (SourceDocument source : sources) {
            if (!ids.add(source.id())) {
                throw new DocumentValidationException("Duplicate document id '" + source.id() + "' (" + source.sourceName() + ")");
            }
        }
        for (SourceDocument source : sources) {
            for (String superseded : source.supersedes()) {
                if (!ids.contains(superseded)) {
                    throw new DocumentValidationException(source.sourceName()
                            + ": supersedes unknown document '" + superseded + "'");
                }
            }
        }
    }

    private static String hash(SourceDocument source) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            // The record's toString covers every metadata field and the body.
            return HexFormat.of().formatHex(digest.digest(source.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record IngestionReport(int documents, int ingested, int skipped, int removed, int chunks,
                                  String indexSignature) {
    }

    /** Published after every ingestion run, whether or not anything changed. */
    public record CorpusChangedEvent(IngestionReport report) {
    }
}
