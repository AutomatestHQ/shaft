"""Tests for scripts/ci/inference_compositor_oracle.py (#NSP-SH-E1)."""
from __future__ import annotations

import importlib.util
import json
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "inference_compositor_oracle", ROOT / "scripts/ci/inference_compositor_oracle.py"
)
oracle = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(oracle)


class InferenceCompositorOracleTest(unittest.TestCase):
    def _legs(self, a_tps: float = 100.0, b_tps: float = 112.0, sha: str = "abc", ulp: int = 0, ids=None):
        ids = ids if ids is not None else list(range(16))
        return [
            {"label": "A", "tok_per_s": a_tps, "token_sha256": sha, "max_ulp": 0, "token_ids": ids},
            {"label": "B", "tok_per_s": b_tps, "token_sha256": sha, "max_ulp": ulp, "token_ids": ids},
            {"label": "B", "tok_per_s": b_tps, "token_sha256": sha, "max_ulp": ulp, "token_ids": ids},
            {"label": "A", "tok_per_s": a_tps, "token_sha256": sha, "max_ulp": 0, "token_ids": ids},
        ]

    def test_verify_row_cost_law(self) -> None:
        self.assertTrue(oracle.evaluate_verify_row_cost(2.6, 3.0, 0.05)["ok"])
        self.assertFalse(oracle.evaluate_verify_row_cost(2.05, 3.0, 0.05)["ok"])
        self.assertFalse(oracle.evaluate_verify_row_cost(float("nan"), 3.0)["ok"])
        self.assertFalse(oracle.evaluate_verify_row_cost(None, 3.0)["ok"])
        self.assertFalse(oracle.evaluate_verify_row_cost("bad", 3.0)["ok"])

    def test_double_speculation_detector(self) -> None:
        self.assertTrue(oracle.detect_double_speculation(["llama-server", "--mtp"])["ok"])
        res = oracle.detect_double_speculation(["llama-server", "--draft-mtp", "--model-draft", "d.gguf"])
        self.assertFalse(res["ok"])
        self.assertEqual("double_speculation_mtp_forbidden", res["reason"])

    def test_abba_parity_pass_and_quarantine(self) -> None:
        ok = oracle.evaluate_abba_parity(self._legs())
        self.assertTrue(ok["ok"])
        self.assertAlmostEqual(1.12, ok["speedup"], places=4)
        legs = self._legs()
        self.assertFalse(oracle.evaluate_abba_parity([legs[0], legs[2], legs[3], legs[1]])["ok"])
        self.assertIn("placebo_or_regression", oracle.evaluate_abba_parity(self._legs(b_tps=100.5))["reasons"])
        self.assertIn("ulp_budget_exceeded", oracle.evaluate_abba_parity(self._legs(ulp=2))["reasons"])
        loop_ids = [7] * 12 + [1, 2, 3, 4]
        self.assertIn("degenerate_loop_quarantine", oracle.evaluate_abba_parity(self._legs(ids=loop_ids))["reasons"])
        bad_sha = self._legs()
        bad_sha[1]["token_sha256"] = "zzz"
        self.assertIn("token_sha_mismatch", oracle.evaluate_abba_parity(bad_sha)["reasons"])
        empty_sha = self._legs(sha="   ")
        self.assertIn("token_sha_mismatch", oracle.evaluate_abba_parity(empty_sha)["reasons"])
        none_ids = self._legs()
        none_ids[0]["token_ids"] = None
        self.assertTrue(oracle.evaluate_abba_parity(none_ids)["ok"])
        self.assertEqual("invalid_min_speedup", oracle.evaluate_abba_parity(self._legs(), min_speedup=float("nan"))["reason"])
        null_tps = self._legs()
        null_tps[0]["tok_per_s"] = None
        self.assertFalse(oracle.evaluate_abba_parity(null_tps)["ok"])
        bad_ulp = self._legs()
        bad_ulp[1]["max_ulp"] = "not-an-int"
        self.assertFalse(oracle.evaluate_abba_parity(bad_ulp)["ok"])
        null_ulp = self._legs()
        null_ulp[1]["max_ulp"] = None
        self.assertFalse(oracle.evaluate_abba_parity(null_ulp)["ok"])

    def test_xkv1_slot_integrity(self) -> None:
        desc = {"model": "qwen3-8b", "quant": "Q4_K_M", "rope": "yarn", "gdn": 1}
        payload = b"kv-and-gdn-state"
        crc = zlib.crc32(payload) & 0xFFFFFFFF
        blob = struct.pack(oracle._HEADER_FMT, b"XKV1", 1, oracle.descriptor_sha256(desc), len(payload), crc) + payload
        self.assertTrue(oracle.verify_xkv1_slot(blob, desc)["ok"])
        self.assertEqual("trailing_or_missing_bytes", oracle.verify_xkv1_slot(blob + b"x", desc)["reason"])
        self.assertEqual("descriptor_mismatch", oracle.verify_xkv1_slot(blob, {**desc, "quant": "Q8_0"})["reason"])
        self.assertEqual("crc32_mismatch", oracle.verify_xkv1_slot(blob[:-1] + b"!", desc)["reason"])
        self.assertEqual("slot_size_exceeded", oracle.verify_xkv1_slot(blob, desc, max_bytes=8)["reason"])

    def test_cli_exit_codes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp, "report.json")
            p.write_text(
                json.dumps(
                    {
                        "legs": self._legs(),
                        "cost": {"expected_accepted": 2.5, "verify_cost_cw": 3.0},
                        "launch_argv": ["--mtp"],
                    }
                ),
                encoding="utf-8",
            )
            self.assertEqual(0, oracle.main(["--report", str(p)]))


if __name__ == "__main__":
    unittest.main()
