#!/usr/bin/env python3
"""Parity gate for shaft-skills specialists and live shaft-mcp tool counts (#8564)."""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPECIALISTS = ROOT / "shaft-skills/shaft-developer/references/specialists"
TOOL_INDEX = ROOT / "shaft-mcp/src/main/resources/META-INF/shaft-mcp/tool-index.json"
SCHEMA_DIGEST = ROOT / "shaft-skills/cache/mcp-tool-schemas.digest.json"
MCP_TOOLS_MD = ROOT / "shaft-skills/shaft-developer/references/shaft-mcp-tools.md"
README = ROOT / "README.md"
TOOL_ANN_RE = re.compile(r"@(?:McpTool|Tool)\(")
MAX_BYTES = 11_500
MAX_LINES = 500


def count_live_tools(root: Path = ROOT) -> int:
    total = 0
    for java in (root / "shaft-mcp/src/main/java").rglob("*.java"):
        total += len(TOOL_ANN_RE.findall(java.read_text(encoding="utf-8")))
    return total


def check_parity(root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    live = count_live_tools(root)
    idx = json.loads((root / "shaft-mcp/src/main/resources/META-INF/shaft-mcp/tool-index.json").read_text("utf-8"))
    idx_count = len(idx.get("tools", [])) if isinstance(idx, dict) else len(idx)
    if idx_count != live:
        errors.append(f"tool-index.json has {idx_count} tools != live {live}")
    digest = json.loads((root / "shaft-skills/cache/mcp-tool-schemas.digest.json").read_text("utf-8"))
    digest_count = digest.get("toolCount", len(digest.get("tools", [])))
    if digest_count != live:
        errors.append(f"mcp-tool-schemas.digest.json has {digest_count} tools != live {live}")
    tools_md = (root / "shaft-skills/shaft-developer/references/shaft-mcp-tools.md").read_text("utf-8")
    if f"{live} tools" not in tools_md:
        errors.append(f"shaft-mcp-tools.md missing '{live} tools'")
    readme = (root / "README.md").read_text("utf-8")
    for match in re.finditer(r"\b(\d{3})[-\s]+tools?\b", readme, re.IGNORECASE):
        if int(match.group(1)) != live and "shaft-mcp" in readme[max(0, match.start() - 40):match.end() + 40].lower():
            errors.append(f"README.md stale shaft-mcp tool count: '{match.group(0)}' != {live}")
    for md in sorted((root / "shaft-skills/shaft-developer/references/specialists").glob("*.md")):
        raw = md.read_bytes()
        text = raw.decode("utf-8")
        if len(raw) > MAX_BYTES:
            errors.append(f"{md.name}: {len(raw)} B > {MAX_BYTES} B")
        if len(text.splitlines()) > MAX_LINES:
            errors.append(f"{md.name}: {len(text.splitlines())} lines > {MAX_LINES}")
        if "do not use for" not in text.lower():
            errors.append(f"{md.name}: missing 'Do NOT use for' negative trigger")
        if "done criteria" not in text.lower():
            errors.append(f"{md.name}: missing 'Done Criteria' block")
    return errors


def main() -> int:
    errors = check_parity()
    if errors:
        for err in errors:
            print(f"::error::{err}", file=sys.stderr)
        return 1
    print(f"shaft-skills parity OK ({count_live_tools()} live tools, specialists within bounds).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
