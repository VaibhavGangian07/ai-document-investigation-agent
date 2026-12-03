package com.northwind.investigator.document;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * A contiguous slice of a document's content. {@code text} is always exactly
 * {@code document.content.substring(startOffset, endOffset)}, so quotes and
 * evaluation labels can be checked against character offsets.
 */
@Entity
@Table(name = "document_chunks", indexes = @Index(name = "idx_chunk_document", columnList = "document_id"))
public class DocumentChunk {

    /** {@code <documentId>#<zero-padded index>}, e.g. {@code HB-V4#003}. */
    @Id
    @Column(length = 80)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "document_id", nullable = false)
    private Document document;

    @Column(nullable = false)
    private int chunkIndex;

    /** Inclusive start offset in the document content. */
    @Column(nullable = false)
    private int startOffset;

    /** Exclusive end offset in the document content. */
    @Column(nullable = false)
    private int endOffset;

    @Column(nullable = false)
    private int tokenCount;

    /** Nearest heading above the chunk start, used in citations; may be null. */
    private String sectionHeading;

    @Lob
    @Column(nullable = false)
    private String text;

    /** L2-normalized embedding of {@link #text}, little-endian float32. */
    @Lob
    @Column(nullable = false)
    private byte[] embedding;

    protected DocumentChunk() {
    }

    public DocumentChunk(Document document, int chunkIndex, int startOffset, int endOffset,
                         int tokenCount, String sectionHeading, String text, byte[] embedding) {
        this.id = idFor(document.getId(), chunkIndex);
        this.document = document;
        this.chunkIndex = chunkIndex;
        this.startOffset = startOffset;
        this.endOffset = endOffset;
        this.tokenCount = tokenCount;
        this.sectionHeading = sectionHeading;
        this.text = text;
        this.embedding = embedding;
    }

    public static String idFor(String documentId, int chunkIndex) {
        return "%s#%03d".formatted(documentId, chunkIndex);
    }

    public String getId() { return id; }
    public Document getDocument() { return document; }
    public int getChunkIndex() { return chunkIndex; }
    public int getStartOffset() { return startOffset; }
    public int getEndOffset() { return endOffset; }
    public int getTokenCount() { return tokenCount; }
    public String getSectionHeading() { return sectionHeading; }
    public String getText() { return text; }
    public byte[] getEmbedding() { return embedding; }
}
