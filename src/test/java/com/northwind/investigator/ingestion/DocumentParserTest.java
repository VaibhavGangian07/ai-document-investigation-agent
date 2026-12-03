package com.northwind.investigator.ingestion;

import com.northwind.investigator.document.Classification;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentParserTest {

    private final DocumentParser parser = new DocumentParser();

    private static final String VALID = """
            ---
            id: DOC-1
            title: Sample Policy
            version: "2.0"
            classification: restricted
            authority: 3
            scope: [region:india, team:platform]
            effective-from: 2025-04-01
            effective-to: 2025-12-31
            supersedes: [DOC-0]
            ---

            # Heading

            Body text.
            """;

    @Test
    void parsesAllGenericMetadataAndBody() {
        SourceDocument doc = parser.parse("doc.md", VALID);
        assertThat(doc.id()).isEqualTo("DOC-1");
        assertThat(doc.title()).isEqualTo("Sample Policy");
        assertThat(doc.version()).isEqualTo("2.0");
        assertThat(doc.classification()).isEqualTo(Classification.RESTRICTED);
        assertThat(doc.authority()).isEqualTo(3);
        assertThat(doc.scopeTags()).containsExactly("region:india", "team:platform");
        assertThat(doc.effectiveFrom()).isEqualTo(LocalDate.of(2025, 4, 1));
        assertThat(doc.effectiveTo()).isEqualTo(LocalDate.of(2025, 12, 31));
        assertThat(doc.supersedes()).containsExactly("DOC-0");
        assertThat(doc.body()).isEqualTo("# Heading\n\nBody text.\n");
    }

    @Test
    void optionalFieldsMayBeOmitted() {
        SourceDocument doc = parser.parse("doc.md", """
                ---
                id: DOC-2
                title: Minimal
                classification: PUBLIC
                authority: 1
                ---
                Body.
                """);
        assertThat(doc.version()).isNull();
        assertThat(doc.scopeTags()).isEmpty();
        assertThat(doc.supersedes()).isEmpty();
        assertThat(doc.effectiveFrom()).isNull();
        assertThat(doc.effectiveTo()).isNull();
    }

    @Test
    void windowsLineEndingsGiveIdenticalBodyAndOffsets() {
        SourceDocument unix = parser.parse("doc.md", VALID);
        SourceDocument windows = parser.parse("doc.md", "﻿" + VALID.replace("\n", "\r\n"));
        assertThat(windows.body()).isEqualTo(unix.body());
    }

    @Test
    void rejectsMissingFrontMatter() {
        assertThatThrownBy(() -> parser.parse("doc.md", "# Just a body"))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("front-matter");
    }

    @Test
    void rejectsMissingRequiredField() {
        assertThatThrownBy(() -> parser.parse("doc.md", VALID.replace("title: Sample Policy\n", "")))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("'title'");
    }

    @Test
    void rejectsUnknownClassification() {
        assertThatThrownBy(() -> parser.parse("doc.md", VALID.replace("restricted", "secret")))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("classification");
    }

    @Test
    void rejectsAuthorityOutOfRangeOrNotInteger() {
        assertThatThrownBy(() -> parser.parse("doc.md", VALID.replace("authority: 3", "authority: 11")))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("authority");
        assertThatThrownBy(() -> parser.parse("doc.md", VALID.replace("authority: 3", "authority: high")))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("authority");
    }

    @Test
    void rejectsEffectiveToBeforeEffectiveFrom() {
        assertThatThrownBy(() -> parser.parse("doc.md", VALID.replace("2025-12-31", "2025-01-01")))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("effective-to");
    }

    @Test
    void rejectsUnknownFieldsToCatchTypos() {
        assertThatThrownBy(() -> parser.parse("doc.md", VALID.replace("authority: 3", "authority: 3\nauthorty: 2")))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("authorty");
    }

    @Test
    void rejectsSelfSupersession() {
        assertThatThrownBy(() -> parser.parse("doc.md", VALID.replace("[DOC-0]", "[DOC-1]")))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("supersede itself");
    }

    @Test
    void rejectsEmptyBody() {
        assertThatThrownBy(() -> parser.parse("doc.md", """
                ---
                id: DOC-3
                title: Empty
                classification: PUBLIC
                authority: 1
                ---

                """))
                .isInstanceOf(DocumentValidationException.class).hasMessageContaining("empty");
    }
}
