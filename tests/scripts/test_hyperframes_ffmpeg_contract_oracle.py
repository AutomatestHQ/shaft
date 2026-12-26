from __future__ import annotations

import math
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts" / "ci"))

from hyperframes_ffmpeg_contract_oracle import (  # noqa: E402
    IEEE754_MS_SAFE_MAX_SECONDS,
    audit_animation_map,
    lint_html_timeline_determinism,
    prove_ffmpeg_edit_contract,
)


class HyperframesFfmpegContractOracleTests(unittest.TestCase):
    def test_lints_html_determinism_and_lazy_images(self) -> None:
        bad = (
            '<img src="hero.png" loading="lazy">'
            "<script>const x = Math.random(); const t = Date.now(); gsap.timeline({repeat: -1});</script>"
        )
        res = lint_html_timeline_determinism(bad)
        self.assertFalse(res["ok"])
        self.assertIn("NONDETERMINISTIC_MATH_RANDOM", res["errors"])
        self.assertIn("NONDETERMINISTIC_WALL_CLOCK", res["errors"])
        self.assertIn("INFINITE_REPEAT_BREAKS_CAPTURE", res["errors"])
        self.assertIn("LAZY_IMG_BLOCKS_VIDEO_CAPTURE", res["errors"])
        self.assertIn("TIMELINE_NOT_STARTED_PAUSED", res["errors"])

        unquoted_lazy = '<img src="a.png" loading=lazy><script>gsap.timeline({ paused: trueish });</script>'
        res_unquoted = lint_html_timeline_determinism(unquoted_lazy)
        self.assertIn("LAZY_IMG_BLOCKS_VIDEO_CAPTURE", res_unquoted["errors"])
        self.assertIn("TIMELINE_NOT_STARTED_PAUSED", res_unquoted["errors"])

        gt_in_alt = '<img alt="a > b" loading=" lazy "><script>// paused: true\nconst other = { paused: true }; gsap.timeline({});</script>'
        res_gt = lint_html_timeline_determinism(gt_in_alt)
        self.assertIn("LAZY_IMG_BLOCKS_VIDEO_CAPTURE", res_gt["errors"])
        self.assertIn("TIMELINE_NOT_STARTED_PAUSED", res_gt["errors"])

        good = "<p>Don't break</p><img src=\"hero.png\"><script>const tl = gsap.timeline({ onComplete: fn(), paused: true, repeat: 2 });</script>"
        self.assertTrue(lint_html_timeline_determinism(good)["ok"])

        commented_bad = '<script>/* Math.random() Date.now() repeat: -1 */ const s = "Math.random()"; gsap.timeline({ paused: true });</script>'
        self.assertTrue(lint_html_timeline_determinism(commented_bad)["ok"])

        second_unpaused = "<script>gsap.timeline({ paused: true }); gsap.timeline({});</script>"
        self.assertIn("TIMELINE_NOT_STARTED_PAUSED", lint_html_timeline_determinism(second_unpaused)["errors"])

        overridden_paused = "<script>gsap.timeline({ paused: true, paused: false });</script>"
        self.assertIn("TIMELINE_NOT_STARTED_PAUSED", lint_html_timeline_determinism(overridden_paused)["errors"])

        unclosed_block = "<script>" + ("/*" * 1000) + "gsap.timeline({ paused: true });</script>"
        self.assertIn("TIMELINE_NOT_STARTED_PAUSED", lint_html_timeline_determinism(unclosed_block)["errors"])

    def test_animation_map_detects_dead_zones_collisions_and_exempts_captions(self) -> None:
        report = audit_animation_map(
            composition_width=1080,
            composition_height=1920,
            duration_sec=4.0,
            tweens=[
                {"id": "card1", "track_kind": "visual", "start_sec": 0.0, "end_sec": 1.0, "bbox": {"x": 100, "y": 200, "w": 400, "h": 300}},
                {"id": "cap1", "track_kind": "captions", "start_sec": 0.1, "end_sec": 0.2, "bbox": {"x": 120, "y": 220, "w": 300, "h": 100}},
                {"id": "card2", "track_kind": "visual", "start_sec": 2.5, "end_sec": 3.8, "bbox": {"x": 900, "y": 200, "w": 300, "h": 300}},
            ],
        )
        self.assertFalse(report["ok"])
        flag_names = [f["flag"] for f in report["flags"]]
        self.assertIn("dead-zone", flag_names)
        self.assertIn("offscreen", flag_names)
        self.assertNotIn("paced-fast", flag_names)
        self.assertNotIn("collision", flag_names)

    def test_animation_map_flags_pacing_collision_trailing_dead_zone_and_invalid_range(self) -> None:
        report = audit_animation_map(
            composition_width=1080,
            composition_height=1920,
            duration_sec=6.0,
            tweens=[
                {"id": "fast", "start_sec": 0.0, "end_sec": 0.1, "bbox": {"x": 10, "y": 10, "w": 200, "h": 200}},
                {"id": "slow", "start_sec": 0.05, "end_sec": 3.0, "bbox": {"x": 50, "y": 50, "w": 200, "h": 200}},
                {"id": "bad", "start_sec": 2.0, "end_sec": 1.0},
                {"id": "zero_box", "start_sec": 3.0, "end_sec": 4.0, "bbox": {"x": 10, "y": 10, "w": 0, "h": 50}},
            ],
        )
        flag_names = [f["flag"] for f in report["flags"]]
        self.assertIn("paced-fast", flag_names)
        self.assertIn("paced-slow", flag_names)
        self.assertIn("collision", flag_names)
        self.assertIn("invalid-range", flag_names)
        self.assertIn("offscreen", flag_names)
        self.assertIn("dead-zone", flag_names)

        clean = audit_animation_map(
            composition_width=1080,
            composition_height=1920,
            duration_sec=2.0,
            tweens=[
                {"id": "a", "start_sec": 0.0, "end_sec": 1.0, "bbox": {"x": 0, "y": 0, "w": 500, "h": 500}},
                {"id": "b", "start_sec": 1.0, "end_sec": 2.0, "bbox": {"x": 500, "y": 0, "w": 500, "h": 500}},
            ],
        )
        self.assertTrue(clean["ok"])

        nan_sort = audit_animation_map(
            composition_width=1080,
            composition_height=1920,
            duration_sec=2.0,
            tweens=[
                {"id": "x1", "start_sec": 0.0, "end_sec": 1.5, "bbox": {"x": 0, "y": 0, "w": 200, "h": 200}},
                {"id": "bad_nan", "start_sec": math.nan, "end_sec": 1.0},
                {"id": "x2", "start_sec": 0.5, "end_sec": 1.8, "bbox": {"x": 100, "y": 100, "w": 200, "h": 200}},
                {"id": "bad_bool", "start_sec": True, "end_sec": 1.0},
                {"id": "past_end", "start_sec": 1.0, "end_sec": 3.0},
            ],
        )
        nan_flags = [f["flag"] for f in nan_sort["flags"]]
        self.assertIn("invalid-range", nan_flags)
        self.assertIn("collision", nan_flags)

        bad_dur = audit_animation_map(
            composition_width=1080, composition_height=1920, duration_sec=-1.0, tweens=[]
        )
        self.assertFalse(bad_dur["ok"])
        self.assertEqual(bad_dur["flags"][0]["flag"], "invalid-duration")

        bad_canvas = audit_animation_map(
            composition_width=0, composition_height=1920, duration_sec=2.0, tweens=[]
        )
        self.assertFalse(bad_canvas["ok"])
        self.assertEqual(bad_canvas["flags"][0]["flag"], "invalid-canvas")

    def test_ffmpeg_prove_enforces_ieee754_ms_ceiling_and_structured_failure_docs(self) -> None:
        over = prove_ffmpeg_edit_contract({"fps": 30, "start_sec": IEEE754_MS_SAFE_MAX_SECONDS + 1000.0})
        self.assertFalse(over["ok"])
        self.assertEqual(over["kind"], "input")
        self.assertEqual(over["code"], "TIME_OUT_OF_IEEE754_MS_BOUNDS")

        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 0.0001, "duration_sec": 5.0})["code"], "FPS_BELOW_SAFE_FLOOR")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": True})["code"], "FPS_BELOW_SAFE_FLOOR")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "start_sec": ""})["code"], "EMPTY_OR_NONNUMERIC_TIME")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "start_sec": True})["code"], "EMPTY_OR_NONNUMERIC_TIME")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "start_sec": math.nan})["code"], "TIME_OUT_OF_IEEE754_MS_BOUNDS")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "start_sec": 5.0, "end_sec": 5.0})["code"], "INVALID_TIME_RANGE")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "duration_sec": 0.0005})["code"], "SUB_MILLISECOND_DURATION")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "width": 0, "height": 1920})["code"], "ODD_OR_ZERO_FRAME_DIMENSIONS")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "width": 1081, "height": 1920})["code"], "ODD_OR_ZERO_FRAME_DIMENSIONS")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "width": True, "height": 1920})["code"], "ODD_OR_ZERO_FRAME_DIMENSIONS")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "width": "1080", "height": 1920})["code"], "ODD_OR_ZERO_FRAME_DIMENSIONS")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 10**400})["code"], "FPS_BELOW_SAFE_FLOOR")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 1e300})["code"], "FPS_BELOW_SAFE_FLOOR")
        self.assertEqual(
            prove_ffmpeg_edit_contract({"fps": 30, "start_sec": IEEE754_MS_SAFE_MAX_SECONDS - 10.0, "duration_sec": 100.0})["code"],
            "TIME_OUT_OF_IEEE754_MS_BOUNDS",
        )
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "end_sec": 0.0})["code"], "INVALID_TIME_RANGE")
        self.assertEqual(
            prove_ffmpeg_edit_contract({"fps": 30, "start_sec": 1.0, "end_sec": 5.0, "duration_sec": 2.0})["code"],
            "INVALID_TIME_RANGE",
        )
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 0.5, "duration_sec": 0.001})["code"], "SUB_FRAME_DURATION")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "end_sec": 2.0, "duration_sec": 5.0})["code"], "INVALID_TIME_RANGE")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 30, "end_sec": 0.0005})["code"], "SUB_MILLISECOND_DURATION")
        self.assertEqual(prove_ffmpeg_edit_contract({"fps": 0.5, "end_sec": 0.001})["code"], "SUB_FRAME_DURATION")
        self.assertTrue(
            prove_ffmpeg_edit_contract(
                {"fps": 30, "start_sec": IEEE754_MS_SAFE_MAX_SECONDS - 10.0, "end_sec": IEEE754_MS_SAFE_MAX_SECONDS, "duration_sec": 10.0}
            )["ok"]
        )

        ok = prove_ffmpeg_edit_contract({"fps": 30, "start_sec": 0.0, "duration_sec": 45.0, "width": 1080, "height": 1920})
        self.assertTrue(ok["ok"])
        self.assertTrue(ok["proven_output"]["single_pass_fused"])


if __name__ == "__main__":
    unittest.main()
