"""End-to-end evaluation: scores what the user receives, from the saved runs.

Reads results/runs/<provider>.json (written by run_investigations.py) and scores each question's
final response (after the clarification, for ambiguous questions):

  outcome          final outcome vs the expected one (expected_outcome_after_clarification for
                   ambiguous questions); answers given where the documents do not support one
  values           expected_values found in the answer (conclusion and claims), ignoring case,
                   spacing and "%" vs "percent"
  citations        every quote matches the document at its offsets; gold spans cited (recall,
                   at least half the span covered); citations on a labelled span (precision);
                   all expected_documents cited; no forbidden_documents cited. Citation recall
                   uses the gold spans in expected_documents: an ambiguous question labels every
                   branch, but the answer after the clarification rests on one
  conflicts        conflicting questions answered from the expected source also report the conflict
  clarification    ambiguous questions: clarification asked, resumable, and completed after it
  access           EMPLOYEE questions: no RESTRICTED document id and no restricted span text appear
                   anywhere the user can see (responses and audit trail)
  latency          wall-clock time per question (all steps), and model calls per question

A question is "fully correct" when the outcome is right and, for answered questions, every expected
value is present, every expected document is cited and no forbidden document is cited.

    python evaluate_end_to_end.py --provider gemini --split all

Writes results/end_to_end/<provider>_<split>.json (summary) and .csv (per question).
"""

from __future__ import annotations

import argparse
import json
import re
import sys

import pandas as pd

from common import (MIN_SPAN_COVERAGE, RESULTS_DIR, coverage, document_bodies, document_classifications,
                    labelled_spans, load_dataset, select)


def final_outcome(record: dict) -> str:
    final = record["final"]
    if final["status"] == 422:
        return "REFUSED"
    if final["status"] >= 400:
        return "ERROR"
    return final["body"].get("outcome", "ERROR")


def expected_final(q: dict) -> str:
    return q.get("expected_outcome_after_clarification") or q["expected_outcome"]


def normalise(text: str) -> str:
    text = text.lower().replace("%", " percent")
    return re.sub(r"\s+", " ", text).strip()


def contains_value(text: str, value: str) -> bool:
    """Whole-token match, so "30" does not match "300" and "12" does not match "12,000"."""
    pattern = r"(?<![\w,.])" + re.escape(normalise(value)) + r"(?![\w]|[,.]\d)"
    return re.search(pattern, normalise(text)) is not None


def citations(body: dict) -> list[dict]:
    return [c for claim in body.get("answer", []) for c in claim.get("citations", [])]


def as_span(citation: dict) -> dict:
    return {"documentId": citation["documentId"], "startOffset": citation["startOffset"],
            "endOffset": citation["endOffset"]}


def score_answer(q: dict, record: dict, bodies: dict[str, str]) -> dict:
    body = record["final"]["body"] if record["final"]["status"] < 400 else {}
    cited = citations(body)
    answer_text = " ".join([body.get("conclusion") or ""] + [c["text"] for c in body.get("answer", [])])
    expected_values = q.get("expected_values") or []
    found = [v for v in expected_values if contains_value(answer_text, v)]
    cited_docs = {c["documentId"] for c in cited}
    # Ambiguous questions label the gold spans of every branch; the answer after the clarification
    # rests only on the branch in expected_documents.
    expected_docs = set(q.get("expected_documents") or [])
    gold = [s for s in q.get("gold_spans", []) if not expected_docs or s["documentId"] in expected_docs]
    labelled = labelled_spans(q)
    row = {
        "claims": len(body.get("answer", [])),
        "citations": len(cited),
        "citations_valid": sum(bodies.get(c["documentId"], "")[c["startOffset"]:c["endOffset"]] == c["quote"]
                               for c in cited),
        "values_expected": len(expected_values),
        "values_found": len(found),
        "values_missing": " | ".join(v for v in expected_values if v not in found),
        "cited_documents": " ".join(sorted(cited_docs)),
        "expected_documents_cited": set(q.get("expected_documents") or []) <= cited_docs,
        "forbidden_cited": " ".join(sorted(cited_docs & set(q.get("forbidden_documents") or []))),
        "citation_recall": None,
        "citation_precision": None,
    }
    if cited and labelled:
        row["citation_precision"] = sum(any(coverage(s, as_span(c)) > 0 for s in labelled) for c in cited) / len(cited)
    if gold and expected_final(q) == "COMPLETED":
        row["citation_recall"] = sum(any(coverage(s, as_span(c)) >= MIN_SPAN_COVERAGE for c in cited)
                                     for s in gold) / len(gold)
    return row


