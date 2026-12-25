#!/usr/bin/env python3
"""Pure-stdlib interop adapter bridging shaft-skills with chaos-engine tool skill."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import stat
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

L1_MAX_CHARS = 160
L2_MAX_BYTES = 3584
L3_MAX_BYTES = 4608
CAPTURE_SCHEMA_REL = Path(
    "shaft-capture/src/main/resources/schema/shaft-capture-session-1.2.schema.json"
)
SKILL_INDEX_REL = Path("shaft-skills/skill-index.json")
ROUTER_SKILL_REL = Path("shaft-skills/shaft-developer/SKILL.md")
SPECIALISTS_PREFIX = "shaft-developer/references/specialists/"
DEFAULT_MAX_RISK_SCORE = 50
BLOCK_SEVERITIES = frozenset({"HIGH", "CRITICAL"})

_FRONTMATTER_RE = re.compile(r"\A---\r?\n(.*?)\r?\n---\r?\n", re.DOTALL)


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _parse_frontmatter(text: str) -> dict[str, str]:
    match = _FRONTMATTER_RE.match(text)
    if not match:
        return {}
    fields: dict[str, str] = {}
    for line in match.group(1).splitlines():
        if ":" not in line or line.lstrip().startswith("#"):
            continue
        key, raw_value = line.split(":", 1)
        val = raw_value.strip()
        if len(val) >= 2 and val[0] == val[-1] and val[0] in ('"', "'"):
            val = val[1:-1]
        fields[key.strip()] = val
    return fields


def _load_routing_eval_summary(root: Path) -> dict[str, Any]:
    try:
        from scripts.ci import shaft_skill_routing_eval

        defects = shaft_skill_routing_eval.validate_repository(root)
        corpus_path = root / shaft_skill_routing_eval.CORPUS_RELATIVE
        case_count = 0
        if corpus_path.is_file():
            corpus = json.loads(corpus_path.read_text(encoding="utf-8"))
            case_count = len(corpus.get("cases", []))
        return {
            "available": True,
            "valid": len(defects) == 0,
            "defect_count": len(defects),
            "case_count": case_count,
        }
    except Exception as exc:  # pragma: no cover - defensive fallback
        return {
            "available": False,
            "valid": False,
            "defect_count": 1,
            "case_count": 0,
            "error": str(exc),
        }


def _load_skillspector_policy(root: Path) -> dict[str, Any]:
    try:
        from scripts.ci import skillspector_gate

        max_score = int(getattr(skillspector_gate, "MAX_SCORE", DEFAULT_MAX_RISK_SCORE))
        block_sev = sorted(getattr(skillspector_gate, "BLOCK_SEVERITIES", BLOCK_SEVERITIES))
        pin = None
        if (root / skillspector_gate.PIN_PATH).is_file():
            pin = skillspector_gate.load_pin(root).get("commit")
        return {
            "max_score": max_score,
            "block_severities": block_sev,
            "pin_commit": pin,
        }
    except Exception:  # pragma: no cover - defensive fallback
        return {
            "max_score": DEFAULT_MAX_RISK_SCORE,
            "block_severities": sorted(BLOCK_SEVERITIES),
            "pin_commit": None,
        }


def export_catalog(root: Path = REPO_ROOT) -> dict[str, Any]:
    """Export shaft-skills catalog metadata for chaos-engine tool skill interop."""
    router_path = root / ROUTER_SKILL_REL
    if not router_path.is_file():
        raise FileNotFoundError(f"Router skill not found: {router_path}")
    router_text = router_path.read_text(encoding="utf-8")
    router_bytes = router_path.stat().st_size
    frontmatter = _parse_frontmatter(router_text)
    description = frontmatter.get("description", "")

    index_path = root / SKILL_INDEX_REL
    if not index_path.is_file():
        raise FileNotFoundError(f"Skill index not found: {index_path}")
    index_data = json.loads(index_path.read_text(encoding="utf-8"))
    entries = index_data.get("entries", [])
    specialists = [
        {
            "path": entry.get("path"),
            "bytes": entry.get("bytes"),
            "sha256": entry.get("sha256"),
            "tier": entry.get("tier"),
            "hopDistance": entry.get("hopDistance"),
        }
        for entry in entries
        if isinstance(entry, dict) and SPECIALISTS_PREFIX in str(entry.get("path", ""))
    ]

    return {
        "schema": "SkillForgeCatalogInteropV1",
        "source_repo": "AutomatestHQ/shaft",
        "chaos_uri_prefix": "chaos://shaft/shaft-skills/",
        "budgets": {
            "l1_max_chars": L1_MAX_CHARS,
            "l2_max_bytes": L2_MAX_BYTES,
            "l3_max_bytes": L3_MAX_BYTES,
        },
        "router": {
            "name": frontmatter.get("name", ""),
            "path": str(ROUTER_SKILL_REL).replace("\\", "/"),
            "bytes": router_bytes,
            "sha256": _sha256_file(router_path),
            "description": description,
            "description_chars": len(description),
            "l1_within_budget": 0 < len(description) <= L1_MAX_CHARS,
            "l2_within_budget": router_bytes <= L2_MAX_BYTES,
        },
        "index_schema_version": index_data.get("schemaVersion"),
        "entry_count": int(index_data.get("entryCount", len(entries))),
        "specialist_count": len(specialists),
        "specialists": specialists,
        "routing_eval": _load_routing_eval_summary(root),
        "skillspector_policy": _load_skillspector_policy(root),
    }


def eval_candidate(candidate_path: Path, root: Path = REPO_ROOT) -> dict[str, Any]:
    """Evaluate a candidate skill JSON file for chaos-engine tool skill lint/evolve."""
    payload = json.loads(candidate_path.read_text(encoding="utf-8"))
    if not isinstance(payload, dict):
        raise ValueError("Candidate JSON root must be an object")

    policy = _load_skillspector_policy(root)
    max_score = int(policy["max_score"])
    block_severities = {str(s).upper() for s in policy["block_severities"]}

    defects: list[dict[str, str]] = []
    candidate_id = str(payload.get("id", "")).strip()
    if not candidate_id:
        defects.append({"code": "missing-id", "message": "candidate id is required"})

    description = str(payload.get("description", "")).strip()
    if not description:
        defects.append({"code": "missing-description", "message": "description is required"})
    elif len(description) > L1_MAX_CHARS:
        defects.append(
            {
                "code": "l1-budget",
                "message": f"description length {len(description)} exceeds {L1_MAX_CHARS} chars",
            }
        )

    risk_score = payload.get("risk_score", 0)
    if not isinstance(risk_score, (int, float)) or isinstance(risk_score, bool):
        defects.append({"code": "invalid-risk-score", "message": "risk_score must be numeric"})
    elif risk_score > max_score:
        defects.append(
            {
                "code": "risk-score-exceeded",
                "message": f"risk_score {risk_score} exceeds max {max_score}",
            }
        )

    findings = payload.get("findings", [])
    if not isinstance(findings, list):
        defects.append({"code": "invalid-findings", "message": "findings must be a list"})
    else:
        for finding in findings:
            if not isinstance(finding, dict):
                continue
            severity = str(finding.get("severity", "")).upper()
            if severity in block_severities and not finding.get("suppressed", False):
                rule_id = str(finding.get("rule_id", "unknown"))
                defects.append(
                    {
                        "code": "blocking-finding",
                        "message": f"unsuppressed {severity} finding ({rule_id})",
                    }
                )

    privacy_leak_score = payload.get("privacy_leak_score", 0)
    if not isinstance(privacy_leak_score, (int, float)) or isinstance(privacy_leak_score, bool):
        defects.append(
            {
                "code": "invalid-privacy-leak-score",
                "message": "privacy_leak_score must be numeric",
            }
        )
    elif privacy_leak_score != 0:
        defects.append(
            {
                "code": "g2-privacy-leak",
                "message": f"privacy_leak_score {privacy_leak_score} must be 0",
            }
        )

    intake_decision = payload.get("decision")
    allowed_decisions = {
        "adopt-code",
        "adopt-pattern",
        "adopt-tool",
        "retain-test-target",
        "reject",
    }
    if intake_decision is not None and intake_decision not in allowed_decisions:
        defects.append(
            {
                "code": "invalid-decision",
                "message": f"decision {intake_decision!r} is not in canonical intake set",
            }
        )

    passed = len(defects) == 0 and intake_decision != "reject"
    return {
        "schema": "SkillForgeCandidateEvalV1",
        "candidate_id": candidate_id or None,
        "status": "pass" if passed else "reject",
        "chaos_engine_actions": {
            "distill": "ready" if passed else "blocked",
            "lint": "pass" if not defects else "fail",
            "evolve": "eligible" if passed else "blocked",
        },
        "defects": defects,
        "policy": policy,
    }


def export_capture_schema(dest: Path, root: Path = REPO_ROOT) -> dict[str, Any]:
    """Copy shaft-capture-session-1.2.schema.json to dest and return SHA-256 provenance."""
    src = root / CAPTURE_SCHEMA_REL
    if not src.is_file():
        raise FileNotFoundError(f"Capture schema not found: {src}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, dest)
    src_sha = _sha256_file(src)
    dest_sha = _sha256_file(dest)
    if src_sha != dest_sha:
        raise RuntimeError(f"SHA-256 mismatch after copy: {src_sha} != {dest_sha}")
    schema_obj = json.loads(dest.read_text(encoding="utf-8"))
    return {
        "schema": "CaptureSchemaProvenanceV1",
        "source": str(CAPTURE_SCHEMA_REL).replace("\\", "/"),
        "destination": str(dest),
        "bytes": dest.stat().st_size,
        "sha256": dest_sha,
        "id": schema_obj.get("$id"),
        "title": schema_obj.get("title"),
    }


MAX_SKILL_FILE_BYTES = 10 * 1024 * 1024
_EXCLUDED_SKILL_PARTS = frozenset({".git", "__pycache__", "__pypackages__"})


def _has_symlink_ancestor(root: Path, target: Path) -> bool:
    current = root
    for part in target.relative_to(root).parts:
        current = current / part
        if current.is_symlink():
            return True
    return False


def _read_regular_bounded(fp: Path, max_bytes: int = MAX_SKILL_FILE_BYTES) -> bytes | None:
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)
    try:
        fd = os.open(str(fp), flags)
    except OSError:
        return None
    close_fd = True
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            return None
        if st.st_size > max_bytes:
            raise ValueError(f"Skill file exceeds {max_bytes} byte cap: {fp}")
        close_fd = False
        with os.fdopen(fd, "rb") as handle:
            data = handle.read(max_bytes + 1)
            if len(data) > max_bytes:
                raise ValueError(f"Skill file exceeds {max_bytes} byte cap: {fp}")
            return data
    finally:
        if close_fd:
            os.close(fd)


def compute_skills_lock_v2_hash(skill_dir: Path) -> str:
    """Compute skills-lock.json v2 computedHash (CRLF->LF for non-NUL, UTF-8 byte sort)."""
    root = skill_dir.resolve()
    entries: list[tuple[bytes, bytes]] = []
    for fp in sorted(root.rglob("*")):
        rel = fp.relative_to(root)
        if fp.name == "metadata.json" or any(p in _EXCLUDED_SKILL_PARTS for p in rel.parts):
            continue
        if _has_symlink_ancestor(root, fp):
            continue
        raw = _read_regular_bounded(fp)
        if raw is None:
            continue
        if b"\x00" not in raw and b"\r\n" in raw:
            raw = raw.replace(b"\r\n", b"\n")
        entries.append((rel.as_posix().encode("utf-8"), raw))
    entries.sort(key=lambda item: item[0])
    digest = hashlib.sha256()
    for p_bytes, body in entries:
        digest.update(p_bytes)
        digest.update(b"\x00")
        digest.update(str(len(body)).encode("ascii"))
        digest.update(b"\x00")
        digest.update(body)
    return digest.hexdigest()


def export_wellknown_v2(root: Path = REPO_ROOT) -> dict[str, Any]:
    """Emit agentskills.io discovery/0.2.0 well-known descriptor + skills-lock.json v2 hash."""
    router_md = root / ROUTER_SKILL_REL
    raw = router_md.read_bytes()
    fm = _parse_frontmatter(raw.decode("utf-8"))
    return {
        "$schema": "https://schemas.agentskills.io/discovery/0.2.0/schema.json",
        "skills": [
            {
                "name": fm.get("name", "shaft-developer"),
                "type": "skill-md",
                "description": fm.get("description", ""),
                "url": "/.well-known/agent-skills/shaft-developer/SKILL.md",
                "digest": f"sha256:{hashlib.sha256(raw).hexdigest()}",
            }
        ],
        "skills_lock_v2_computed_hash": compute_skills_lock_v2_hash(router_md.parent),
    }


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Interop adapter bridging shaft-skills with chaos-engine tool skill."
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=REPO_ROOT,
        help="Path to AutomatestHQ/shaft checkout (default: auto-detected).",
    )
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument(
        "--export-catalog-json",
        action="store_true",
        help="Export shaft-skills catalog JSON metadata.",
    )
    group.add_argument(
        "--eval-candidate-json",
        type=Path,
        metavar="PATH",
        help="Evaluate a candidate skill JSON file against interop & gate thresholds.",
    )
    group.add_argument(
        "--export-capture-schema",
        type=Path,
        metavar="DEST",
        help="Export shaft-capture-session-1.2.schema.json with SHA-256 provenance.",
    )
    group.add_argument(
        "--export-wellknown-v2",
        action="store_true",
        help="Export discovery/0.2.0 index + skills-lock.json v2 computedHash.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)
    root = args.repo_root.resolve()

    if args.export_wellknown_v2:
        print(json.dumps(export_wellknown_v2(root), indent=2))
        return 0

    if args.export_catalog_json:
        result = export_catalog(root)
        print(json.dumps(result, indent=2))
        return 0

    if args.eval_candidate_json is not None:
        result = eval_candidate(args.eval_candidate_json, root)
        print(json.dumps(result, indent=2))
        return 0 if result["status"] == "pass" else 1

    if args.export_capture_schema is not None:
        result = export_capture_schema(args.export_capture_schema, root)
        print(json.dumps(result, indent=2))
        return 0

    return 2  # pragma: no cover


if __name__ == "__main__":
    raise SystemExit(main())
