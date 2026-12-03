package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.investigation.InvestigationOutcome;
import com.northwind.investigator.llm.contract.Comparison.ItemStatus;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Stage ⑨: decides from the verified item states whether the evidence is enough to answer.
 * The same rules are applied again in the final decision after claim validation.
 * <ol>
 *   <li>A required item with no evidence, or with a material unresolved conflict: INSUFFICIENT_EVIDENCE.</li>
 *   <li>Otherwise, an item whose answer depends on an unstated condition: CLARIFICATION_REQUIRED.</li>
 *   <li>Otherwise every required item is supported: the answer can be composed.</li>
 * </ol>
 * Conflicts that touch no supporting evidence are disclosed but do not block.
 */
@Component
public class SufficiencyAssessor {

    /**
     * @param outcome null when the evidence is sufficient and the answer can be composed
     */
    public record Decision(InvestigationOutcome outcome, List<String> reasons, List<String> gaps,
                           List<String> clarificationQuestions) {

        public boolean sufficient() {
            return outcome == null;
        }
    }

    public Decision assess(List<ItemState> items, List<GroundedEvidence> evidence) {
        Map<String, GroundedEvidence> byId = evidence.stream()
                .collect(Collectors.toMap(GroundedEvidence::evidenceId, Function.identity()));
        List<String> reasons = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        for (ItemState item : items) {
            if (item.status() == ItemStatus.NO_EVIDENCE) {
                reasons.add(item.requiredItemId() + " has no supporting evidence");
                gaps.add(item.description());
            } else if (item.status() == ItemStatus.UNRESOLVED_CONFLICT) {
                reasons.add(item.requiredItemId() + " has an unresolved conflict between sources");
                gaps.add(item.description() + " (sources disagree and nothing decides between them)");
            }
        }
        if (!gaps.isEmpty()) {
            return new Decision(InvestigationOutcome.INSUFFICIENT_EVIDENCE, reasons, gaps, List.of());
        }

        List<String> questions = new ArrayList<>();
        for (ItemState item : items) {
            if (item.status() == ItemStatus.CONDITION_DEPENDENT) {
                reasons.add(item.requiredItemId() + " depends on " + item.condition());
                TreeSet<String> options = item.supportingEvidenceIds().stream()
                        .map(byId::get).filter(Objects::nonNull)
                        .flatMap(e -> e.source().scopeTags().stream())
                        .collect(Collectors.toCollection(TreeSet::new));
                questions.add("The answer to \"" + item.description() + "\" depends on " + item.condition()
                        + ". Please specify it" + (options.isEmpty() ? "." : " (the sources cover: "
                        + String.join(", ", options) + ")."));
            }
        }
        if (!questions.isEmpty()) {
            return new Decision(InvestigationOutcome.CLARIFICATION_REQUIRED, reasons, List.of(), questions);
        }
        reasons.add("Every required item is supported");
        return new Decision(null, reasons, List.of(), List.of());
    }
}
