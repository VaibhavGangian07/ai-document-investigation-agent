package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.document.Classification;
import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Comparison.Conflict;
import com.northwind.investigator.llm.contract.Comparison.ItemAssessment;
import com.northwind.investigator.llm.contract.Comparison.ItemStatus;
import com.northwind.investigator.llm.contract.Comparison.Justification;
import com.northwind.investigator.llm.contract.Comparison.JustificationType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static com.northwind.investigator.investigation.stage.Fixtures.R1;
import static com.northwind.investigator.investigation.stage.Fixtures.R2;
import static com.northwind.investigator.investigation.stage.Fixtures.chunk;
import static com.northwind.investigator.investigation.stage.Fixtures.evidence;
import static org.assertj.core.api.Assertions.assertThat;

class ComparisonVerifierTest {

    private static final LocalDate AS_OF = LocalDate.of(2026, 1, 15);

    private final ComparisonVerifier verifier = new ComparisonVerifier();

    private static final GroundedEvidence OLD = evidence("E1", "R1", "5 days", chunk("V3#0", "V3", Classification.PUBLIC,
            "up to 5 days", 0, 3, Set.of("global"), LocalDate.of(2024, 1, 1), LocalDate.of(2025, 3, 31), Set.of()));
    private static final GroundedEvidence NEW = evidence("E2", "R1", "10 days", chunk("V4#0", "V4", Classification.PUBLIC,
            "up to 10 days", 0, 3, Set.of("global"), LocalDate.of(2025, 4, 1), null, Set.of("V3")));
    private static final GroundedEvidence OTHER = evidence("E3", "R1", "3 days", chunk("P#0", "P", Classification.PUBLIC,
            "up to 3 days", 0, 3, Set.of("global"), LocalDate.of(2025, 4, 1), null, Set.of()));
    private static final GroundedEvidence MEMO = evidence("E4", "R1", "7 days", chunk("M#0", "M", Classification.PUBLIC,
            "up to 7 days", 0, 1, Set.of("global"), LocalDate.of(2025, 4, 1), null, Set.of()));
    private static final List<GroundedEvidence> ALL = List.of(OLD, NEW, OTHER, MEMO);

    private ItemState verify(ItemAssessment assessment) {
        return verifier.verify(List.of(R1), ALL, new Comparison.Result(List.of(assessment)), AS_OF).get(0);
    }

    private static Conflict resolved(String winner, Justification... why) {
        return new Conflict(List.of("E1", "E2"), true, winner, List.of(why), "explanation");
    }

    private static Justification metadata(String evidenceId, String field) {
        return new Justification(JustificationType.METADATA, evidenceId, field);
    }

