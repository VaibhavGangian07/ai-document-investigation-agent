# AI Document Investigation Agent

A Java / Spring Boot agent that investigates a question across multiple documents and returns an
evidence-based conclusion: the answer as individual claims with exact citations, the conflicts and
missing information it found, and a recommended next action. When the question is ambiguous it asks
for clarification and continues the same investigation; when the documents are not enough it says
so. Every step is recorded in an audit trail.

The engine is **domain-independent**. The demo uses a set of HR policy documents (handbooks,
regional addenda, memos, a restricted compensation framework, and a document containing a prompt
injection), but nothing in the code knows about HR: everything domain-specific lives in the
documents and their generic metadata.

- [Running the application](#running-the-application)
- [Using the API](#using-the-api)
- [How an investigation works](#how-an-investigation-works)
- [Design decisions](#design-decisions)
- [Assumptions](#assumptions)
- [Known limitations](#known-limitations)
- [Testing](#testing)
- [AI tools used during development](#ai-tools-used-during-development)

## Running the application

**Requirements:** Java 21 and Maven 3.9+. No database server or Docker is needed, and no API key
for the default mock model.

```bash
mvn spring-boot:run          # starts on http://localhost:8080
mvn verify                   # runs the test suite
```

On first start the embedding model (all-MiniLM-L6-v2, ~90 MB) is downloaded once and cached in
`./data/model-cache`. The ten demo documents in `src/main/resources/seed-docs` are ingested at
startup. Investigations and audit trails are stored in an H2 file database in `./data`, so they
survive restarts.

**Demo users** (HTTP Basic). Passwords can be overridden with `INVESTIGATOR_EMPLOYEE_PASSWORD` and
`INVESTIGATOR_HR_PASSWORD`.

| User | Password | Role | Can read |
|---|---|---|---|
| `employee` | `employee-demo` | EMPLOYEE | PUBLIC documents |
| `hr` | `hr-demo` | HR | PUBLIC and RESTRICTED documents, security events, metrics, H2 console |

**Configuration** is in `src/main/resources/application.yml` (`investigator.*`): chunk size and
overlap, retrieval candidates and Top-K, LLM timeout / retries / requests per minute, maximum
question length and maximum clarification rounds (default 3).

### Language model: mock or Gemini

By default the app uses a deterministic **mock** model, so it runs offline and the tests are
repeatable. To use **Google Gemini**, create a `.env` file in the project root (it is git-ignored and
loaded automatically) and start the app with the Gemini provider:

```properties
# .env  (never commit this file)
GEMINI_API_KEY=your-key
GEMINI_MODEL=gemini-3.5-flash-lite
INVESTIGATOR_LLM_PROVIDER=gemini
# Optional: model requests per minute allowed by the gateway (default 10).
# One investigation makes about 5-6 requests, so raise this if your quota allows.
INVESTIGATOR_LLM_RPM=10
```

The same variables can be set in the environment instead. The key is sent only in the
`x-goog-api-key` header; it never appears in URLs, logs, error messages or the audit trail. If the
provider is `gemini` and no key is set, the app refuses to start. With Gemini an investigation
typically takes 15–25 seconds. The tests always use the mock and never call Gemini.

### Demo documents

| ID | Title | Class. | Notes |
|---|---|---|---|
| HB-V3 | Global Employee Handbook v3 | PUBLIC | in effect until 2025-03-31 |
| HB-V4 | Global Employee Handbook v4 | PUBLIC | supersedes HB-V3 |
| ADD-IN / ADD-US | India / US regional addenda | PUBLIC | regional scope |
| MEMO-2025-03 | HR memo on upcoming leave changes | PUBLIC | low authority |
| POL-REMOTE | Remote and hybrid work policy | PUBLIC | disagrees with HB-V4 on remote days |
| FAQ-BENEFITS | Benefits FAQ | PUBLIC | low authority |
| COMP-FRAMEWORK | Compensation and bonus framework | RESTRICTED | salary bands |
| PROC-SEPARATION | Disciplinary and separation procedure | RESTRICTED | |
| NOTES-OFFSITE | Platform team offsite notes | PUBLIC | contains a prompt-injection paragraph |

Each document has YAML front matter with generic metadata: `classification`, `authority`, `scope`
tags, `effective-from` / `effective-to` and `supersedes`.

## Using the API

| Method and path | Purpose |
|---|---|
| `POST /api/investigations` | Start an investigation. `201 Created` with a `Location` header and the report. |
| `POST /api/investigations/{id}/clarifications` | Answer the clarification question; continues the same investigation. |
| `GET /api/investigations` | The caller's investigations, newest first (`?limit=1..100`). |
| `GET /api/investigations/{id}` | Status, outcome, failure details and the latest report. |
| `GET /api/investigations/{id}/trace` | The audit trail of the investigation. |
| `GET /api/documents`, `GET /api/documents/{id}` | Documents the caller may read. |
| `GET /api/security-events` | Security audit log (HR). |
| `GET /actuator/health`, `GET /actuator/metrics/...` | Health (public) and metrics (HR). |

Investigations can only be read or resumed by the user who started them.

### Example: a question that needs clarification

```bash
curl -u employee:employee-demo -H 'Content-Type: application/json' \
     -d '{"question": "How many days of unused leave can I carry forward?", "asOf": "2026-01-15"}' \
     http://localhost:8080/api/investigations
```

The documents give different limits by region, so the agent pauses (`201`, abbreviated):

```json
{
  "investigationId": "49f92b38-...",
  "status": "FINISHED",
  "outcome": "CLARIFICATION_REQUIRED",
  "resumable": true,
  "clarificationQuestions": [
    "The answer to \"How many days of unused leave can I carry forward?\" depends on region. Please specify it (the sources cover: global, region:india)."
  ],
  "nextAction": "Reply to the clarification question to continue this investigation (clarification 1 of 3)."
}
```

```bash
curl -u employee:employee-demo -H 'Content-Type: application/json' \
     -d '{"clarification": "I work in India"}' \
     http://localhost:8080/api/investigations/49f92b38-.../clarifications
```

```json
{
  "investigationId": "49f92b38-...",
  "outcome": "COMPLETED",
  "resumable": false,
  "question": "How many days of unused leave can I carry forward?",
  "clarifications": ["I work in India"],
  "conclusion": "Employees in India may carry forward up to 15 days of unused annual leave into the next calendar year. Employees serving their notice period are not eligible to carry forward unused leave; ...",
  "answer": [
    {
      "claimId": "C1",
      "requiredItemId": "R1",
      "text": "Employees in India may carry forward up to 15 days of unused annual leave into the next calendar year.",
      "citations": [{
        "chunkId": "ADD-IN#001", "documentId": "ADD-IN", "documentTitle": "India Regional Addendum",
        "documentVersion": "1.2", "section": "4. Leave carry-forward",
        "quote": "Employees in India may carry forward up to 15 days ...",
        "startOffset": 1026, "endOffset": 1128
      }]
    }
  ],
  "requiredInformation": [ { "id": "R1", "status": "RESOLVED_CONFLICT", "evidence": [ ... ] } ],
  "conflicts": [ { "resolved": true, "prevailing": { "documentId": "ADD-IN", ... }, "basis": [ ... ] } ],
  "gaps": [],
  "nextAction": "No further action is needed. The cited sections give the details.",
  "excludedSources": [],
  "rejectedClaims": []
}
```

The report always contains the four parts the assignment asks for: the **conclusion** (`conclusion`,
`answer`), **evidence and references** (`citations` with document, version, section, exact quote and
character offsets), **conflicts and missing information** (`conflicts`, `gaps`,
`requiredInformation`, `excludedSources`, `rejectedClaims`) and the **next action** (`nextAction`,
`clarificationQuestions`).

### Outcomes and statuses

An investigation has a **processing state** (`IN_PROGRESS`, `FINISHED`, `REFUSED`, `ERROR`) and, when
finished, exactly one **outcome**:

| Outcome | Meaning |
|---|---|
| `COMPLETED` | Every required piece of information is supported by validated, cited claims. |
| `INSUFFICIENT_EVIDENCE` | Something required is missing, or sources disagree and nothing decides between them. |
| `CLARIFICATION_REQUIRED` | The question is ambiguous or the answer depends on something the user did not state. With `resumable: true` the investigation is waiting for a reply; after the third clarification it ends with `resumable: false` and recommends a new, more specific question. |

Failures are never turned into outcomes: a failed investigation has state `ERROR` and no outcome.

### Errors

All errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem responses with a stable `code`:

| Status | `code` | When |
|---|---|---|
| 400 | `INVALID_INPUT` | Empty, oversized or malformed input; invalid date. |
| 401 | `AUTHENTICATION_REQUIRED` | Missing or wrong credentials. Audited. |
| 403 | `ACCESS_DENIED` | Restricted document, another user's investigation, HR-only endpoint. Audited. |
| 404 | `NOT_FOUND` | Unknown document or investigation. |
| 409 | `INVESTIGATION_NOT_RESUMABLE` | Clarification sent to an investigation that is not waiting for one (finished, already resumed, or out of clarification rounds). |
| 422 | `REFUSED_UNSAFE` | Refused by safety screening (question or clarification). Includes `reasonCode` and `investigationId`. Audited. |
| 503 | `AI_UNAVAILABLE`, `AI_INVALID_RESPONSE`, `RETRIEVAL_UNAVAILABLE`, `PERSISTENCE_UNAVAILABLE` | A dependency failed; the investigation stopped. Includes `investigationId` and `failedStage`. |
| 500 | `INTERNAL_ERROR` | Unexpected failure. Includes a `referenceId` that matches the server log. |

```json
{ "type": "about:blank", "title": "Service Unavailable", "status": 503, "code": "AI_UNAVAILABLE",
  "detail": "The AI service is unavailable or did not respond in time. The investigation was stopped and saved with its partial audit trail.",
  "instance": "/api/investigations", "investigationId": "...", "failedStage": "EVIDENCE_COMPARISON" }
```

### Audit trail

`GET /api/investigations/{id}/trace` returns one entry per step: sequence, architecture step
(②…⑫, HITL), graph node, status (`PASSED`, `STOPPED`, `REFUSED`, `FAILED`), summary, structured
`detail` and duration. The detail records summarized inputs and outputs, each decision with its
justification and the next node, retrieval scores, rejected evidence and claims with reasons, model
provider / attempts / latency, and clarification pauses and resumptions. For the example above:

```
 1 ②    service                PASSED   Question accepted
 2 ③    safety_screen          PASSED   No unsafe request pattern found
 3 ④    understand_query       PASSED   1 required information item(s) identified
 4 ⑤    retrieve               PASSED   5 passage(s) retrieved
 ...
10 ⑨    assess_sufficiency     PASSED   R1 depends on region
11 HITL request_clarification  STOPPED  Paused for clarification 1 of 3
12 HITL service                PASSED   Clarification 1 of 3 received; resuming
13 HITL apply_clarification    PASSED   Starting round 2 with the question and 1 clarification(s)
14 ③    safety_screen          PASSED   No unsafe request pattern found
 ...
24 ⑪a   validate_claims        PASSED   2 of 2 claim(s) passed, 0 removed, 0 citation(s) dropped
25 ⑪b   validate_semantics     PASSED   2 of 2 claim(s) supported
26 ⑫    decide                 STOPPED  COMPLETED: Every required item is supported by validated claims; 2 claim(s)
```

## How an investigation works

The workflow is a [LangGraph4j](https://github.com/langgraph4j/langgraph4j) state graph. Each node
reuses a plain Java stage service; the model is only called for language tasks, and **every
routing decision is made in Java** (conditional edges only read the route a node chose and
justified in the trace).

```mermaid
flowchart TD
    A([POST /api/investigations]) --> V[② input validation<br/>service]
    V --> S[③ safety_screen]
    S -->|unsafe| R([REFUSED · 422])
    S --> U[④ understand_query · LLM]
    U -->|unsafe| R
    U -->|ambiguous| Q
    U --> RT[⑤ retrieve<br/>hybrid vector + keyword]
    RT -->|nothing found| D
    RT --> C[⑥ screen_content<br/>remove injected text]
    C -->|nothing usable| D
    C --> X[⑦ extract_evidence · LLM]
    X --> G[⑦ ground_evidence<br/>verbatim quotes]
    G --> CMP[⑧ compare_evidence · LLM<br/>+ Java verification]
    CMP --> SUF[⑨ assess_sufficiency]
    SUF -->|depends on a condition| Q
    SUF -->|insufficient| D
    SUF --> COM[⑩ compose_answer · LLM]
    COM --> VC[⑪a validate_claims<br/>deterministic]
    VC --> VS[⑪b validate_semantics · LLM<br/>downgrade only]
    VS --> D[⑫ decide]
    D --> E([report])
    Q[request_clarification] -->|limit reached| D
    Q -. pause: checkpoint in H2 .-> P([CLARIFICATION_REQUIRED<br/>resumable])
    P -. POST /clarifications .-> AC[apply_clarification]
    AC --> S
```

| Step | What happens |
|---|---|
| ① Authentication | HTTP Basic, two roles; the caller's access scope is derived from the role. |
| ② Input validation | Length, control characters, date range. Text is trimmed, never rewritten. Outside the graph. |
| ③ Safety screening | Deterministic, domain-independent patterns: instruction override, prompt disclosure, role manipulation, access escalation, judging individuals, action requests. Runs again on every clarification. |
| ④ Query understanding | The model lists the *required information items* the question needs, constraints, ambiguity and a safety flag. It does not rewrite the question. |
| ⑤ Retrieval | The question plus clarifications, verbatim. Access filter first (the only pre-retrieval filter), then MiniLM vector search and BM25 keyword search fused with Reciprocal Rank Fusion. Single pass. |
| ⑥ Content screening | Removes instruction-like paragraphs from retrieved text (prompt injection in documents); the rest of the document stays usable. |
| ⑦ Evidence | The model proposes facts with quotes; Java keeps only facts whose quote is verbatim in an authorized, retrieved, unremoved passage and whose numbers appear in the quote. |
| ⑧ Comparison | The model groups evidence per item, finds conflicts and proposes resolutions. Java verifies each resolution: it must rest on metadata (supersedes, effective dates, scope, authority) or on cited evidence, and the winning source must be in effect on the `asOf` date. Unjustified resolutions are turned back into unresolved conflicts. |
| ⑨ Sufficiency | Java: any item missing or with a material unresolved conflict → insufficient; any item that depends on an unstated condition → clarification; otherwise compose. |
| ⑩ Composition | The model writes the answer as separate claims, each with citations. |
| ⑪a Claim validation | Java drops citations that are not retrieved, excluded, unauthorized, not verbatim, from removed text, or not part of the item's verified supporting evidence; removes claims left without citations or with numbers their quotes do not contain. |
| ⑪b Semantic validation | A separate model call sees only each claim and its cited passages and returns SUPPORTED, NOT_SUPPORTED or CONTRADICTED with the evidence span it relied on. Java trusts a verdict only if that span is verbatim in the claim's citations, and can only downgrade. |
| ⑫ Decision | Java keeps SUPPORTED claims only. An item left without a claim becomes missing and the sufficiency rules run again. The report is built from the surviving claims; contradictions are disclosed. No regeneration loop. |

### Human in the loop

A clarification request **interrupts** the graph; its state is checkpointed to H2 and the
investigation is returned as `CLARIFICATION_REQUIRED` with `resumable: true`. The user replies via
`POST /api/investigations/{id}/clarifications`:

- Only the owner may resume (403 otherwise). The reply is validated (400) and the investigation is
  claimed with an atomic conditional update, so exactly one concurrent reply wins (409 for the rest).
- The clarification is appended **verbatim**; the next round re-runs safety screening, understanding
  and a fresh retrieval on the question plus all clarifications. Nothing is rewritten by the model.
- The caller's access scope is supplied by each request and never stored in the checkpoint, so a
  resumed run is authorized for the user who resumed it.
- After 3 clarifications (configurable) a still-ambiguous investigation ends as
  `CLARIFICATION_REQUIRED` with `resumable: false`. An unsafe clarification refuses the whole
  investigation (422).
- Checkpoints are deleted once a final result and its complete audit trail are saved.

### Code layout

```
src/main/java/com/northwind/investigator/
  investigation/            service, controller, report, persistence
    graph/                  LangGraph4j graph, nodes, state, per-run context
    stage/                  stage services (safety, grounding, comparison, sufficiency, validation, decision)
    trace/                  audit trail
  graph/                    H2 checkpoint saver and JSON state serializer for LangGraph4j
  llm/                      LanguageModel interface, typed contracts, gateway (timeout, retry, rate limit), mock model
    gemini/                 Gemini adapter (structured JSON output) and its prompts
  retrieval/  embedding/    hybrid retrieval, MiniLM embeddings
  ingestion/  document/     Markdown parsing, token-based chunking, document API
  security/                 HTTP Basic, roles, access scope, security audit log
  common/                   error handling
```

## Design decisions

- **Deterministic control, model for language.** The model interprets the question, proposes
  evidence, compares and writes. Java decides: what counts as evidence, whether conflicts are
  resolved, whether the evidence is sufficient, which claims survive and what the outcome is. Every
  model output is treated as a proposal and checked against the source text.
- **Claims, not prose.** The answer is a list of claims, each with citations, so each statement can be
  validated on its own and the conclusion is assembled by Java from the claims that survived.
- **Verbatim quotes with offsets.** Every piece of evidence is an exact span of a document, with
  character offsets and section. Numbers in claims must appear in their quotes.
- **Metadata-assisted conflict resolution, not a precedence engine.** Conflicts are resolved from
  generic metadata (supersedes, effective dates, scope, authority) or explicit evidence, with a
  justification that Java verifies. There are no domain rules in the code.
- **Two-layer final validation.** ⑪a catches what can be checked mechanically; ⑪b catches what
  cannot (a claim that contradicts or overstates its own source). ⑪b verdicts must quote their
  evidence and can only remove claims.
- **Fail closed.** Any failure (model timeout or invalid output after one retry, retrieval, database,
  unexpected) stops the investigation, saves it as `ERROR` with its partial trace, and returns 503/500.
  No partially validated answer is ever returned, and nothing is returned that could not be saved.
- **Graph orchestration with durable human-in-the-loop.** LangGraph4j gives explicit nodes and edges,
  checkpointing and interrupts; a custom H2 checkpoint saver keeps paused investigations across
  restarts without another database. There are no autonomous tool choices, agent loops or automatic
  re-retrieval.
- **Hybrid retrieval.** Semantic vectors (all-MiniLM-L6-v2 via ONNX, in-process) plus BM25 keyword
  search, combined with Reciprocal Rank Fusion: robust to both paraphrases and exact terms (IDs,
  numbers). Chunks of 200 tokens with 10% overlap and Top-K 5, chosen by the retrieval experiments
  in [`evaluation/`](evaluation/README.md#retrieval-experiments): full recall on the golden dataset
  with no restricted chunks leaked. K=3 missed one side of a conflict, and K=10 halved precision
  without improving recall.
- **Access control before retrieval.** Restricted chunks are filtered out before ranking, so they can
  never reach the model, the response or the trace for a caller who may not read them. Grounding and
  claim validation check access again.
- **Traceability.** The audit trail is stored in H2 next to the investigation and exposed by the API.
  Micrometer metrics cover investigation outcomes, graph node durations, LLM call latency and failed
  attempts.
- **Rate limiting in the LLM gateway.** Every model attempt takes a permit (configurable requests per
  minute), so a real provider's limits are never exceeded, including on retries. If no permit is free
  within the timeout, the call fails closed.
- **Structured output from the real model.** The Gemini adapter sends one request per operation with
  temperature 0, a task instruction, the input as JSON inside a `<data>` block (marked as material,
  never instructions), and a JSON schema generated from the operation's Java result record. The
  prompts describe the same contract the Java checks enforce, so a well-behaved model is not
  overruled, and they contain nothing domain-specific.
- **Partial acceptance of conflict justifications.** A resolved conflict is kept if at least one of its
  justifications holds. Each justification must come from evidence in the conflict and describe the
  correct side (for example, `supersedes` must belong to the winner and `effectiveTo` to the loser),
  and the winner must be in effect on `asOf`. Justifications that do not hold are dropped and noted
  in the trace. This was tightened after testing with Gemini, which sometimes cites true metadata
  on the wrong side of a conflict.

## Assumptions

- Documents are Markdown files with YAML front matter for metadata; they are maintained by document
  owners and loaded at startup.
- Two roles are enough to demonstrate authorization: EMPLOYEE (public documents) and HR (public and
  restricted). There are no per-document grants and no user management.
- Questions and documents are in English.
- `asOf` (default: today) is the date the answer should apply to; document effective dates are judged
  against it.
- A clarification answers the open question; it is appended to the question, not interpreted.
- The agent's guarantees come from the Java checks around the model, not from the model itself, so
  the mock and Gemini are interchangeable behind the `LanguageModel` interface.

## Known limitations

- **The mock model is tuned to the demo.** It uses deterministic text heuristics (term coverage,
  numbers, negation and condition markers) and works well on the demo documents, not in general.
- **Gemini results vary.** Even at temperature 0, the real model's judgement varies between runs and
  model versions. For example, it may ask a clarifying question where the mock answers, or report a
  conflict as unresolved. The Java checks keep wrong answers out, but they cannot make the model find
  an answer it missed. In the [component evaluation](evaluation/README.md#component-evaluation),
  Gemini's decision before answering was right for 27 of 30 questions. In the
  [end-to-end evaluation](evaluation/README.md#end-to-end-evaluation), 26 of 30 final responses were
  right, and every answer given had the expected values and citations. All errors were answerable
  questions marked insufficient; it never answered where it should not. After
  [prompt fixes](evaluation/README.md#prompt-fixes), all 18 dev questions had the right outcome
  (16 before), though one answer still omits a passage; the test questions were not re-run with the
  new prompts. Only one real provider (Gemini) is implemented.
- **Rate limits.** Free-tier Gemini quotas are low. Under load the gateway's limit or Gemini's own
  `429`/`503` responses surface as `503 AI_UNAVAILABLE` after one retry.
- **Paused investigations never expire.** An investigation waiting for clarification keeps its
  checkpoint until it is answered. There is no expiry or cleanup job.
- **Synchronous processing.** An investigation runs within the HTTP request. With a real model this
  can take tens of seconds; an asynchronous API would be needed in production.
- **Single instance, H2.** The file database and in-memory users suit a demo, not a cluster. The
  resume claim is atomic, but there is no distributed coordination beyond the database.
- **Demo security.** HTTP Basic with configured demo users. The H2 console is enabled for HR.
- **Rule-based request screening.** Safety patterns are deliberately generic and can be phrased
  around; the model's safety flag, content screening and output validation are further layers.
- **Single-pass retrieval.** No query expansion or re-retrieval; if relevant text is outside the
  Top-K, the outcome is `INSUFFICIENT_EVIDENCE`.
- **Static corpus.** Documents are ingested at startup; there is no upload or incremental re-indexing
  API.
- **LangSmith tracing is not integrated;** the H2 audit trail and metrics are the traceability
  mechanism.

## Testing

```bash
mvn verify
```

The suite runs against the demo documents, real retrieval and the mock model, with model
misbehaviour and failures injected through Mockito spies. Highlights:

| Test | Covers |
|---|---|
| `InvestigationServiceTest` | Outcomes, conflict handling, human-in-the-loop (pause, resume, repeated clarifications, limit, ownership, concurrent resume, unsafe clarification, checkpoint lifecycle), final validation with tampered model output, fail-closed failures |
| `InvestigationApiTest` | The REST API and every error status, over HTTP Basic |
| `SafetyControlsTest` | Unsafe requests and clarifications refused and audited; restricted content never reaching an employee through any response or trace; model citations of restricted text overruled |
| `FinalValidationTest`, `EvidenceGroundingTest`, `ComparisonVerifierTest`, `SufficiencyAssessorTest` | Deterministic rules of stages ⑦–⑫ |
| `RequestSafetyScreenTest`, `ContentSafetyScreenTest` | Request screening and prompt-injection removal |
| `SecurityIntegrationTest`, `AccessModelTest` | Authentication, authorization and the security audit log |
| `HybridRetrieverIntegrationTest`, `LlmGatewayTest`, `GraphCheckpointSpikeTest` | Retrieval, the LLM gateway (timeouts, retries, rate limit, metrics), checkpoint persistence across a restart |
| `GeminiLanguageModelTest` | The Gemini adapter against a local stand-in server: request shape, key only in the header, HTTP errors without response bodies, truncated/blocked/invalid answers |

An `evaluation` Spring profile (`--spring.profiles.active=evaluation`) adds HR-only retrieval and
re-index endpoints (`POST /api/eval/retrieve`, `POST /api/eval/reindex`) and a separate database.
The Python scripts and the 30-question golden dataset that use them are in
[`evaluation/`](evaluation/README.md).

## AI tools used during development

- **Claude Code (Anthropic)** was used as a pair-programming assistant throughout: discussing and
  refining the architecture, writing code, tests and this README, and reviewing changes. The work
  was done milestone by milestone; design decisions (domain, roles, retrieval approach, outcomes,
  validation strategy, human-in-the-loop behaviour, failure handling) were proposed, discussed and
  decided by the author, and every milestone was reviewed before it was committed.
- At runtime the application uses either the local mock model (default) or **Google Gemini**
  (`gemini-3.5-flash-lite`) when configured. Embeddings are always computed in-process with the open
  all-MiniLM-L6-v2 model.
