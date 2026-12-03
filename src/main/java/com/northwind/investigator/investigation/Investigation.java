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

import java.time.Instant;
import java.time.LocalDate;

/**
 * A persisted investigation. Saved before the first stage runs, so every outcome,
 * refusal and failure has an audit record.
 */
@Entity
@Table(name = "investigations", indexes = {
        @Index(name = "idx_investigation_owner", columnList = "username, createdAt"),
        @Index(name = "idx_investigation_parent", columnList = "followUpTo")})
public class Investigation {

    @Id
    @Column(length = 36)
    private String id;

    @Column(nullable = false, length = 128)
    private String username;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Role role;

    /** The question as asked; for a follow-up, the text of the investigation it follows. */
    @Lob
    @Column(nullable = false)
    private String question;

    /** The user's clarification, for a follow-up. */
    @Lob
    private String clarification;

    /** The investigation this one follows up, if any. */
    @Column(length = 36)
    private String followUpTo;

    /** Text used for understanding and retrieval: the question, plus the clarification verbatim. */
    @Lob
    @Column(nullable = false)
    private String investigatedText;

    @Column(nullable = false)
    private LocalDate asOf;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ProcessingState state;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private InvestigationOutcome outcome;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private Stage failedStage;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private FailureCode failureCode;

    /** The report as JSON, once the investigation finished. */
    @Lob
    private String report;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant finishedAt;

    protected Investigation() {
    }

    public Investigation(String id, String username, Role role, String question, String clarification,
                         String followUpTo, String investigatedText, LocalDate asOf, Instant createdAt) {
        this.id = id;
        this.username = username;
        this.role = role;
        this.question = question;
        this.clarification = clarification;
        this.followUpTo = followUpTo;
        this.investigatedText = investigatedText;
        this.asOf = asOf;
        this.state = ProcessingState.IN_PROGRESS;
        this.createdAt = createdAt;
    }

    void finish(InvestigationOutcome outcome, String report, Instant at) {
        this.state = ProcessingState.FINISHED;
        this.outcome = outcome;
        this.report = report;
        this.finishedAt = at;
    }

    void refuse(Instant at) {
        this.state = ProcessingState.REFUSED;
        this.finishedAt = at;
    }

    void fail(Stage stage, FailureCode code, Instant at) {
        this.state = ProcessingState.ERROR;
        this.failedStage = stage;
        this.failureCode = code;
        this.finishedAt = at;
    }

    public String getId() { return id; }
    public String getUsername() { return username; }
    public Role getRole() { return role; }
    public String getQuestion() { return question; }
    public String getClarification() { return clarification; }
    public String getFollowUpTo() { return followUpTo; }
    public String getInvestigatedText() { return investigatedText; }
    public LocalDate getAsOf() { return asOf; }
    public ProcessingState getState() { return state; }
    public InvestigationOutcome getOutcome() { return outcome; }
    public Stage getFailedStage() { return failedStage; }
    public FailureCode getFailureCode() { return failureCode; }
    public String getReport() { return report; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
