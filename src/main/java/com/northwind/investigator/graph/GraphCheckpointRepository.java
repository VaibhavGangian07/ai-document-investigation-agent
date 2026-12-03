package com.northwind.investigator.graph;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface GraphCheckpointRepository extends JpaRepository<GraphCheckpoint, String> {

    List<GraphCheckpoint> findByThreadIdOrderBySequenceDesc(String threadId);

    long countByThreadId(String threadId);

    @Modifying
    @Query("delete from GraphCheckpoint c where c.threadId = :threadId")
    int deleteByThreadId(String threadId);
}
