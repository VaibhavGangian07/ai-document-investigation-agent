package com.northwind.investigator.investigation.trace;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface TraceEntryRepository extends JpaRepository<TraceEntry, Long> {

    List<TraceEntry> findByInvestigationIdOrderBySequence(String investigationId);

    @Query("select coalesce(max(t.sequence), 0) from TraceEntry t where t.investigationId = :investigationId")
    int lastSequence(String investigationId);
}
