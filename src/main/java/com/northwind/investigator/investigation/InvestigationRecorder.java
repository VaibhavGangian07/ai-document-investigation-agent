package com.northwind.investigator.investigation;

import com.northwind.investigator.investigation.trace.Stage;
import com.northwind.investigator.investigation.trace.TraceEntry;
import com.northwind.investigator.investigation.trace.TraceEntryRepository;
import com.northwind.investigator.investigation.trace.TraceStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

/**
 * Writes investigations and their trace. Every write commits on its own, so the trace
 * up to a failure survives the failure. Database errors propagate: the caller fails closed.
 */
@Component
public class InvestigationRecorder {

    private final InvestigationRepository investigations;
    private final TraceEntryRepository traceEntries;
    private final TransactionTemplate tx;
    private final Clock clock;

    public InvestigationRecorder(InvestigationRepository investigations, TraceEntryRepository traceEntries,
                                 PlatformTransactionManager txManager, Clock clock) {
        this.investigations = investigations;
        this.traceEntries = traceEntries;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    public void start(Investigation investigation) {
        tx.executeWithoutResult(s -> investigations.save(investigation));
    }

    public void append(String investigationId, int sequence, Stage stage, TraceStatus status, String summary,
                       String detailJson, long durationMs) {
        tx.executeWithoutResult(s -> traceEntries.save(new TraceEntry(investigationId, sequence, stage, status,
                summary, detailJson, durationMs, clock.instant())));
    }

    /** Saves an outcome; {@code resumable} is true only when paused for clarification. */
    public void finish(String investigationId, InvestigationOutcome outcome, String reportJson, boolean resumable) {
        update(investigationId, i -> i.finish(outcome, reportJson, resumable, clock.instant()));
    }

    /**
     * Atomically claims a paused investigation for resumption and records the extended text.
     *
     * @return false if it was not awaiting clarification (another request may have claimed it)
     */
    public boolean claimForResume(String investigationId, String investigatedText) {
        Integer updated = tx.execute(s -> investigations.claimForResume(investigationId, investigatedText));
        return updated != null && updated == 1;
    }

    public int lastSequence(String investigationId) {
        return traceEntries.lastSequence(investigationId);
    }

    public void refuse(String investigationId) {
        update(investigationId, i -> i.refuse(clock.instant()));
    }

    public void fail(String investigationId, Stage stage, FailureCode code) {
        update(investigationId, i -> i.fail(stage, code, clock.instant()));
    }

    private void update(String investigationId, java.util.function.Consumer<Investigation> change) {
        tx.executeWithoutResult(s -> {
            Investigation investigation = investigations.findById(investigationId)
                    .orElseThrow(() -> new IllegalStateException("Investigation " + investigationId + " not found"));
            change.accept(investigation);
        });
    }
}
