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
 *   <li>a resolution must name a winner among the conflicting evidence and give justifications that
 *       reference real evidence, or a metadata field whose value actually supports it; otherwise the
 *       item becomes UNRESOLVED_CONFLICT;</li>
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
                String problem = resolutionProblem(c, ids, evidence, asOf);
                if (problem == null) {
                    conflicts.add(new Conflict(ids, true, c.winningEvidenceId(), c.justifications(), c.explanation()));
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
                if (touches(ids, supporting) || a.status() == ItemStatus.RESOLVED_CONFLICT) {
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

    /** Why a claimed resolution is not acceptable, or null if it is. */
    String resolutionProblem(Conflict c, List<String> ids, Map<String, GroundedEvidence> evidence, LocalDate asOf) {
        if (c.winningEvidenceId() == null || !ids.contains(c.winningEvidenceId())) {
            return "the winner is not one of the conflicting evidence items";
        }
        if (c.justifications().isEmpty()) {
            return "no justification was given";
        }
        for (Justification j : c.justifications()) {
            GroundedEvidence ref = evidence.get(j.evidenceId());
            if (ref == null) {
                return "a justification references unknown evidence " + j.evidenceId();
            }
            if (j.type() == JustificationType.EVIDENCE) {
                continue;
            }
            if (j.metadataField() == null || !METADATA_FIELDS.contains(j.metadataField())) {
                return "a justification references unknown metadata field '" + j.metadataField() + "'";
            }
            List<GroundedEvidence> others = ids.stream().filter(id -> !id.equals(j.evidenceId()))
                    .map(evidence::get).toList();
            if (!metadataSupports(j.metadataField(), ref, others, asOf)) {
                return "metadata field '" + j.metadataField() + "' of " + ref.documentId()
                        + " does not support the resolution";
            }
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
