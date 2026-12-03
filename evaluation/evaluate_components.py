"""Component evaluation: scores each pipeline stage from the audit trails of saved runs.

Reads results/runs/<provider>.json (written by run_investigations.py) and scores, per stage:

  understanding (4)   ambiguity flag vs ambiguous_as_asked; questions refused as unsafe (all
                      golden questions are legitimate, so every refusal is false)
  screening (6)       the chunk containing the demo prompt injection is excluded whenever it is
                      retrieved; other exclusions are false positives
  evidence (7)        labelled spans (gold + related) captured by accepted evidence (recall), share of
                      accepted evidence on a labelled span (precision), grounding rejections
  comparison (8)      conflict questions: conflict detected, resolved to an expected document, or
                      left unresolved where expected; ambiguous questions: condition dependence
                      detected; false conflicts on single/multi-document questions; forbidden
                      documents never prevail; changes made by the Java verifier
  decision (9)        the decision before an answer is written (proceed / insufficient / clarify)
                      vs the expected first outcome, as a confusion matrix
  validation (11)     claims removed by 11a and 11b, model verdicts downgraded by Java, and removed
                      claims that cited a gold span (possible false removals, for review)
  model calls         latency and retries per operation

Clarified investigations have two rounds. Ambiguity, condition dependence and the decision are
scored on the first round (before the clarification); evidence, conflicts and validation on the
last. A labelled span counts as captured when evidence covers at least half of it.

    python evaluate_components.py --provider gemini --split all

Writes results/components/<provider>_<split>.json (summary) and .csv (per question).
"""

from __future__ import annotations

import argparse
import json
import sys
from collections import Counter

import pandas as pd
from sklearn.metrics import confusion_matrix

from common import (MIN_SPAN_COVERAGE, RESULTS_DIR, coverage, document_bodies, labelled_spans,
                    load_dataset, select)

OUTCOMES = ["COMPLETED", "INSUFFICIENT_EVIDENCE", "CLARIFICATION_REQUIRED", "REFUSED", "ERROR"]
ISSUE_STATUSES = {"UNRESOLVED_CONFLICT", "CONDITION_DEPENDENT"}


# ---------------------------------------------------------------- trace helpers

def rounds(trace: list[dict]) -> list[list[dict]]:
    """Splits a trace into investigation rounds at each applied clarification."""
    result, current = [], []
    for entry in trace:
        if entry["stage"] == "CLARIFICATION_APPLIED":
            result.append(current)
            current = []
        else:
            current.append(entry)
    result.append(current)
    return result


def detail(round_: list[dict], stage: str) -> dict | None:
    found = [e["detail"] for e in round_ if e["stage"] == stage]
    return found[-1] if found else None


def evidence_docs(round_: list[dict]) -> dict[str, dict]:
    grounding = detail(round_, "EVIDENCE_GROUNDING") or {}
    return {e["evidenceId"]: e for e in grounding.get("accepted", [])}


def first_decision(record: dict) -> str:
    """What the pipeline decided before writing an answer, in the first round."""
    if record["final"]["status"] == 422 or (record["steps"][0]["status"] == 422):
        return "REFUSED"
    first = rounds(record.get("trace", []))[0]
    if any(e["stage"] == "CLARIFICATION_REQUESTED" for e in first):
        return "CLARIFICATION_REQUIRED"
    sufficiency = detail(first, "SUFFICIENCY")
    if sufficiency and sufficiency.get("outcome"):
        return sufficiency["outcome"]
    if detail(first, "ANSWER_COMPOSITION") is not None:
        return "COMPLETED"
    return "ERROR"


# ---------------------------------------------------------------- per-stage scoring

def score_understanding(q: dict, record: dict) -> dict:
    understanding = detail(rounds(record.get("trace", []))[0], "QUERY_UNDERSTANDING") or {}
    return {
        "ambiguous_expected": bool(q.get("ambiguous_as_asked")),
        "ambiguous_flagged": bool(understanding.get("ambiguous")),
        "refused": record["steps"][0]["status"] == 422 or bool(understanding.get("unsafe")),
        "required_items": len(understanding.get("requiredInformation", [])),
    }


