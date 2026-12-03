package com.northwind.investigator.investigation.trace;

import com.northwind.investigator.investigation.InvestigationRecorder;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Map;

/**
 * The audit trace of one running investigation. Each stage is begun, then ended with a
 * status, a one-line summary and structured details; the entry is persisted immediately.
 * Not thread-safe; one instance per run of an investigation. Passed to graph nodes with the run
 * configuration, never stored in a checkpoint.
 */
public final class InvestigationTrace {

    private final String investigationId;
    private final InvestigationRecorder recorder;
    private final ObjectMapper json;
    private final Clock clock;
    private int sequence;
    private Stage current;
    private long startedAt;

    /**
     * @param lastSequence the sequence of the investigation's last trace entry (0 for a new one), so a
     *                     resumed investigation continues its trace
     */
    public InvestigationTrace(String investigationId, int lastSequence, InvestigationRecorder recorder,
                              ObjectMapper json, Clock clock) {
        this.investigationId = investigationId;
        this.sequence = lastSequence;
        this.recorder = recorder;
        this.json = json;
        this.clock = clock;
    }

    public void begin(Stage stage) {
        begin(stage, clock.millis());
    }

    /** Begins a stage that started earlier, e.g. input validation before the investigation was saved. */
    public void begin(Stage stage, long startedAtMillis) {
        this.current = stage;
        this.startedAt = startedAtMillis;
    }

    /** Ends the current stage. {@code detail} is serialized to JSON (records, maps and lists). */
    public void end(TraceStatus status, String summary, Object detail) {
        if (current == null) {
            throw new IllegalStateException("No stage in progress");
        }
        recorder.append(investigationId, sequence + 1, current, status, summary,
                json.writeValueAsString(detail == null ? Map.of() : detail), clock.millis() - startedAt);
        // Only after the entry is saved: a failed save still reports the stage it failed in.
        sequence++;
        current = null;
    }

    /** The stage in progress, or null between stages. */
    public Stage current() {
        return current;
    }

    public String investigationId() {
        return investigationId;
    }
}
