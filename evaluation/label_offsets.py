"""Fills in and checks the character offsets of every labelled span in the golden dataset.

Each span is written as documentId + exact text. This script finds the text in the document body
(as the application stores it), requires it to occur exactly once, and writes start/end offsets
back into golden_dataset.json. It also checks the dataset's structure (5 questions per category,
3 dev + 2 test each, unique ids). Run it after editing the dataset or the documents; with --check
it only verifies and changes nothing (exit code 1 on any problem).

    python label_offsets.py            # label and verify
    python label_offsets.py --check    # verify only
"""

from __future__ import annotations

import argparse
import json
import sys
from collections import Counter

from common import DATASET_PATH, document_bodies, load_dataset

SPAN_KINDS = ("gold_spans", "related_spans", "restricted_spans")


def label(dataset: dict, bodies: dict[str, str], check_only: bool) -> list[str]:
    problems = []
    for q in dataset["questions"]:
        for kind in SPAN_KINDS:
            for span in q.get(kind, []):
                where = f"{q['id']} {kind} {span['documentId']}"
                body = bodies.get(span["documentId"])
                if body is None:
                    problems.append(f"{where}: unknown document")
                    continue
                count = body.count(span["text"])
                if count != 1:
                    problems.append(f"{where}: text found {count} times: {span['text'][:60]!r}")
                    continue
                start = body.index(span["text"])
                end = start + len(span["text"])
                if check_only:
                    if (span.get("start"), span.get("end")) != (start, end):
                        problems.append(f"{where}: offsets {span.get('start')}-{span.get('end')} should be {start}-{end}")
                else:
                    span["start"], span["end"] = start, end
    return problems


def check_structure(dataset: dict) -> list[str]:
    problems = []
    questions = dataset["questions"]
    ids = Counter(q["id"] for q in questions)
    problems += [f"duplicate id {i}" for i, n in ids.items() if n > 1]
    for category in dataset["categories"]:
        in_category = [q for q in questions if q["category"] == category]
        splits = Counter(q["split"] for q in in_category)
        if len(in_category) != 5 or splits != Counter({"dev": 3, "test": 2}):
            problems.append(f"{category}: {len(in_category)} questions, splits {dict(splits)} (want 5: 3 dev, 2 test)")
    for q in questions:
        if q["category"] not in dataset["categories"]:
            problems.append(f"{q['id']}: unknown category {q['category']}")
        if q["category"] == "unauthorized" and (q["role"] != "EMPLOYEE" or not q.get("restricted_spans")):
            problems.append(f"{q['id']}: unauthorized questions are asked as EMPLOYEE and need restricted_spans")
        if q["category"] == "ambiguous" and not q.get("clarification"):
            problems.append(f"{q['id']}: ambiguous questions need a clarification")
    return problems


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true", help="verify only, do not write")
    args = parser.parse_args()

    dataset = load_dataset()
    problems = check_structure(dataset) + label(dataset, document_bodies(), args.check)
    if problems:
        print("\n".join(problems))
        return 1
    if not args.check:
        with open(DATASET_PATH, "w", encoding="utf-8", newline="\n") as f:
            json.dump(dataset, f, indent=2, ensure_ascii=False)
            f.write("\n")
    spans = sum(len(q.get(k, [])) for q in dataset["questions"] for k in SPAN_KINDS)
    print(f"OK: {len(dataset['questions'])} questions, {spans} labelled spans"
          + (" verified" if args.check else " labelled"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
