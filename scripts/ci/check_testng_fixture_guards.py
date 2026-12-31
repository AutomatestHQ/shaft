#!/usr/bin/env python3
"""Static guard preventing unguarded TestNG lifecycle/test annotations in non-*Test classes.

Preventing Surefire ``testng-engine`` auto-discovery poisoning (#8852 / #8853 / #8866):
``TestNgLifecycleFixtures`` lived under ``shaft-engine/src/test/java`` and carried
``@BeforeSuite`` / ``@BeforeClass`` / ``@BeforeMethod`` / ``@Test`` annotations on
nested fixture classes. Because Surefire's default include pattern matches ``Test*.java``
and ``GLOBAL_TESTING_SCOPE`` omitted the fixture class, ``testng-engine`` auto-discovered
and executed those fixtures across nightly Grid and Local E2E runs, poisoning unrelated
tests and aborting suites at ``@BeforeSuite``.

This guard scans ``shaft-engine/src/test/java/**/*.java`` statically:
1. Any non-``*Test``/``*Tests``/``*TestCase``/``*IT`` Java file carrying ``@BeforeSuite``
   or ``@AfterSuite`` MUST guard every such lifecycle method with a programmatic
   runtime check (e.g. ``isProgrammaticRun()`` / ``PROGRAMMATIC_RUN``) AND be excluded
   in both ``e2eTests.yml`` and ``e2eLocalTests.yml`` ``GLOBAL_TESTING_SCOPE``.
2. Any non-``*Test``/``*Tests``/``*TestCase``/``*IT`` Java file (outside abstract-only
   base classes and the shrink-only legacy allowlist below) carrying any TestNG
   lifecycle or ``@Test`` annotation MUST guard every non-empty annotated method with a
   programmatic runtime check AND be excluded in both E2E workflows.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TEST_ROOT = Path("shaft-engine/src/test/java")
E2E_WORKFLOWS = (
    Path(".github/workflows/e2eTests.yml"),
    Path(".github/workflows/e2eLocalTests.yml"),
)

SUITE_ANNOTATIONS = ("BeforeSuite", "AfterSuite")
ALL_TESTNG_ANNOTATIONS = (
    "BeforeSuite",
    "AfterSuite",
    "BeforeTest",
    "AfterTest",
    "BeforeClass",
    "AfterClass",
    "BeforeMethod",
    "AfterMethod",
    "Test",
)
STANDARD_TEST_SUFFIXES = ("Test", "Tests", "TestCase", "IT")

# Shrink-only allowlist of pre-existing standalone test classes in shaft-engine/src/test/java
# that predate the *Test naming convention. None of these carry @BeforeSuite/@AfterSuite
# and no new entries may be added; new test classes must end in *Test.java.
LEGACY_STANDALONE_TEST_CLASSES: frozenset[str] = frozenset(
    {
        "com/shaft/api/TestUpload.java",
        "com/shaft/test/unittests/TestClass.java",
        "testPackage/CopilotGeneratedTests/UnitTestsRestActions.java",
        "testPackage/CopilotGeneratedTests/UnitTestsSHAFT.java",
        "testPackage/LambdaTest/Test_LTDesktopWebMac.java",
        "testPackage/LambdaTest/Test_LTDesktopWebWindows.java",
        "testPackage/LambdaTest/Test_LTMobAPKAPPURL.java",
        "testPackage/LambdaTest/Test_LTMobAPKRelativePath.java",
        "testPackage/LambdaTest/Test_LTMobIPAAppURL.java",
        "testPackage/LambdaTest/Test_LTMobIPARelativePath.java",
        "testPackage/LambdaTest/Test_LTWebAppIOS.java",
        "testPackage/LambdaTest/Test_LTWebAppRealme.java",
    }
)

PROGRAMMATIC_GUARD_PATTERN = re.compile(
    r"\b(?:isProgrammaticRun\s*\(|PROGRAMMATIC_RUN\b|requireProgrammaticRun\s*\()"
)
TESTNG_IMPORT_PATTERN = re.compile(r"\bimport\s+org\.testng\.annotations\.")
ANNOTATION_PATTERN = re.compile(r"@(" + "|".join(ALL_TESTNG_ANNOTATIONS) + r")\b")
CLASS_DECL_PATTERN = re.compile(
    r"\b(?:public|protected|private|static|final|sealed|non-sealed|strictfp|\s)*"
    r"(abstract\s+)?class\s+([A-Za-z_][A-Za-z0-9_]*)\b"
)
GLOBAL_SCOPE_PATTERN = re.compile(r'^\s*GLOBAL_TESTING_SCOPE:\s*"([^"]*)"\s*$', re.MULTILINE)
JAVA_TOKEN_PATTERN = re.compile(
    r'//[^\n]*|/\*[\s\S]*?\*/|"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'',
    re.MULTILINE,
)


def strip_java_comments_and_strings(source: str) -> str:
    """Replace Java comments and string/char literals with spaces while preserving line breaks."""
    return JAVA_TOKEN_PATTERN.sub(
        lambda m: "".join("\n" if ch == "\n" else " " for ch in m.group(0)),
        source,
    )


def _skip_annotation_args(text: str, pos: int) -> int:
    while pos < len(text) and text[pos].isspace():
        pos += 1
    if pos >= len(text) or text[pos] != "(":
        return pos
    depth = 0
    while pos < len(text):
        if text[pos] == "(":
            depth += 1
        elif text[pos] == ")":
            depth -= 1
            if depth == 0:
                return pos + 1
        pos += 1
    return pos


def _find_matching_brace(text: str, open_idx: int) -> int:
    depth = 0
    for idx in range(open_idx, len(text)):
        if text[idx] == "{":
            depth += 1
        elif text[idx] == "}":
            depth -= 1
            if depth == 0:
                return idx
    return -1


def _find_annotated_methods(cleaned: str) -> list[tuple[str, int, str]]:
    """Return (annotation_name, line_number, method_body) for TestNG-annotated methods."""
    results: list[tuple[str, int, str]] = []
    for match in ANNOTATION_PATTERN.finditer(cleaned):
        pos = _skip_annotation_args(cleaned, match.end())
        brace_idx = cleaned.find("{", pos)
        semi_idx = cleaned.find(";", pos)
        if brace_idx == -1 or (semi_idx != -1 and semi_idx < brace_idx):
            continue
        if re.search(r"\b(?:class|interface|enum|record)\b", cleaned[pos:brace_idx]):
            continue
        close_idx = _find_matching_brace(cleaned, brace_idx)
        body = cleaned[brace_idx + 1 : close_idx] if close_idx != -1 else cleaned[brace_idx + 1 :]
        results.append((match.group(1), cleaned.count("\n", 0, match.start()) + 1, body))
    return results


def _is_abstract_only_file(cleaned: str) -> bool:
    decls = list(CLASS_DECL_PATTERN.finditer(cleaned))
    return bool(decls) and all(bool(m.group(1)) for m in decls)


def _e2e_scopes(root: Path) -> dict[str, str]:
    scopes: dict[str, str] = {}
    for rel in E2E_WORKFLOWS:
        wf_path = root / rel
        if wf_path.is_file():
            match = GLOBAL_SCOPE_PATTERN.search(wf_path.read_text(encoding="utf-8"))
            scopes[rel.as_posix()] = match.group(1) if match else ""
    return scopes


def _is_excluded_in_scope(scope: str, class_stem: str) -> bool:
    return any(tok.strip().startswith("!") and class_stem in tok for tok in scope.split(","))


def issue(code: str, path: str, message: str) -> dict[str, str]:
    return {"code": code, "path": path, "message": message}


def _validate_java_file(
    java_file: Path,
    test_root: Path,
    root: Path,
    scopes: dict[str, str],
) -> list[dict[str, str]]:
    stem = java_file.stem
    if stem.endswith(STANDARD_TEST_SUFFIXES):
        return []
    cleaned = strip_java_comments_and_strings(java_file.read_text(encoding="utf-8", errors="replace"))
    if not TESTNG_IMPORT_PATTERN.search(cleaned):
        return []
    annotated_methods = _find_annotated_methods(cleaned)
    if not annotated_methods:
        return []

    has_suite_hook = any(ann in SUITE_ANNOTATIONS for ann, _, _ in annotated_methods)
    if _is_abstract_only_file(cleaned) and not has_suite_hook:
        return []
    rel_from_test_root = java_file.relative_to(test_root).as_posix()
    if rel_from_test_root in LEGACY_STANDALONE_TEST_CLASSES and not has_suite_hook:
        return []

    rel_from_repo = java_file.relative_to(root).as_posix()
    errors: list[dict[str, str]] = []
    unguarded = [
        f"@{ann} (line {line_no})"
        for ann, line_no, body in annotated_methods
        if not (ann == "Test" and not body.strip()) and not PROGRAMMATIC_GUARD_PATTERN.search(body)
    ]
    if unguarded:
        errors.append(
            issue(
                "unguarded-testng-fixture-annotation",
                rel_from_repo,
                "Non-*Test class carries unguarded TestNG annotation(s): "
                + ", ".join(unguarded)
                + ". Rename to *Test.java if standalone, or guard every annotated method "
                "with isProgrammaticRun()/PROGRAMMATIC_RUN and exclude from GLOBAL_TESTING_SCOPE.",
            )
        )
    for wf_rel, scope in scopes.items():
        if scope and not _is_excluded_in_scope(scope, stem):
            errors.append(
                issue(
                    "unexcluded-testng-fixture",
                    rel_from_repo,
                    f"Non-*Test TestNG fixture '{stem}' is not excluded from GLOBAL_TESTING_SCOPE in {wf_rel}",
                )
            )
    return errors


def validate_repository(root: Path = ROOT) -> list[dict[str, str]]:
    """Validate that no non-*Test class in shaft-engine/src/test carries unguarded TestNG annotations."""
    test_root = root / TEST_ROOT
    if not test_root.is_dir():
        return []
    scopes = _e2e_scopes(root)
    errors: list[dict[str, str]] = []
    for java_file in sorted(test_root.rglob("*.java")):
        if java_file.is_file():
            errors.extend(_validate_java_file(java_file, test_root, root, scopes))
    return errors


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--format", choices=("text", "json"), default="text")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    errors = validate_repository(args.root.resolve())
    if args.format == "json":
        print(json.dumps({"valid": not errors, "errors": errors}, indent=2))
    elif errors:
        for err in errors:
            print(f"{err['code']}: {err['path']}: {err['message']}", file=sys.stderr)
    else:
        print("All non-*Test TestNG fixture classes in shaft-engine/src/test are properly guarded and excluded.")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
