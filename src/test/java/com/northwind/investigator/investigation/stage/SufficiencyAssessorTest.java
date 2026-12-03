package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.document.Classification;
import com.northwind.investigator.investigation.InvestigationOutcome;
import com.northwind.investigator.llm.contract.Comparison.ItemStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.northwind.investigator.investigation.stage.Fixtures.chunk;
import static com.northwind.investigator.investigation.stage.Fixtures.evidence;
import static org.assertj.core.api.Assertions.assertThat;

class SufficiencyAssessorTest {

    private final SufficiencyAssessor assessor = new SufficiencyAssessor();

    private static ItemState item(String id, ItemStatus status, String condition, String... supporting) {
        return new ItemState(id, "item " + id, status, List.of(supporting), List.of(), condition, List.of());
    }

    @Test
    void allSupportedIsSufficient() {
        var d = assessor.assess(List.of(item("R1", ItemStatus.AGREED, null, "E1"),
                item("R2", ItemStatus.RESOLVED_CONFLICT, null, "E2")), List.of());
        assertThat(d.sufficient()).isTrue();
    }

    @Test
    void missingOrUnresolvedItemIsInsufficientAndTakesPrecedence() {
        var d = assessor.assess(List.of(item("R1", ItemStatus.NO_EVIDENCE, null),
                item("R2", ItemStatus.CONDITION_DEPENDENT, "region", "E1"),
                item("R3", ItemStatus.UNRESOLVED_CONFLICT, null, "E2")), List.of());
        assertThat(d.outcome()).isEqualTo(InvestigationOutcome.INSUFFICIENT_EVIDENCE);
        assertThat(d.gaps()).hasSize(2).anyMatch(g -> g.startsWith("item R1")).anyMatch(g -> g.contains("disagree"));
    }

    @Test
    void conditionDependentAsksForClarificationNamingTheOptions() {
        var india = evidence("E1", "R1", "15 days", chunk("IN#0", "IN", Classification.PUBLIC, "15 days", 0, 3,
                Set.of("region:india"), null, null, Set.of()));
        var us = evidence("E2", "R1", "8 days", chunk("US#0", "US", Classification.PUBLIC, "8 days", 0, 3,
                Set.of("region:us"), null, null, Set.of()));
        var d = assessor.assess(List.of(item("R1", ItemStatus.CONDITION_DEPENDENT, "region", "E1", "E2")),
                List.of(india, us));
        assertThat(d.outcome()).isEqualTo(InvestigationOutcome.CLARIFICATION_REQUIRED);
        assertThat(d.clarificationQuestions()).singleElement().asString()
                .contains("depends on region").contains("region:india, region:us");
    }
}
