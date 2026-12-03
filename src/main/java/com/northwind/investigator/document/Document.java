package com.northwind.investigator.document;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A source document with generic, domain-independent metadata.
 * <p>
 * The engine never interprets the meaning of a document; it only uses these fields:
 * <ul>
 *   <li>{@code classification} - access control (pre-retrieval filter)</li>
 *   <li>{@code authority} - relative weight of the source (higher = more authoritative)</li>
 *   <li>{@code scopeTags} - free-text applicability tags, e.g. {@code region:india}</li>
 *   <li>{@code effectiveFrom/To} - validity period</li>
 *   <li>{@code supersedes} - ids of documents this one explicitly replaces</li>
 * </ul>
 * Offsets of chunks refer to {@link #content}, the normalized document body.
 */
@Entity
@Table(name = "documents")
public class Document {

    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false)
    private String title;

    @Column(length = 32)
    private String version;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Classification classification;

    @Column(nullable = false)
    private int authority;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "document_scope_tags", joinColumns = @JoinColumn(name = "document_id"))
    @Column(name = "tag", length = 128)
    private Set<String> scopeTags = new LinkedHashSet<>();

    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "document_supersedes", joinColumns = @JoinColumn(name = "document_id"))
    @Column(name = "superseded_id", length = 64)
    private Set<String> supersedes = new LinkedHashSet<>();

    @Column(nullable = false)
    private String sourceName;

    @Lob
    @Column(nullable = false)
    private String content;

    /** Hash of metadata + content; used to skip re-ingesting unchanged documents. */
    @Column(nullable = false, length = 64)
    private String contentHash;

    /**
     * Parameters the stored chunks and embeddings were produced with,
     * e.g. {@code size=200;overlap=20;embedding=all-MiniLM-L6-v2}.
     */
    @Column(nullable = false, length = 128)
    private String indexSignature;

    @Column(nullable = false)
    private Instant ingestedAt;

    protected Document() {
    }

    public Document(String id) {
        this.id = id;
    }

    public String getId() { return id; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }

    public Classification getClassification() { return classification; }
    public void setClassification(Classification classification) { this.classification = classification; }

    public int getAuthority() { return authority; }
    public void setAuthority(int authority) { this.authority = authority; }

    public Set<String> getScopeTags() { return scopeTags; }
    public void setScopeTags(Set<String> scopeTags) { this.scopeTags = new LinkedHashSet<>(scopeTags); }

    public LocalDate getEffectiveFrom() { return effectiveFrom; }
    public void setEffectiveFrom(LocalDate effectiveFrom) { this.effectiveFrom = effectiveFrom; }

    public LocalDate getEffectiveTo() { return effectiveTo; }
    public void setEffectiveTo(LocalDate effectiveTo) { this.effectiveTo = effectiveTo; }

    public Set<String> getSupersedes() { return supersedes; }
    public void setSupersedes(Set<String> supersedes) { this.supersedes = new LinkedHashSet<>(supersedes); }

    public String getSourceName() { return sourceName; }
    public void setSourceName(String sourceName) { this.sourceName = sourceName; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public String getContentHash() { return contentHash; }
    public void setContentHash(String contentHash) { this.contentHash = contentHash; }

    public String getIndexSignature() { return indexSignature; }
    public void setIndexSignature(String indexSignature) { this.indexSignature = indexSignature; }

    public Instant getIngestedAt() { return ingestedAt; }
    public void setIngestedAt(Instant ingestedAt) { this.ingestedAt = ingestedAt; }
}
