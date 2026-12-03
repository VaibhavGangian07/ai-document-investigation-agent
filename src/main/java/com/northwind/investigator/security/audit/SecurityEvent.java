package com.northwind.investigator.security.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * A persisted security-relevant event. Never contains passwords or document content.
 */
@Entity
@Table(name = "security_events", indexes = @Index(name = "idx_security_event_time", columnList = "occurredAt"))
public class SecurityEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 32)
    private SecurityEventType type;

    /** Authenticated or attempted username; null if none was supplied. */
    @Column(length = 128)
    private String username;

    @Column(nullable = false, length = 10)
    private String httpMethod;

    @Column(nullable = false, length = 512)
    private String path;

    @Column(length = 512)
    private String detail;

    @Column(nullable = false)
    private Instant occurredAt;

    protected SecurityEvent() {
    }

    public SecurityEvent(SecurityEventType type, String username, String httpMethod, String path,
                         String detail, Instant occurredAt) {
        this.type = type;
        this.username = truncate(username, 128);
        this.httpMethod = httpMethod;
        this.path = truncate(path, 512);
        this.detail = truncate(detail, 512);
        this.occurredAt = occurredAt;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    public Long getId() { return id; }
    public SecurityEventType getType() { return type; }
    public String getUsername() { return username; }
    public String getHttpMethod() { return httpMethod; }
    public String getPath() { return path; }
    public String getDetail() { return detail; }
    public Instant getOccurredAt() { return occurredAt; }
}
