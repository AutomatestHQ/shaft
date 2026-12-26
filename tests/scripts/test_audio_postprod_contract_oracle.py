"""Deterministic unittest suite for audio_postprod_contract_oracle ([AUP-SHF-E1])."""
from __future__ import annotations

import importlib.util
import math
import sys
import unittest
from pathlib import Path

_ROOT = Path(__file__).resolve().parents[2]
_MOD_PATH = _ROOT / "scripts" / "ci" / "audio_postprod_contract_oracle.py"
_SPEC = importlib.util.spec_from_file_location("audio_postprod_contract_oracle", _MOD_PATH)
assert _SPEC and _SPEC.loader
ora = importlib.util.module_from_spec(_SPEC)
sys.modules[_SPEC.name] = ora
_SPEC.loader.exec_module(ora)


class AudioPostprodContractOracleTests(unittest.TestCase):
    def test_intersample_4x_true_peak_detects_overshoot_between_samples(self) -> None:
        samples = [-0.60, 0.82, 0.82, -0.60]
        tp_db = ora.estimate_4x_true_peak_dbtp(samples)
        sample_peak_db = 20.0 * math.log10(0.82)
        self.assertGreater(tp_db, sample_peak_db)

    def test_intersample_4x_true_peak_edge_cases(self) -> None:
        self.assertEqual(ora.estimate_4x_true_peak_dbtp([]), -96.0)
        self.assertAlmostEqual(ora.estimate_4x_true_peak_dbtp([0.5]), 20.0 * math.log10(0.5), places=6)
        self.assertAlmostEqual(ora.estimate_4x_true_peak_dbtp([0.0, 0.0]), -180.0, places=6)
        for bad in ([float("nan")], [float("inf")], [0.1, float("-inf")]):
            with self.assertRaises(ValueError):
                ora.estimate_4x_true_peak_dbtp(bad)

    def test_bwe_unvoiced_hiss_invariance_oracle(self) -> None:
        self.assertTrue(ora.assert_bwe_unvoiced_hiss_invariance(-62.0, -61.8)["ok"])
        boundary = ora.assert_bwe_unvoiced_hiss_invariance(-62.0, -61.5, max_boost_db=0.5)
        self.assertTrue(boundary["ok"])
        self.assertEqual(boundary["highband_delta_db"], 0.5)
        self.assertEqual(boundary["error_code"], "")
        fp_boundary = ora.assert_bwe_unvoiced_hiss_invariance(-1.3, -1.0, max_boost_db=0.3)
        self.assertTrue(fp_boundary["ok"])
        self.assertEqual(fp_boundary["highband_delta_db"], 0.3)
        bad = ora.assert_bwe_unvoiced_hiss_invariance(-62.0, -56.0)
        self.assertFalse(bad["ok"])
        self.assertEqual(bad["error_code"], "BWE_UNVOICED_HISS_AMPLIFIED")
        self.assertEqual(bad["highband_delta_db"], 6.0)
        with self.assertRaises(ValueError):
            ora.assert_bwe_unvoiced_hiss_invariance(float("nan"), -60.0)
        with self.assertRaises(ValueError):
            ora.assert_bwe_unvoiced_hiss_invariance(-60.0, -60.0, max_boost_db=-0.1)

    def test_cmx3600_edl_monotonic_multireel_and_broadcast_start(self) -> None:
        valid_edl = (
            "TITLE: DEMO\nFCM: NON-DROP FRAME\n\n"
            "001  AX       AA/V  C        00:00:00:00 00:00:02:00 00:00:00:00 00:00:02:00\n"
            "002  AX       AA/V  C        00:00:03:00 00:00:05:15 00:00:02:00 00:00:04:15\n"
            "* FROM CLIP NAME: intro.wav\n"
        )
        res = ora.validate_cmx3600_edl_timeline(valid_edl, fps=30)
        self.assertTrue(res["ok"])
        self.assertEqual(res["events"], 2)
        self.assertEqual(res["total_record_frames"], 135)

        multireel = (
            "001  REELA  V  C  00:00:05:00 00:00:06:00 01:00:00:00 01:00:01:00\n"
            "002  REELB  V  C  00:00:00:00 00:00:01:00 01:00:01:00 01:00:02:00\n"
        )
        mr_res = ora.validate_cmx3600_edl_timeline(multireel, fps=30)
        self.assertTrue(mr_res["ok"])
        self.assertEqual(mr_res["events"], 2)
        self.assertEqual(mr_res["total_record_frames"], 108060)

    def test_cmx3600_edl_rejects_malformed_drop_frame_dup_and_bad_fps(self) -> None:
        self.assertEqual(ora.validate_cmx3600_edl_timeline("")["error_code"], "EDL_EMPTY")
        self.assertEqual(
            ora.validate_cmx3600_edl_timeline("TITLE: ONLY HEADER\n")["error_code"],
            "EDL_EMPTY",
        )
        malformed = (
            "001  AX  V  C  00:00:00:00 00:00:01:00 00:00:00:00 00:00:01:00\n"
            "002  AX  V  C  00:00:01:00 00:00:02:00 00:00:01:00 00:00:02:0O\n"
        )
        self.assertEqual(ora.validate_cmx3600_edl_timeline(malformed)["error_code"], "EDL_MALFORMED_EVENT")
        dissolve = "001  AX  V  D  00:00:00:00 00:00:01:00 00:00:00:00 00:00:01:00\n"
        self.assertEqual(ora.validate_cmx3600_edl_timeline(dissolve)["error_code"], "EDL_MALFORMED_EVENT")
        drop_frame = (
            "FCM: DROP FRAME\n"
            "001  AX  V  C  00:00:00;00 00:00:01;00 00:00:00;00 00:00:01;00\n"
        )
        self.assertEqual(
            ora.validate_cmx3600_edl_timeline(drop_frame)["error_code"],
            "EDL_DROP_FRAME_UNSUPPORTED",
        )
        dup_num = (
            "001  AX  V  C  00:00:00:00 00:00:01:00 00:00:00:00 00:00:01:00\n"
            "001  AX  V  C  00:00:01:00 00:00:02:00 00:00:01:00 00:00:02:00\n"
        )
        self.assertEqual(ora.validate_cmx3600_edl_timeline(dup_num)["error_code"], "EDL_NON_MONOTONIC_EVENT")
        duration_mismatch = "001  AX  V  C  00:00:00:00 00:00:02:00 00:00:00:00 00:00:01:00\n"
        self.assertEqual(
            ora.validate_cmx3600_edl_timeline(duration_mismatch)["error_code"],
            "EDL_DURATION_MISMATCH",
        )
        zero_duration = "001  AX  V  C  00:00:02:00 00:00:02:00 00:00:00:00 00:00:00:00\n"
        self.assertEqual(
            ora.validate_cmx3600_edl_timeline(zero_duration)["error_code"],
            "EDL_DURATION_MISMATCH",
        )
        rec_gap = (
            "001  AX  V  C  00:00:00:00 00:00:01:00 00:00:00:00 00:00:01:00\n"
            "002  AX  V  C  00:00:01:00 00:00:02:00 00:00:01:05 00:00:02:05\n"
        )
        self.assertEqual(
            ora.validate_cmx3600_edl_timeline(rec_gap)["error_code"],
            "EDL_NON_MONOTONIC_TIMECODE",
        )
        src_overlap = (
            "001  AX  V  C  00:00:02:00 00:00:04:00 00:00:00:00 00:00:02:00\n"
            "002  AX  V  C  00:00:03:00 00:00:05:00 00:00:02:00 00:00:04:00\n"
        )
        self.assertEqual(
            ora.validate_cmx3600_edl_timeline(src_overlap)["error_code"],
            "EDL_NON_MONOTONIC_TIMECODE",
        )
        with self.assertRaises(ValueError):
            ora.validate_cmx3600_edl_timeline(
                "001  AX  V  C  00:00:00:30 00:00:01:00 00:00:00:00 00:00:00:30\n", fps=30
            )
        with self.assertRaises(ValueError):
            ora.validate_cmx3600_edl_timeline(
                "001  AX  V  C  00:60:00:00 00:61:00:00 00:00:00:00 00:01:00:00\n", fps=30
            )
        for bad_fps in (0, -24, True, 29.97):
            with self.assertRaises(ValueError):
                ora.validate_cmx3600_edl_timeline(duration_mismatch, fps=bad_fps)  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
