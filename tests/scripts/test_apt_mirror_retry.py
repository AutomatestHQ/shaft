from pathlib import Path
import os
import stat
import subprocess
import tempfile
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts" / "ci" / "apt_mirror_retry.sh"
WORKFLOW = ROOT / ".github" / "workflows" / "e2eTests.yml"
ACTION = ROOT / ".github" / "actions" / "apt-package-cache" / "action.yml"


class AptMirrorRetryTest(unittest.TestCase):
    def _env(self, mirrors_file: Path, count_file: Path, extra: dict[str, str] | None = None) -> dict[str, str]:
        env = os.environ.copy()
        env.update({
            "APT_MIRRORS_FILE": str(mirrors_file),
            "APT_RETRY_SLEEP_SECONDS": "0",
            "COUNT_FILE": str(count_file),
        })
        if extra:
            env.update(extra)
        return env

    def _run_cmd(self, timeout_s: str, script_body: str, mirrors_initial: str = "http://azure.archive.ubuntu.com/ubuntu/\n"):
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            mirrors = t / "apt-mirrors.txt"
            mirrors.write_text(mirrors_initial, encoding="utf-8")
            count = t / "count"
            count.write_text("0", encoding="utf-8")
            seen = t / "seen.txt"
            cmd = t / "fake_cmd.sh"
            cmd.write_text(
                "#!/usr/bin/env bash\n"
                "n=$(($(cat \"$COUNT_FILE\") + 1))\n"
                "echo \"$n\" > \"$COUNT_FILE\"\n"
                f"echo \"---$n---\" >> \"{seen}\"\n"
                f"cat \"$APT_MIRRORS_FILE\" >> \"{seen}\"\n"
                + script_body,
                encoding="utf-8",
            )
            cmd.chmod(cmd.stat().st_mode | stat.S_IEXEC)
            res = subprocess.run(
                ["bash", str(SCRIPT), timeout_s, str(cmd)],
                env=self._env(mirrors, count),
                capture_output=True,
                text=True,
                check=False,
            )
            return res, int(count.read_text(encoding="utf-8").strip()), seen.read_text(encoding="utf-8"), mirrors.read_text(encoding="utf-8")

    def test_retries_timeout_and_rotates_mirrors_then_restores(self):
        res, attempts, seen, final_mirrors = self._run_cmd(
            "10",
            'if [ "$n" -lt 3 ]; then exit 124; fi\necho "ok"\n',
        )
        self.assertEqual(0, res.returncode, res.stdout + res.stderr)
        self.assertEqual(3, attempts)
        self.assertIn("http://azure.archive.ubuntu.com/ubuntu/", seen)
        self.assertIn("http://archive.ubuntu.com/ubuntu/", seen)
        self.assertIn("http://mirrors.edge.kernel.org/ubuntu/", seen)
        self.assertEqual("http://azure.archive.ubuntu.com/ubuntu/\n", final_mirrors)

    def test_retries_apt_transfer_error(self):
        res, attempts, seen, _ = self._run_cmd(
            "10",
            'if [ "$n" -eq 1 ]; then echo "E: Failed to fetch http://azure.archive.ubuntu.com/foo.deb"; exit 100; fi\n',
        )
        self.assertEqual(0, res.returncode, res.stdout + res.stderr)
        self.assertEqual(2, attempts)
        self.assertIn("http://archive.ubuntu.com/ubuntu/", seen)

    def test_does_not_retry_non_transfer_failure(self):
        res, attempts, _, _ = self._run_cmd(
            "10",
            'echo "compilation error"\nexit 1\n',
        )
        self.assertEqual(1, res.returncode)
        self.assertEqual(1, attempts)

    def test_rejects_invalid_timeout(self):
        res = subprocess.run(["bash", str(SCRIPT), "0", "true"], capture_output=True, text=True, check=False)
        self.assertEqual(2, res.returncode)

    def test_workflow_and_cache_action_wire_mirror_retry_and_apt_permissions(self):
        jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        for job_name in ("Ubuntu_Playwright_WebKit", "Ubuntu_Playwright_IPhone17ProMax"):
            steps = jobs[job_name]["steps"]
            dep_step = next(s for s in steps if s.get("name") == "Install Playwright WebKit host dependencies")
            run = dep_step["run"]
            self.assertIn("bash scripts/ci/apt_mirror_retry.sh 240", run)
            self.assertIn("bash scripts/ci/build_retry.sh 2 15", run)
            self.assertIn("install-deps webkit", run)

        action_text = ACTION.read_text(encoding="utf-8")
        self.assertIn("id -u _apt", action_text)
        self.assertIn('-o _apt -g root "$archives/partial"', action_text)


if __name__ == "__main__":
    unittest.main()
