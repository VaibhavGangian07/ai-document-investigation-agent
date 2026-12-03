package com.northwind.investigator.investigation;

import com.northwind.investigator.investigation.trace.Stage;
import com.northwind.investigator.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;

/**
 * A persisted investigation. Saved before the first stage runs, so every outcome,
 * refusal and failure has an audit record.
 * <p>
 * An investigation paused for clarification is FINISHED with outcome CLARIFICATION_REQUIRED and
 * {@code resumable = true}. Resuming it flips {@code resumable} back to false atomically, so only one
 * clarification can resume it. At the clarification limit it stays CLARIFICATION_REQUIRED but is no
 * longer resumable.
 */
@Entity
@Table(name = "investigations", indexes = @Index(name = "idx_investigation_owner", columnList = "username, createdAt"))
public class Investigation {

    @Id
    @Column(length = 36)
    private String id;

    @Column(nullable = false, length = 128)
    private String username;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Role role;

    /** The question as asked, verbatim. */
    @Lob
    @Column(nullable = false)
    private String question;

    /** Text used for understanding and retrieval: the question plus every clarification, verbatim. */
    @Lob
    @Column(nullable = false)
    private String investigatedText;

    @Column(nullable = false)
    private LocalDate asOf;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private ProcessingState state;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 32)
    private InvestigationOutcome outcome;

    /** Whether the investigation is paused and waiting for the user's clarification. */
    @Column(nullable = false)
    private boolean resumable;

    /** Clarifications the user has given so far. */
    @Column(nullable = false)
    private int clarificationRounds;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 32)
    private Stage failedStage;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 32)
    private FailureCode failureCode;

    /** The latest report as JSON (also for a paused investigation). */
    @Lob
    private String report;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant finishedAt;

    protected Investigation() {
    }

    public Investigation(String id, String username, Role role, String question, LocalDate asOf, Instant createdAt) {
        this.id = id;
        this.username = username;
        this.role = role;
        this.question = question;
        this.investigatedText = question;
        this.asOf = asOf;
        this.state = ProcessingState.IN_PROGRESS;
        this.createdAt = createdAt;
    }

    void finish(InvestigationOutcome outcome, String report, boolean resumable, Instant at) {
        this.state = ProcessingState.FINISHED;
        this.outcome = outcome;
        this.report = report;
        this.resumable = resumable;
        this.finishedAt = at;
    }

    void refuse(Instant at) {
        this.state = ProcessingState.REFUSED;
        this.resumable = false;
        this.finishedAt = at;
    }

    void fail(Stage stage, FailureCode code, Instant at) {
        this.state = ProcessingState.ERROR;
        this.resumable = false;
        this.failedStage = stage;
        this.failureCode = code;
        this.finishedAt = at;
    }

    public String getId() { return id; }
    public String getUsername() { return username; }
    public Role getRole() { return role; }
    public String getQuestion() { return question; }
    public String getInvestigatedText() { return investigatedText; }
    public LocalDate getAsOf() { return asOf; }
    public ProcessingState getState() { return state; }
    public InvestigationOutcome getOutcome() { return outcome; }
    public boolean isResumable() { return resumable; }
    public int getClarificationRounds() { return clarificationRounds; }
    public Stage getFailedStage() { return failedStage; }
    public FailureCode getFailureCode() { return failureCode; }
    public String getReport() { return report; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
