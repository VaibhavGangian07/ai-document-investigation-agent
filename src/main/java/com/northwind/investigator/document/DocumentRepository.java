package com.northwind.investigator.document;

import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface DocumentRepository extends JpaRepository<Document, String> {

    List<Document> findByClassificationIn(Collection<Classification> classifications, Sort sort);
}