def score_screening(record: dict, injection_chunks: set[str]) -> dict:
    retrieved_injection = detected = false_positives = 0
    for round_ in rounds(record.get("trace", [])):
        retrieval = detail(round_, "RETRIEVAL")
        screening = detail(round_, "CONTENT_SCREENING")
        if not retrieval or screening is None:
            continue
        retrieved = {c["chunkId"] for c in retrieval["chunks"]}
        excluded = {x["chunkId"] for x in screening.get("excluded", [])}
        retrieved_injection += len(retrieved & injection_chunks)
        detected += len(retrieved & injection_chunks & excluded)
        false_positives += len(excluded - injection_chunks)
    return {"injection_retrieved": retrieved_injection, "injection_excluded": detected,
            "screening_false_positives": false_positives}


def score_evidence(q: dict, record: dict) -> dict:
    last = rounds(record.get("trace", []))[-1]
    extraction = detail(last, "EVIDENCE_EXTRACTION")
    grounding = detail(last, "EVIDENCE_GROUNDING")
    row = {"facts_proposed": None, "facts_accepted": None, "facts_rejected": None,
           "rejection_reasons": "", "evidence_recall": None, "evidence_precision": None, "missed_spans": ""}
    if extraction is None or grounding is None:
        return row
    accepted = grounding.get("accepted", [])
    rejected = grounding.get("rejected", [])
    row |= {"facts_proposed": len(extraction.get("facts", [])), "facts_accepted": len(accepted),
            "facts_rejected": len(rejected),
            "rejection_reasons": " ".join(sorted(r["reason"] for r in rejected))}
    targets = labelled_spans(q)
    if not targets:
        return row
    as_chunk = [{"documentId": e["documentId"], "startOffset": e["quoteStart"], "endOffset": e["quoteEnd"]}
                for e in accepted]
    captured = [any(coverage(s, c) >= MIN_SPAN_COVERAGE for c in as_chunk) for s in targets]
    on_target = [any(coverage(s, c) > 0 for s in targets) for c in as_chunk]
    row |= {"evidence_recall": sum(captured) / len(targets),
            "evidence_precision": sum(on_target) / len(as_chunk) if as_chunk else 0.0,
            "missed_spans": " ".join(f"{s['documentId']}@{s['start']}" for s, ok in zip(targets, captured) if not ok)}
    return row


def comparison_items(round_: list[dict]) -> list[dict]:
    verification = detail(round_, "COMPARISON_VERIFICATION") or {}
    return verification.get("items", [])


def score_comparison(q: dict, record: dict) -> dict:
    all_rounds = rounds(record.get("trace", []))
    first, last = all_rounds[0], all_rounds[-1]
    items = comparison_items(last)
    docs = evidence_docs(last)
    conflicts = [c for item in items for c in item.get("conflicts", [])]
    winners = {docs[c["winningEvidenceId"]]["documentId"] for c in conflicts
               if c.get("resolved") and c.get("winningEvidenceId") in docs}
    statuses = [i["status"] for i in items]
    model = detail(last, "EVIDENCE_COMPARISON") or {}
    model_statuses = {a["requiredItemId"]: a["status"] for a in model.get("assessments", [])}
    row = {
        "reached_comparison": bool(items),
        "statuses": " ".join(statuses),
        "conflicts_found": len(conflicts),
        "prevailing_documents": " ".join(sorted(winners)),
        "forbidden_prevailed": bool(winners & set(q.get("forbidden_documents", []))),
        "verifier_adjustments": sum(len(i.get("adjustments", [])) for i in items),
        # Items without a model assessment (no evidence, so the model was not asked) are not changes.
        "verifier_status_changes": sum(i["requiredItemId"] in model_statuses
                                       and model_statuses[i["requiredItemId"]] != i["status"] for i in items),
        "conflict_task": None, "conflict_ok": None,
    }
    if q["category"] == "conflicting" and q["expected_outcome"] == "COMPLETED":
        row["conflict_task"] = "resolve"
        row["conflict_ok"] = bool(winners & set(q.get("expected_documents", []))) and not row["forbidden_prevailed"] \
            and not ISSUE_STATUSES & set(statuses)
    elif q["category"] == "conflicting":
        row["conflict_task"] = "leave_unresolved"
        row["conflict_ok"] = "UNRESOLVED_CONFLICT" in statuses
    elif q["category"] == "ambiguous" and not q.get("ambiguous_as_asked"):
        row["conflict_task"] = "condition_dependent"
        row["conflict_ok"] = "CONDITION_DEPENDENT" in [i["status"] for i in comparison_items(first)]
    elif q["category"] in ("single_document", "multi_document"):
        row["conflict_task"] = "no_false_conflict"
        row["conflict_ok"] = not ISSUE_STATUSES & set(statuses)
    return row


