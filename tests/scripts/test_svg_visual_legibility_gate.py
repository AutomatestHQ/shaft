import io
import os
import stat
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from scripts.ci.svg_visual_legibility_gate import (  # noqa: E402
    ContrastiveSeedLedger,
    clamped_halo_ring_indices,
    main,
    validate_svg_file,
    validate_svg_text,
    wcag_contrast_ratio,
)


class SvgVisualLegibilityGateTest(unittest.TestCase):
    def test_valid_shaft_2tone_svg_passes(self) -> None:
        svg = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64" viewBox="0 0 64 64">'
            '<defs><linearGradient id="c4162a"><stop stop-color="#00335C"/></linearGradient></defs>'
            '<rect width="100%" height="100%" rx="8" fill="url(#c4162a)"/>'
            '<circle cx="32" cy="32" r="16" fill="#005596"/>'
            "</svg>"
        )
        res = validate_svg_text(svg, brand_profile="shaft-2tone")
        self.assertTrue(res.ok, res.findings)

    def test_canonical_shaft_svgs_pass_2tone_gate(self) -> None:
        images_dir = ROOT / "shaft-engine" / "src" / "main" / "resources" / "images"
        for name in (
            "shaft-symbol.svg",
            "shaft-symbol-light.svg",
            "shaft-symbol-dark.svg",
            "shaft-lockup-light.svg",
            "shaft-lockup-dark.svg",
        ):
            res = validate_svg_file(images_dir / name, brand_profile="shaft-2tone")
            self.assertTrue(res.ok, f"{name}: {res.findings}")

    def test_shaft_2tone_rejects_garnet_and_titanium(self) -> None:
        garnet = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64" viewBox="0 0 64 64">'
            '<rect x="4" y="4" width="56" height="56" fill="#C4162A"/>'
            "</svg>"
        )
        res_g = validate_svg_text(garnet, brand_profile="shaft-2tone")
        self.assertFalse(res_g.ok)
        self.assertIn("BRAND_GARNET_FORBIDDEN", [f.code for f in res_g.findings])

        titanium = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64" viewBox="0 0 64 64">'
            '<rect x="4" y="4" width="56" height="56" fill="#52637880"/>'
            "</svg>"
        )
        res_t = validate_svg_text(titanium, brand_profile="shaft-2tone")
        self.assertFalse(res_t.ok)
        self.assertIn("BRAND_TITANIUM_FORBIDDEN", [f.code for f in res_t.findings])

        for payload, code in (
            ('<rect width="10" height="10" fill="rgb(196, 22, 42)"/>', "BRAND_GARNET_FORBIDDEN"),
            ('<rect width="10" height="10" fill="hsl(353, 80%, 43%)"/>', "BRAND_NON_PALETTE"),
            ('<rect width="10" height="10" fill="crimson"/>', "BRAND_NON_PALETTE"),
        ):
            svg = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">{payload}</svg>'
            res = validate_svg_text(svg, brand_profile="shaft-2tone")
            self.assertFalse(res.ok, payload)
            self.assertIn(code, [f.code for f in res.findings], payload)

        with self.assertRaises(ValueError):
            validate_svg_text('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"/>', brand_profile="shaft_2tone")

        chaos_bad = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="5" height="5" fill="#005596"/></svg>'
        self.assertIn("BRAND_SAPPHIRE_FORBIDDEN", [f.code for f in validate_svg_text(chaos_bad, brand_profile="chaos-strict").findings])
        for c_bad in (
            '<rect width="5" height="5" style="fill:#005596 !important"/>',
            '<rect width="5" height="5" style="fill:rgb(0,85,150) !important"/>',
            '<rect width="5" height="5" style="fill:color-mix(in srgb, #005596 100%, #FFFFFF)"/>',
        ):
            res_c = validate_svg_text(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">{c_bad}</svg>', brand_profile="chaos-strict")
            self.assertFalse(res_c.ok, c_bad)
            self.assertIn("BRAND_SAPPHIRE_FORBIDDEN", [f.code for f in res_c.findings], c_bad)

        double_dec = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="5" height="5" fill="#00335C" style="fill:\\\\6e one"/></svg>'
        self.assertIn("BRAND_NON_PALETTE", [f.code for f in validate_svg_text(double_dec, brand_profile="shaft-2tone").findings])
        anim_brand = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><set attributeName="fill" to="#C4162A"/></svg>'
        self.assertIn("BRAND_GARNET_FORBIDDEN", [f.code for f in validate_svg_text(anim_brand, brand_profile="shaft-2tone").findings])

    def test_light_dark_and_transparent_text_contrast(self) -> None:
        svg_ld = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 100">'
            '<text x="20" y="50" font-size="16" fill="light-dark(#00335C, #FFFFFF)">HI</text>'
            "</svg>"
        )
        self.assertIn("SVG_LOW_CONTRAST", [f.code for f in validate_svg_text(svg_ld).findings])

        svg_alpha = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 100">'
            '<text x="20" y="50" font-size="16" fill="#00335C00">GHOST</text>'
            "</svg>"
        )
        res_alpha = validate_svg_text(svg_alpha)
        self.assertFalse(res_alpha.ok)
        self.assertIn("SVG_LOW_ALPHA_TEXT", [f.code for f in res_alpha.findings])

        svg_op = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 100">'
            '<text x="20" y="50" font-size="16" fill="#00335C" opacity="0">GHOST</text>'
            "</svg>"
        )
        self.assertIn("SVG_LOW_ALPHA_TEXT", [f.code for f in validate_svg_text(svg_op).findings])
        with self.assertRaises(ValueError):
            validate_svg_text('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"/>', bg_hex="bogus")

    def test_edge_clipping_detected(self) -> None:
        svg = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" viewBox="0 0 100 100">'
            '<rect x="80" y="10" width="40" height="20" fill="#00335C"/>'
            "</svg>"
        )
        res = validate_svg_text(svg)
        self.assertFalse(res.ok)
        self.assertIn("SVG_EDGE_CLIP", [f.code for f in res.findings])

        scaled_ok = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="240" height="240" viewBox="0 0 240 240">'
            '<g transform="translate(24,24) scale(0.1875)">'
            '<rect x="16" y="16" width="992" height="992" rx="220" fill="#FFFFFF" stroke="#CBD5E1"/>'
            "</g></svg>"
        )
        self.assertTrue(validate_svg_text(scaled_ok, brand_profile="shaft-2tone").ok)

        scaled_clip = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="240" height="240" viewBox="0 0 240 240">'
            '<g transform="translate(100,0) scale(0.2)">'
            '<rect x="0" y="0" width="900" height="200" fill="#00335C"/>'
            "</g></svg>"
        )
        self.assertIn("SVG_EDGE_CLIP", [f.code for f in validate_svg_text(scaled_clip).findings])

        deep = "<g>" * 1500 + "</g>" * 1500
        deep_svg = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">{deep}</svg>'
        self.assertTrue(validate_svg_text(deep_svg).ok)

        nan_svg = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">'
            '<g transform="matrix(1e309,0,0,1,0,0)"><rect x="10" y="0" width="10" height="10" fill="#00335C"/></g>'
            "</svg>"
        )
        self.assertIn("SVG_INVALID_TRANSFORM", [f.code for f in validate_svg_text(nan_svg).findings])

        bad_args = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">'
            '<g transform="translate(10,20,999)"><rect x="0" y="0" width="10" height="10" fill="#00335C"/></g>'
            "</svg>"
        )
        self.assertIn("SVG_INVALID_TRANSFORM", [f.code for f in validate_svg_text(bad_args).findings])

        rot_clip = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">'
            '<g transform="rotate(45 50 50)"><rect x="10" y="10" width="80" height="80" fill="#00335C"/></g>'
            "</svg>"
        )
        self.assertIn("SVG_EDGE_CLIP", [f.code for f in validate_svg_text(rot_clip).findings])

        skew_clip = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">'
            '<g transform="skewX(60)"><rect x="10" y="10" width="80" height="80" fill="#00335C"/></g>'
            "</svg>"
        )
        self.assertIn("SVG_EDGE_CLIP", [f.code for f in validate_svg_text(skew_clip).findings])

        tiny_scaled_text = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">'
            '<g transform="scale(0.01)"><text x="100" y="100" font-size="12" fill="#00335C">HI</text></g>'
            "</svg>"
        )
        self.assertIn("SVG_TEXT_TOO_SMALL", [f.code for f in validate_svg_text(tiny_scaled_text).findings])

    def test_text_under_shape_and_full_canvas_occlusion_detected(self) -> None:
        svg = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100" viewBox="0 0 200 100">'
            '<text x="20" y="50" font-size="16" fill="#00335C">HELLO</text>'
            '<rect x="10" y="30" width="100" height="30" fill="#FFFFFF"/>'
            "</svg>"
        )
        res = validate_svg_text(svg)
        self.assertFalse(res.ok)
        self.assertIn("SVG_TEXT_OCCLUDED", [f.code for f in res.findings])

        full_cover = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100" viewBox="0 0 200 100">'
            '<text x="20" y="50" font-size="16" fill="#00335C">HIDDEN</text>'
            '<rect x="0" y="0" width="200" height="100" fill="#FFFFFF"/>'
            "</svg>"
        )
        res_full = validate_svg_text(full_cover)
        self.assertFalse(res_full.ok)
        self.assertIn("SVG_TEXT_OCCLUDED", [f.code for f in res_full.findings])

    def test_weight_cap_enforced_without_parsing(self) -> None:
        svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><script>alert(1)</script></svg>'
        res = validate_svg_text(svg, max_bytes=10)
        self.assertFalse(res.ok)
        self.assertEqual([f.code for f in res.findings], ["SVG_WEIGHT_EXCEEDED"])

    def test_clamped_halo_ring_does_not_wrap_around(self) -> None:
        coords = clamped_halo_ring_indices(0, 0, height=4, width=4, radius=1)
        self.assertEqual(set(coords), {(0, 1), (1, 0), (1, 1)})
        self.assertNotIn((3, 3), coords)

    def test_wcag_contrast_ratio_exact_black_white(self) -> None:
        self.assertAlmostEqual(wcag_contrast_ratio("#000000", "#FFFFFF"), 21.0, places=2)

    def test_unsafe_svg_and_symlink_and_cli_rejected(self) -> None:
        svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><script>alert(1)</script></svg>'
        res = validate_svg_text(svg)
        self.assertFalse(res.ok)
        self.assertIn("SVG_UNSAFE_TAG", [f.code for f in res.findings])

        style_svg = (
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">'
            '<rect width="10" height="10" style="fill:url(javascript:alert(1))"/>'
            "</svg>"
        )
        res_style = validate_svg_text(style_svg)
        self.assertFalse(res_style.ok)
        self.assertIn("SVG_UNSAFE_URI", [f.code for f in res_style.findings])

        for bad, code in (
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><a href="java&#x09;script:alert(1)"/></svg>', "SVG_UNSAFE_URI"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="5" height="5" style="fill:url(/*x*/javascript:alert(1))"/></svg>', "SVG_UNSAFE_URI"),
            ('<?xml-stylesheet type="text/xsl" href="https://evil.example/x.xsl"?><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"/>', "SVG_UNSAFE_PI"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><set attributeName="href" to="javascript:alert(1)"/></svg>', "SVG_UNSAFE_ANIMATION"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><a href="data:application/xhtml+xml,&lt;html/&gt;"/></svg>', "SVG_UNSAFE_URI"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><style>@im\\\nport "https://evil.example/x.css";</style></svg>', "SVG_UNSAFE_STYLE"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><style>@i\\0mport "https://evil.example/x.css";</style></svg>', "SVG_UNSAFE_STYLE"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="5" height="5" fill="url(javascript:alert(1))"/></svg>', "SVG_UNSAFE_URI"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="5" height="5" filter="url(https://evil.example/f.svg#x)"/></svg>', "SVG_UNSAFE_URI"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><set attributeName="fill" to="url(javascript:alert(1))"/></svg>', "SVG_UNSAFE_URI"),
            ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><set attributeName="style" to="/*x*/fill:url(javascript:alert(1))"/></svg>', "SVG_UNSAFE_URI"),
        ):
            res_bad = validate_svg_text(bad)
            self.assertFalse(res_bad.ok, bad)
            self.assertIn(code, [f.code for f in res_bad.findings], bad)

        if os.name == "posix":
            with tempfile.TemporaryDirectory() as td:
                real_svg = Path(td) / "real.svg"
                real_svg.write_text('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"/>', encoding="utf-8")
                link_svg = Path(td) / "link.svg"
                link_svg.symlink_to(real_svg)
                with self.assertRaises(OSError):
                    validate_svg_file(link_svg)
                buf = io.StringIO()
                with redirect_stdout(buf):
                    rc = main(["--json", str(link_svg)])
                self.assertEqual(rc, 1)
                self.assertIn("SVG_IO_ERROR", buf.getvalue())

    def test_contrastive_seed_ledger_avoids_cliches_and_enforces_0600(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            ledger_path = Path(td) / "seeds.jsonl"
            ledger = ContrastiveSeedLedger(ledger_path)
            r1 = ledger.draw_axis("persona", ["Jane Doe", "Nadia Mansour", "Tarek El-Sayed"])
            r2 = ledger.draw_axis("persona", ["Jane Doe", "Nadia Mansour", "Tarek El-Sayed"])
            self.assertNotEqual(r1["value"], "Jane Doe")
            self.assertNotEqual(r2["value"], "Jane Doe")
            self.assertNotEqual(r1["value"], r2["value"])
            if os.name == "posix":
                self.assertEqual(stat.S_IMODE(ledger_path.stat().st_mode), 0o600)
                self.assertEqual(stat.S_IMODE((Path(td) / "seeds.jsonl.lock").stat().st_mode), 0o600)


if __name__ == "__main__":
    unittest.main()