    @Test
    void validSupersessionIsKept() {
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2"),
                List.of(resolved("E2", metadata("E2", "supersedes"))), null));
        assertThat(s.status()).isEqualTo(ItemStatus.RESOLVED_CONFLICT);
        assertThat(s.supportingEvidenceIds()).containsExactly("E2");
        assertThat(s.adjustments()).isEmpty();
    }

    @Test
    void metadataThatDoesNotSupportTheResolutionMakesItUnresolved() {
        // V3 does not supersede V4: the claimed justification is false.
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E1"),
                List.of(resolved("E1", metadata("E1", "supersedes"))), null));
        assertThat(s.status()).isIn(ItemStatus.UNRESOLVED_CONFLICT, ItemStatus.NO_EVIDENCE);
        assertThat(s.adjustments()).anyMatch(n -> n.contains("does not support the resolution"));
    }

    @Test
    void unknownMetadataFieldOrEvidenceMakesItUnresolved() {
        ItemState field = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2"),
                List.of(resolved("E2", metadata("E2", "popularity"))), null));
        assertThat(field.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);

        ItemState ghost = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2"),
                List.of(resolved("E2", new Justification(JustificationType.EVIDENCE, "E99", null))), null));
        assertThat(ghost.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);
    }

    @Test
    void winnerMustBeOneOfTheConflictingItems() {
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E3"),
                List.of(new Conflict(List.of("E1", "E2"), true, "E3", List.of(metadata("E2", "supersedes")), "x")), null));
        assertThat(s.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);
    }

    @Test
    void authorityAndEffectiveDateJustificationsAreChecked() {
        Conflict byAuthority = new Conflict(List.of("E3", "E4"), true, "E3", List.of(metadata("E3", "authority")), "x");
        assertThat(verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E3"), List.of(byAuthority), null))
                .status()).isEqualTo(ItemStatus.RESOLVED_CONFLICT);

        Conflict wrongAuthority = new Conflict(List.of("E3", "E4"), true, "E4", List.of(metadata("E4", "authority")), "x");
        assertThat(verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E4"), List.of(wrongAuthority), null))
                .status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);

        Conflict expired = resolved("E2", metadata("E1", "effectiveTo"));
        assertThat(verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2"), List.of(expired), null))
                .status()).isEqualTo(ItemStatus.RESOLVED_CONFLICT);
    }

    @Test
    void justificationMustDescribeTheRightSideOfTheConflict() {
        // "V3 wins because V3 expired" mixes up winner and loser.
        ItemState expiredWinner = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E1"),
                List.of(resolved("E1", metadata("E1", "effectiveTo"))), null));
        assertThat(expiredWinner.conflicts()).noneMatch(Conflict::resolved);
        assertThat(expiredWinner.adjustments()).anyMatch(n -> n.contains("must describe the losing side"));

        // "V4 wins because V3 supersedes" points the winner-side field at the loser.
        ItemState loserSupersedes = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2"),
                List.of(resolved("E2", metadata("E1", "supersedes"))), null));
        assertThat(loserSupersedes.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);
        assertThat(loserSupersedes.adjustments()).anyMatch(n -> n.contains("must describe the winner"));
    }

    @Test
    void metadataJustificationMustComeFromTheConflict() {
        // E1 expired, but E1 is not part of the conflict between E3 and E4.
        Conflict borrowed = new Conflict(List.of("E3", "E4"), true, "E3", List.of(metadata("E1", "effectiveTo")), "x");
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E3"), List.of(borrowed), null));
        assertThat(s.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);
        assertThat(s.adjustments()).anyMatch(n -> n.contains("not part of the conflict"));
    }

    @Test
    void winnerMustBeInEffect() {
        Conflict expired = new Conflict(List.of("E1", "E3"), true, "E1",
                List.of(new Justification(JustificationType.EVIDENCE, "E3", null)), "x");
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E1"), List.of(expired), null));
        assertThat(s.conflicts()).noneMatch(Conflict::resolved);
        assertThat(s.adjustments()).anyMatch(n -> n.contains("is not in effect"));
    }

    @Test
    void invalidJustificationsAreDroppedWhileAValidOneKeepsTheResolution() {
        // V4 does not supersede M, but V4's higher authority does decide the conflict.
        Conflict mixed = new Conflict(List.of("E2", "E4"), true, "E2",
                List.of(metadata("E2", "supersedes"), metadata("E2", "authority")), "x");
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2"), List.of(mixed), null));

        assertThat(s.status()).isEqualTo(ItemStatus.RESOLVED_CONFLICT);
        assertThat(s.conflicts()).singleElement().satisfies(c -> {
            assertThat(c.resolved()).isTrue();
            assertThat(c.justifications()).extracting(Justification::metadataField).containsExactly("authority");
        });
        assertThat(s.adjustments()).singleElement().asString().contains("Dropped a justification", "supersedes");
    }

    @Test
    void aRejectedResolutionAwayFromTheAnswerDoesNotBlockIt() {
        Conflict valid = resolved("E2", metadata("E2", "supersedes"));
        Conflict invalid = new Conflict(List.of("E3", "E4"), true, "E4", List.of(metadata("E4", "authority")), "x");
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2"), List.of(valid, invalid), null));

        assertThat(s.status()).isEqualTo(ItemStatus.RESOLVED_CONFLICT);
        assertThat(s.supportingEvidenceIds()).containsExactly("E2");
        assertThat(s.conflicts()).extracting(Conflict::resolved).containsExactly(true, false);
    }

    @Test
    void losingEvidenceIsRemovedFromSupport() {
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.RESOLVED_CONFLICT, List.of("E2", "E1"),
                List.of(resolved("E2", metadata("E2", "supersedes"))), null));
        assertThat(s.supportingEvidenceIds()).containsExactly("E2");
    }

    @Test
    void evidenceNotInEffectCannotSupportTheAnswer() {
        ItemState s = verify(new ItemAssessment("R1", ItemStatus.AGREED, List.of("E1"), List.of(), null));
        assertThat(s.status()).isEqualTo(ItemStatus.NO_EVIDENCE);
        assertThat(s.adjustments()).anyMatch(n -> n.contains("not in effect"));
    }

    @Test
    void unknownOrForeignSupportingEvidenceIsDropped() {
        GroundedEvidence forR2 = evidence("E5", "R2", null, chunk("Z#0", "Z", "text"));
        ItemState s = verifier.verify(List.of(R1, R2), List.of(NEW, forR2), new Comparison.Result(List.of(
                new ItemAssessment("R1", ItemStatus.AGREED, List.of("E2", "E5", "E77"), List.of(), null))), AS_OF).get(0);
        assertThat(s.supportingEvidenceIds()).containsExactly("E2");
        assertThat(s.adjustments()).hasSize(2);
    }

    @Test
    void unresolvedConflictIsMaterialOnlyWhenItTouchesSupportingEvidence() {
        Conflict unresolved = new Conflict(List.of("E2", "E3"), false, null, List.of(), "disagree");
        ItemState material = verify(new ItemAssessment("R1", ItemStatus.AGREED, List.of("E2"), List.of(unresolved), null));
        assertThat(material.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);

        Conflict aside = new Conflict(List.of("E3", "E4"), false, null, List.of(), "disagree on something else");
        ItemState disclosed = verify(new ItemAssessment("R1", ItemStatus.AGREED, List.of("E2"), List.of(aside), null));
        assertThat(disclosed.status()).isEqualTo(ItemStatus.AGREED);
        assertThat(disclosed.conflicts()).hasSize(1);
    }

    @Test
    void missingAssessmentAndConditionWithoutTextAreUnresolved() {
        ItemState missing = verifier.verify(List.of(R1), ALL, new Comparison.Result(List.of()), AS_OF).get(0);
        assertThat(missing.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);

        ItemState noEvidence = verifier.verify(List.of(R2), ALL, new Comparison.Result(List.of()), AS_OF).get(0);
        assertThat(noEvidence.status()).isEqualTo(ItemStatus.NO_EVIDENCE);

        ItemState blankCondition = verify(new ItemAssessment("R1", ItemStatus.CONDITION_DEPENDENT,
                List.of("E2", "E3"), List.of(), " "));
        assertThat(blankCondition.status()).isEqualTo(ItemStatus.UNRESOLVED_CONFLICT);
    }
}
