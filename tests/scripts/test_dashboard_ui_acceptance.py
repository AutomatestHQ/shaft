"""Tests for scripts/ci/dashboard_ui_acceptance.py (#8872, #8874)."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))  # noqa: E402
from scripts.ci import dashboard_ui_acceptance as mod


class DashboardUiAcceptanceTest(unittest.TestCase):
    def test_repository_web_assets_pass_caliber_audit(self) -> None:
        self.assertEqual([], mod.audit_web_assets())

    def test_banned_hex_fails_caliber_audit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            web = Path(tmp)
            (web / "styles.css").write_text(
                ":root { --a: #0F172A; --b: #005596; --c: #38BDF8; --d: #64748B; --bad: #C4162A; }\n"
                "@media (prefers-reduced-motion: reduce) { * { transition-duration: 0ms; } }\n",
                encoding="utf-8",
            )
            errors = mod.audit_web_assets(web)
            self.assertEqual(1, len(errors), errors)
            self.assertIn("#C4162A", errors[0])

    def test_missing_reduced_motion_fails_audit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            web = Path(tmp)
            (web / "styles.css").write_text(
                ":root { --a: #0F172A; --b: #005596; --c: #38BDF8; --d: #64748B; }\n",
                encoding="utf-8",
            )
            errors = mod.audit_web_assets(web)
            self.assertTrue(any("prefers-reduced-motion" in e for e in errors), errors)

    def test_zero_css_duration_rejects_nonzero_transitions(self) -> None:
        self.assertTrue(mod._is_zero_css_duration("0s"))
        self.assertTrue(mod._is_zero_css_duration("0ms"))
        self.assertTrue(mod._is_zero_css_duration("0.01ms"))
        self.assertFalse(mod._is_zero_css_duration("0.2s"))
        self.assertFalse(mod._is_zero_css_duration("0.5s"))
        self.assertFalse(mod._is_zero_css_duration("200ms"))


if __name__ == "__main__":
    unittest.main()
