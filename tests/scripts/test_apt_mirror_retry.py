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
            "APT_RETRY_SKIP_RECOVERY": "1",
            "COUNT_FILE": str(count_file),
        })
        if extra:
            env.update(extra)
        return env

    def _run_cmd(
        self,
        timeout_s: str,
        script_body: str,
        mirrors_initial: str | None = "http://azure.archive.ubuntu.com/ubuntu/\n",
        extra_env: dict[str, str] | None = None,
    ):
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            mirrors = t / "apt-mirrors.txt"
            if mirrors_initial is not None:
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
                "if [ -f \"$APT_MIRRORS_FILE\" ]; then "
                f"head -n 1 \"$APT_MIRRORS_FILE\" >> \"{seen}\"; "
                f"else echo MISSING >> \"{seen}\"; fi\n"
                + script_body,
                encoding="utf-8",
            )
            cmd.chmod(cmd.stat().st_mode | stat.S_IEXEC)
            res = subprocess.run(
                ["bash", str(SCRIPT), timeout_s, str(cmd)],
                env=self._env(mirrors, count, extra_env),
                capture_output=True,
                text=True,
                check=False,
            )
            final = mirrors.read_text(encoding="utf-8") if mirrors.exists() else None
            return res, int(count.read_text(encoding="utf-8").strip()), seen.read_text(encoding="utf-8"), final

    def test_retries_timeout_and_rotates_mirrors_in_order_then_restores(self):
        res, attempts, seen, final_mirrors = self._run_cmd(
            "10",
            'if [ "$n" -lt 3 ]; then exit 124; fi\necho "ok"\n',
        )
        self.assertEqual(0, res.returncode, res.stdout + res.stderr)
        self.assertEqual(3, attempts)
        self.assertEqual(
            [
                "---1---",
                "http://azure.archive.ubuntu.com/ubuntu/",
                "---2---",
                "http://archive.ubuntu.com/ubuntu/",
                "---3---",
                "http://mirrors.edge.kernel.org/ubuntu/",
            ],
            seen.splitlines(),
        )
        self.assertEqual("http://azure.archive.ubuntu.com/ubuntu/\n", final_mirrors)

    def test_retries_timeout_sigkill_exit_137(self):
        # GNU timeout --kill-after=15 exits 137 when SIGKILL fires; exercise exit-137 retry without waiting 15s.
        res, attempts, _, final_mirrors = self._run_cmd(
            "10",
            'if [ "$n" -eq 1 ]; then exit 137; fi\necho "recovered"\n',
        )
        self.assertEqual(0, res.returncode, res.stdout + res.stderr)
        self.assertEqual(2, attempts)
        self.assertEqual("http://azure.archive.ubuntu.com/ubuntu/\n", final_mirrors)

    def test_exhausted_retries_return_final_code_and_restore(self):
        res, attempts, _, final_mirrors = self._run_cmd("10", "exit 124\n")
        self.assertEqual(124, res.returncode)
        self.assertEqual(3, attempts)
        self.assertEqual("http://azure.archive.ubuntu.com/ubuntu/\n", final_mirrors)

    def test_removes_created_mirrors_file_when_originally_absent(self):
        res, attempts, seen, final_mirrors = self._run_cmd(
            "10",
            'if [ "$n" -eq 1 ]; then echo "E: Failed to fetch http://x"; exit 100; fi\n',
            mirrors_initial=None,
        )
        self.assertEqual(0, res.returncode, res.stdout + res.stderr)
        self.assertEqual(2, attempts)
        self.assertIn("MISSING", seen)
        self.assertIn("http://archive.ubuntu.com/ubuntu/", seen)
        self.assertIsNone(final_mirrors)

    def test_does_not_retry_non_transfer_or_deterministic_dpkg_failure(self):
        res, attempts, _, _ = self._run_cmd(
            "10",
            'echo "E: Sub-process /usr/bin/dpkg returned an error code (1)"\nexit 100\n',
        )
        self.assertEqual(100, res.returncode)
        self.assertEqual(1, attempts)

    def test_stubbed_sudo_recovery_runs_bounded_noninteractive_dpkg(self):
        with tempfile.TemporaryDirectory() as bin_dir:
            sudo_log = Path(bin_dir) / "sudo.log"
            fake_sudo = Path(bin_dir) / "sudo"
            fake_sudo.write_text(
                "#!/usr/bin/env bash\n"
                f"echo \"$*\" >> \"{sudo_log}\"\n"
                "exit 0\n",
                encoding="utf-8",
            )
            fake_sudo.chmod(fake_sudo.stat().st_mode | stat.S_IEXEC)
            path_env = f"{bin_dir}:{os.environ.get('PATH', '')}"
            res, attempts, _, _ = self._run_cmd(
                "10",
                'if [ "$n" -eq 1 ]; then exit 137; fi\n',
                extra_env={"APT_RETRY_SKIP_RECOVERY": "0", "PATH": path_env},
            )
            self.assertEqual(0, res.returncode, res.stdout + res.stderr)
            self.assertEqual(2, attempts)
            logged = sudo_log.read_text(encoding="utf-8")
            self.assertIn("pkill -TERM -x apt-get", logged)
            self.assertIn("dpkg --configure -a --force-confdef --force-confold", logged)
            self.assertIn("DEBIAN_FRONTEND=noninteractive", logged)

    def test_rejects_invalid_timeout_and_missing_command(self):
        for args in (["0", "true"], ["00", "true"], ["abc", "true"], ["10"]):
            res = subprocess.run(["bash", str(SCRIPT), *args], capture_output=True, text=True, check=False)
            self.assertEqual(2, res.returncode, f"args={args} stdout={res.stdout} stderr={res.stderr}")

    def test_workflow_and_cache_action_wire_mirror_retry_and_apt_permissions(self):
        jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        for job_name in ("Ubuntu_Playwright_WebKit", "Ubuntu_Playwright_IPhone17ProMax"):
            steps = jobs[job_name]["steps"]
            dep_step = next(s for s in steps if s.get("name") == "Install Playwright WebKit host dependencies")
            run = dep_step["run"]
            self.assertIn("bash scripts/ci/apt_mirror_retry.sh 240", run)
            self.assertIn("bash scripts/ci/build_retry.sh 1 0", run)
            self.assertLess(run.index("apt_mirror_retry.sh"), run.index("build_retry.sh"))
            self.assertNotIn("timeout 300", run)
            self.assertIn("install-deps webkit", run)

        action_text = ACTION.read_text(encoding="utf-8")
        self.assertIn("id -u _apt", action_text)
        self.assertIn('-m 0700 -o _apt -g root "$archives/partial"', action_text)


if __name__ == "__main__":
    unittest.main()
