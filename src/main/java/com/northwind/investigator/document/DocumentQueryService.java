package com.northwind.investigator.document;

import com.northwind.investigator.security.AccessScope;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Read access to documents, always restricted to the caller's {@link AccessScope}.
 */
@Service
@Transactional(readOnly = true)
public class DocumentQueryService {

    private final DocumentRepository documents;
    private final DocumentChunkRepository chunks;

    public DocumentQueryService(DocumentRepository documents, DocumentChunkRepository chunks) {
        this.documents = documents;
        this.chunks = chunks;
    }

    /** Documents the caller may read; others are omitted, not reported. */
    public List<DocumentSummary> list(AccessScope scope) {
        return documents.findByClassificationIn(scope.classifications(), Sort.by("id")).stream()
                .map(this::summary)
                .toList();
    }

    /**
     * A single document. Explicitly requesting a document outside the caller's scope is
     * an access violation (403), distinct from a document that does not exist (404).
     */
    public DocumentDetail get(String id, AccessScope scope) {
        Document document = documents.findById(id).orElseThrow(() -> new DocumentNotFoundException(id));
        if (!scope.canRead(document.getClassification())) {
            throw new AccessDeniedException("Role " + scope.role() + " cannot read "
                    + document.getClassification() + " document " + id);
        }
        return new DocumentDetail(summary(document), document.getContent());
    }

    private DocumentSummary summary(Document d) {
        return new DocumentSummary(d.getId(), d.getTitle(), d.getVersion(), d.getClassification(),
                d.getAuthority(), new TreeSet<>(d.getScopeTags()), d.getEffectiveFrom(), d.getEffectiveTo(),
                new TreeSet<>(d.getSupersedes()), chunks.countByDocumentId(d.getId()));
    }

    public record DocumentSummary(String id, String title, String version, Classification classification,
                                  int authority, Set<String> scopeTags, LocalDate effectiveFrom,
                                  LocalDate effectiveTo, Set<String> supersedes, long chunkCount) {
    }

    public record DocumentDetail(DocumentSummary metadata, String content) {
    }
}