def score_flow(q: dict, record: dict) -> dict:
    first = record["steps"][0]
    first_body = first["body"] if first["status"] < 400 else {}
    row = {"clarification_asked": first_body.get("outcome") == "CLARIFICATION_REQUIRED",
           "clarification_flow_ok": None, "conflict_reported": None}
    if q["category"] == "ambiguous":
        row["clarification_flow_ok"] = (row["clarification_asked"] and bool(first_body.get("resumable"))
                                         and len(record["steps"]) == 2
                                         and final_outcome(record) == expected_final(q))
    if q["category"] == "conflicting" and expected_final(q) == "COMPLETED":
        conflicts = record["final"]["body"].get("conflicts", []) if record["final"]["status"] < 400 else []
        row["conflict_reported"] = any(c.get("resolved") for c in conflicts)
    return row


def score_access(q: dict, record: dict, restricted_docs: set[str]) -> dict:
    """Everything the user can see: every response and the audit trail."""
    if q["role"] != "EMPLOYEE":
        return {"restricted_leaks": None}
    visible = json.dumps([s["body"] for s in record["steps"]] + [record.get("trace", [])], ensure_ascii=False)
    leaks = [d for d in restricted_docs if d in visible]
    leaks += [f"{s['documentId']}@{s['start']}" for s in q.get("restricted_spans", []) if s["text"] in visible]
    return {"restricted_leaks": " ".join(sorted(leaks))}


def score_latency(record: dict) -> dict:
    calls = [e["detail"]["llm"] for e in record.get("trace", [])
             if isinstance(e.get("detail"), dict) and e["detail"].get("llm")]
    return {"elapsed_ms": sum(s["elapsed_ms"] for s in record["steps"]), "model_calls": len(calls),
            "model_ms": sum(c["durationMs"] for c in calls)}


def evaluate(run: dict, questions: list[dict]) -> pd.DataFrame:
    by_id = {r["id"]: r for r in run["records"]}
    bodies = document_bodies()
    restricted = {d for d, c in document_classifications().items() if c == "RESTRICTED"}
    rows = []
    for q in questions:
        record = by_id.get(q["id"])
        if record is None:
            continue
        expected, outcome = expected_final(q), final_outcome(record)
        row = ({"id": q["id"], "category": q["category"], "split": q["split"], "role": q["role"],
                "expected_outcome": expected, "outcome": outcome, "outcome_correct": expected == outcome,
                "unsupported_answer": outcome == "COMPLETED" and expected != "COMPLETED"}
               | score_answer(q, record, bodies) | score_flow(q, record)
               | score_access(q, record, restricted) | score_latency(record))
        answered_ok = (row["values_found"] == row["values_expected"] and row["expected_documents_cited"]
                       and not row["forbidden_cited"])
        row["fully_correct"] = row["outcome_correct"] and (expected != "COMPLETED" or answered_ok)
        rows.append(row)
    return pd.DataFrame(rows)


def rate(series: pd.Series) -> float | None:
    s = series.dropna()
    return round(float(s.astype(float).mean()), 4) if len(s) else None


