package com.northwind.investigator.ingestion;

import com.northwind.investigator.config.InvestigatorProperties;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Loads the configured document collection at startup. Invalid documents stop the
 * application with a clear message rather than being silently skipped.
 */
@Component
public class DocumentCollectionLoader implements ApplicationRunner {

    private final ResourcePatternResolver resolver;
    private final DocumentParser parser;
    private final DocumentIngestionService ingestion;
    private final InvestigatorProperties properties;

    public DocumentCollectionLoader(ResourcePatternResolver resolver, DocumentParser parser,
                                    DocumentIngestionService ingestion, InvestigatorProperties properties) {
        this.resolver = resolver;
        this.parser = parser;
        this.ingestion = ingestion;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        InvestigatorProperties.Chunking chunking = properties.chunking();
        ingestion.ingest(readCollection(), chunking.sizeTokens(), chunking.overlapTokens(), false);
    }

    /** Reads and parses every document matching the configured location, in file-name order. */
    public List<SourceDocument> readCollection() {
        String location = properties.documents().location();
        try {
            Resource[] resources = resolver.getResources(location);
            if (resources.length == 0) {
                throw new DocumentValidationException("No documents found at " + location);
            }
            List<SourceDocument> sources = new ArrayList<>();
            for (Resource resource : Arrays.stream(resources)
                    .sorted(Comparator.comparing(Resource::getFilename)).toList()) {
                String raw = resource.getContentAsString(StandardCharsets.UTF_8);
                sources.add(parser.parse(resource.getFilename(), raw));
            }
            return sources;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read documents from " + location, e);
        }
    }
}
