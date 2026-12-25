#!/usr/bin/env python3
"""41-specialist SHAFT skill routing, zero-hallucination & Resource2Skill wash evaluator (#8594)."""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[2]
ROUTING_MD = Path("shaft-skills/shaft-developer/references/routing.md")
INVENTORY_MD = Path("shaft-skills/INVENTORY.md")
SPECIALISTS_DIR = Path("shaft-skills/shaft-developer/references/specialists")
TOOL_INDEX_JSON = Path("shaft-mcp/src/main/resources/META-INF/shaft-mcp/tool-index.json")
ROUTING_HOLDOUT_JSON = Path("evals/shaft-skills/routing_holdout.json")
API_LOCATOR_HOLDOUT_JSON = Path("evals/shaft-skills/api_locator_holdout.json")
SUPPORT_SPECIALIST = "journey-coverage-map"
MAX_INVENTORY_BYTES = 11_500

ROUTED_ROW_RE = re.compile(
    r"^\| (?P<output>.+?) \| \[`?(?P<name>[a-z0-9-]+)`?\]\((?P<target>specialists/[^)#]+)(?:#[^)]+)?\)",
    re.M,
)
INVENTORY_ROW_RE = re.compile(r"^\| (?P<name>[a-z0-9-]+) \| `(?P<source>[^`]+)` \|", re.M)
CODE_FENCE_RE = re.compile(r"```[a-zA-Z0-9_-]*\n(.*?)```", re.S)
TOKEN_RE = re.compile(r"[a-z0-9_]+")

# Zero-tolerance hallucination & legacy-symbol adversarial detectors (#6909, #7185, #8278, #8283, #8284, #8572)
BANNED_CODE_PATTERNS: tuple[tuple[str, str, re.Pattern[str]], ...] = (
    ("mobile_tap_coordinates_banned", "Do not invent mobile_tap_coordinates (#6909)", re.compile(r"\bmobile_tap_coordinates\b")),
    ("thread_sleep_banned", "Do not emit Thread.sleep in SHAFT tests", re.compile(r"\bThread\.sleep\s*\(")),
    ("swallowed_catch_banned", "Do not emit empty swallowed catch blocks", re.compile(r"catch\s*\([^)]+\)\s*\{\s*\}")),
    ("webdrivermanager_legacy", "Legacy WebDriverManager.chromedriver().setup() banned (#8572)", re.compile(r"\bWebDriverManager\.[a-zA-Z0-9_]+\(\)\.setup\s*\(")),
    ("junit4_legacy", "Legacy JUnit 4 @Before/@Test(expected=...) banned (#8572)", re.compile(r"@Before\b|@Test\s*\(\s*expected\s*=")),
    ("desired_capabilities_legacy", "Legacy DesiredCapabilities banned (#8572)", re.compile(r"\bDesiredCapabilities\b")),
    ("selenium3_findsby_legacy", "Legacy Selenium 3 FindsBy* interface banned (#8572)", re.compile(r"\bFindsBy[A-Za-z]+\b")),
    ("swapped_report_attach", "Swapped SHAFT.Report.attach argument order (#7185)", re.compile(r"SHAFT\.Report\.attach\s*\(\s*\"[^\"]+\"\s*,\s*\"(?:text|image|application)/")),
    ("parenthesized_preceding_sibling", "Parenthesized preceding-sibling XPath union inversion (#8284)", re.compile(r"\([^)]*preceding-sibling::[^)]*\|[^)]*\)")),
    ("four_predicate_xpath_union", "4+ predicate cross-platform XPath union (#8283)", re.compile(r"(?://[^|\n\"']*\[[^\]]+\][^|\n\"']*\|[ \t]*){3,}//[^|\n\"']*\[[^\]]+\]")),
)


def parse_routing_specialists(root: Path = ROOT) -> dict[str, str]:
    """Return mapping of specialist name -> relative specialists/*.md path from routing.md."""
    text = (root / ROUTING_MD).read_text(encoding="utf-8")
    return {m.group("name"): m.group("target") for m in ROUTED_ROW_RE.finditer(text)}


def parse_inventory_skills(root: Path = ROOT) -> dict[str, str]:
    """Return mapping of skill name -> canonical source path from INVENTORY.md."""
    text = (root / INVENTORY_MD).read_text(encoding="utf-8")
    return {m.group("name"): m.group("source") for m in INVENTORY_ROW_RE.finditer(text)}


def load_mcp_tool_index(root: Path = ROOT) -> dict[str, dict[str, Any]]:
    """Load canonical MCP tool metadata keyed by tool name from META-INF/shaft-mcp/tool-index.json."""
    raw = json.loads((root / TOOL_INDEX_JSON).read_text(encoding="utf-8"))
    entries = raw if isinstance(raw, list) else raw.get("tools", [])
    return {entry["name"]: entry for entry in entries if isinstance(entry, dict) and "name" in entry}


