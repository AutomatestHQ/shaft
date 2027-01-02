"""Unit tests for scripts/ci/allure_caliber_visual_evidence_gate.py."""

from __future__ import annotations

import importlib.util
import os
import tempfile
import unittest
import unittest.mock
from pathlib import Path

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci import allure_caliber_visual_evidence_gate as gate


class AllureCaliberVisualEvidenceGateTests(unittest.TestCase):
    def test_unwatched_files_pass_without_screenshots(self) -> None:
        changed = ["shaft-engine/src/main/java/com/shaft/api/RestActions.java"]
        self.assertFalse(gate.touches_watched_theme_surface(changed))
        self.assertEqual([], gate.validate_pr_body_visual_evidence("Plain summary.", changed))

    def test_watched_theme_change_fails_closed_when_screenshots_missing(self) -> None:
        changed = ["shaft-engine/src/main/java/com/shaft/tools/io/internal/AllureManagerThemePatches.java"]
        self.assertTrue(gate.touches_watched_theme_surface(changed))
        errors = gate.validate_pr_body_visual_evidence("Updated Allure Caliber styles.", changed)
        self.assertEqual(3, len(errors))

    def test_watched_theme_change_passes_with_light_and_dark_before_after_screenshots(self) -> None:
        changed = ["shaft-engine/src/main/java/com/shaft/tools/io/internal/CaliberTerminalTheme.java"]
        body = (
            "## Evidence\n"
            "Side-by-side Before and After screenshots across Light and Dark themes:\n"
            "![Light Before vs After](https://github.com/user-attachments/assets/11111111-1111-1111-1111-111111111111)\n"
            "![Dark Before vs After](https://github.com/user-attachments/assets/22222222-2222-2222-2222-222222222222)\n"
        )
        self.assertEqual([], gate.validate_pr_body_visual_evidence(body, changed))

    def test_allure_manager_non_visual_diff_skips_visual_gate_while_branding_diff_fails_closed(self) -> None:
        changed = [gate.ALLURE_MANAGER_PATH]
        non_visual_diff = (
            "@@ -964,0 +965,4 @@ static void writeEnvironmentVariablesToAllureResultsDirectory() {\n"
            "+AllureProvenanceHelper.Provenance provenance = AllureProvenanceHelper.capture(root);\n"
            "+writeExecutorJsonSafely(resultsPath, provenance);\n"
        )
        self.assertFalse(gate.touches_watched_theme_surface(changed, allure_manager_diff=non_visual_diff))
        self.assertEqual([], gate.validate_pr_body_visual_evidence("Plain summary.", changed, allure_manager_diff=non_visual_diff))

        branding_diff = (
            "@@ -200,1 +200,1 @@ private static String resolveCustomLogo() {\n"
            "+return \"caliber-logo.svg\";\n"
        )
        self.assertTrue(gate.touches_watched_theme_surface(changed, allure_manager_diff=branding_diff))
        self.assertEqual(3, len(gate.validate_pr_body_visual_evidence("Plain summary.", changed, allure_manager_diff=branding_diff)))
        # CamelCase branding identifiers in AllureManager.java must also fail closed.
        for camel_diff in (
            "@@ -500,1 +500,0 @@\n-AllureManagerThemePatches.patchGeneratedAllureReportIndex(reportDirectory);\n",
            "@@ -180,1 +180,1 @@\n+String t = normalizeAllureTheme(raw);\n",
            "@@ -210,1 +210,1 @@\n+String s = resolveReportLogo();\n",
        ):
            self.assertTrue(gate.touches_watched_theme_surface(changed, allure_manager_diff=camel_diff), camel_diff)
        # Fail closed when diff context is absent.
        self.assertTrue(gate.touches_watched_theme_surface(changed, allure_manager_diff=None))

    def test_cli_verify_pr_body_returns_nonzero_when_missing_evidence(self) -> None:
        with unittest.mock.patch.dict(os.environ, {"PR_BODY": "No screenshots."}, clear=False):
            rc = gate.main([
                "--verify-pr-body",
                "--changed-file",
                "shaft-engine/src/main/java/com/shaft/tools/io/internal/AllureManagerThemePatches.java",
            ])
        self.assertEqual(1, rc)

    def test_cli_verify_pr_body_fails_closed_when_git_diff_errors(self) -> None:
        self.assertEqual("origin/main", gate._normalize_base_ref("main"))
        self.assertEqual("origin/release", gate._normalize_base_ref("origin/release"))
        with unittest.mock.patch.dict(os.environ, {"PR_BODY": "Plain."}, clear=False):
            rc = gate.main(["--verify-pr-body", "--base-ref", "origin/__nonexistent_ref_for_test__"])
        self.assertEqual(1, rc)

    @unittest.skipUnless(importlib.util.find_spec("PIL") is not None, "Pillow not installed in stdlib-only environment")
    def test_stitch_side_by_side_png_outputs_expected_dimensions(self) -> None:
        from PIL import Image

        with tempfile.TemporaryDirectory(prefix="shaft-caliber-stitch-") as tmp:
            tmp_path = Path(tmp)
            before = tmp_path / "before.png"
            after = tmp_path / "after.png"
            out = tmp_path / "out.png"
            Image.new("RGB", (120, 80), (255, 255, 255)).save(before)
            Image.new("RGB", (120, 80), (15, 23, 42)).save(after)
            rc = gate.main(["--before", str(before), "--after", str(after), "--out", str(out), "--label", "Dark"])
            self.assertEqual(0, rc)
            self.assertTrue(out.is_file())
            with Image.open(out) as stitched:
                self.assertEqual((120 * 2 + 12, 80 + 48), stitched.size)


if __name__ == "__main__":
    unittest.main()