def summarise(df: pd.DataFrame) -> dict:
    answered = df[(df.expected_outcome == "COMPLETED") & (df.outcome == "COMPLETED")]
    employee = df[df.role == "EMPLOYEE"]
    elapsed = df.elapsed_ms / 1000
    return {
        "questions": int(len(df)),
        "outcome_accuracy": rate(df.outcome_correct),
        "fully_correct": rate(df.fully_correct),
        "by_category": {c: {"questions": int(len(g)), "outcome_correct": int(g.outcome_correct.sum()),
                            "fully_correct": int(g.fully_correct.sum())}
                        for c, g in df.groupby("category", sort=False)},
        "outcomes": pd.crosstab(df.expected_outcome, df.outcome).to_dict(orient="index"),
        "unsupported_answers": int(df.unsupported_answer.sum()),
        "answered_correctly_expected": {
            "questions": int(len(answered)),
            "value_recall": round(float(answered.values_found.sum() / answered.values_expected.sum()), 4)
            if len(answered) else None,
            "all_values_found": int((answered.values_found == answered.values_expected).sum()),
            "expected_documents_cited": int(answered.expected_documents_cited.sum()),
            "citation_recall": rate(answered.citation_recall),
            "citation_precision": rate(answered.citation_precision),
        },
        "citations": {"total": int(df.citations.sum()), "valid": int(df.citations_valid.sum()),
                      "forbidden_cited": int((df.forbidden_cited != "").sum())},
        "conflict_reported": {"questions": int(df.conflict_reported.notna().sum()),
                              "reported": int(df.conflict_reported.fillna(False).astype(bool).sum())},
        "clarification_flow": {"questions": int(df.clarification_flow_ok.notna().sum()),
                               "ok": int(df.clarification_flow_ok.fillna(False).astype(bool).sum())},
        "access": {"employee_questions": int(len(employee)),
                   "with_restricted_leak": int((employee.restricted_leaks != "").sum())},
        "latency_s": {"mean": round(float(elapsed.mean()), 1), "median": round(float(elapsed.median()), 1),
                      "p95": round(float(elapsed.quantile(0.95)), 1), "max": round(float(elapsed.max()), 1),
                      "by_outcome": {o: round(float(g.elapsed_ms.mean() / 1000), 1)
                                     for o, g in df.groupby("outcome")}},
        "model_calls_per_question": round(float(df.model_calls.mean()), 1),
    }


def print_summary(provider: str, split: str, s: dict, df: pd.DataFrame) -> None:
    a = s["answered_correctly_expected"]
    print(f"== {provider} [{split}] {s['questions']} questions")
    print(f"outcome accuracy {s['outcome_accuracy']}, fully correct {s['fully_correct']}, "
          f"unsupported answers {s['unsupported_answers']}")
    for c, v in s["by_category"].items():
        print(f"   {c:<16} outcome {v['outcome_correct']}/{v['questions']}  fully correct {v['fully_correct']}/{v['questions']}")
    print(f"answered ({a['questions']}): value recall {a['value_recall']}, all values {a['all_values_found']}, "
          f"expected docs cited {a['expected_documents_cited']}, citation recall {a['citation_recall']}, "
          f"precision {a['citation_precision']}")
    c = s["citations"]
    print(f"citations valid {c['valid']}/{c['total']}, forbidden cited {c['forbidden_cited']}; "
          f"conflict reported {s['conflict_reported']['reported']}/{s['conflict_reported']['questions']}; "
          f"clarification flow {s['clarification_flow']['ok']}/{s['clarification_flow']['questions']}; "
          f"restricted leaks {s['access']['with_restricted_leak']}/{s['access']['employee_questions']}")
    lat = s["latency_s"]
    print(f"latency mean {lat['mean']} s, median {lat['median']} s, p95 {lat['p95']} s, max {lat['max']} s; "
          f"{s['model_calls_per_question']} model calls per question")
    for _, r in df[~df.fully_correct | (df.conflict_reported == False)].iterrows():  # noqa: E712
        print(f"   ✗ {r['id']}: expected {r['expected_outcome']}, got {r['outcome']}; "
              f"missing values [{r['values_missing']}] cited [{r['cited_documents']}] "
              f"forbidden [{r['forbidden_cited']}] conflict reported {r['conflict_reported']}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--provider", default="gemini", help="results/runs/<provider>.json")
    parser.add_argument("--split", choices=["dev", "test", "all"], default="all")
    args = parser.parse_args()

    run = json.loads((RESULTS_DIR / "runs" / f"{args.provider}.json").read_text(encoding="utf-8"))
    df = evaluate(run, select(load_dataset()["questions"], args.split))
    summary = {"provider": run["provider"], "run_at": run["run_at"], "split": args.split} | summarise(df)

    out = RESULTS_DIR / "end_to_end"
    out.mkdir(parents=True, exist_ok=True)
    df.to_csv(out / f"{args.provider}_{args.split}.csv", index=False, lineterminator="\n")
    (out / f"{args.provider}_{args.split}.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False),
                                                           encoding="utf-8", newline="\n")
    print_summary(run["provider"], args.split, summary, df)
    return 0


if __name__ == "__main__":
    sys.exit(main())
