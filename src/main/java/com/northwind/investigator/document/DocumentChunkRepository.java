package com.northwind.investigator.document;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface DocumentChunkRepository extends JpaRepository<DocumentChunk, String> {

    List<DocumentChunk> findByDocumentIdOrderByChunkIndex(String documentId);

    long countByDocumentId(String documentId);

    @Query("select c from DocumentChunk c join fetch c.document order by c.id")
    List<DocumentChunk> findAllWithDocument();

    @Modifying
    @Query("delete from DocumentChunk c where c.document.id = :documentId")
    void deleteByDocumentId(@Param("documentId") String documentId);
}
