package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.document.MarkdownHeadings;
import com.northwind.investigator.investigation.InvestigationReport.SourceCitation;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;
import com.northwind.investigator.security.AccessScope;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Stage ⑪a: deterministic validation of the composed claims, before any of them can be returned.
 * <p>
 * Each citation is checked on its own and dropped when its chunk was not retrieved, was excluded by
 * content screening, is outside the caller's access scope, its quote is not verbatim in the chunk,
 * the quote overlaps text removed by content screening, or the quote is not part of the verified
 * evidence supporting the claim's required item (so a claim cannot rest on a superseded or
 * out-of-scope source that comparison set aside). A claim is then removed when it is for an
 * unknown required item, has no valid citation left, or states a number none of its remaining
 * quotes contains.
 */
@Component
public class ClaimValidator {

    public enum CitationRejection {
        CHUNK_NOT_RETRIEVED,
        EXCLUDED_SOURCE,
        UNAUTHORIZED_SOURCE,
        QUOTE_NOT_VERBATIM,
        NOT_SUPPORTING_EVIDENCE
    }

    public enum ClaimRejection {
        DUPLICATE_CLAIM_ID,
        UNKNOWN_REQUIRED_ITEM,
        NO_VALID_CITATION,
        VALUE_NOT_IN_CITATIONS
    }

    /** A citation that passed every check; the quote is the exact text of the chunk. */
    public record ValidCitation(String chunkId, String quote, SourceCitation source) {
    }

    public record DroppedCitation(String claimId, String chunkId, String quote, CitationRejection reason, String detail) {
    }

    /** A claim that passed ⑪a, with only its valid citations. */
    public record ValidatedClaim(String claimId, String requiredItemId, String text, List<ValidCitation> citations) {
    }

    public record RejectedClaim(String claimId, String requiredItemId, String text, ClaimRejection reason,
                                String detail) {
    }

    public record Result(List<ValidatedClaim> valid, List<RejectedClaim> rejected, List<DroppedCitation> dropped) {
    }

    /**
     * @param supported the item states after comparison verification; only their supporting evidence may be cited
     * @param excluded  chunk ids dropped entirely by content screening
     */
    public Result validate(List<Composition.Claim> claims, List<ItemState> supported, List<GroundedEvidence> evidence,
                           List<ScreenedPassage> usable, Set<String> excluded, AccessScope scope) {
        Map<String, ScreenedPassage> passages = usable.stream()
                .collect(Collectors.toMap(ScreenedPassage::chunkId, Function.identity(), (a, b) -> a));
        Map<String, GroundedEvidence> evidenceById = evidence.stream()
                .collect(Collectors.toMap(GroundedEvidence::evidenceId, Function.identity(), (a, b) -> a));
        Map<String, List<GroundedEvidence>> supportByItem = supported.stream().collect(Collectors.toMap(
                ItemState::requiredItemId,
                s -> s.supportingEvidenceIds().stream().map(evidenceById::get).filter(e -> e != null).toList(),
                (a, b) -> a));

        List<ValidatedClaim> valid = new ArrayList<>();
        List<RejectedClaim> rejected = new ArrayList<>();
        List<DroppedCitation> dropped = new ArrayList<>();
        Set<String> seenClaimIds = new HashSet<>();

        for (Composition.Claim claim : claims) {
            if (!seenClaimIds.add(claim.claimId())) {
                rejected.add(new RejectedClaim(claim.claimId(), claim.requiredItemId(), claim.text(),
                        ClaimRejection.DUPLICATE_CLAIM_ID, "Another claim already uses this id"));
                continue;
            }
            List<GroundedEvidence> support = supportByItem.get(claim.requiredItemId());
            if (support == null) {
                rejected.add(new RejectedClaim(claim.claimId(), claim.requiredItemId(), claim.text(),
                        ClaimRejection.UNKNOWN_REQUIRED_ITEM,
                        "Required item " + claim.requiredItemId() + " was not identified for this question"));
                continue;
            }

            List<ValidCitation> citations = new ArrayList<>();
            for (Composition.Citation citation : claim.citations()) {
                check(claim.claimId(), citation, passages, excluded, scope, support)
                        .ifPresentOrElse(dropped::add, () -> citations.add(valid(citation, passages)));
            }
            if (citations.isEmpty()) {
                rejected.add(new RejectedClaim(claim.claimId(), claim.requiredItemId(), claim.text(),
                        ClaimRejection.NO_VALID_CITATION, "None of the claim's citations passed validation"));
                continue;
            }
            String quotes = citations.stream().map(ValidCitation::quote).collect(Collectors.joining(" "));
            List<String> missing = QuoteLocator.numbersMissingFrom(claim.text(), quotes);
            if (!missing.isEmpty()) {
                rejected.add(new RejectedClaim(claim.claimId(), claim.requiredItemId(), claim.text(),
                        ClaimRejection.VALUE_NOT_IN_CITATIONS,
                        "Claim states " + missing + " which its cited quotes do not"));
                continue;
            }
            valid.add(new ValidatedClaim(claim.claimId(), claim.requiredItemId(), claim.text(), List.copyOf(citations)));
        }
        return new Result(List.copyOf(valid), List.copyOf(rejected), List.copyOf(dropped));
    }

