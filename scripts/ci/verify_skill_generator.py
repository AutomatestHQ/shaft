#!/usr/bin/env python3
"""Repo-interviewed verify-<project> skill generator & drift checker (#8620).

Clean-room pure-stdlib CLI that interviews a SHAFT Maven/Gradle repository,
emits a manual-only ``.agents/skills/verify-<project>/SKILL.md`` (with bare
unquoted ``disable-model-invocation: true`` and SHA-256 fingerprint) plus a
Codex ``agents/openai.yaml`` sidecar (``allow_implicit_invocation: false``),
and verifies drift deterministically via ``check-drift``.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import xml.etree.ElementTree as ET  # nosec B405 - local repository pom.xml only.
from pathlib import Path
from typing import Any

SHAFT_SURFACES: tuple[str, ...] = (
    "SHAFT.GUI.WebDriver",
    "SHAFT.API",
    "SHAFT.CLI",
    "SHAFT.DB",
    "SHAFT.GUI.Mobile",
)

_FRAMEWORK_MARKERS: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("Allure", ("allure", "io.qameta.allure")),
    ("Extent", ("extentreports", "com.aventstack.extentreports")),
    ("JUnit5", ("junit-jupiter", "org.junit.jupiter", "usejunitplatform")),
    ("TestNG", ("testng", "org.testng")),
)

_GRADLE_ROOT_NAME_RE = re.compile(r"""rootProject\.name\s*=\s*["']([^"']+)["']""")
_DIGEST_RE = re.compile(r"<!--\s*interview-sha256:\s*([0-9a-f]{64})\s*-->")
_SKIP_DIRS: frozenset[str] = frozenset({"target", ".git", "node_modules"})


def _slugify(name: str) -> str:
    slug = re.sub(r"[^a-z0-9]+", "-", name.strip().lower()).strip("-")
    return slug or "project"


def _extract_maven_artifact_id(pom_path: Path) -> str | None:
    try:
        root = ET.parse(pom_path).getroot()  # nosec B314 - local repo pom.xml only.
    except (ET.ParseError, OSError):
        return None
    for child in root:
        tag = child.tag.rsplit("}", 1)[-1]
        if tag == "artifactId" and child.text and child.text.strip():
            return child.text.strip()
    return None


def _extract_gradle_project_name(repo_root: Path) -> str | None:
    for candidate in ("settings.gradle.kts", "settings.gradle"):
        path = repo_root / candidate
        if path.is_file():
            text = path.read_text(encoding="utf-8", errors="replace")
            match = _GRADLE_ROOT_NAME_RE.search(text)
            if match:
                return match.group(1).strip()
    return None


def _module_roots(repo_root: Path) -> list[Path]:
    roots = [repo_root]
    for child in sorted(repo_root.iterdir()):
        if (
            child.is_dir()
            and not child.is_symlink()
            and child.name not in _SKIP_DIRS
            and not child.name.startswith(".")
            and (child / "src").is_dir()
        ):
            roots.append(child)
    return roots


def _collect_source_files(repo_root: Path) -> list[Path]:
    found: list[Path] = []
    for module_root in _module_roots(repo_root):
        for scope in ("main", "test"):
            for lang in ("java", "kotlin"):
                base = module_root / "src" / scope / lang
                if base.is_dir():
                    for ext in ("*.java", "*.kt"):
                        found.extend(p for p in base.rglob(ext) if p.is_file())
    return sorted(set(found))


def interview_repo(repo_root: Path) -> dict[str, Any]:
    """Interview ``repo_root`` and compute a deterministic SHA-256 fingerprint."""
    root = repo_root.resolve()
    build_candidates = (
        "pom.xml",
        "build.gradle.kts",
        "build.gradle",
        "settings.gradle.kts",
        "settings.gradle",
    )
    build_paths = sorted(root / name for name in build_candidates if (root / name).is_file())
    build_files = [p.relative_to(root).as_posix() for p in build_paths]

    if (root / "pom.xml").is_file():
        build_system = "maven"
        project_name = _extract_maven_artifact_id(root / "pom.xml") or root.name
    elif any((root / f).is_file() for f in build_candidates[1:]):
        build_system = "gradle"
        project_name = _extract_gradle_project_name(root) or root.name
    else:
        build_system = "unknown"
        project_name = root.name

    prop_paths: list[Path] = []
    for module_root in _module_roots(root):
        for rel_dir in ("src/test/resources/properties", "src/main/resources/properties"):
            prop_dir = module_root / rel_dir
            if prop_dir.is_dir():
                prop_paths.extend(p for p in prop_dir.glob("*.properties") if p.is_file())
    prop_paths = sorted(set(prop_paths))
    properties_files = [p.relative_to(root).as_posix() for p in prop_paths]

    source_paths = _collect_source_files(root)

    surfaces: set[str] = set()
    frameworks: set[str] = set()

    for path in build_paths + source_paths:
        text = path.read_text(encoding="utf-8", errors="replace")
        lower = text.lower()
        for fw, markers in _FRAMEWORK_MARKERS:
            if any(marker in lower for marker in markers):
                frameworks.add(fw)
        if path in source_paths:
            for surface in SHAFT_SURFACES:
                if surface in text:
                    surfaces.add(surface)

    hasher = hashlib.sha256()
    interviewed = sorted(set(build_paths + prop_paths + source_paths), key=lambda p: p.relative_to(root).as_posix())
    for path in interviewed:
        rel = path.relative_to(root).as_posix().encode("utf-8")
        hasher.update(rel)
        hasher.update(b"\x00")
        hasher.update(path.read_bytes())
        hasher.update(b"\x00")

    return {
        "project_name": project_name,
        "project_slug": _slugify(project_name),
        "build_system": build_system,
        "build_files": build_files,
        "properties_files": properties_files,
        "surfaces": sorted(surfaces),
        "frameworks": sorted(frameworks),
        "interview_sha256": hasher.hexdigest(),
    }


def _render_skill_md(interview: dict[str, Any]) -> str:
    slug = interview["project_slug"]
    name = interview["project_name"]
    build_system = interview["build_system"]
    if build_system == "gradle":
        compile_cmd = "./gradlew --no-daemon testClasses"
        test_cmd = "./gradlew --no-daemon test"
    else:
        compile_cmd = "mvn -B -ntp test-compile"
        test_cmd = "mvn -B -ntp test"

    surfaces = ", ".join(interview["surfaces"]) or "none detected"
    frameworks = ", ".join(interview["frameworks"]) or "none detected"
    props = ", ".join(interview["properties_files"]) or "none detected"
    artifact_dir = f"artifacts/verify-{slug}/"
    description = json.dumps(f"Manual-only verification skill for {name} ({build_system}).")

    return (
        "---\n"
        f"name: verify-{slug}\n"
        f"description: {description}\n"
        "disable-model-invocation: true\n"
        "---\n\n"
        f"<!-- interview-sha256: {interview['interview_sha256']} -->\n\n"
        f"# Verify `{name}`\n\n"
        f"- **Build system:** `{build_system}`\n"
        f"- **Detected SHAFT surfaces:** {surfaces}\n"
        f"- **Detected test/reporting frameworks:** {frameworks}\n"
        f"- **Properties files:** {props}\n\n"
        "## Launch\n\n"
        "Prepare an isolated run id and compile test sources before launching services:\n\n"
        "```bash\n"
        'RUN_ID="${RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-$$}"\n'
        f'mkdir -p .verify-pids "{artifact_dir}"\n'
        f"{compile_cmd}\n"
        "```\n\n"
        "Record every spawned background process PID in `.verify-pids/${RUN_ID}.pid`.\n\n"
        "## Doctor\n\n"
        "Confirm toolchain readiness, JDK/build wrapper availability, and drift status:\n\n"
        "```bash\n"
        "python3 scripts/ci/verify_skill_generator.py check-drift --repo-root .\n"
        "```\n\n"
        "## Drive\n\n"
        "Execute the project verification suite against the detected surfaces:\n\n"
        "```bash\n"
        f"{test_cmd}\n"
        "```\n\n"
        "## Evidence\n\n"
        f"Archive Surefire/JUnit XML, Allure results, and Extent reports outside scratch teardown directories under `{artifact_dir}`.\n\n"
        "## Cleanup\n\n"
        "Terminate only PIDs tracked in `.verify-pids/${RUN_ID}.pid` (never run broad `pkill`, `killall`, or `taskkill /IM`):\n\n"
        "```bash\n"
        'if [ -f ".verify-pids/${RUN_ID}.pid" ]; then\n'
        '  while read -r pid; do [ -n "$pid" ] && kill "$pid" 2>/dev/null || true; done < ".verify-pids/${RUN_ID}.pid"\n'
        '  rm -f ".verify-pids/${RUN_ID}.pid"\n'
        "fi\n"
        "```\n"
    )


def generate_verify_skill(repo_root: Path, output_root: Path | None = None) -> dict[str, Any]:
    """Generate ``.agents/skills/verify-<slug>/SKILL.md`` and ``agents/openai.yaml``."""
    interview = interview_repo(repo_root)
    target_root = (output_root or repo_root).resolve()
    skill_dir = target_root / ".agents" / "skills" / f"verify-{interview['project_slug']}"
    agents_dir = skill_dir / "agents"
    agents_dir.mkdir(parents=True, exist_ok=True)

    skill_md = skill_dir / "SKILL.md"
    openai_yaml = agents_dir / "openai.yaml"
    skill_md.write_text(_render_skill_md(interview), encoding="utf-8")
    openai_yaml.write_text("policy:\n  allow_implicit_invocation: false\n", encoding="utf-8")

    return {
        "status": "generated",
        "project_slug": interview["project_slug"],
        "skill_dir": str(skill_dir),
        "skill_md": str(skill_md),
        "openai_yaml": str(openai_yaml),
        "interview_sha256": interview["interview_sha256"],
        "interview": interview,
    }


def check_drift(repo_root: Path, skill_dir: Path | None = None) -> dict[str, Any]:
    """Validate recorded ``interview-sha256`` in ``SKILL.md`` against live repo state."""
    interview = interview_repo(repo_root)
    resolved_dir = (
        skill_dir.resolve()
        if skill_dir is not None
        else repo_root.resolve() / ".agents" / "skills" / f"verify-{interview['project_slug']}"
    )
    skill_md = resolved_dir / "SKILL.md"
    expected = interview["interview_sha256"]
    if not skill_md.is_file():
        return {
            "status": "missing",
            "skill_md": str(skill_md),
            "expected_sha256": expected,
            "recorded_sha256": None,
        }
    text = skill_md.read_text(encoding="utf-8", errors="replace")
    match = _DIGEST_RE.search(text)
    if not match:
        return {
            "status": "missing",
            "skill_md": str(skill_md),
            "expected_sha256": expected,
            "recorded_sha256": None,
        }
    recorded = match.group(1)
    status = "ok" if recorded == expected else "drift"
    return {
        "status": status,
        "skill_md": str(skill_md),
        "expected_sha256": expected,
        "recorded_sha256": recorded,
    }


def main(argv: list[str] | None = None) -> int:
    """CLI entrypoint for ``generate`` and ``check-drift``."""
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)

    gen = sub.add_parser("generate", help="Interview repo and emit verify-<project> skill")
    gen.add_argument("--repo-root", type=Path, default=Path.cwd())
    gen.add_argument("--output-root", type=Path, default=None)
    gen.add_argument("--json", action="store_true", dest="as_json")

    drift = sub.add_parser("check-drift", help="Check recorded interview-sha256 against repo")
    drift.add_argument("--repo-root", type=Path, default=Path.cwd())
    drift.add_argument("--skill-dir", type=Path, default=None)
    drift.add_argument("--json", action="store_true", dest="as_json")

    args = parser.parse_args(argv)
    if args.command == "generate":
        result = generate_verify_skill(args.repo_root, args.output_root)
        if args.as_json:
            print(json.dumps(result, indent=2))
        else:
            print(f"generated {result['skill_md']} ({result['interview_sha256'][:12]})")
        return 0

    result = check_drift(args.repo_root, args.skill_dir)
    if args.as_json:
        print(json.dumps(result, indent=2))
    else:
        print(f"drift-check {result['status']}: {result['skill_md']}")
    return 0 if result["status"] == "ok" else 1


if __name__ == "__main__":
    raise SystemExit(main())
