package com.northwind.investigator.evaluation;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.ingestion.DocumentCollectionLoader;
import com.northwind.investigator.ingestion.DocumentIngestionService;
import com.northwind.investigator.ingestion.DocumentIngestionService.IngestionReport;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Re-chunks and re-embeds the document collection with different chunking parameters, so the
 * retrieval evaluation can compare configurations without restarting the application. Exists only
 * under the {@code evaluation} profile (which uses its own database) and is HR-only.
 * <p>
 * The change lasts until the next start: at startup the collection is re-chunked with the
 * configured values again.
 */
@Profile("evaluation")
@RestController
@RequestMapping("/api/eval")
public class EvaluationIndexController {

    private final DocumentCollectionLoader loader;
    private final DocumentIngestionService ingestion;
    private final InvestigatorProperties properties;

    public EvaluationIndexController(DocumentCollectionLoader loader, DocumentIngestionService ingestion,
                                     InvestigatorProperties properties) {
        this.loader = loader;
        this.ingestion = ingestion;
        this.properties = properties;
    }

    @PostMapping("/reindex")
    public IngestionReport reindex(@Valid @RequestBody ReindexRequest request) {
        InvestigatorProperties.Chunking configured = properties.chunking();
        InvestigatorProperties.Chunking chunking = new InvestigatorProperties.Chunking(
                request.sizeTokens() == null ? configured.sizeTokens() : request.sizeTokens(),
                request.overlapPercent() == null ? configured.overlapPercent() : request.overlapPercent());
        return ingestion.ingest(loader.readCollection(), chunking.sizeTokens(), chunking.overlapTokens(), true);
    }

    /**
     * @param sizeTokens     chunk size in tokens; the configured value when omitted
     * @param overlapPercent overlap as a percentage of the chunk size; the configured value when omitted
     */
    public record ReindexRequest(
            @Min(16) @Max(256) Integer sizeTokens,
            @Min(0) @Max(50) Integer overlapPercent) {
    }
}
