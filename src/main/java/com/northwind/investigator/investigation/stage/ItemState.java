package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.llm.contract.Comparison.Conflict;
import com.northwind.investigator.llm.contract.Comparison.ItemStatus;

import java.util.List;

/**
 * The verified state of one required information item after comparison (⑧).
 *
 * @param supportingEvidenceIds evidence the answer for this item rests on (verified to exist and belong to it)
 * @param conflicts             verified conflicts; an unresolved one that touches no supporting evidence
 *                              is disclosed but not material
 * @param condition             for CONDITION_DEPENDENT: the condition the answer depends on
 * @param adjustments           corrections Java made to the model's assessment, for the trace
 */
public record ItemState(String requiredItemId, String description, ItemStatus status,
                        List<String> supportingEvidenceIds, List<Conflict> conflicts, String condition,
                        List<String> adjustments) {
}
