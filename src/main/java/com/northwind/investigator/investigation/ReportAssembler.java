package com.northwind.investigator.investigation;

import com.northwind.investigator.investigation.InvestigationReport.AnswerClaim;
import com.northwind.investigator.investigation.InvestigationReport.ConflictSummary;
import com.northwind.investigator.investigation.InvestigationReport.ExcludedSource;
import com.northwind.investigator.investigation.InvestigationReport.RequiredItem;
import com.northwind.investigator.investigation.InvestigationReport.SourceCitation;
import com.northwind.investigator.document.MarkdownHeadings;
import com.northwind.investigator.investigation.stage.ContentSafetyScreen;
import com.northwind.investigator.investigation.stage.GroundedEvidence;
import com.northwind.investigator.investigation.stage.ItemState;
import com.northwind.investigator.investigation.stage.QuoteLocator;
import com.northwind.investigator.llm.contract.Comparison.Conflict;
import com.northwind.investigator.llm.contract.Comparison.JustificationType;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Understanding.RequiredInformation;
import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the {@link InvestigationReport} from verified pipeline state. Free text from the
 * model only appears as cited claims and conflict explanations backed by verified justifications.
 */
final class ReportAssembler {

    private final Investigation investigation;
    private final List<ExcludedSource> excluded = new ArrayList<>();
    private List<RequiredItem> items = List.of();
    private List<ConflictSummary> conflicts = List.of();

    ReportAssembler(Investigation investigation) {
        this.investigation = investigation;
    }

    ReportAssembler excluded(List<ContentSafetyScreen.Exclusion> exclusions) {
        exclusions.forEach(x -> excluded.add(new ExcludedSource(x.chunkId(), x.documentId(), x.reason())));
        return this;
    }

    /** Items known only by description (before comparison): all without evidence. */
    ReportAssembler unassessed(List<RequiredInformation> required) {
        this.items = required.stream()
                .map(r -> new RequiredItem(r.id(), r.description(), null, null, List.of())).toList();
        return this;
    }

    ReportAssembler assessed(List<ItemState> states, List<GroundedEvidence> evidence) {
        Map<String, GroundedEvidence> byId = evidence.stream()
                .collect(Collectors.toMap(GroundedEvidence::evidenceId, Function.identity()));
        this.items = states.stream().map(s -> new RequiredItem(s.requiredItemId(), s.description(), s.status(),
                s.condition(), s.supportingEvidenceIds().stream().map(byId::get).filter(Objects::nonNull)
                .map(ReportAssembler::citation).toList())).toList();
        List<ConflictSummary> summaries = new ArrayList<>();
        for (ItemState s : states) {
            for (Conflict c : s.conflicts()) {
                boolean material = !c.resolved() && c.evidenceIds().stream().anyMatch(s.supportingEvidenceIds()::contains);
                List<String> basis = c.justifications().stream().map(j -> j.type() == JustificationType.METADATA
                        ? "metadata:" + j.metadataField() + " (" + documentOf(byId, j.evidenceId()) + ")"
                        : "evidence:" + j.evidenceId() + " (" + documentOf(byId, j.evidenceId()) + ")").distinct().toList();
                summaries.add(new ConflictSummary(s.requiredItemId(), c.resolved(), material,
                        c.evidenceIds().stream().map(byId::get).filter(Objects::nonNull).map(ReportAssembler::citation).toList(),
                        c.resolved() ? Optional.ofNullable(byId.get(c.winningEvidenceId())).map(ReportAssembler::citation).orElse(null) : null,
                        basis, c.explanation()));
            }
        }
        this.conflicts = List.copyOf(summaries);
        return this;
    }

    InvestigationReport clarification(List<String> questions) {
        return build(InvestigationOutcome.CLARIFICATION_REQUIRED, List.of(), List.of(), questions,
                "Reply with a clarification as a follow-up to this investigation.");
    }

    InvestigationReport insufficient(List<String> gaps) {
        return build(InvestigationOutcome.INSUFFICIENT_EVIDENCE, List.of(), gaps, List.of(),
                "The documents available to you do not establish this. Ask the owner of the relevant documents.");
    }

    InvestigationReport completed(List<AnswerClaim> claims, String nextAction) {
        return build(InvestigationOutcome.COMPLETED, claims, List.of(), List.of(), nextAction);
    }

    private InvestigationReport build(InvestigationOutcome outcome, List<AnswerClaim> answer, List<String> gaps,
                                      List<String> questions, String nextAction) {
        return new InvestigationReport(investigation.getId(), investigation.getFollowUpTo(),
                investigation.getQuestion(), investigation.getClarification(), investigation.getAsOf(), outcome,
                answer, items, conflicts, gaps, questions, nextAction, List.copyOf(excluded));
    }

    /** Maps composed claims to report claims, resolving each citation against the passages. */
    static List<AnswerClaim> claims(List<Composition.Claim> claims, Map<String, RetrievedChunk> passages) {
        return claims.stream().map(c -> new AnswerClaim(c.claimId(), c.requiredItemId(), c.text(),
                c.citations().stream().map(cit -> citation(cit, passages.get(cit.chunkId()))).toList())).toList();
    }

    static SourceCitation citation(Composition.Citation citation, RetrievedChunk chunk) {
        if (chunk == null) {
            return new SourceCitation(citation.chunkId(), null, null, null, null, citation.quote(), null, null);
        }
        return QuoteLocator.find(chunk.text(), citation.quote())
                .map(span -> new SourceCitation(chunk.chunkId(), chunk.documentId(), chunk.documentTitle(),
                        chunk.documentVersion(), MarkdownHeadings.at(chunk.text(), span.start(), chunk.sectionHeading()),
                        chunk.text().substring(span.start(), span.end()),
                        chunk.startOffset() + span.start(), chunk.startOffset() + span.end()))
                .orElseGet(() -> new SourceCitation(chunk.chunkId(), chunk.documentId(), chunk.documentTitle(),
                        chunk.documentVersion(), null, citation.quote(), null, null));
    }

    static SourceCitation citation(GroundedEvidence e) {
        RetrievedChunk c = e.chunk();
        return new SourceCitation(c.chunkId(), c.documentId(), c.documentTitle(), c.documentVersion(), e.section(),
                e.quote(), e.quoteStart(), e.quoteEnd());
    }

    private static String documentOf(Map<String, GroundedEvidence> byId, String evidenceId) {
        GroundedEvidence e = byId.get(evidenceId);
        return e == null ? evidenceId : e.documentId();
    }
}
