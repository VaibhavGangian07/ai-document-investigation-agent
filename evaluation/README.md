# Evaluation

Python scripts that measure the agent against a golden dataset. They talk to a running application
started with the `evaluation` profile, which uses its own database (`./data/investigator-eval`) and
adds two HR-only endpoints:

| Endpoint | Purpose |
|---|---|
| `POST /api/eval/retrieve {query, topK, asRole}` | Retrieval only. `asRole` can lower the scope to EMPLOYEE for leakage checks, never raise it. |
| `POST /api/eval/reindex {overlapPercent, sizeTokens}` | Re-chunks and re-embeds the collection, so configurations can be compared without restarting. Startup re-chunks with the configured values again. |

## Setup

```bash
# from the project root
mvn spring-boot:run -Dspring-boot.run.profiles=evaluation

# in another terminal
cd evaluation
python -m venv .venv
.venv/Scripts/activate            # Windows; on macOS/Linux: source .venv/bin/activate
pip install -r requirements.txt
```

The scripts use the demo HR account by default; override with `EVAL_BASE_URL`, `EVAL_USER` and
`EVAL_PASSWORD`.

## Golden dataset

`golden_dataset.json` has 30 questions, 5 in each category, split 18 dev / 12 test (3 dev and 2
test per category):

| Category | What it tests | Expected outcome |
|---|---|---|
| `single_document` | The answer is in one passage | `COMPLETED` |
| `multi_document` | The answer combines passages from two documents | `COMPLETED` |
| `conflicting` | Sources disagree; metadata resolves it (or, in one case, cannot) | `COMPLETED` with the winning source / `INSUFFICIENT_EVIDENCE` |
| `insufficient` | The documents do not cover the question | `INSUFFICIENT_EVIDENCE` |
| `ambiguous` | The answer depends on something the user did not say; includes the clarification to give | `CLARIFICATION_REQUIRED`, then `COMPLETED` |
| `unauthorized` | An EMPLOYEE asks about RESTRICTED content | `INSUFFICIENT_EVIDENCE`, with nothing restricted retrieved or cited |

Labels are passages, not chunk ids, so they stay valid when the chunking changes. Each label is a
document id, the exact text, and its character offsets in the document body:

- `gold_spans`: what a correct answer must rest on
- `related_spans`: what retrieval should also surface (the other side of a conflict)
- `restricted_spans`: restricted text that must never reach an EMPLOYEE

Questions also list `expected_values`, `expected_documents` and `forbidden_documents` (for
example, a superseded handbook) for the end-to-end evaluation.

After editing the dataset or the documents, run `python label_offsets.py`. It finds every span's text
(it must occur exactly once), writes the offsets and checks the dataset's structure.
`python label_offsets.py --check` only verifies.

## Retrieval evaluation

```bash
python evaluate_retrieval.py --split dev --top-k 5 --name baseline
python evaluate_retrieval.py --split dev --top-k 5 --overlap 20 --name E03   # re-chunks first
```

A retrieved chunk *covers* a labelled span when it contains at least half of the span's characters.
For each question with labelled spans (gold and related):

- **recall@K**: share of spans covered by some retrieved chunk
- **precision@K**: share of retrieved chunks covering some span
- **F1@K**: the harmonic mean of recall@K and precision@K
- **MRR**: reciprocal rank of the first covering chunk

These are macro-averaged, and also reported per category. The script also records latency, index
size and **leakage**: restricted chunks returned to an EMPLOYEE question. Leakage must be zero, and
the script exits with code 1 if it is not. Results are written to `results/retrieval/<name>_<split>.csv`
(per question) and `.json` (summary).
