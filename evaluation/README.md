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

## Retrieval experiments

```bash
python run_retrieval_experiments.py
```

This runs two stages on the dev split, then one confirming run on the test split. Chunk size stays at
200 tokens, and the index is restored to the configured 10% overlap afterwards.

- **Stage 1 (E01–E03):** overlap 0 / 10 / 20% at K=5.
- **Stage 2 (E04–E05):** K=3 and K=10 at the best overlap from stage 1.

The selection rule was fixed before running: highest recall, then F1, then MRR, then the cheaper
configuration (smaller index, smaller K). Recall comes first because later stages can discard
irrelevant passages but cannot recover a passage that retrieval missed.

### Results

| Exp. | Split | Overlap | K | Chunks | Recall@K | Precision@K | F1@K | MRR | Leakage |
|---|---|---|---|---|---|---|---|---|---|
| E01 | dev | 0% | 5 | 21 | 1.000 | 0.364 | 0.523 | 0.848 | 0 |
| **E02** | dev | 10% | 5 | 21 | **1.000** | 0.418 | **0.562** | 0.803 | 0 |
| E03 | dev | 20% | 5 | 22 | 1.000 | 0.400 | 0.552 | 0.848 | 0 |
| E04 | dev | 10% | 3 | 21 | 0.970 | 0.606 | 0.718 | 0.803 | 0 |
| E05 | dev | 10% | 10 | 21 | 1.000 | 0.209 | 0.334 | 0.803 | 0 |
| **E02** | **test** | 10% | 5 | 21 | **1.000** | 0.325 | 0.475 | 1.000 | 0 |

![Retrieval experiments](results/retrieval/experiments.png)

The selected configuration is **10% overlap, K=5 (E02)**, which is the configured default, so
`application.yml` is unchanged. Per-question results are in `results/retrieval/`.

- **Overlap:** all three settings find every labelled passage at K=5. 10% has the best F1, while 0%
  and 20% rank the first relevant chunk slightly higher (MRR). The F1 difference amounts to about
  three relevant chunks across 11 scored questions, so it decides a near tie rather than showing a
  strong effect. 20% adds a chunk without improving recall.
- **K=3** has the highest F1, but recall drops: for C02 it misses the outdated FAQ passage
  (12 weeks) that conflicts with the current handbook (16 weeks). The answer is still right, but the
  conflict is no longer seen or reported. Precision rises mainly because fewer chunks are returned.
- **K=10** gains no recall over K=5 and halves precision, which means more text for the model to
  read and more latency per call.
- **The test split** confirms full recall with zero leakage. Precision is lower than on dev because
  half of the scored test questions have a single labelled passage, so their precision at K=5 is at
  most 0.2.
- **Leakage** was 0 in every run: no RESTRICTED chunk reached an EMPLOYEE question.

**Limitation:** the demo collection is small (10 documents, about 21 chunks of 200 tokens), so recall
saturates at K=5 and the configurations differ mainly in precision. The experiments validate the
setup on this collection; a larger collection would be needed to tune overlap and K with
confidence. Retrieval latency is about 5 ms per query and does not separate the configurations.
