"""Tests for scripts/ci/check_dashboard_jar_size.py (#8874, D18-A)."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))  # noqa: E402
from scripts.ci import check_dashboard_jar_size as mod


class CheckDashboardJarSizeTest(unittest.TestCase):
    def test_passes_under_budget(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / "shaft-dashboard-10.1.0-standalone.jar"
            jar.write_bytes(b"0" * 1024)
            ok, msg = mod.check_jar_size(jar, max_bytes=2048, target_bytes=1536)
            self.assertTrue(ok, msg)
            self.assertIn("OK:", msg)

    def test_fails_over_budget(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / "shaft-dashboard-10.1.0-standalone.jar"
            jar.write_bytes(b"0" * 4096)
            ok, msg = mod.check_jar_size(jar, max_bytes=2048, target_bytes=1024)
            self.assertFalse(ok, msg)
            self.assertIn("FAIL:", msg)

    def test_find_standalone_jar_ignores_original_prefix(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            (d / "original-shaft-dashboard-10.1.0-standalone.jar").write_bytes(b"x")
            real = d / "shaft-dashboard-10.1.0-standalone.jar"
            real.write_bytes(b"y")
            self.assertEqual(real, mod.find_standalone_jar(d))

    def test_main_returns_nonzero_when_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(1, mod.main(["--target-dir", tmp]))


if __name__ == "__main__":
    unittest.main()
