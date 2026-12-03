package com.northwind.investigator.graph;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A LangGraph4j checkpoint: the graph state after a node, and the node to run next.
 * Internal execution state only; never exposed through the API. The audit trail is kept
 * separately and outlives checkpoints, which are deleted once an investigation ends.
 */
@Entity
@Table(name = "graph_checkpoints", indexes = @Index(name = "idx_checkpoint_thread", columnList = "threadId, sequence"))
public class GraphCheckpoint {

    @Id
    @Column(length = 36)
    private String id;

    @Column(nullable = false, length = 64)
    private String threadId;

    /** Order within the thread; the highest is the latest. */
    @Column(nullable = false)
    private int sequence;

    @Column(length = 64)
    private String nodeId;

    @Column(length = 64)
    private String nextNodeId;

    @Lob
    @Column(nullable = false)
    private String state;

    @Column(nullable = false)
    private Instant savedAt;

    protected GraphCheckpoint() {
    }

    public GraphCheckpoint(String id, String threadId, int sequence, String nodeId, String nextNodeId, String state,
                           Instant savedAt) {
        this.id = id;
        this.threadId = threadId;
        this.sequence = sequence;
        this.nodeId = nodeId;
        this.nextNodeId = nextNodeId;
        this.state = state;
        this.savedAt = savedAt;
    }

    void replace(String nodeId, String nextNodeId, String state, Instant savedAt) {
        this.nodeId = nodeId;
        this.nextNodeId = nextNodeId;
        this.state = state;
        this.savedAt = savedAt;
    }

    public String getId() { return id; }
    public String getThreadId() { return threadId; }
    public int getSequence() { return sequence; }
    public String getNodeId() { return nodeId; }
    public String getNextNodeId() { return nextNodeId; }
    public String getState() { return state; }
    public Instant getSavedAt() { return savedAt; }
}
