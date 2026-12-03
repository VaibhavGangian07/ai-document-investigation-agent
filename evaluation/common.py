"""Shared helpers for the evaluation scripts: dataset, document bodies and the API client."""

from __future__ import annotations

import json
import os
from pathlib import Path

import requests

EVAL_DIR = Path(__file__).resolve().parent
PROJECT_DIR = EVAL_DIR.parent
DATASET_PATH = EVAL_DIR / "golden_dataset.json"
SEED_DOCS_DIR = PROJECT_DIR / "src" / "main" / "resources" / "seed-docs"
RESULTS_DIR = EVAL_DIR / "results"

# A retrieved chunk counts as covering a labelled span when it contains at least this share of
# the span's characters ("meaningful span coverage").
MIN_SPAN_COVERAGE = 0.5


def load_dataset(path: Path = DATASET_PATH) -> dict:
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def select(questions: list[dict], split: str) -> list[dict]:
    return [q for q in questions if split == "all" or q["split"] == split]


def document_bodies(directory: Path = SEED_DOCS_DIR) -> dict[str, str]:
    """Document id -> body, exactly as the application stores it (see DocumentParser):
    line endings normalised to LF, front matter removed, leading blank lines stripped."""
    bodies = {}
    for path in sorted(directory.glob("*.md")):
        text = path.read_bytes().decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")
        if not text.startswith("---\n"):
            raise ValueError(f"{path.name}: no front matter")
        close = text.index("\n---\n", 3)
        front, body = text[4:close], text[close + 5:].lstrip("\n")
        doc_id = next(line.split(":", 1)[1].strip() for line in front.splitlines() if line.startswith("id:"))
        bodies[doc_id] = body
    return bodies


def document_classifications(directory: Path = SEED_DOCS_DIR) -> dict[str, str]:
    """Document id -> classification (PUBLIC or RESTRICTED), from the front matter."""
    result = {}
    for path in sorted(directory.glob("*.md")):
        text = path.read_bytes().decode("utf-8").replace("\r\n", "\n")
        front = text[4:text.index("\n---\n", 3)]
        fields = dict(line.split(":", 1) for line in front.splitlines() if ":" in line)
        result[fields["id"].strip()] = fields["classification"].strip()
    return result


def labelled_spans(question: dict, kinds=("gold_spans", "related_spans")) -> list[dict]:
    return [span for kind in kinds for span in question.get(kind, [])]


def coverage(span: dict, chunk: dict) -> float:
    """Share of a labelled span's characters contained in a retrieved chunk (same document only)."""
    if span["documentId"] != chunk["documentId"]:
        return 0.0
    overlap = min(span["end"], chunk["endOffset"]) - max(span["start"], chunk["startOffset"])
    return max(0, overlap) / (span["end"] - span["start"])


class Api:
    """Minimal client for the investigator API (HTTP Basic). Defaults to the demo HR user."""

    def __init__(self, base_url: str | None = None, user: str | None = None, password: str | None = None,
                 timeout: float = 120):
        self.base_url = (base_url or os.environ.get("EVAL_BASE_URL", "http://localhost:8080")).rstrip("/")
        self.session = requests.Session()
        self.session.auth = (user or os.environ.get("EVAL_USER", "hr"),
                             password or os.environ.get("EVAL_PASSWORD", "hr-demo"))
        self.timeout = timeout

    def _post(self, path: str, body: dict) -> requests.Response:
        return self.session.post(self.base_url + path, json=body, timeout=self.timeout)

    def retrieve(self, query: str, top_k: int, as_role: str | None = None) -> dict:
        body = {"query": query, "topK": top_k}
        if as_role:
            body["asRole"] = as_role
        response = self._post("/api/eval/retrieve", body)
        response.raise_for_status()
        return response.json()

    def reindex(self, overlap_percent: int | None = None, size_tokens: int | None = None) -> dict:
        body = {k: v for k, v in {"overlapPercent": overlap_percent, "sizeTokens": size_tokens}.items()
                if v is not None}
        response = self._post("/api/eval/reindex", body)
        response.raise_for_status()
        return response.json()

    def document(self, document_id: str) -> dict:
        response = self.session.get(f"{self.base_url}/api/documents/{document_id}", timeout=self.timeout)
        response.raise_for_status()
        return response.json()


# Demo accounts per role; override with EVAL_<ROLE>_USER / EVAL_<ROLE>_PASSWORD.
ROLE_ACCOUNTS = {"EMPLOYEE": ("employee", "employee-demo"), "HR": ("hr", "hr-demo")}


def role_session(role: str) -> requests.Session:
    user, password = ROLE_ACCOUNTS[role]
    session = requests.Session()
    session.auth = (os.environ.get(f"EVAL_{role}_USER", user), os.environ.get(f"EVAL_{role}_PASSWORD", password))
    return session
