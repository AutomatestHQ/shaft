import copy
import json
import sys
import unittest
from pathlib import Path

try:
    import yaml  # type: ignore[import-untyped]
except ImportError:  # pragma: no cover - stdlib fallback for minimal images
    yaml = None

_BENCH_ROOT = Path(__file__).resolve().parents[1]
if str(_BENCH_ROOT) not in sys.path:
    sys.path.insert(0, str(_BENCH_ROOT))

from corpus.loader import filter_scenarios, load_corpus, validate_corpus
from schema.validator import load_schema, validate_results_document


class SchemaCorpusAndComposeTest(unittest.TestCase):
    def test_sample_synthetic_fixture_validates_against_schema_v1(self) -> None:
        schema = load_schema()
        self.assertEqual("https://json-schema.org/draft/2020-12/schema", schema["$schema"])
        sample = json.loads((_BENCH_ROOT / "schema" / "sample-results-synthetic.json").read_text(encoding="utf-8"))
        self.assertEqual("synthetic_fixture", sample["data_origin"])
        self.assertEqual([], validate_results_document(sample, schema))

    def test_validator_rejects_missing_disclaimer_bad_spdx_or_inverted_percentiles(self) -> None:
        sample = json.loads((_BENCH_ROOT / "schema" / "sample-results-synthetic.json").read_text(encoding="utf-8"))

        no_disclaimer = copy.deepcopy(sample)
        no_disclaimer.pop("disclaimer", None)
        self.assertTrue(validate_results_document(no_disclaimer))

        bad_spdx = copy.deepcopy(sample)
        bad_spdx["contenders"][0]["spdx_license"] = "GPL-3.0-only"
        self.assertTrue(validate_results_document(bad_spdx))

        inverted_latency = copy.deepcopy(sample)
        inverted_latency["contenders"][0]["p95_ms"] = 100.0
        inverted_latency["contenders"][0]["p50_ms"] = 500.0
        self.assertTrue(validate_results_document(inverted_latency))

        blank_disclaimer = copy.deepcopy(sample)
        blank_disclaimer["disclaimer"] = "   "
        self.assertTrue(validate_results_document(blank_disclaimer))

        synthetic_conclusive = copy.deepcopy(sample)
        synthetic_conclusive["status"] = "CONCLUSIVE"
        self.assertTrue(validate_results_document(synthetic_conclusive))

        nan_metric = copy.deepcopy(sample)
        nan_metric["contenders"][0]["p50_ms"] = float("nan")
        self.assertTrue(validate_results_document(nan_metric))

        inf_metric = copy.deepcopy(sample)
        inf_metric["contenders"][0]["p95_ms"] = float("inf")
        self.assertTrue(validate_results_document(inf_metric))

        contaminated_conclusive = copy.deepcopy(sample)
        contaminated_conclusive["data_origin"] = "measured"
        contaminated_conclusive["status"] = "CONCLUSIVE"
        contaminated_conclusive["db_isolation"]["disjoint"] = False
        contaminated_conclusive["db_isolation"]["overlap_count"] = 1
        self.assertTrue(validate_results_document(contaminated_conclusive))

    def test_sample_fixture_splits_align_with_corpus(self) -> None:
        corpus = load_corpus()
        split_by_id = {s["id"]: s["split"] for s in corpus["scenarios"]}
        sample = json.loads((_BENCH_ROOT / "schema" / "sample-results-synthetic.json").read_text(encoding="utf-8"))
        for entry in sample["scenarios"]:
            self.assertEqual(split_by_id[entry["id"]], entry["split"], msg=f"split mismatch for {entry['id']}")

    def test_corpus_has_exact_30_scenarios_and_d1_to_d6_coverage(self) -> None:
        corpus = load_corpus()
        self.assertEqual([], validate_corpus(corpus))
        self.assertEqual(15, len(filter_scenarios(corpus, suite="web")))
        self.assertEqual(10, len(filter_scenarios(corpus, suite="hybrid")))
        self.assertEqual(5, len(filter_scenarios(corpus, suite="fullstack")))
        self.assertEqual(30, len(filter_scenarios(corpus, suite="all")))

        d6_tasks = [s for s in corpus["scenarios"] if s["drift_id"] == "D6"]
        self.assertGreaterEqual(len(d6_tasks), 3)
        self.assertTrue(all(s["negative_oracle"] is True for s in d6_tasks))

    def test_docker_compose_is_valid_yaml_with_bench_and_runner_services(self) -> None:
        raw = (_BENCH_ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        if yaml is not None:
            compose = yaml.safe_load(raw)
            self.assertIn("services", compose)
            self.assertIn("bench", compose["services"])
            self.assertIn("bench-runner", compose["services"])
            self.assertEqual("eclipse-temurin:25-jdk", compose["services"]["bench"]["image"])
            self.assertEqual(["runner"], compose["services"]["bench-runner"]["profiles"])
        else:
            self.assertIn("services:", raw)
            self.assertIn("bench:", raw)
            self.assertIn("bench-runner:", raw)
            self.assertIn("eclipse-temurin:25-jdk", raw)


if __name__ == "__main__":
    unittest.main()