def _tokenize(text: str) -> list[str]:
    return TOKEN_RE.findall(text.lower())


def bm25_duplicate_pairs(
    docs: dict[str, str], *, k1: float = 1.5, b: float = 0.75, cosine_threshold: float = 0.97
) -> list[tuple[str, str, float, float]]:
    """Detect near-duplicate specialist clauses via (source_hash, symbol_set) + BM25 + cosine."""
    names = sorted(docs)
    tokenized = {n: _tokenize(docs[n]) for n in names}
    tfs = {n: Counter(toks) for n, toks in tokenized.items()}
    avgdl = sum(len(t) for t in tokenized.values()) / max(1, len(names))
    df: Counter[str] = Counter()
    for tf in tfs.values():
        for tok in tf:
            df[tok] += 1
    n_docs = max(1, len(names))
    pairs: list[tuple[str, str, float, float]] = []
    for i, left in enumerate(names):
        for right in names[i + 1 :]:
            h_left = hashlib.sha256(docs[left].encode("utf-8")).hexdigest()
            h_right = hashlib.sha256(docs[right].encode("utf-8")).hexdigest()
            cos = _cosine_similarity(tfs[left], tfs[right])
            if h_left == h_right or cos >= cosine_threshold:
                bm25 = _bm25_score(tokenized[left], tfs[right], len(tokenized[right]), avgdl, df, n_docs, k1, b)
                pairs.append((left, right, round(cos, 4), round(bm25, 4)))
    return pairs


def _cosine_similarity(a: Counter[str], b: Counter[str]) -> float:
    dot = sum(v * b[k] for k, v in a.items() if k in b)
    if dot == 0:
        return 0.0
    norm_a = math.sqrt(sum(v * v for v in a.values()))
    norm_b = math.sqrt(sum(v * v for v in b.values()))
    return dot / (norm_a * norm_b) if norm_a > 0 and norm_b > 0 else 0.0


def _bm25_score(
    query_tokens: list[str],
    doc_tf: Counter[str],
    doc_len: int,
    avgdl: float,
    df: Counter[str],
    n_docs: int,
    k1: float,
    b: float,
) -> float:
    score = 0.0
    for tok in set(query_tokens):
        freq = doc_tf.get(tok, 0)
        if freq == 0:
            continue
        idf = math.log(1.0 + (n_docs - df[tok] + 0.5) / (df[tok] + 0.5))
        denom = freq + k1 * (1.0 - b + b * (doc_len / max(1.0, avgdl)))
        score += idf * ((freq * (k1 + 1.0)) / denom)
    return score


def verify_catalog_sync(root: Path = ROOT) -> dict[str, Any]:
    """Verify 1-to-1 sync across routing.md, INVENTORY.md, specialists/*.md, and tool-index.json."""
    errors: list[dict[str, str]] = []
    routed = parse_routing_specialists(root)
    inventory = parse_inventory_skills(root)
    tools = load_mcp_tool_index(root)

    inv_bytes = (root / INVENTORY_MD).stat().st_size
    if inv_bytes > MAX_INVENTORY_BYTES:
        errors.append({"code": "meta_schema_violation", "detail": f"INVENTORY.md {inv_bytes}B > {MAX_INVENTORY_BYTES}B"})

    for name, rel_target in sorted(routed.items()):
        target_path = root / "shaft-skills/shaft-developer/references" / rel_target
        if not target_path.is_file():
            errors.append({"code": "missing_signature_json", "detail": f"{name} missing target {rel_target}"})
        if name != SUPPORT_SPECIALIST and name not in inventory:
            errors.append({"code": "registry_error", "detail": f"{name} missing from INVENTORY.md"})

    for inv_name in sorted(inventory):
        if inv_name != "shaft-developer" and inv_name not in routed:
            errors.append({"code": "registry_error", "detail": f"INVENTORY.md skill {inv_name} absent from routing.md"})

    specialist_docs: dict[str, str] = {}
    for md in sorted((root / SPECIALISTS_DIR).glob("*.md")):
        content = md.read_text(encoding="utf-8")
        specialist_docs[md.name] = content
        if not content.lstrip().startswith("# "):
            errors.append({"code": "meta_schema_violation", "detail": f"{md.name} missing top-level heading"})

    dup_pairs = bm25_duplicate_pairs(specialist_docs)
    for left, right, cos, _bm25 in dup_pairs:
        errors.append({"code": "duplicate_specialist_clause", "detail": f"{left} ~ {right} (cosine={cos})"})

    return {
        "ok": not errors,
        "routed_count": len(routed),
        "inventory_count": len(inventory),
        "mcp_tool_count": len(tools),
        "inventory_bytes": inv_bytes,
        "wash_errors": errors,
    }


