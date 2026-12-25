"""Tests for scripts/ci/shaft_skills_eval.py and scripts/ci/shaft_skills_opt.py (#8594)."""
from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def _load(name: str, rel: str):
    spec = importlib.util.spec_from_file_location(name, ROOT / rel)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


skills_eval = _load("shaft_skills_eval", "scripts/ci/shaft_skills_eval.py")
skills_opt = _load("shaft_skills_opt", "scripts/ci/shaft_skills_opt.py")


class ShaftSkillsEvalAndOptTest(unittest.TestCase):
    def test_verify_catalog_sync_and_holdouts_pass_against_live_repo(self) -> None:
        sync = skills_eval.verify_catalog_sync(ROOT)
        self.assertTrue(sync["ok"], sync)
        self.assertEqual(41, sync["routed_count"])
        self.assertGreaterEqual(sync["mcp_tool_count"], 218)
        self.assertEqual(0, skills_eval.main(["--root", str(ROOT), "--verify-catalog-sync"]))
        self.assertEqual(0, skills_eval.main(["--root", str(ROOT), "--validate-holdouts"]))

    def test_grade_code_response_catches_hallucinations_and_legacy_symbols(self) -> None:
        tools = set(skills_eval.load_mcp_tool_index(ROOT))
        holdout = json.loads((ROOT / skills_eval.API_LOCATOR_HOLDOUT_JSON).read_text(encoding="utf-8"))
        for case in holdout["cases"]:
            good = skills_eval.grade_code_response(
                case["good_sample"],
                known_tools=tools,
                required_symbols=case["required_symbols"],
                referenced_tools=case["expected_tools"],
            )
            self.assertTrue(good["ok"], (case["id"], good))
            bad = skills_eval.grade_code_response(
                case["bad_sample"],
                known_tools=tools,
                required_symbols=case["required_symbols"],
                referenced_tools=["nonexistent_tool_xyz"] if case["category"] == "mcp_tool_grounding" else [],
            )
            self.assertFalse(bad["ok"], (case["id"], bad))

    def test_routing_confusion_matrix_and_meter_csv(self) -> None:
        holdout = json.loads((ROOT / skills_eval.ROUTING_HOLDOUT_JSON).read_text(encoding="utf-8"))["cases"]
        self.assertGreaterEqual(len(holdout), 135)
        preds = {c["id"]: c["expected_skill"] for c in holdout}
        perfect = skills_eval.evaluate_routing_predictions(holdout, preds)
        self.assertEqual(1.0, perfect["accuracy"])

        preds[holdout[0]["id"]] = "wrong-skill"
        imperfect = skills_eval.evaluate_routing_predictions(holdout, preds)
        self.assertLess(imperfect["accuracy"], 1.0)
        self.assertEqual(1, len(imperfect["top_confusions"]))

        with tempfile.TemporaryDirectory() as tmp:
            csv_path = skills_eval.write_meter_report_csv(
                [
                    {
                        "task_id": "t1",
                        "model_tier": "compact",
                        "input_tokens": 1200,
                        "cached_tokens": 800,
                        "output_tokens": 180,
                        "cost_usd": 0.0012,
                        "passed": True,
                    }
                ],
                Path(tmp, "meter_report.csv"),
            )
            self.assertTrue(csv_path.is_file())
            self.assertIn("task_id,model_tier", csv_path.read_text(encoding="utf-8"))
            with self.assertRaises(ValueError):
                skills_eval.write_meter_report_csv([], ROOT / "shaft-skills/meter_report.csv", repo_root=ROOT)

    def test_skillopt_ee_te_hda_badevolve_and_loo_ablation(self) -> None:
        mined = skills_opt.mine_doctor_rca_pairs(
            [
                {"cluster_key": "loc-1", "doctor_cause_label": "LOCATOR", "passed": False, "trace_id": "f1"},
                {"cluster_key": "loc-1", "doctor_cause_label": "LOCATOR", "passed": True, "trace_id": "s1"},
                {"cluster_key": "loc-1", "doctor_cause_label": "LOCATOR", "passed": True, "trace_id": "s2"},
                {"cluster_key": "only-fail", "doctor_cause_label": "TIMING", "passed": False, "trace_id": "f2"},
            ]
        )
        self.assertEqual(1, len(mined))
        self.assertEqual(2, len(mined[0]["clean_trace_ids"]))
        self.assertTrue(skills_opt.badevolve_corroboration_gate(mined[0]["clean_trace_ids"])["admitted"])
        self.assertFalse(skills_opt.badevolve_corroboration_gate(["s1"])["admitted"])

        self.assertTrue(
            skills_opt.score_causal_rubric(
                {
                    "failure_mechanism_encoding": 0.9,
                    "actionable_specificity": 0.85,
                    "high_risk_action_blacklist": 0.8,
                }
            )["passed"]
        )
        self.assertFalse(skills_opt.score_causal_rubric({"failure_mechanism_encoding": 0.4})["passed"])
        self.assertFalse(
            skills_opt.score_causal_rubric(
                {
                    "failure_mechanism_encoding": float("nan"),
                    "actionable_specificity": float("inf"),
                    "high_risk_action_blacklist": 0.9,
                }
            )["passed"]
        )

        self.assertFalse(
            skills_opt.score_causal_rubric(
                {
                    "failure_mechanism_encoding": None,
                    "actionable_specificity": "bad",
                    "high_risk_action_blacklist": 0.9,
                }
            )["passed"]
        )

        ee_te = skills_opt.evaluate_ee_te_transfer_matrix(
            {"frontier": 0.90, "compact": 0.80},
            {
                "frontier_ext": {"frontier": 0.92, "compact": 0.78},
                "missing_tier_ext": {"frontier": 0.95},
                "nan_ext": {"frontier": float("nan"), "compact": 0.95},
                "null_ext": {"frontier": None, "compact": 0.95},
                "compact_ext": {"frontier": 0.91, "compact": 0.86},
            },
        )
        self.assertEqual("compact_ext", ee_te["best_extractor"])
        self.assertIn("frontier_ext", ee_te["rejected_negative_transfer"])
        self.assertIn("missing_tier_ext", ee_te["rejected_negative_transfer"])
        self.assertIn("nan_ext", ee_te["rejected_negative_transfer"])
        self.assertIn("null_ext", ee_te["rejected_negative_transfer"])
        null_base = skills_opt.evaluate_ee_te_transfer_matrix(
            {"frontier": None, "compact": 0.80},
            {"compact_ext": {"frontier": 0.91, "compact": 0.86}},
        )
        self.assertIsNone(null_base["best_extractor"])
        self.assertIn("compact_ext", null_base["rejected_negative_transfer"])

        diff = skills_opt.autosaddler_four_way_diff(
            {"c1": False, "c2": True, "c3": True},
            {"c1": True, "c2": True, "c3": False},
        )
        self.assertFalse(diff["gate_no_regression"])
        self.assertEqual(["c1"], diff["buckets"]["fixed"])
        self.assertEqual(["c3"], diff["buckets"]["regressed"])

        self.assertEqual("router", skills_opt.attribute_fault_plane({"chosen_skill": "a", "expected_skill": "b"}))
        self.assertEqual(
            "shaft_code_explore",
            skills_opt.attribute_fault_plane({"chosen_skill": "a", "expected_skill": "a", "explore_context_hit": False}),
        )
        self.assertEqual(
            "specialist_card",
            skills_opt.attribute_fault_plane({"chosen_skill": "a", "expected_skill": "a", "explore_context_hit": True}),
        )

        kept = skills_opt.loo_ablation_prune(["helpful", "redundant"], lambda es: 1.0 if "helpful" in es else 0.5)
        self.assertEqual(["helpful"], kept)

        with tempfile.TemporaryDirectory() as tmp:
            rej_file = Path(tmp, "rejected-edits.jsonl")
            cand = [{"diff": "bad hunk"}, {"diff": "good hunk"}]
            first = skills_opt.filter_rejected_edits(cand, rej_file)
            rej_file.write_text(json.dumps({"edit_sha256": first[0]["edit_sha256"]}) + "\n", encoding="utf-8")
            filtered = skills_opt.filter_rejected_edits(cand, rej_file)
            self.assertEqual(1, len(filtered))
            self.assertEqual("good hunk", filtered[0]["diff"])


if __name__ == "__main__":
    unittest.main()
