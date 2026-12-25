import json
import sys
import unittest
from pathlib import Path

_BENCH_ROOT = str(Path(__file__).resolve().parents[1])
if _BENCH_ROOT not in sys.path:
    sys.path.insert(0, _BENCH_ROOT)

from profiler.async_profiler_gate import (
    allocation_gate,
    build_jvm_agent_args,
    evaluate_allocation_gate,
    parse_android_benchmark_output,
)
from scheduler.abc_cba import balanced, build_plan, schedule
from scheduler.inconclusive import compare_distributions, confidence_interval, verdict


class SchedulerAndProfilerTest(unittest.TestCase):
    def test_abc_cba_is_balanced_and_noise_is_inconclusive(self) -> None:
        rows = schedule(7, rounds=4)
        self.assertTrue(balanced(rows))
        self.assertEqual("INCONCLUSIVE", verdict([1.0, 1.1, 0.9], [1.05, 1.0, 1.2]))
        schema = json.loads(
            (Path(__file__).resolve().parents[1] / "schema" / "benchmark-results-v1.json").read_text(encoding="utf-8")
        )
        self.assertEqual("automatest.bench.results/v1", schema["properties"]["schema"]["const"])

    def test_build_plan_carries_cooldown_and_symmetry(self) -> None:
        plan = build_plan(seed=42, rounds=4, cooldown_ms=300)
        self.assertTrue(plan.is_balanced)
        self.assertEqual("ABC-CBA", plan.protocol)
        self.assertEqual(300, plan.cooldown_ms)
        self.assertEqual(8, len(plan.rows))

    def test_confidence_interval_formats_mean_plus_minus_margin_n(self) -> None:
        ci = confidence_interval([0.88, 0.90, 0.92, 0.90, 0.90])
        self.assertEqual(5, ci.n)
        self.assertAlmostEqual(0.90, ci.mean, places=4)
        self.assertRegex(ci.formatted, r"^0\.900 ± \d+\.\d{3} \(n=5\)$")

    def test_compare_distributions_fails_closed_on_overlap_or_high_cv(self) -> None:
        overlap = compare_distributions([0.85, 0.88, 0.87, 0.86], [0.84, 0.89, 0.86, 0.87])
        self.assertEqual("INCONCLUSIVE", overlap["status"])

        noisy = compare_distributions([0.1, 0.9, 0.2, 0.95], [0.05, 0.06, 0.05, 0.06], max_cv=0.25)
        self.assertEqual("INCONCLUSIVE", noisy["status"])

        clear = compare_distributions([0.92, 0.91, 0.93, 0.92, 0.92], [0.70, 0.71, 0.69, 0.70, 0.70])
        self.assertEqual("CONCLUSIVE", clear["status"])
        self.assertEqual("left", clear["winner"])

    def test_async_profiler_gate_and_android_npu_parser(self) -> None:
        ready = allocation_gate(binary_override="/usr/local/bin/asprof")
        self.assertEqual("ready", ready["status"])
        self.assertEqual("4.6", ready["version"])

        args = build_jvm_agent_args(Path("/tmp/alloc.jfr"), event="alloc", interval="256k")
        self.assertIn("event=alloc,alloc=256k,file=/tmp/alloc.jfr", args[0])

        passed = evaluate_allocation_gate([1024, 2048, 3072, 4096], budget_bytes=4096)
        self.assertEqual("passed", passed["status"])
        failed = evaluate_allocation_gate([1024, 2048, 8192], budget_bytes=4096)
        self.assertEqual("failed", failed["status"])

        raw_adb = (
            "cpu_p50_ms=142.5\n"
            "npu_p50_ms=36.2\n"
            "ttft_ms=88.4\n"
            "tokens_sec=26.1\n"
            "peak_rss_mb=398.0\n"
            "thermal_delta_c=2.1\n"
        )
        parsed = parse_android_benchmark_output(raw_adb, vendor="qualcomm", accelerator="Hexagon-HTP")
        self.assertEqual("qualcomm", parsed["vendor"])
        self.assertAlmostEqual(36.2, parsed["accelerator_p50_ms"])
        self.assertAlmostEqual(88.4, parsed["ttft_ms"])
        self.assertAlmostEqual(26.1, parsed["tokens_per_sec"])


if __name__ == "__main__":
    unittest.main()
