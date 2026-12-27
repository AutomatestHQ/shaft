"""Tests for scripts/ci/flaky_report.py (#7005) and scripts/ci/mvn_offline_probe.sh."""
from __future__ import annotations

import importlib.util
import io
import os
import shlex
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("flaky_report", ROOT / "scripts/ci/flaky_report.py")
flaky = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(flaky)

REPORT = """<testsuite>
<testcase classname="a.T" name="stable"/>
<testcase classname="a.T" name="flaky"><flakyFailure message="x"/></testcase>
<testcase classname="a.T" name="flakyErr"><flakyError message="y"/></testcase>
<testcase classname="a.T" name="broken"><failure message="z"/></testcase>
</testsuite>"""


class FlakyReportTest(unittest.TestCase):
    def test_reports_only_tests_that_passed_on_retry_and_surfaces_hard_failures(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports = Path(tmp, "m", "target", "surefire-reports")
            reports.mkdir(parents=True)
            (reports / "TEST-a.T.xml").write_text(REPORT, encoding="utf-8")
            self.assertEqual(["a.T#flaky", "a.T#flakyErr"], flaky.flaky_tests(reports))
            self.assertEqual(["a.T#broken: z"], flaky.failed_tests(reports))
            out = io.StringIO()
            with redirect_stdout(out):
                self.assertEqual(0, flaky.main(["x", str(Path(tmp, "m"))]))
        rendered = out.getvalue()
        self.assertIn("::warning title=Flaky test::a.T#flaky passed only on retry", rendered)
        self.assertIn("2 passed only on retry", rendered)
        self.assertIn("::error title=Failed test (", rendered)
        self.assertIn("### Failed tests (", rendered)

    def test_no_reports_means_no_flakes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual([], flaky.flaky_tests(Path(tmp)))
        self.assertIn("None: no test passed only on retry.", flaky.render("m", []))

    def test_corrupt_xml_emits_warning_instead_of_crashing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports = Path(tmp, "m", "target", "surefire-reports")
            reports.mkdir(parents=True)
            (reports / "TEST-corrupt.xml").write_text("<testsuite><testcase name='x'", encoding="utf-8")
            out = io.StringIO()
            with redirect_stdout(out):
                self.assertEqual(0, flaky.main(["x", str(Path(tmp, "m"))]))
        rendered = out.getvalue()
        self.assertIn("::warning title=Corrupt Surefire XML::TEST-corrupt.xml", rendered)
        self.assertEqual(1, rendered.count("::warning title=Corrupt Surefire XML::TEST-corrupt.xml"))

    def test_mvn_offline_probe_runs_single_probe_and_surfaces_stderr_on_fallback(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bin_dir = Path(tmp, "bin")
            bin_dir.mkdir()
            calls = Path(tmp, "calls.log")
            fake_mvn = bin_dir / "mvn"
            fake_mvn.write_text(
                f"#!/usr/bin/env bash\necho \"$*\" >> {shlex.quote(str(calls))}\n"
                "if [[ \"$1\" == \"-o\" ]]; then echo 'missing offline artifact foo:bar:1.0' >&2; exit 1; fi\n"
                "exit 0\n",
                encoding="utf-8",
            )
            fake_mvn.chmod(0o755)
            env = dict(os.environ, PATH=f"{bin_dir}:{os.environ.get('PATH', '')}")
            proc = subprocess.run(
                ["bash", str(ROOT / "scripts/ci/mvn_offline_probe.sh"), "-pl", "shaft-dashboard", "test"],
                capture_output=True, text=True, env=env, check=False,
            )
            logged = calls.read_text(encoding="utf-8").splitlines()
        self.assertEqual(0, proc.returncode, proc.stderr)
        self.assertEqual(2, len(logged), logged)
        self.assertIn("-pl shaft-dashboard", logged[0])
        self.assertNotIn(" test", f" {logged[0]} ")
        self.assertIn("missing offline artifact foo:bar:1.0", proc.stderr)


if __name__ == "__main__":
    unittest.main()
