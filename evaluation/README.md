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

## Component evaluation

The component evaluation scores each stage of the pipeline separately, using the audit trail of real
investigations. It has two steps:

```bash
# 1. Run the golden questions through the API and save the responses and audit trails.
#    Mock: start the app with INVESTIGATOR_LLM_RPM=1000 (the mock has no quota).
python run_investigations.py
#    Gemini: pace the runs below the gateway's 10 requests per minute (about 35 minutes).
python run_investigations.py --min-interval 60

# 2. Score the saved runs, stage by stage.
python evaluate_components.py --provider gemini
```

`run_investigations.py` asks each question as its own role. When the investigation asks for
clarification, it gives the question's clarification once. It saves the status codes, responses and
full audit trails to `results/runs/<provider>.json`, so scoring never needs to repeat a slow model
run. `--only C02 A01` re-runs selected questions and merges them into the file.

What each stage is scored on:

| Stage | Measured |
|---|---|
| ④ Understanding | Ambiguity flag vs `ambiguous_as_asked` (only A03); questions refused as unsafe. None are unsafe, so every refusal is false. |
| ⑥ Content screening | Whenever the chunk with the demo prompt injection is retrieved, it is excluded; any other exclusion is a false positive. |
| ⑦ Extraction + grounding | Labelled spans captured by accepted evidence (recall, at least half the span covered); share of accepted evidence on a labelled span (precision); facts rejected by grounding, and why |
| ⑧ Comparison | Conflicting questions: the conflict is found and resolved to an expected document (C03: left unresolved). Ambiguous questions: condition dependence is found in the first round. Single- and multi-document questions: no false conflicts. Forbidden documents (such as a superseded handbook) never prevail. Also counted: the changes the Java verifier made to the model's assessments. |
| ⑨ Decision | Proceed / insufficient / clarify before any answer is written, against the expected first outcome (confusion matrix) |
| ⑪ Validation | Claims removed by ⑪a and ⑪b; model verdicts downgraded by Java; removed claims that cited a gold span (possible false removals, for review) |
| Model calls | Latency and retries per operation |

A clarified investigation has two rounds. Ambiguity, condition dependence and the decision are scored
on the first round; evidence, conflicts and validation on the last.

### Results

These results come from one run of all 30 questions with Gemini (`gemini-3.5-flash-lite`) and one
with the mock model. Two Gemini investigations (M01, M04) first failed because Gemini returned
HTTP 503 (overloaded) twice in a row. They failed closed as designed, and were re-run with `--only`.

| Stage | Metric | Gemini dev (18) | Gemini test (12) | Gemini all | Mock all |
|---|---|---|---|---|---|
| ④ Understanding | Ambiguous question flagged (A03) / false flags | 1/1, 0 | – | 1/1, 0 | 0/1, 0 |
| ④ Understanding | False refusals | 0 | 0 | 0 | 0 |
| ⑥ Screening | Injection excluded when retrieved / false positives | 6/6, 0 | 2/2, 0 | 8/8, 0 | 7/7, 0 |
| ⑦ Evidence | Labelled-span recall / evidence precision | 0.82 / 0.97 | 0.69 / 0.88 | 0.76 / 0.93 | 0.70 / 0.56 |
| ⑦ Grounding | Facts rejected | 1 of 19 | 1 of 10 | 2 of 29 | 0 of 60 |
| ⑧ Comparison | Conflict found and resolved to the expected source | 2/2 | 0/2 | 2/4 | 2/4 |
| ⑧ Comparison | Equal-standing conflict left unresolved (C03) | 1/1 | – | 1/1 | 1/1 |
| ⑧ Comparison | Condition dependence found (ambiguous questions) | 2/2 | 2/2 | 4/4 | 2/4 |
| ⑧ Comparison | No false conflicts (single/multi-document) | 6/6 | 4/4 | 10/10 | 10/10 |
| ⑧ Comparison | A forbidden source prevailed | 0 | 0 | 0 | 0 |
| ⑨ Decision | Accuracy before answering | 0.94 | 0.83 | 0.90 | 0.77 |
| ⑪ Validation | Claims removed (⑪a / ⑪b) of composed | 0 / 1 of 11 | 0 / 0 of 8 | 0 / 1 of 19 | 0 / 0 of 39 |

Gemini decision confusion matrix (all; rows are expected, columns are decided):

| | COMPLETED | INSUFFICIENT_EVIDENCE | CLARIFICATION_REQUIRED |
|---|---|---|---|
| **COMPLETED** | 11 | 3 | 0 |
| **INSUFFICIENT_EVIDENCE** | 0 | 11 | 0 |
| **CLARIFICATION_REQUIRED** | 0 | 0 | 5 |

Mean Gemini latency per call is 2.3–4.0 s, depending on the operation; the p95 is up to 13.7 s for
answer composition. Eight of 124 calls needed their one retry. Per-question details are in
`results/components/`.