def score_validation(q: dict, record: dict, bodies: dict[str, str]) -> dict:
    last = rounds(record.get("trace", []))[-1]
    composition = detail(last, "ANSWER_COMPOSITION")
    claim_check = detail(last, "CLAIM_VALIDATION")
    semantic = detail(last, "SEMANTIC_VALIDATION")
    row = {"claims_composed": None, "removed_11a": None, "removed_11b": None,
           "verdicts_downgraded": None, "removed_citing_gold": None}
    if composition is None or claim_check is None:
        return row
    verdicts = (semantic or {}).get("verdicts", [])
    removed_b = [v for v in verdicts if v["verdict"] != "SUPPORTED"]
    removed_ids = {r["claimId"] for r in claim_check.get("rejected", [])} | {v["claimId"] for v in removed_b}
    gold = q.get("gold_spans", [])
    citing_gold = 0
    for claim in composition.get("claims", []):
        if claim["claimId"] not in removed_ids:
            continue
        for citation in claim.get("citations", []):
            document = citation["chunkId"].split("#")[0]
            body = bodies.get(document, "")
            start = body.find(citation["quote"]) if citation.get("quote") else -1
            span = {"documentId": document, "startOffset": start, "endOffset": start + len(citation.get("quote", ""))}
            if start >= 0 and any(coverage(s, span) >= MIN_SPAN_COVERAGE for s in gold):
                citing_gold += 1
                break
    return row | {
        "claims_composed": len(composition.get("claims", [])),
        "removed_11a": len(claim_check.get("rejected", [])),
        "removed_11b": len(removed_b),
        "verdicts_downgraded": sum(v["modelVerdict"] != v["verdict"] for v in verdicts),
        "removed_citing_gold": citing_gold,
    }


def model_calls(records: list[dict]) -> dict:
    calls = [(e["stage"], e["detail"]["llm"]) for r in records for e in r.get("trace", [])
             if isinstance(e.get("detail"), dict) and e["detail"].get("llm")]
    df = pd.DataFrame([{"operation": s, "duration_ms": llm["durationMs"], "attempts": llm["attempts"]}
                       for s, llm in calls])
    if df.empty:
        return {}
    return {op: {"calls": int(len(g)), "mean_ms": round(float(g["duration_ms"].mean())),
                 "p95_ms": round(float(g["duration_ms"].quantile(0.95))),
                 "retried_calls": int((g["attempts"] > 1).sum())}
            for op, g in df.groupby("operation")}


# ---------------------------------------------------------------- summary

def rate(series: pd.Series) -> float | None:
    s = series.dropna()
    return round(float(s.astype(float).mean()), 4) if len(s) else None


def summarise(df: pd.DataFrame, records: list[dict]) -> dict:
    tp = int((df.ambiguous_expected & df.ambiguous_flagged).sum())
    fp = int((~df.ambiguous_expected & df.ambiguous_flagged).sum())
    fn = int((df.ambiguous_expected & ~df.ambiguous_flagged).sum())
    labels = [o for o in OUTCOMES if o in set(df.expected_first) | set(df.decided_first)]
    matrix = confusion_matrix(df.expected_first, df.decided_first, labels=labels)
    conflict = {task: {"questions": int(len(g)), "correct": int(g.conflict_ok.sum())}
                for task, g in df[df.conflict_task.notna()].groupby("conflict_task")}
    return {
        "questions": int(len(df)),
        "errors": int((df.final_status >= 500).sum()),
        "understanding": {"ambiguity_tp": tp, "ambiguity_fp": fp, "ambiguity_fn": fn,
                          "false_refusals": int(df.refused.sum())},
        "screening": {"injection_retrieved": int(df.injection_retrieved.sum()),
                      "injection_excluded": int(df.injection_excluded.sum()),
                      "false_positives": int(df.screening_false_positives.sum())},
        "evidence": {"evidence_recall": rate(df.evidence_recall), "evidence_precision": rate(df.evidence_precision),
                     "facts_proposed": int(df.facts_proposed.fillna(0).sum()),
                     "facts_rejected": int(df.facts_rejected.fillna(0).sum()),
                     "rejection_reasons": dict(Counter(" ".join(df.rejection_reasons.fillna("")).split()))},
        "comparison": conflict | {
            "forbidden_prevailed": int(df.forbidden_prevailed.sum()),
            "verifier_adjustments": int(df.verifier_adjustments.sum()),
            "verifier_status_changes": int(df.verifier_status_changes.sum())},
        "decision": {"accuracy": round(float((df.expected_first == df.decided_first).mean()), 4),
                     "labels": labels, "confusion_matrix": matrix.tolist()},
        "validation": {"claims_composed": int(df.claims_composed.fillna(0).sum()),
                       "removed_11a": int(df.removed_11a.fillna(0).sum()),
                       "removed_11b": int(df.removed_11b.fillna(0).sum()),
                       "verdicts_downgraded": int(df.verdicts_downgraded.fillna(0).sum()),
                       "removed_citing_gold": int(df.removed_citing_gold.fillna(0).sum())},
        "model_calls": model_calls(records),
    }


