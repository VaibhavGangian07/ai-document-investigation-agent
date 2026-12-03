package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.document.MarkdownHeadings;
import com.northwind.investigator.llm.contract.Extraction.ExtractedFact;
import com.northwind.investigator.llm.contract.Understanding.RequiredInformation;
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
 * Stage ⑦, Java part: deterministic grounding of the facts the model extracted.
 * A fact is rejected when its chunk was not retrieved, its quote comes from text excluded by content screening,
 * its document is outside the caller's access scope, its quote is not verbatim in the chunk,
 * or a number in its value or claim is not in the quote.
 */
@Component
public class EvidenceGrounding {

    public enum RejectionReason {
        UNKNOWN_REQUIRED_ITEM,
        CHUNK_NOT_RETRIEVED,
        EXCLUDED_SOURCE,
        UNAUTHORIZED_SOURCE,
        QUOTE_NOT_VERBATIM,
        VALUE_NOT_IN_QUOTE,
        DUPLICATE
    }

    public record Rejection(ExtractedFact fact, RejectionReason reason, String detail) {
    }

    public record Result(List<GroundedEvidence> accepted, List<Rejection> rejected) {
    }

    /**
     * @param facts    facts proposed by the model
     * @param usable   passages retrieved and kept by content screening
     * @param excluded chunk ids dropped entirely by content screening
     */
    public Result ground(List<ExtractedFact> facts, List<RequiredInformation> requiredItems,
                         List<ScreenedPassage> usable, Set<String> excluded, AccessScope scope) {
        Map<String, ScreenedPassage> passages = usable.stream()
                .collect(Collectors.toMap(ScreenedPassage::chunkId, Function.identity(), (a, b) -> a));
        Set<String> itemIds = requiredItems.stream().map(RequiredInformation::id).collect(Collectors.toSet());
        Set<String> seen = new HashSet<>();
        List<GroundedEvidence> accepted = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();

        for (ExtractedFact fact : facts) {
            if (!itemIds.contains(fact.requiredItemId())) {
                rejected.add(new Rejection(fact, RejectionReason.UNKNOWN_REQUIRED_ITEM,
                        "Required item " + fact.requiredItemId() + " was not identified for this question"));
                continue;
            }
            ScreenedPassage passage = passages.get(fact.chunkId());
            if (passage == null) {
                boolean wasExcluded = excluded.contains(fact.chunkId());
                rejected.add(new Rejection(fact,
                        wasExcluded ? RejectionReason.EXCLUDED_SOURCE : RejectionReason.CHUNK_NOT_RETRIEVED,
                        wasExcluded ? "Chunk was excluded by content screening"
                                : "Chunk " + fact.chunkId() + " is not among this investigation's passages"));
                continue;
            }
            RetrievedChunk chunk = passage.chunk();
            if (!scope.canRead(chunk.classification())) {
                rejected.add(new Rejection(fact, RejectionReason.UNAUTHORIZED_SOURCE,
                        "Document " + chunk.documentId() + " is outside the caller's access scope"));
                continue;
            }
            Optional<QuoteLocator.Span> span = QuoteLocator.find(chunk.text(), fact.quote());
            if (span.isEmpty()) {
                rejected.add(new Rejection(fact, RejectionReason.QUOTE_NOT_VERBATIM,
                        "Quote does not appear verbatim in " + chunk.chunkId()));
                continue;
            }
            if (passage.overlapsRemoved(span.get())) {
                rejected.add(new Rejection(fact, RejectionReason.EXCLUDED_SOURCE,
                        "Quote overlaps text removed by content screening"));
                continue;
            }
            String quote = chunk.text().substring(span.get().start(), span.get().end());
            if (!QuoteLocator.valueInQuote(fact.value(), quote)) {
                rejected.add(new Rejection(fact, RejectionReason.VALUE_NOT_IN_QUOTE,
                        "Value '" + fact.value() + "' is not stated in the quote"));
                continue;
            }
            List<String> claimNumbers = QuoteLocator.numbersMissingFrom(fact.claim(), quote);
            if (!claimNumbers.isEmpty()) {
                rejected.add(new Rejection(fact, RejectionReason.VALUE_NOT_IN_QUOTE,
                        "Claim states " + claimNumbers + " which the quote does not"));
                continue;
            }
            int start = chunk.startOffset() + span.get().start();
            int end = chunk.startOffset() + span.get().end();
            if (!seen.add(fact.requiredItemId() + "|" + chunk.documentId() + "|" + start + "|" + end)) {
                rejected.add(new Rejection(fact, RejectionReason.DUPLICATE, "Same quote already accepted for this item"));
                continue;
            }
            String section = MarkdownHeadings.at(chunk.text(), span.get().start(), chunk.sectionHeading());
            accepted.add(new GroundedEvidence("E" + (accepted.size() + 1), fact.requiredItemId(), fact.claim(),
                    fact.value(), quote, chunk, start, end, section));
        }
        return new Result(List.copyOf(accepted), List.copyOf(rejected));
    }
}
