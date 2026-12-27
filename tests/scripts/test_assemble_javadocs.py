import tempfile
import unittest
from pathlib import Path

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci.assemble_javadocs import MODULES, assemble_javadocs, reactor_java_modules


class AssembleJavadocsTest(unittest.TestCase):
    def test_module_inventory_covers_every_java_bearing_reactor_module(self):
        root = Path(__file__).resolve().parents[2]

        self.assertEqual(set(MODULES), set(reactor_java_modules(root)))

    def test_assembles_all_module_sites_with_navigation(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / "pom.xml").write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                "<modelVersion>4.0.0</modelVersion><version>1.2.3</version></project>",
                encoding="utf-8",
            )
            for module in MODULES:
                source = root / module / "target" / "reports" / "apidocs"
                source.mkdir(parents=True)
                (source / "index.html").write_text(module, encoding="utf-8")
            generator = root / "shaft-engine" / "src" / "main" / "javadoc" / "resources"
            generator.mkdir(parents=True)
            (generator / "index.html").write_text("generator", encoding="utf-8")
            fonts = root / "shaft-engine" / "src" / "main" / "resources" / "fonts"
            fonts.mkdir(parents=True)
            for name in (
                "CaliberDisplay-Bold.woff2",
                "CaliberDisplay-SemiBold.woff2",
                "CaliberText-Medium.woff2",
                "CaliberText-Regular.woff2",
            ):
                (fonts / name).write_bytes(b"wOF2")

            destination = assemble_javadocs(root)

            index = (destination / "index.html").read_text(encoding="utf-8")
            self.assertIn("SHAFT 1.2.3 JavaDocs", index)
            self.assertIn('data-geometry="caliber-v1"', index)
            self.assertIn("CaliberDisplay-Bold.woff2", index)
            self.assertIn("font-weight:700", index)
            self.assertIn("CaliberDisplay-SemiBold.woff2", index)
            self.assertIn("CaliberText-Medium.woff2", index)
            self.assertIn("CaliberText-Regular.woff2", index)
            self.assertIn("#00335C", index)
            self.assertIn("#005596", index)
            self.assertIn("data:image/svg+xml", index)
            for forbidden in ("#484848", "#C4162A", "#FF3B4D", "#06080D", "#10141C"):
                self.assertNotIn(forbidden, index.upper())
            for module in MODULES:
                self.assertIn(f'{module}/index.html', index)
                self.assertEqual((destination / module / "index.html").read_text(encoding="utf-8"), module)
            self.assertEqual(
                (destination / "shaft-engine" / "resources" / "index.html").read_text(encoding="utf-8"),
                "generator",
            )
            for name in (
                "CaliberDisplay-Bold.woff2",
                "CaliberDisplay-SemiBold.woff2",
                "CaliberText-Medium.woff2",
                "CaliberText-Regular.woff2",
            ):
                copied_font = destination / "shaft-engine" / "resources" / "fonts" / name
                self.assertTrue(copied_font.is_file(), f"Missing copied font: {copied_font}")
                self.assertEqual(copied_font.read_bytes(), b"wOF2")

    def test_rejects_missing_module_javadocs(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            with self.assertRaisesRegex(FileNotFoundError, "shaft-engine"):
                assemble_javadocs(root)


if __name__ == "__main__":
    unittest.main()
