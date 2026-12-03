"""Retrieval evaluation against the golden dataset.

Runs every selected question through the evaluation retrieval endpoint (with the question's own
role, so access control is part of what is measured) and scores the ranked chunks against the
labelled spans. Needs the app running with the evaluation profile:

    mvn spring-boot:run -Dspring-boot.run.profiles=evaluation

    python evaluate_retrieval.py --split dev --top-k 5 --name baseline
    python evaluate_retrieval.py --split dev --top-k 5 --overlap 20 --name E03   # re-chunks first

Metrics, per question with retrieval targets (gold + related spans), macro-averaged:
  recall@K     share of target spans covered by at least one retrieved chunk
  precision@K  share of retrieved chunks that cover at least one target span
  F1@K         harmonic mean of the two
  MRR          1 / rank of the first chunk covering a target span (0 if none)
A chunk covers a span when it contains at least half of the span's characters.
Also reported: latency, index size (chunks), and leakage: RESTRICTED chunks returned to an
EMPLOYEE query (must be 0). Questions without targets (insufficient, unauthorized, and an ambiguous
question with no topic) are excluded from the averages and only checked for leakage.

Writes results/retrieval/<name>_<split>.csv (per question) and <name>_<split>.json (summary).
"""

from __future__ import annotations

import argparse
import json
import sys
from datetime import datetime, timezone

import pandas as pd

from common import MIN_SPAN_COVERAGE, RESULTS_DIR, Api, coverage, labelled_spans, load_dataset, select


def score_question(question: dict, result: dict) -> dict:
    chunks = result["chunks"]
    targets = labelled_spans(question)
    restricted = question.get("restricted_spans", [])
    leaked = [c["chunkId"] for c in chunks
              if question["role"] == "EMPLOYEE" and c["classification"] != "PUBLIC"]
    row = {
        "id": question["id"],
        "category": question["category"],
        "role": question["role"],
        "retrieved": len(chunks),
        "targets": len(targets),
        "latency_ms": result["latencyMillis"],
        "leaked_chunks": len(leaked),
        "restricted_spans_retrieved": sum(
            any(coverage(s, c) >= MIN_SPAN_COVERAGE for c in chunks) for s in restricted),
        "retrieved_chunk_ids": " ".join(c["chunkId"] for c in chunks),
    }
    if not targets:
        return row | {"recall": None, "precision": None, "f1": None, "mrr": None, "missed_spans": ""}

    covers = [[coverage(s, c) >= MIN_SPAN_COVERAGE for s in targets] for c in chunks]
    covered = [any(row_[i] for row_ in covers) for i in range(len(targets))]
    relevant = [any(r) for r in covers]
    recall = sum(covered) / len(targets)
    precision = sum(relevant) / len(chunks) if chunks else 0.0
    f1 = 2 * precision * recall / (precision + recall) if precision + recall else 0.0
    first = next((i + 1 for i, r in enumerate(relevant) if r), None)
    missed = [f"{s['documentId']}@{s['start']}" for s, ok in zip(targets, covered) if not ok]
    return row | {"recall": recall, "precision": precision, "f1": f1, "mrr": 1 / first if first else 0.0,
                  "missed_spans": " ".join(missed)}


def summarise(df: pd.DataFrame, top_k: int, index: dict) -> dict:
    scored = df[df["targets"] > 0]
    mean = lambda col: round(float(scored[col].mean()), 4) if len(scored) else None
    return {
        "top_k": top_k,
        "questions": int(len(df)),
        "scored_questions": int(len(scored)),
        "recall": mean("recall"),
        "precision": mean("precision"),
        "f1": mean("f1"),
        "mrr": mean("mrr"),
        "latency_ms_mean": round(float(df["latency_ms"].mean()), 1),
        "latency_ms_p95": float(df["latency_ms"].quantile(0.95)),
        "index_chunks": index.get("chunks"),
        "index_signature": index.get("indexSignature"),
        "leaked_chunks": int(df["leaked_chunks"].sum()),
        "restricted_spans_retrieved": int(df["restricted_spans_retrieved"].sum()),
        "by_category": {
            cat: {k: round(float(v), 4) for k, v in group[["recall", "precision", "f1", "mrr"]].mean().items()}
            for cat, group in scored.groupby("category")
        },
    }


def run(api: Api, questions: list[dict], top_k: int, index: dict) -> tuple[pd.DataFrame, dict]:
    rows = []
    for q in questions:
        result = api.retrieve(q["question"], top_k, as_role=q["role"])
        rows.append(score_question(q, result))
    df = pd.DataFrame(rows)
    return df, summarise(df, top_k, index)


def index_info(api: Api, overlap: int | None) -> dict:
    """Re-chunks when an overlap is given; otherwise reports the current index size."""
    if overlap is not None:
        return api.reindex(overlap_percent=overlap)
    # The HR scope sees every chunk, so accessibleChunks is the index size.
    return {"chunks": api.retrieve("index size", 1)["accessibleChunks"], "indexSignature": None}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--split", choices=["dev", "test", "all"], default="dev")
    parser.add_argument("--top-k", type=int, default=5)
    parser.add_argument("--overlap", type=int, help="re-chunk with this overlap percentage first")
    parser.add_argument("--name", default="run", help="name for the result files")
    parser.add_argument("--base-url")
    args = parser.parse_args()

    api = Api(args.base_url)
    questions = select(load_dataset()["questions"], args.split)
    index = index_info(api, args.overlap)
    df, summary = run(api, questions, args.top_k, index)
    summary = {"name": args.name, "split": args.split, "overlap_percent": args.overlap,
               "run_at": datetime.now(timezone.utc).isoformat(timespec="seconds")} | summary

    out = RESULTS_DIR / "retrieval"
    out.mkdir(parents=True, exist_ok=True)
    df.to_csv(out / f"{args.name}_{args.split}.csv", index=False)
    with open(out / f"{args.name}_{args.split}.json", "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=2)

    print(f"{args.name} [{args.split}] K={args.top_k} chunks={summary['index_chunks']}: "
          f"R={summary['recall']} P={summary['precision']} F1={summary['f1']} MRR={summary['mrr']} "
          f"latency={summary['latency_ms_mean']}ms leaked={summary['leaked_chunks']}")
    misses = df[(df["targets"] > 0) & (df["recall"] < 1)]
    for _, r in misses.iterrows():
        print(f"  {r['id']} recall={r['recall']:.2f} missed {r['missed_spans']}")
    # Leakage is a hard failure, not a quality metric.
    return 1 if summary["leaked_chunks"] or summary["restricted_spans_retrieved"] else 0


if __name__ == "__main__":
    sys.exit(main())
