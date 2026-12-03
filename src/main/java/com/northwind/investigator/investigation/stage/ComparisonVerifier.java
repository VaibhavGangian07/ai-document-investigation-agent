package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Comparison.Conflict;
import com.northwind.investigator.llm.contract.Comparison.ItemAssessment;
import com.northwind.investigator.llm.contract.Comparison.ItemStatus;
import com.northwind.investigator.llm.contract.Comparison.Justification;
import com.northwind.investigator.llm.contract.Comparison.JustificationType;
import com.northwind.investigator.llm.contract.Understanding.RequiredInformation;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Stage ⑧, Java part: checks the model's comparison against the verified evidence and its metadata.
 * The model's assessment can only be made more cautious here, never more confident:
 * <ul>
 *   <li>unknown evidence ids are dropped; an answer left without supporting evidence becomes NO_EVIDENCE;</li>
 *   <li>a resolution must name a winner among the conflicting evidence that is in effect on the as-of
 *       date, and at least one justification that holds: evidence that states which source prevails, or
 *       a metadata field of one side of the conflict whose value actually decides it ({@code supersedes},
 *       {@code authority} and {@code scopeTags} of the winner; {@code effectiveTo} and
 *       {@code effectiveFrom} of the losing side). Justifications that do not hold are dropped and
 *       recorded; without any that holds the conflict stays unresolved;</li>
 *   <li>evidence from a document not in effect on the as-of date cannot support the answer;</li>
 *   <li>an unresolved conflict is material when it involves the item's supporting evidence.</li>
 * </ul>
 */
@Component
public class ComparisonVerifier {

    static final Set<String> METADATA_FIELDS = Set.of("supersedes", "effectiveFrom", "effectiveTo", "authority", "scopeTags");

    public List<ItemState> verify(List<RequiredInformation> items, List<GroundedEvidence> evidence,
                                  Comparison.Result comparison, LocalDate asOf) {
        Map<String, GroundedEvidence> byId = evidence.stream()
                .collect(Collectors.toMap(GroundedEvidence::evidenceId, Function.identity()));
        List<ItemState> states = new ArrayList<>();
        for (RequiredInformation item : items) {
            ItemAssessment assessment = comparison == null ? null : comparison.items().stream()
                    .filter(a -> a.requiredItemId().equals(item.id())).findFirst().orElse(null);
            states.add(verifyItem(item, assessment, byId, asOf));
        }
        return states;
    }

    private ItemState verifyItem(RequiredInformation item, ItemAssessment a, Map<String, GroundedEvidence> evidence,
                                 LocalDate asOf) {
        List<String> notes = new ArrayList<>();
        if (a == null) {
            boolean hasEvidence = evidence.values().stream().anyMatch(e -> e.requiredItemId().equals(item.id()));
            if (hasEvidence) {
                notes.add("No assessment was returned for this item; treated as unresolved");
            }
            return new ItemState(item.id(), item.description(),
                    hasEvidence ? ItemStatus.UNRESOLVED_CONFLICT : ItemStatus.NO_EVIDENCE, List.of(), List.of(), null, notes);
        }
        if (a.status() == ItemStatus.NO_EVIDENCE) {
            return new ItemState(item.id(), item.description(), ItemStatus.NO_EVIDENCE, List.of(), List.of(), null, notes);
        }

        // Supporting evidence must exist and belong to this item.
        LinkedHashSet<String> supporting = new LinkedHashSet<>();
        for (String id : a.supportingEvidenceIds()) {
            GroundedEvidence e = evidence.get(id);
            if (e == null) {
                notes.add("Dropped unknown supporting evidence " + id);
            } else if (!e.requiredItemId().equals(item.id())) {
                notes.add("Dropped supporting evidence " + id + " which belongs to " + e.requiredItemId());
            } else {
                supporting.add(id);
            }
        }

        ItemStatus status = a.status();
        List<Conflict> conflicts = new ArrayList<>();
        for (Conflict c : a.conflicts()) {
            List<String> ids = c.evidenceIds().stream().filter(evidence::containsKey).distinct().toList();
            if (ids.size() < c.evidenceIds().size()) {
                notes.add("Dropped unknown evidence from a conflict: " + c.evidenceIds());
            }
            if (ids.size() < 2) {
                notes.add("Ignored a conflict with fewer than two known evidence items");
                continue;
            }
            if (c.resolved()) {
                Resolution check = checkResolution(c, ids, evidence, asOf);
                String problem = check.problem();
                check.dropped().forEach(d -> notes.add("Dropped a justification that does not hold: " + d));
                if (problem == null) {
                    conflicts.add(new Conflict(ids, true, c.winningEvidenceId(), check.valid(), c.explanation()));
                    // The losing side of a resolved conflict cannot support the answer.
                    for (String loser : ids) {
                        if (!loser.equals(c.winningEvidenceId()) && supporting.remove(loser)) {
                            notes.add("Removed " + loser + " from the supporting evidence: it lost a resolved conflict");
                        }
                    }
                    if (!supporting.contains(c.winningEvidenceId()) && touches(ids, supporting)) {
                        supporting.add(c.winningEvidenceId());
                    }
                    continue;
                }
                notes.add("Resolution rejected: " + problem);
                conflicts.add(new Conflict(ids, false, null, c.justifications(), c.explanation()));
                // Material only if it involves the answer's evidence; an item left without any valid
                // resolution is caught below.
                if (touches(ids, supporting)) {
                    status = ItemStatus.UNRESOLVED_CONFLICT;
                }
                continue;
            }
            conflicts.add(new Conflict(ids, false, null, c.justifications(), c.explanation()));
            if (touches(ids, supporting) && status != ItemStatus.CONDITION_DEPENDENT) {
                if (status != ItemStatus.UNRESOLVED_CONFLICT) {
                    notes.add("An unresolved conflict involves the supporting evidence; the item is unresolved");
                }
                status = ItemStatus.UNRESOLVED_CONFLICT;
            }
        }

        // A document that does not apply on the as-of date cannot support the answer.
        for (String id : List.copyOf(supporting)) {
            GroundedEvidence e = evidence.get(id);
            if (!inEffect(e, asOf)) {
                supporting.remove(id);
                notes.add("Removed " + id + " from the supporting evidence: " + e.documentId()
                        + " is not in effect on " + asOf);
            }
        }

        String condition = null;
        if (status == ItemStatus.CONDITION_DEPENDENT) {
            if (a.condition() == null || a.condition().isBlank()) {
                notes.add("Condition-dependent without a stated condition; treated as unresolved");
                status = ItemStatus.UNRESOLVED_CONFLICT;
            } else {
                condition = a.condition().strip();
            }
        }
        if (status == ItemStatus.RESOLVED_CONFLICT && conflicts.stream().noneMatch(Conflict::resolved)) {
            notes.add("Marked as a resolved conflict but no valid resolution was given; treated as unresolved");
            status = ItemStatus.UNRESOLVED_CONFLICT;
        }
        if ((status == ItemStatus.AGREED || status == ItemStatus.RESOLVED_CONFLICT
                || status == ItemStatus.CONDITION_DEPENDENT) && supporting.isEmpty()) {
            notes.add("No valid supporting evidence remains; treated as no evidence");
            status = ItemStatus.NO_EVIDENCE;
        }
        return new ItemState(item.id(), item.description(), status, List.copyOf(supporting), List.copyOf(conflicts),
                condition, notes);
    }

