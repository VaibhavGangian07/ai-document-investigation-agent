"""Two-stage retrieval experiments on the dev split, then one confirming run on the test split.

    Stage 1  E01-E03: chunk overlap 0 / 10 / 20 percent at Top-K 5
    Stage 2  E04-E05: Top-K 3 and 10 at the best overlap from stage 1
    Final    the selected configuration once on the test split

Selection rule (fixed before running): highest recall, then highest F1, then highest MRR, then the
cheaper configuration (smaller index, smaller K). Recall comes first because later stages can
discard irrelevant passages but cannot recover a passage retrieval missed.

Needs the app running with the evaluation profile. Chunk size stays at 200 tokens. The index is
restored to the configured overlap at the end. Writes results/retrieval/experiments.csv,
experiments.json and experiments.png.
"""

from __future__ import annotations

import argparse
import json
import sys

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import pandas as pd

from common import RESULTS_DIR, Api, load_dataset, select
from evaluate_retrieval import run

STAGE1 = [("E01", 0, 5), ("E02", 10, 5), ("E03", 20, 5)]
STAGE2_K = [("E04", 3), ("E05", 10)]
CONFIGURED_OVERLAP = 10


def rank_key(row: dict) -> tuple:
    return (row["recall"], row["f1"], row["mrr"], -row["index_chunks"], -row["top_k"])


def experiment(api: Api, questions: list[dict], name: str, overlap: int, top_k: int, split: str,
               out) -> dict:
    index = api.reindex(overlap_percent=overlap)
    df, summary = run(api, questions, top_k, index)
    df.to_csv(out / f"{name}_{split}.csv", index=False)
    row = {"experiment": name, "split": split, "overlap_percent": overlap} | {
        k: v for k, v in summary.items() if k != "by_category"}
    row |= {f"recall_{c}": m["recall"] for c, m in summary["by_category"].items()}
    print(f"{name} [{split}] overlap={overlap}% K={top_k} chunks={row['index_chunks']}: "
          f"R={row['recall']} P={row['precision']} F1={row['f1']} MRR={row['mrr']} leaked={row['leaked_chunks']}")
    return row


def plot(dev: pd.DataFrame, path) -> None:
    fig, ax = plt.subplots(figsize=(7, 3.6))
    labels = [f"{r.experiment}\n{r.overlap_percent}%, K={r.top_k}" for r in dev.itertuples()]
    x = range(len(dev))
    width = 0.2
    names = {"recall": "Recall@K", "precision": "Precision@K", "f1": "F1@K", "mrr": "MRR"}
    for i, metric in enumerate(names):
        ax.bar([p + (i - 1.5) * width for p in x], dev[metric], width, label=names[metric])
    ax.set_xticks(list(x), labels)
    ax.set_ylim(0, 1.05)
    ax.set_title("Retrieval experiments (dev split)")
    ax.legend(ncol=4, loc="upper center", bbox_to_anchor=(0.5, -0.22), frameon=False)
    ax.spines[["top", "right"]].set_visible(False)
    fig.tight_layout()
    fig.savefig(path, dpi=150)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base-url")
    args = parser.parse_args()

    api = Api(args.base_url)
    questions = load_dataset()["questions"]
    dev, test = select(questions, "dev"), select(questions, "test")
    out = RESULTS_DIR / "retrieval"
    out.mkdir(parents=True, exist_ok=True)

    try:
        rows = [experiment(api, dev, name, overlap, k, "dev", out) for name, overlap, k in STAGE1]
        best_overlap = max(rows, key=rank_key)["overlap_percent"]
        print(f"Stage 1: best overlap {best_overlap}%")
        rows += [experiment(api, dev, name, best_overlap, k, "dev", out) for name, k in STAGE2_K]
        stage2 = [r for r in rows if r["overlap_percent"] == best_overlap]
        best = max(stage2, key=rank_key)
        print(f"Stage 2: selected {best['experiment']} (overlap {best['overlap_percent']}%, K={best['top_k']})")
        final = experiment(api, test, best["experiment"], best["overlap_percent"], best["top_k"], "test", out)
    finally:
        api.reindex(overlap_percent=CONFIGURED_OVERLAP)

    table = pd.DataFrame(rows + [final])
    table.to_csv(out / "experiments.csv", index=False)
    with open(out / "experiments.json", "w", encoding="utf-8") as f:
        json.dump({"selection_rule": "recall, then F1, then MRR, then smaller index / K",
                   "best_overlap_stage1": best_overlap,
                   "selected": {"experiment": best["experiment"], "overlap_percent": best["overlap_percent"],
                                "top_k": best["top_k"]},
                   "dev": rows, "test": final}, f, indent=2)
    plot(table[table["split"] == "dev"].reset_index(drop=True), out / "experiments.png")
    leaked = int(table["leaked_chunks"].sum() + table["restricted_spans_retrieved"].sum())
    print(f"Leakage across all runs: {leaked}")
    return 1 if leaked else 0


if __name__ == "__main__":
    sys.exit(main())