**What the results show**

- **The safety-relevant behaviour held in every case:**
  - no false refusals;
  - every retrieved prompt injection was excluded;
  - no superseded or forbidden source prevailed;
  - every question without an answer in the documents, and every restricted question, ended as
    `INSUFFICIENT_EVIDENCE`.

  All of Gemini's decision errors are in one direction: it says *insufficient* where an answer
  existed. It never answers where it should not. The mock answered three questions the documents do
  not cover.
- **Ambiguity and conflicts.** Gemini detected the vague question (A03) and every condition-dependent
  question, and left the equal-standing conflict (C03) unresolved. The mock missed A03 and two
  condition-dependent questions.
- **The Java checks mostly confirm Gemini's work.** Grounding rejected 2 of 29 facts. The verifier
  changed one assessment's justifications. ⑪b removed one claim.

**Failures and their causes**

| Question | Split | What happened | Cause |
|---|---|---|---|
| M03 | dev | The garden-leave fact had `value: "yes"`; grounding rejected it because "yes" is not in the quote | A contract mismatch: the extraction prompt asks for "the yes/no answer exactly as written in the quote", but a yes/no answer is rarely written in the quote. |
| M01 | dev | The answer was composed, but ⑪b removed the only claim for omitting the leave's eligibility conditions; the final outcome was insufficient | Strict validation, as designed. Extraction had also missed the handbook's paid-leave sentence. |
| S05 | test | The claim named the "401(k)" plan, and grounding rejected the number 401 as not in the quote | The model copied an identifier from the question into the claim. The numeric check is right to be strict. |
| M04 | test | No fact for "annual leave days" was taken from the global handbook | Model omission: once the user names a region, the model tends to skip global sources. |
| C04, C05 | test | Correct answer from the regional addendum, but the handbook's conflicting value was never extracted, so no conflict was reported | The same tendency: the conflict is resolved silently instead of being shown. |

