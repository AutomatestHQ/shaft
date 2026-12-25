"""Unit tests for scripts/ci/nvme_kv_slot_oracle.py (#3FS-SH-E1)."""
from __future__ import annotations

import importlib.util
import struct
import sys
import tempfile
import unittest
from pathlib import Path

_MOD_PATH = Path(__file__).resolve().parents[2] / "scripts" / "ci" / "nvme_kv_slot_oracle.py"
_SPEC = importlib.util.spec_from_file_location("nvme_kv_slot_oracle", _MOD_PATH)
assert _SPEC is not None and _SPEC.loader is not None
oracle = importlib.util.module_from_spec(_SPEC)
sys.modules[_SPEC.name] = oracle
_SPEC.loader.exec_module(oracle)


class NvmeKvSlotOracleTest(unittest.TestCase):
    def test_3fsk_frame_alignment_crc_schema_flags_and_recurrent_guard(self) -> None:
        frame = oracle.build_3fsk_slot_frame(
            token_ids=[1, 2, 3, 4], payload=b"kv-bytes" * 32, descriptor_sha256="desc-abc", recurrent_sha256="rec-123",
        )
        self.assertEqual(len(frame) % 4096, 0)
        ok = oracle.verify_3fsk_slot_frame(
            frame, expected_descriptor_sha256="desc-abc", expected_recurrent_sha256="rec-123", has_hybrid_recurrent_layers=True,
        )
        self.assertTrue(ok["ok"])
        self.assertEqual(ok["recurrent_sha256"], "rec-123")

        corrupted = bytearray(frame)
        corrupted[180] ^= 0xFF
        bad_crc = oracle.verify_3fsk_slot_frame(bytes(corrupted))
        self.assertEqual((bad_crc["ok"], bad_crc["reason"]), (False, "CRC32_MISMATCH"))

        unaligned = oracle.verify_3fsk_slot_frame(frame[:-1])
        self.assertEqual((False, "UNALIGNED_SLOT_SIZE"), (unaligned["ok"], unaligned["reason"]))

        dirty_pad = bytearray(frame)
        dirty_pad[-1] = 0x01
        bad_pad = oracle.verify_3fsk_slot_frame(bytes(dirty_pad))
        self.assertEqual((False, "NONZERO_TRAILING_PADDING"), (bad_pad["ok"], bad_pad["reason"]))

        bad_flags = bytearray(frame)
        struct.pack_into("<I", bad_flags, 20, 0x02)
        self.assertEqual(oracle.verify_3fsk_slot_frame(bytes(bad_flags))["reason"], "UNKNOWN_FLAGS")

        no_rec = oracle.build_3fsk_slot_frame(token_ids=[1, 2], payload=b"kv", descriptor_sha256="desc-abc")
        self.assertEqual(oracle.verify_3fsk_slot_frame(no_rec, has_hybrid_recurrent_layers=True)["reason"], "MISSING_RECURRENT_CHECKPOINT")

        with self.assertRaises(ValueError):
            oracle.build_3fsk_slot_frame(token_ids=[1], payload=b"kv", descriptor_sha256="desc", recurrent_sha256="")

    def test_selector_healing_parity_and_q4_0_quarantine(self) -> None:
        toks = list(range(256))
        sels = ["//button[@data-test='save']", "css=.submit-btn"]
        good = oracle.verify_selector_healing_parity(
            cold_token_ids=toks, warm_token_ids=toks, cold_selectors=sels,
            warm_selectors=[" //button[@data-test='save'] ", "css=.submit-btn"], kv_quant_codec="f16",
        )
        self.assertTrue(good["ok"])
        self.assertEqual(good["selector_fidelity"], 1.0)
        self.assertNotEqual(oracle.normalize_selector("//a[text()='x   y']"), oracle.normalize_selector("//a[text()='x y']"))

        drift = oracle.verify_selector_healing_parity(
            cold_token_ids=toks, warm_token_ids=toks[:-1] + [999], cold_selectors=sels,
            warm_selectors=["//button[@data-test='save']", "css=.wrong-btn"], kv_quant_codec="-ctv q4_0",
        )
        self.assertFalse(drift["ok"])
        self.assertTrue(drift["quarantined"])
        self.assertEqual(drift["reason"], "KV_QUANT_DRIFT_QUARANTINED")

        false_pos = oracle.verify_selector_healing_parity(
            cold_token_ids=toks, warm_token_ids=toks[:-1] + [999], cold_selectors=sels,
            warm_selectors=["//button[@data-test='save']", "css=.wrong-btn"], kv_quant_codec="no-q4_0-used",
        )
        self.assertFalse(false_pos["quarantined"])
        self.assertEqual(false_pos["reason"], "SELECTOR_FIDELITY_BELOW_GATE")
        self.assertTrue(oracle._is_quant_drift_codec("f16/q4_0"))
        self.assertTrue(oracle._is_quant_drift_codec('ctv="q4_0"'))

    def test_craq_versioned_reads_across_parallel_threads(self) -> None:
        good_events = [
            {"op": "commit", "slot_id": "repo-40", "version": 1, "state": "CLEAN"},
            {"op": "read", "slot_id": "repo-40", "version": 1, "state": "CLEAN", "thread_id": "junit-1"},
            {"op": "commit", "slot_id": "other-slot", "version": 1, "state": "CLEAN"},
            {"op": "commit", "slot_id": "repo-40", "version": 2, "state": "CLEAN"},
            {"op": "read", "slot_id": "repo-40", "version": 2, "state": "CLEAN", "thread_id": "junit-3"},
        ]
        self.assertTrue(oracle.check_craq_versioned_reads(good_events)["ok"])
        self.assertEqual(oracle.check_craq_versioned_reads(good_events + [{"op": "read", "slot_id": "repo-40", "version": 3, "state": "DIRTY"}])["reason"], "DIRTY_READ_OBSERVED")
        self.assertEqual(oracle.check_craq_versioned_reads(good_events + [{"op": "read", "slot_id": "repo-40", "version": 1, "state": "CLEAN"}])["reason"], "STALE_VERSION_READ")
        self.assertEqual(oracle.check_craq_versioned_reads(good_events + [{"op": "commit", "slot_id": "repo-40", "version": 2, "state": "CLEAN"}])["reason"], "NON_MONOTONIC_COMMIT")
        self.assertEqual(oracle.check_craq_versioned_reads([{"op": "commit", "slot_id": "", "version": 1, "state": "CLEAN"}])["reason"], "INVALID_EVENT_SCHEMA")
        self.assertEqual(oracle.check_craq_versioned_reads([{"op": "commit", "slot_id": "repo-40", "version": 1, "state": "UNKNOWN"}])["reason"], "INVALID_EVENT_SCHEMA")
        self.assertEqual(oracle.check_craq_versioned_reads("")["reason"], "INVALID_EVENTS_TYPE")
        self.assertEqual(oracle.check_craq_versioned_reads({})["reason"], "INVALID_EVENTS_TYPE")

    def test_nvme_crossover_and_report_threshold_hardening(self) -> None:
        ok = oracle.evaluate_nvme_crossover(prompt_tokens=16384, cold_prefill_ms=2500.0, warm_restore_ms=400.0)
        self.assertTrue(ok["ok"])
        self.assertEqual(ok["speedup"], 6.25)
        self.assertEqual(oracle.evaluate_nvme_crossover(prompt_tokens=4096, cold_prefill_ms=600.0, warm_restore_ms=100.0)["reason"], "SUB_CROSSOVER_SHORT_PROMPT")
        self.assertEqual(oracle.evaluate_nvme_crossover(prompt_tokens=32768, cold_prefill_ms=1200.0, warm_restore_ms=400.0)["reason"], "BELOW_SPEEDUP_GATE")
        self.assertEqual(oracle.evaluate_nvme_crossover(prompt_tokens=16384, cold_prefill_ms=float("nan"), warm_restore_ms=100.0)["reason"], "INVALID_TIMING")
        self.assertEqual(oracle.evaluate_nvme_crossover(prompt_tokens=16384, cold_prefill_ms=1e308, warm_restore_ms=1e-308)["reason"], "INVALID_TIMING")
        self.assertEqual(oracle.evaluate_nvme_crossover(prompt_tokens=16384, cold_prefill_ms=10**400, warm_restore_ms=1.0)["reason"], "INVALID_TIMING")
        self.assertEqual(oracle.evaluate_nvme_crossover(prompt_tokens=16384, cold_prefill_ms=2500.0, warm_restore_ms=400.0, min_tokens=0)["reason"], "INVALID_THRESHOLD")

        with self.assertRaises(ValueError):
            oracle.evaluate_report({
                "parity": {"cold_token_ids": [1], "warm_token_ids": [1], "cold_selectors": [], "warm_selectors": [], "min_fidelity": 0.0},
                "craq_events": [],
                "crossover": {"prompt_tokens": 16384, "cold_prefill_ms": 2500.0, "warm_restore_ms": 400.0},
            })

        with tempfile.TemporaryDirectory() as td:
            bad_json = Path(td) / "nan.json"
            bad_json.write_text('{"parity":{},"craq_events":[],"crossover":{"warm_restore_ms":NaN}}', encoding="utf-8")
            with self.assertRaises(ValueError):
                oracle._read_regular_json(bad_json)


if __name__ == "__main__":
    unittest.main()
