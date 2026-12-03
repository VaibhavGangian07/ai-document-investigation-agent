package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.investigation.InvestigationOutcome;
import com.northwind.investigator.investigation.stage.ClaimValidator.ValidatedClaim;
import com.northwind.investigator.investigation.stage.VerdictVerifier.FinalVerdict;
import com.northwind.investigator.llm.contract.Comparison.ItemStatus;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Stage ⑫: the final decision, made in Java from the claims that survived validation (⑪a and ⑪b).
 * Surviving claims are mapped back to their required items; an item left without a surviving
 * claim loses its support and becomes NO_EVIDENCE. The sufficiency rules (⑨) are then applied
 * again, so the answer can only be COMPLETED when every required item is still supported.
 * There is no regeneration loop.
 */
@Component
public class FinalDecision {

    private final SufficiencyAssessor sufficiency;

    public FinalDecision(SufficiencyAssessor sufficiency) {
        this.sufficiency = sufficiency;
    }

    /**
     * @param items             the item states after validation
     * @param survivingClaims   claims with a final SUPPORTED verdict; the answer is built only from these
     * @param itemsLostSupport  required items whose every claim was removed
     */
    public record Result(SufficiencyAssessor.Decision decision, List<ItemState> items,
                         List<ValidatedClaim> survivingClaims, List<String> itemsLostSupport) {
    }

    public Result decide(List<ItemState> items, List<GroundedEvidence> evidence, List<ValidatedClaim> validated,
                         List<FinalVerdict> verdicts) {
        Set<String> supported = verdicts.stream().filter(FinalVerdict::supported)
                .map(FinalVerdict::claimId).collect(Collectors.toSet());
        List<ValidatedClaim> surviving = validated.stream().filter(c -> supported.contains(c.claimId())).toList();
        Set<String> coveredItems = surviving.stream().map(ValidatedClaim::requiredItemId).collect(Collectors.toSet());

        List<ItemState> updated = new ArrayList<>();
        List<String> lost = new ArrayList<>();
        for (ItemState item : items) {
            boolean answered = item.status() == ItemStatus.AGREED || item.status() == ItemStatus.RESOLVED_CONFLICT;
            if (answered && !coveredItems.contains(item.requiredItemId())) {
                lost.add(item.requiredItemId());
                List<String> adjustments = new ArrayList<>(item.adjustments());
                adjustments.add("No claim for this item survived final validation; treated as having no evidence");
                updated.add(new ItemState(item.requiredItemId(), item.description(), ItemStatus.NO_EVIDENCE,
                        List.of(), item.conflicts(), item.condition(), List.copyOf(adjustments)));
            } else {
                updated.add(item);
            }
        }

        SufficiencyAssessor.Decision decision = sufficiency.assess(updated, evidence);
        if (decision.outcome() == InvestigationOutcome.CLARIFICATION_REQUIRED) {
            // Validation only removes support, so a condition-dependent item cannot appear here.
            throw new IllegalStateException("Final validation produced a condition-dependent item");
        }
        if (decision.sufficient() && surviving.isEmpty()) {
            decision = new SufficiencyAssessor.Decision(InvestigationOutcome.INSUFFICIENT_EVIDENCE,
                    List.of("No claim survived final validation"), List.of("No validated statement answers the question"),
                    List.of());
        }
        return new Result(decision, List.copyOf(updated), surviving, List.copyOf(lost));
    }
}