    static boolean inEffect(GroundedEvidence e, LocalDate asOf) {
        var source = e.source();
        return (source.effectiveFrom() == null || !asOf.isBefore(source.effectiveFrom()))
                && (source.effectiveTo() == null || !asOf.isAfter(source.effectiveTo()));
    }

    private static boolean touches(Collection<String> conflictIds, Set<String> supporting) {
        return conflictIds.stream().anyMatch(supporting::contains);
    }

    /**
     * @param valid   the justifications that hold
     * @param dropped why each other justification does not hold
     * @param problem why the resolution is not acceptable, or null if it is
     */
    record Resolution(List<Justification> valid, List<String> dropped, String problem) {
    }

    Resolution checkResolution(Conflict c, List<String> ids, Map<String, GroundedEvidence> evidence, LocalDate asOf) {
        String winner = c.winningEvidenceId();
        if (winner == null || !ids.contains(winner)) {
            return new Resolution(List.of(), List.of(), "the winner is not one of the conflicting evidence items");
        }
        if (c.justifications().isEmpty()) {
            return new Resolution(List.of(), List.of(), "no justification was given");
        }
        List<Justification> valid = new ArrayList<>();
        List<String> dropped = new ArrayList<>();
        for (Justification j : c.justifications()) {
            String problem = justificationProblem(j, winner, ids, evidence, asOf);
            if (problem == null) {
                valid.add(j);
            } else {
                dropped.add(problem);
            }
        }
        if (valid.isEmpty()) {
            return new Resolution(List.of(), dropped, "no justification holds (" + String.join("; ", dropped) + ")");
        }
        GroundedEvidence won = evidence.get(winner);
        if (!inEffect(won, asOf)) {
            return new Resolution(List.of(), dropped, "the winner " + won.documentId() + " is not in effect on " + asOf);
        }
        return new Resolution(List.copyOf(valid), dropped, null);
    }

    /** Why a justification does not support the resolution, or null if it does. */
    private static String justificationProblem(Justification j, String winner, List<String> ids,
                                               Map<String, GroundedEvidence> evidence, LocalDate asOf) {
        GroundedEvidence ref = evidence.get(j.evidenceId());
        if (ref == null) {
            return "it references unknown evidence " + j.evidenceId();
        }
        if (j.type() == JustificationType.EVIDENCE) {
            return null;
        }
        String field = j.metadataField();
        if (field == null || !METADATA_FIELDS.contains(field)) {
            return "it references unknown metadata field '" + field + "'";
        }
        if (!ids.contains(j.evidenceId())) {
            return "metadata of " + j.evidenceId() + " (" + ref.documentId() + "), which is not part of the conflict";
        }
        boolean describesLoser = field.equals("effectiveTo") || field.equals("effectiveFrom");
        if (describesLoser == j.evidenceId().equals(winner)) {
            return "'" + field + "' must describe the " + (describesLoser ? "losing side" : "winner")
                    + ", not " + ref.documentId();
        }
        List<GroundedEvidence> others = ids.stream().filter(id -> !id.equals(j.evidenceId()))
                .map(evidence::get).toList();
        if (!metadataSupports(field, ref, others, asOf)) {
            return "metadata field '" + field + "' of " + ref.documentId() + " does not support the resolution";
        }
        return null;
    }

    private static boolean metadataSupports(String field, GroundedEvidence ref, List<GroundedEvidence> others,
                                            LocalDate asOf) {
        var source = ref.source();
        return switch (field) {
            case "supersedes" -> others.stream().anyMatch(o -> source.supersedes().contains(o.documentId()));
            case "effectiveTo" -> source.effectiveTo() != null && asOf.isAfter(source.effectiveTo());
            case "effectiveFrom" -> source.effectiveFrom() != null && asOf.isBefore(source.effectiveFrom());
            case "authority" -> others.stream().anyMatch(o -> source.authority() > o.source().authority());
            case "scopeTags" -> !source.scopeTags().isEmpty()
                    && others.stream().anyMatch(o -> !o.source().scopeTags().equals(source.scopeTags()));
            default -> false;
        };
    }
}
