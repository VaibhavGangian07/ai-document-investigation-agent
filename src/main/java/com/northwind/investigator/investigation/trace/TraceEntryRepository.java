package com.northwind.investigator.investigation.trace;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TraceEntryRepository extends JpaRepository<TraceEntry, Long> {

    List<TraceEntry> findByInvestigationIdOrderBySequence(String investigationId);
}