    /** Returns why a citation is invalid, or empty when it is valid. */
    private static Optional<DroppedCitation> check(String claimId, Composition.Citation citation,
                                                   Map<String, ScreenedPassage> passages, Set<String> excluded,
                                                   AccessScope scope, List<GroundedEvidence> support) {
        ScreenedPassage passage = passages.get(citation.chunkId());
        if (passage == null) {
            boolean wasExcluded = excluded.contains(citation.chunkId());
            return drop(claimId, citation, wasExcluded ? CitationRejection.EXCLUDED_SOURCE
                    : CitationRejection.CHUNK_NOT_RETRIEVED, wasExcluded ? "Chunk was excluded by content screening"
                    : "Chunk is not among this investigation's passages");
        }
        RetrievedChunk chunk = passage.chunk();
        if (!scope.canRead(chunk.classification())) {
            return drop(claimId, citation, CitationRejection.UNAUTHORIZED_SOURCE,
                    "Document " + chunk.documentId() + " is outside the caller's access scope");
        }
        Optional<QuoteLocator.Span> span = QuoteLocator.find(chunk.text(), citation.quote());
        if (span.isEmpty()) {
            return drop(claimId, citation, CitationRejection.QUOTE_NOT_VERBATIM, "Quote does not appear verbatim");
        }
        if (passage.overlapsRemoved(span.get())) {
            return drop(claimId, citation, CitationRejection.EXCLUDED_SOURCE,
                    "Quote overlaps text removed by content screening");
        }
        int start = chunk.startOffset() + span.get().start();
        int end = chunk.startOffset() + span.get().end();
        boolean backed = support.stream().anyMatch(e -> e.chunkId().equals(chunk.chunkId())
                && start < e.quoteEnd() && e.quoteStart() < end);
        if (!backed) {
            return drop(claimId, citation, CitationRejection.NOT_SUPPORTING_EVIDENCE,
                    "Quote is not part of the verified evidence supporting this item");
        }
        return Optional.empty();
    }

    private static ValidCitation valid(Composition.Citation citation, Map<String, ScreenedPassage> passages) {
        RetrievedChunk chunk = passages.get(citation.chunkId()).chunk();
        QuoteLocator.Span span = QuoteLocator.find(chunk.text(), citation.quote()).orElseThrow();
        String quote = chunk.text().substring(span.start(), span.end());
        return new ValidCitation(chunk.chunkId(), quote, new SourceCitation(chunk.chunkId(), chunk.documentId(),
                chunk.documentTitle(), chunk.documentVersion(),
                MarkdownHeadings.at(chunk.text(), span.start(), chunk.sectionHeading()), quote,
                chunk.startOffset() + span.start(), chunk.startOffset() + span.end()));
    }

    private static Optional<DroppedCitation> drop(String claimId, Composition.Citation citation,
                                                  CitationRejection reason, String detail) {
        return Optional.of(new DroppedCitation(claimId, citation.chunkId(), citation.quote(), reason, detail));
    }
}
