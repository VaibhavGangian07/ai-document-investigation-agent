package com.northwind.investigator.investigation.trace;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * One stage of an investigation as recorded in the audit trace: what went in and out,
 * each decision and its reason, rejected evidence or claims, retries and duration.
 */
@Entity
@Table(name = "trace_entries",
        uniqueConstraints = @UniqueConstraint(name = "uk_trace_sequence", columnNames = {"investigationId", "sequence"}),
        indexes = @Index(name = "idx_trace_investigation", columnList = "investigationId"))
public class TraceEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 36)
    private String investigationId;

    @Column(nullable = false)
    private int sequence;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 32)
    private Stage stage;

    /** The graph node that ran the stage, or {@code service} for steps outside the graph. */
    @Column(nullable = false, length = 32)
    private String node;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private TraceStatus status;

    @Column(nullable = false, length = 1000)
    private String summary;

    /** Stage details as JSON. */
    @Lob
    @Column(nullable = false)
    private String detail;

    @Column(nullable = false)
    private long durationMs;

    @Column(nullable = false)
    private Instant recordedAt;

    protected TraceEntry() {
    }

    public TraceEntry(String investigationId, int sequence, Stage stage, TraceStatus status, String summary,
                      String detail, long durationMs, Instant recordedAt) {
        this.investigationId = investigationId;
        this.sequence = sequence;
        this.stage = stage;
        this.node = stage.node();
        this.status = status;
        this.summary = summary.length() <= 1000 ? summary : summary.substring(0, 997) + "...";
        this.detail = detail;
        this.durationMs = durationMs;
        this.recordedAt = recordedAt;
    }

    public Long getId() { return id; }
    public String getInvestigationId() { return investigationId; }
    public int getSequence() { return sequence; }
    public Stage getStage() { return stage; }
    public String getNode() { return node; }
    public TraceStatus getStatus() { return status; }
    public String getSummary() { return summary; }
    public String getDetail() { return detail; }
    public long getDurationMs() { return durationMs; }
    public Instant getRecordedAt() { return recordedAt; }
}