def grade_code_response(
    response_text: str,
    *,
    known_tools: set[str],
    required_symbols: list[str] | None = None,
    referenced_tools: list[str] | None = None,
) -> dict[str, Any]:
    """Grade an agent code/API response for hallucinations, banned legacy symbols, and wash codes."""
    quarantine_codes: list[str] = []
    details: list[str] = []

    for code, msg, pattern in BANNED_CODE_PATTERNS:
        if pattern.search(response_text):
            quarantine_codes.append(code)
            details.append(msg)

    for tool_name in referenced_tools or []:
        if tool_name not in known_tools:
            quarantine_codes.append("unknown_mcp_tool")
            details.append(f"Unknown MCP tool: {tool_name}")

    for sym in required_symbols or []:
        if sym not in response_text:
            quarantine_codes.append("entrypoint_not_callable")
            details.append(f"Missing required symbol: {sym}")

    score = 1.0 if not quarantine_codes else 0.0
    return {
        "ok": score == 1.0,
        "score": score,
        "quarantine_codes": sorted(set(quarantine_codes)),
        "details": details,
    }


def evaluate_routing_predictions(
    holdout: list[dict[str, Any]], predictions: dict[str, str | None]
) -> dict[str, Any]:
    """Compute 41-route accuracy, per-split breakdown, and boundary confusion matrix."""
    total = len(holdout)
    correct = 0
    by_split: dict[str, dict[str, int]] = defaultdict(lambda: {"total": 0, "correct": 0})
    confusions: Counter[tuple[str, str]] = Counter()
    for case in holdout:
        cid = case["id"]
        expected = case["expected_skill"]
        predicted = predictions.get(cid)
        split = case.get("split", "untouched_holdout")
        by_split[split]["total"] += 1
        if predicted == expected:
            correct += 1
            by_split[split]["correct"] += 1
        else:
            confusions[(str(expected), str(predicted))] += 1
    accuracy = correct / total if total else 0.0
    return {
        "total": total,
        "correct": correct,
        "accuracy": round(accuracy, 4),
        "by_split": {k: dict(v) for k, v in sorted(by_split.items())},
        "top_confusions": [
            {"expected": e, "predicted": p, "count": c} for (e, p), c in confusions.most_common(10)
        ],
    }


def write_meter_report_csv(rows: list[dict[str, Any]], output_path: Path, *, repo_root: Path = ROOT) -> Path:
    """Write FreeHand-style headless per-task token/cache/cost meter CSV outside shaft-skills/."""
    skills_dir = (repo_root / "shaft-skills").resolve()
    resolved_out = output_path.resolve()
    if resolved_out == skills_dir or skills_dir in resolved_out.parents:
        raise ValueError(f"meter_report.csv must live outside shaft-skills/: {resolved_out}")
    resolved_out.parent.mkdir(parents=True, exist_ok=True)
    fields = ["task_id", "model_tier", "input_tokens", "cached_tokens", "output_tokens", "cost_usd", "passed"]
    with resolved_out.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=fields)
        writer.writeheader()
        for row in rows:
            writer.writerow({k: row.get(k, "") for k in fields})
    return resolved_out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--verify-catalog-sync", action="store_true")
    parser.add_argument("--validate-holdouts", action="store_true")
    args = parser.parse_args(argv)

    if args.verify_catalog_sync:
        result = verify_catalog_sync(args.root)
        print(json.dumps(result, indent=2, sort_keys=True))
        return 0 if result["ok"] else 2

    if args.validate_holdouts:
        routing_data = json.loads((args.root / ROUTING_HOLDOUT_JSON).read_text(encoding="utf-8"))
        api_data = json.loads((args.root / API_LOCATOR_HOLDOUT_JSON).read_text(encoding="utf-8"))
        routed = set(parse_routing_specialists(args.root))
        tools = set(load_mcp_tool_index(args.root))
        missing_routes = sorted(routed - {c["expected_skill"] for c in routing_data["cases"] if c["expected_skill"]})
        bad_tools = sorted(
            {t for c in api_data["cases"] for t in c.get("expected_tools", []) if t not in tools}
        )
        ok = not missing_routes and not bad_tools and len(routing_data["cases"]) >= 135
        print(
            json.dumps(
                {
                    "ok": ok,
                    "routing_cases": len(routing_data["cases"]),
                    "api_cases": len(api_data["cases"]),
                    "missing_routes": missing_routes,
                    "bad_tools": bad_tools,
                },
                indent=2,
                sort_keys=True,
            )
        )
        return 0 if ok else 2

    parser.print_help()
    return 0


if __name__ == "__main__":
    sys.exit(main())
