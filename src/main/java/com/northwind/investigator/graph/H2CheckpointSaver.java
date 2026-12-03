package com.northwind.investigator.graph;

import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.action.InterruptionMetadata;
import org.bsc.langgraph4j.checkpoint.AbstractCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.bsc.langgraph4j.serializer.StateSerializer;
import org.bsc.langgraph4j.state.AgentState;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedList;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Durable LangGraph4j checkpoints in the application's H2 database, so an investigation
 * paused for clarification survives a restart. One thread per investigation (thread id =
 * investigation id). Each write commits on its own.
 * <p>
 * Releasing a thread (end of a run) keeps its checkpoints; they are deleted explicitly with
 * {@link #deleteThread(String)} once the final result and audit trail are persisted.
 */
public class H2CheckpointSaver extends AbstractCheckpointSaver {

    private final GraphCheckpointRepository repository;
    private final StateSerializer<? extends AgentState> serializer;
    private final TransactionTemplate tx;
    private final Clock clock;

    public H2CheckpointSaver(GraphCheckpointRepository repository, StateSerializer<? extends AgentState> serializer,
                             PlatformTransactionManager txManager, Clock clock) {
        this.repository = repository;
        this.serializer = serializer;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    @Override
    protected LinkedList<Checkpoint> loadCheckpoints(RunnableConfig config) throws Exception {
        LinkedList<Checkpoint> checkpoints = new LinkedList<>();
        for (GraphCheckpoint row : repository.findByThreadIdOrderBySequenceDesc(threadId(config))) {
            checkpoints.add(Checkpoint.builder()
                    .id(row.getId())
                    .nodeId(row.getNodeId())
                    .nextNodeId(row.getNextNodeId())
                    .state(serializer.readDataFromString(row.getState()).data())
                    .savedAt(row.getSavedAt())
                    .build());
        }
        return checkpoints;
    }

    @Override
    protected void insertedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint)
            throws Exception {
        String state = serializer.writeDataAsString(checkpoint.state());
        String threadId = threadId(config);
        tx.executeWithoutResult(s -> repository.save(new GraphCheckpoint(checkpoint.id(), threadId,
                checkpoints.size(), checkpoint.nodeId(), checkpoint.nextNodeId(), state, now(checkpoint))));
    }

    @Override
    protected void updatedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint)
            throws Exception {
        String state = serializer.writeDataAsString(checkpoint.state());
        tx.executeWithoutResult(s -> repository.findById(checkpoint.id())
                .orElseThrow(() -> new IllegalStateException("Checkpoint " + checkpoint.id() + " not found"))
                .replace(checkpoint.nodeId(), checkpoint.nextNodeId(), state, now(checkpoint)));
    }

    @Override
    protected Tag releaseCheckpoints(RunnableConfig config, LinkedList<Checkpoint> checkpoints, String message) {
        return new Tag(threadId(config), checkpoints);
    }

    @Override
    protected Tag releaseCheckpointsOnError(RunnableConfig config, LinkedList<Checkpoint> checkpoints,
                                            Throwable exception) {
        return new Tag(threadId(config), checkpoints);
    }

    /** Deletes every checkpoint of a thread. */
    public int deleteThread(String threadId) {
        Integer deleted = tx.execute(s -> repository.deleteByThreadId(threadId));
        return deleted == null ? 0 : deleted;
    }

    private Instant now(Checkpoint checkpoint) {
        return checkpoint.savedAt() == null || Checkpoint.UNKNOWN_SAVED_AT.equals(checkpoint.savedAt())
                ? clock.instant() : checkpoint.savedAt();
    }

    /** Interruptions need no extra bookkeeping: the checkpoint written before the pause holds the state. */
    @Override
    public <State extends AgentState> CompletableFuture<InterruptionMetadata<State>> registerInterruption(
            RunnableConfig config, InterruptionMetadata<State> interruptionMetadata) {
        return CompletableFuture.completedFuture(interruptionMetadata);
    }

    /** Released-thread tags are not kept: a thread's checkpoints are deleted once its investigation ends. */
    @Override
    public Optional<Tag> tag(RunnableConfig config, Integer version) {
        return Optional.empty();
    }
}