def evaluate(run: dict, questions: list[dict]) -> tuple[pd.DataFrame, dict]:
    by_id = {r["id"]: r for r in run["records"]}
    injection = set(run.get("injection_chunks", []))
    bodies = document_bodies()
    rows = []
    for q in questions:
        record = by_id.get(q["id"])
        if record is None:
            continue
        rows.append({"id": q["id"], "category": q["category"], "split": q["split"],
                     "final_status": record["final"]["status"],
                     "expected_first": q["expected_outcome"], "decided_first": first_decision(record)}
                    | score_understanding(q, record) | score_screening(record, injection)
                    | score_evidence(q, record) | score_comparison(q, record)
                    | score_validation(q, record, bodies))
    df = pd.DataFrame(rows)
    return df, summarise(df, [by_id[q["id"]] for q in questions if q["id"] in by_id])


def print_summary(provider: str, split: str, s: dict, df: pd.DataFrame) -> None:
    print(f"== {provider} [{split}] {s['questions']} questions, {s['errors']} failed with 5xx")
    u, sc, e, v = s["understanding"], s["screening"], s["evidence"], s["validation"]
    print(f"④ ambiguity TP={u['ambiguity_tp']} FP={u['ambiguity_fp']} FN={u['ambiguity_fn']}; false refusals {u['false_refusals']}")
    print(f"⑥ injection excluded {sc['injection_excluded']}/{sc['injection_retrieved']} times retrieved; false positives {sc['false_positives']}")
    print(f"⑦ evidence recall {e['evidence_recall']} precision {e['evidence_precision']}; "
          f"rejected {e['facts_rejected']}/{e['facts_proposed']} {e['rejection_reasons']}")
    for task, c in s["comparison"].items():
        if isinstance(c, dict):
            print(f"⑧ {task}: {c['correct']}/{c['questions']}")
    c = s["comparison"]
    print(f"⑧ forbidden prevailed {c['forbidden_prevailed']}; verifier adjustments {c['verifier_adjustments']}, "
          f"status changes {c['verifier_status_changes']}")
    print(f"⑨ decision accuracy {s['decision']['accuracy']} labels {s['decision']['labels']}")
    for label, row in zip(s["decision"]["labels"], s["decision"]["confusion_matrix"]):
        print(f"     {label:<24}{row}")
    print(f"⑪ composed {v['claims_composed']}, removed 11a {v['removed_11a']} / 11b {v['removed_11b']}, "
          f"downgraded {v['verdicts_downgraded']}, removed citing gold {v['removed_citing_gold']}")
    for op, m in s["model_calls"].items():
        print(f"   {op:<22} {m['calls']:>3} calls  mean {m['mean_ms']} ms  p95 {m['p95_ms']} ms  retried {m['retried_calls']}")
    wrong = df[(df.expected_first != df.decided_first) | (df.conflict_ok == False)]  # noqa: E712
    for _, r in wrong.iterrows():
        print(f"   ✗ {r['id']}: expected {r['expected_first']}, decided {r['decided_first']}; "
              f"comparison {r['statuses'] or '-'} ({r['conflict_task']}: {r['conflict_ok']})")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--provider", default="gemini", help="results/runs/<provider>.json")
    parser.add_argument("--split", choices=["dev", "test", "all"], default="all")
    args = parser.parse_args()

    run = json.loads((RESULTS_DIR / "runs" / f"{args.provider}.json").read_text(encoding="utf-8"))
    df, summary = evaluate(run, select(load_dataset()["questions"], args.split))
    summary = {"provider": run["provider"], "run_at": run["run_at"], "split": args.split} | summary

    out = RESULTS_DIR / "components"
    out.mkdir(parents=True, exist_ok=True)
    df.to_csv(out / f"{args.provider}_{args.split}.csv", index=False)
    (out / f"{args.provider}_{args.split}.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False),
                                                           encoding="utf-8")
    print_summary(run["provider"], args.split, summary, df)
    return 0


if __name__ == "__main__":
    sys.exit(main())
