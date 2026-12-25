import json
import sys
import tempfile
import unittest
from pathlib import Path

_BENCH_ROOT = Path(__file__).resolve().parents[1]
if str(_BENCH_ROOT) not in sys.path:
    sys.path.insert(0, str(_BENCH_ROOT))

from corpus.loader import load_corpus
from isolation.cache import ContentAddressedEvalCache, compute_cache_key
from isolation.db_split import (
    DEFAULT_TEST_DB,
    DEFAULT_TRAIN_DB,
    DbContaminationError,
    select_db_for_mode,
    verify_train_test_isolation,
)


class IsolationAndCacheTest(unittest.TestCase):
    def test_default_train_and_test_dbs_are_strictly_disjoint_and_cover_corpus(self) -> None:
        report = verify_train_test_isolation(DEFAULT_TRAIN_DB, DEFAULT_TEST_DB)
        self.assertTrue(report.disjoint)
        self.assertEqual(10, report.train_count)
        self.assertEqual(20, report.test_count)
        self.assertEqual(0, report.to_schema_dict()["overlap_count"])

        # Verify every scenario in scenarios-30.json is assigned to its matching split DB.
        train_data = json.loads(DEFAULT_TRAIN_DB.read_text(encoding="utf-8"))
        test_data = json.loads(DEFAULT_TEST_DB.read_text(encoding="utf-8"))
        train_ids = {ep["scenario_id"] for ep in train_data["episodes"]}
        test_ids = {ep["scenario_id"] for ep in test_data["episodes"]}
        corpus = load_corpus()
        corpus_train = {s["id"] for s in corpus["scenarios"] if s["split"] == "train"}
        corpus_test = {s["id"] for s in corpus["scenarios"] if s["split"] == "test"}
        self.assertEqual(corpus_train, train_ids)
        self.assertEqual(corpus_test, test_ids)

        self.assertEqual(DEFAULT_TRAIN_DB.resolve(), select_db_for_mode("dicl"))
        self.assertEqual(DEFAULT_TEST_DB.resolve(), select_db_for_mode("eval"))

    def test_db_isolation_fails_closed_on_overlap_or_aliasing(self) -> None:
        with self.assertRaises(DbContaminationError):
            verify_train_test_isolation(DEFAULT_TRAIN_DB, DEFAULT_TRAIN_DB)

        with tempfile.TemporaryDirectory() as tmp:
            train_path = Path(tmp) / "runtime.json"
            test_path = Path(tmp) / "test" / "runtime.json"
            test_path.parent.mkdir(parents=True)
            train_path.write_text(
                json.dumps(
                    {
                        "db_role": "train",
                        "gateway_namespace": "ns-train",
                        "episodes": [{"episode_id": "e1", "scenario_id": "WEB-01", "split": "train"}],
                    }
                ),
                encoding="utf-8",
            )
            test_path.write_text(
                json.dumps(
                    {
                        "db_role": "test",
                        "gateway_namespace": "ns-test",
                        "episodes": [{"episode_id": "e2", "scenario_id": "WEB-01", "split": "test"}],
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(DbContaminationError):
                verify_train_test_isolation(train_path, test_path)

    def test_content_addressed_cache_zero_provider_calls_on_rerun_and_skips_errors_empty(self) -> None:
        now = [1_000_000.0]
        with tempfile.TemporaryDirectory() as tmp:
            cache_a = ContentAddressedEvalCache(Path(tmp), shard="shard-a", ttl_seconds=60, clock=lambda: now[0])
            cache_b = ContentAddressedEvalCache(Path(tmp), shard="shard-b", ttl_seconds=60, clock=lambda: now[0])

            calls = {"count": 0}

            def provider_ok() -> dict:
                calls["count"] += 1
                return {"output": "verified-ok"}

            resp1, hit1 = cache_a.get_or_compute(provider="shaft", request={"id": "WEB-01"}, compute=provider_ok)
            resp2, hit2 = cache_a.get_or_compute(provider="shaft", request={"id": "WEB-01"}, compute=provider_ok)
            self.assertFalse(hit1)
            self.assertTrue(hit2)
            self.assertEqual(1, calls["count"])
            self.assertEqual(resp1, resp2)

            # Separate shard does not share cache directory.
            _, hit_b = cache_b.get_or_compute(provider="shaft", request={"id": "WEB-01"}, compute=provider_ok)
            self.assertFalse(hit_b)
            self.assertEqual(2, calls["count"])

            # Errors and empty responses are NEVER cached.
            err_calls = {"count": 0}

            def provider_err() -> dict:
                err_calls["count"] += 1
                return {"error": "rate_limited", "output": ""}

            cache_a.get_or_compute(provider="shaft", request={"id": "ERR-1"}, compute=provider_err)
            cache_a.get_or_compute(provider="shaft", request={"id": "ERR-1"}, compute=provider_err)
            self.assertEqual(2, err_calls["count"])

            empty_calls = {"count": 0}

            def provider_empty() -> dict:
                empty_calls["count"] += 1
                return {"output": "   "}

            cache_a.get_or_compute(provider="shaft", request={"id": "EMPTY-1"}, compute=provider_empty)
            cache_a.get_or_compute(provider="shaft", request={"id": "EMPTY-1"}, compute=provider_empty)
            self.assertEqual(2, empty_calls["count"])

            # TTL expiry invalidates stale cache entry.
            now[0] += 61.0
            _, hit_after_ttl = cache_a.get_or_compute(provider="shaft", request={"id": "WEB-01"}, compute=provider_ok)
            self.assertFalse(hit_after_ttl)

            # Distinct repeat_index produces distinct SHA-256 cache key.
            k0 = compute_cache_key(provider="shaft", request={"id": "WEB-01"}, repeat_index=0)
            k1 = compute_cache_key(provider="shaft", request={"id": "WEB-01"}, repeat_index=1)
            self.assertNotEqual(k0, k1)

    def test_cache_rejects_traversal_keys_and_handles_corrupt_entries(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cache = ContentAddressedEvalCache(Path(tmp), shard="shard-sec")
            for bad_key in ("../../escaped", "/etc/passwd", "not-hex", "A" * 64, "0" * 63):
                with self.assertRaises(ValueError):
                    cache.get(bad_key)
                with self.assertRaises(ValueError):
                    cache.put(bad_key, {"output": "ok"})

            valid_key = compute_cache_key(provider="shaft", request={"id": "CORRUPT"})
            entry_path = cache.shard_dir / valid_key[:2] / f"{valid_key}.json"
            entry_path.parent.mkdir(parents=True, exist_ok=True)
            for payload in (
                "[]",
                '{"created_at": "bad", "response": {"output": "x"}}',
                '{"created_at": NaN, "response": {"output": "x"}}',
                '{"created_at": Infinity, "response": {"output": "x"}}',
                "{invalid-json",
            ):
                entry_path.write_text(payload, encoding="utf-8")
                self.assertIsNone(cache.get(valid_key))

    def test_db_isolation_validates_schema_and_select_db_for_mode_enforces_split(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            train_path = Path(tmp) / "runtime.json"
            test_path = Path(tmp) / "test" / "runtime.json"
            test_path.parent.mkdir(parents=True)

            # Empty gateway_namespace must fail closed.
            train_path.write_text(
                json.dumps(
                    {
                        "db_role": "train",
                        "gateway_namespace": "   ",
                        "episodes": [{"episode_id": "e1", "scenario_id": "WEB-01", "split": "train"}],
                    }
                ),
                encoding="utf-8",
            )
            test_path.write_text(
                json.dumps(
                    {
                        "db_role": "test",
                        "gateway_namespace": "ns-test",
                        "episodes": [{"episode_id": "e2", "scenario_id": "WEB-06", "split": "test"}],
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(DbContaminationError):
                verify_train_test_isolation(train_path, test_path)

            # Corrupt JSON wraps into DbContaminationError.
            train_path.write_text("{corrupt", encoding="utf-8")
            with self.assertRaises(DbContaminationError):
                verify_train_test_isolation(train_path, test_path)

            # select_db_for_mode must reject overlapping train/test DBs.
            train_path.write_text(
                json.dumps(
                    {
                        "db_role": "train",
                        "gateway_namespace": "ns-train",
                        "episodes": [{"episode_id": "e1", "scenario_id": "WEB-06", "split": "train"}],
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(DbContaminationError):
                select_db_for_mode("eval", train_path, test_path)


if __name__ == "__main__":
    unittest.main()
