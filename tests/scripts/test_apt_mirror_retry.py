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

    def test_sigterm_and_sigint_forward_restore_mirrors_and_exit_cleanly(self):
        import select
        import signal

        for sig, expected_rc in ((signal.SIGTERM, 143), (signal.SIGINT, 130)):
            with self.subTest(signal=sig.name), tempfile.TemporaryDirectory() as tmp:
                t = Path(tmp)
                mirrors = t / "apt-mirrors.txt"
                mirrors.write_text("http://azure.archive.ubuntu.com/ubuntu/\n", encoding="utf-8")
                count = t / "count"
                count.write_text("0", encoding="utf-8")
                mutated = t / "mutated.txt"
                ready = t / "ready.fifo"
                hold = t / "hold.fifo"
                os.mkfifo(ready)
                os.mkfifo(hold)
                cmd = t / "blocked_cmd.sh"
                cmd.write_text(
                    "#!/usr/bin/env bash\n"
                    "n=$(($(cat \"$COUNT_FILE\") + 1))\n"
                    "echo \"$n\" > \"$COUNT_FILE\"\n"
                    "if [ \"$n\" -eq 1 ]; then exit 124; fi\n"
                    f"head -n 1 \"$APT_MIRRORS_FILE\" > \"{mutated}\"\n"
                    f"echo ready > \"{ready}\"\n"
                    f"exec cat \"{hold}\" >/dev/null\n",
                    encoding="utf-8",
                )
                cmd.chmod(cmd.stat().st_mode | stat.S_IEXEC)
                fd = os.open(ready, os.O_RDWR | os.O_NONBLOCK)
                proc = None
                try:
                    proc = subprocess.Popen(
                        ["bash", str(SCRIPT), "60", str(cmd)],
                        env=self._env(mirrors, count),
                        stdout=subprocess.PIPE,
                        stderr=subprocess.PIPE,
                        text=True,
                    )
                    readable, _, _ = select.select([fd], [], [], 5.0)
                    self.assertTrue(readable, "attempt 2 did not signal readiness")
                    self.assertEqual("http://archive.ubuntu.com/ubuntu/\n", mutated.read_text(encoding="utf-8"))
                    proc.send_signal(sig)
                    proc.communicate(timeout=5)
                finally:
                    if proc is not None and proc.poll() is None:
                        proc.kill()
                        proc.wait(timeout=5)
                    os.close(fd)
                self.assertEqual(expected_rc, proc.returncode)
                self.assertEqual("http://azure.archive.ubuntu.com/ubuntu/\n", mirrors.read_text(encoding="utf-8"))

    def test_recovery_sigkill_gated_on_live_apt_and_bounds_dpkg(self):
        for pgrep_rc, expect_sigkill in ((1, False), (0, True)):
            with self.subTest(pgrep_rc=pgrep_rc), tempfile.TemporaryDirectory() as bin_dir:
                b = Path(bin_dir)
                sudo_log = b / "sudo.log"
                timeout_log = b / "timeout.log"
                (b / "sudo").write_text(
                    "#!/usr/bin/env bash\n"
                    f"echo \"$*\" >> \"{sudo_log}\"\n"
                    "exit 0\n",
                    encoding="utf-8",
                )
                (b / "pgrep").write_text(f"#!/usr/bin/env bash\nexit {pgrep_rc}\n", encoding="utf-8")
                (b / "sleep").write_text("#!/usr/bin/env bash\nexit 0\n", encoding="utf-8")
                (b / "timeout").write_text(
                    "#!/usr/bin/env bash\n"
                    f"echo \"$*\" >> \"{timeout_log}\"\n"
                    "if [ \"$1\" = \"--kill-after=10\" ]; then exit 0; fi\n"
                    "shift 2\n"
                    "exec \"$@\"\n",
                    encoding="utf-8",
                )
                for name in ("sudo", "pgrep", "sleep", "timeout"):
                    p = b / name
                    p.chmod(p.stat().st_mode | stat.S_IEXEC)
                res, attempts, _, _ = self._run_cmd(
                    "10",
                    'if [ "$n" -eq 1 ]; then exit 137; fi\n',
                    extra_env={"APT_RETRY_SKIP_RECOVERY": "0", "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}"},
                )
                self.assertEqual(0, res.returncode, res.stdout + res.stderr)
                self.assertEqual(2, attempts)
                sudo_text = sudo_log.read_text(encoding="utf-8")
                self.assertIn("pkill -TERM -x apt-get", sudo_text)
                if expect_sigkill:
                    self.assertIn("pkill -KILL -x apt-get", sudo_text)
                else:
                    self.assertNotIn("pkill -KILL", sudo_text)
                timeout_text = timeout_log.read_text(encoding="utf-8")
                self.assertIn("--kill-after=10 60 sudo -n env DEBIAN_FRONTEND=noninteractive dpkg --configure -a", timeout_text)

    def test_can_mutate_mirrors_matches_only_uncommented_exact_filename(self):
        cases = (
            ("commented_and_suffix", "# deb mirror+file:/etc/apt/apt-mirrors.txt noble main\n", "deb mirror+file:/etc/apt/apt-mirrors.txt.bak noble main\n", False),
            ("uncommented_list", "", "deb mirror+file:/etc/apt/apt-mirrors.txt noble main\n", True),
            ("uncommented_sources", "URIs: mirror+file:/etc/apt/apt-mirrors.txt\n", "", True),
        )
        for label, sources_list_txt, list_d_txt, expect_mutate in cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as src_dir:
                s = Path(src_dir)
                sources_list = s / "sources.list"
                sources_list.write_text(sources_list_txt, encoding="utf-8")
                sources_d = s / "sources.list.d"
                sources_d.mkdir()
                if list_d_txt:
                    (sources_d / "ubuntu.list").write_text(list_d_txt, encoding="utf-8")
                res, attempts, seen, final_mirrors = self._run_cmd(
                    "10",
                    'if [ "$n" -eq 1 ]; then exit 124; fi\n',
                    extra_env={"APT_SOURCES_LIST": str(sources_list), "APT_SOURCES_DIR": str(sources_d)},
                )
                self.assertEqual(0, res.returncode, res.stdout + res.stderr)
                self.assertEqual(2, attempts)
                expected_attempt_2 = "http://archive.ubuntu.com/ubuntu/" if expect_mutate else "http://azure.archive.ubuntu.com/ubuntu/"
                self.assertEqual(
                    ["---1---", "http://azure.archive.ubuntu.com/ubuntu/", "---2---", expected_attempt_2],
                    seen.splitlines(),
                )
                self.assertEqual("http://azure.archive.ubuntu.com/ubuntu/\n", final_mirrors)


if __name__ == "__main__":
    unittest.main()