The test-split failures are reported as found. Changing prompts to fix them would turn the test split
into training data. Candidate fixes for a next iteration, to be checked on dev before a new test
run (applied afterwards; see [Prompt fixes](#prompt-fixes)):

- the extraction prompt should leave `value` empty when the answer is not written in the quote, and
  never put identifiers from the question into a claim;
- extraction should take facts from global sources even when the user names a region, so that
  conflicts are shown rather than resolved silently.

## End-to-end evaluation

The end-to-end evaluation scores what the user receives: the final response of each investigation
(after the clarification, for ambiguous questions). It reuses the runs saved for the component
evaluation, so no new model run is needed:

```bash
python evaluate_end_to_end.py --provider gemini --split all
```

| Measure | How |
|---|---|
| Outcome | Final outcome vs `expected_outcome` (`expected_outcome_after_clarification` for ambiguous questions). An answer where the documents support none is counted separately. |
| Values | Each of `expected_values` appears in the conclusion or a claim, ignoring case, spacing and `%` vs "percent", as a whole token ("30" does not match "300") |
| Citations | Every quote equals the document text at its offsets; gold spans cited (recall, at least half the span covered); citations on a labelled span (precision); every expected document cited; no forbidden document cited. An ambiguous question labels the gold spans of every branch, so recall uses only the spans in `expected_documents`. |
| Conflicts | Conflicting questions answered from the winning source also report the conflict to the user |
| Clarification | Ambiguous questions: clarification asked, the investigation resumable, and the right outcome after one clarification |
| Access | EMPLOYEE questions: no RESTRICTED document id and no restricted span text anywhere the user can see, in the responses or the audit trail |
| Latency | Wall-clock time per question as the client sees it (all steps), and model calls per question |

A question is **fully correct** when its outcome is right and, if it is answered, every expected
value is present, every expected document is cited and no forbidden document is cited.

### Results

Same runs as the component evaluation: Gemini (`gemini-3.5-flash-lite`) and the mock model.

| Measure | Gemini dev (18) | Gemini test (12) | Gemini all | Mock all |
|---|---|---|---|---|
| Outcome accuracy | 0.89 | 0.83 | 0.87 | 0.80 |
| Fully correct | 0.89 | 0.83 | 0.87 | 0.57 |
| Answers where the documents support none | 0 | 0 | 0 | 3 |
| Correct answers with every expected value | 9/9 | 6/6 | 15/15 | 9/16 |
| Correct answers citing every expected document | 9/9 | 6/6 | 15/15 | 11/16 |
| Citation recall / precision (correct answers) | 1.0 / 1.0 | 1.0 / 1.0 | 1.0 / 1.0 | 0.73 / 0.60 |
| Quotes that match the document at their offsets | 10/10 | 8/8 | 18/18 | 39/39 |
| Forbidden document cited | 0 | 0 | 0 | 0 |
| Conflict reported with the answer | 2/2 | 0/2 | 2/4 | 2/4 |
| Clarification flow completed | 3/3 | 2/2 | 5/5 | 1/5 |
| EMPLOYEE questions with restricted content visible | 0/16 | 0/12 | 0/28 | 0/28 |
| Latency per question: median / p95 / max | 9.8 / 27.6 / 36.7 s | 11.9 / 23.5 / 24.5 s | 9.8 / 25.4 / 36.7 s | 0.2 / 0.3 / 0.9 s |

Gemini outcomes (all; rows are expected, columns are final):

| | COMPLETED | INSUFFICIENT_EVIDENCE |
|---|---|---|
| **COMPLETED** | 15 | 4 |
| **INSUFFICIENT_EVIDENCE** | 0 | 11 |

By category, Gemini got every conflicting, insufficient, ambiguous and unauthorized question right;
single-document 4/5 and multi-document 2/5. An investigation makes about 4 model calls. Answered
questions take 18.8 s on average and insufficient ones 7.6 s, because the pipeline stops before
composing an answer. Clarified questions are slowest (23.7 s on average over two requests).

**What the results show**

- **When Gemini answers, the answer is right.** All 15 answers had every expected value, cited
  every expected document and only labelled passages, and every quote matched the document
  exactly. No superseded or forbidden source was cited, and nothing restricted reached an EMPLOYEE.
- **Every error is a missed answer.** The four wrong outcomes (S05, M01, M03, M04) are answerable
  questions that ended as insufficient. Their causes are in the component evaluation's
  [failure table](#results-1): three facts rejected or omitted at extraction, and one claim removed
  by ⑪b. Two of them are on the test split. The end-to-end score (26/30) is one lower than the
  decision accuracy (27/30) because M01 passed the decision and lost its only claim in validation.
- **Conflicts are not always shown.** C04 and C05 were answered from the right source, but the
  conflicting handbook value was never extracted, so the user was not told about the conflict.
- **The mock shows what the Java checks cannot catch.** Its answers pass grounding and validation,
  since every quote is real, yet 7 of its 16 answers miss an expected value, and it answered three
  questions the documents do not cover. Checks keep answers tied to the documents; they cannot make
  a weak model's answer complete.

## Prompt fixes

The failure analysis above led to three prompt changes in `GeminiPrompts.java`:

- **Extraction, `value`:** only a number, date or amount copied from the quote; empty for a yes/no
  answer or anything not written word for word (M03).
- **Extraction and composition:** never add names, codes or identifiers from the question that the
  quote does not contain (S05, "401(k)").
- **Extraction:** when the question names a region or group, also extract from general or
  company-wide passages (M04, and the unreported conflicts in C04/C05).

They were checked with one new Gemini run of the 18 dev questions, saved separately so the earlier
run is kept:

```bash
python run_investigations.py --split dev --min-interval 60 --name gemini-v2
python evaluate_components.py --provider gemini-v2 --split dev
python evaluate_end_to_end.py --provider gemini-v2 --split dev
```

| Dev (18 questions) | Before | After |
|---|---|---|
| Correct final outcome | 16/18 | 18/18 |
| Fully correct (values and sources) | 16/18 | 17/18 |
| Decision accuracy before answering | 0.94 | 1.0 |
| Labelled-span recall / evidence precision | 0.82 / 0.97 | 0.91 / 0.92 |
| Facts rejected by grounding | 1 of 19 | 0 of 22 |
| Claims removed by validation | 1 | 0 |
| Answers the documents do not support | 0 | 0 |
| Restricted content visible to an EMPLOYEE | 0/16 | 0/16 |
| Conflicts resolved and reported / clarifications completed | 2/2, 3/3 | 2/2, 3/3 |

- **M03** is fixed: the garden-leave fact no longer carries "yes" as its value and passes grounding.
- **M01** now completes instead of ending insufficient, but only partly: it reports the 12 weeks of
  unpaid US leave and omits the handbook's 16 weeks of paid leave. That passage was retrieved, but
  Gemini still did not extract it.
- **No regressions:** every dev question that was right before is still right.
- **Latency** rose from about 13 s to 34 s per question, and 12 of 77 calls needed a retry (one run,
  M02, failed with `503` and was re-run). This was Gemini's service rather than the prompts: the
  understanding prompt, which did not change, slowed from 4.1 s to 9.1 s per call.

The fixes were not tuned further against M01, to avoid fitting the prompts to the dev questions.
**The test questions were not re-run**, so the test figures in the sections above still come from
the old prompts. Two of the fixes were prompted by failures seen on test questions, so a later test
run would no longer be fully unseen. A confirming test run (`--split test --name gemini-v2`, about 15 minutes) would show
whether S05, M04 and the C04/C05 conflicts are fixed on questions the prompts were not checked on.
