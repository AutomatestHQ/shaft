#!/usr/bin/env python3
"""Assemble one publishable JavaDocs site from every Java-bearing SHAFT module."""

from __future__ import annotations

import html
import shutil
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
MODULES = {
    "shaft-infrastructure": "Batteries-included setup contracts",
    "shaft-engine": "Core engine",
    "shaft-pilot-core": "SHAFT Pilot contracts and security",
    "shaft-capture": "Deterministic browser capture model",
    "shaft-capture-proxy": "API capture proxy integration",
    "shaft-doctor": "Offline deterministic failure diagnosis",
    "shaft-ai": "Optional direct AI providers",
    "shaft-heal": "Deterministic explainable element recovery",
    "shaft-browserstack": "BrowserStack integration",
    "shaft-video": "Desktop video integration",
    "shaft-visual": "Visual processing integration",
    "shaft-ui-match": "CPU-only UI document matching",
    "shaft-ocr": "Local OCR processing integration",
    "shaft-sikulix": "SikuliX desktop automation",
    "shaft-mcp": "Model Context Protocol server",
    "shaft-dashboard": "SHAFT dashboard",
    "shaft-dashboard-maven-plugin": "SHAFT dashboard Maven plugin",
    "shaft-cli": "SHAFT command-line tools",
    "report-aggregate": "Aggregated SHAFT test reports",
}


def reactor_java_modules(root: Path = ROOT) -> list[str]:
    """Return reactor modules that contain production Java sources."""
    modules = ET.parse(root / "pom.xml").getroot().findall("m:modules/m:module", namespaces=NS)  # nosec B314 - repository-local Maven metadata
    return [
        module.text.strip()
        for module in modules
        if module.text and list((root / module.text.strip() / "src" / "main" / "java").rglob("*.java"))
    ]


def project_version(root: Path = ROOT) -> str:
    value = ET.parse(root / "pom.xml").getroot().findtext("m:version", namespaces=NS)
    if not value:
        raise ValueError("root pom.xml does not declare a project version")
    return value.strip()


def assemble_javadocs(root: Path = ROOT, destination: Path | None = None) -> Path:
    destination = destination or root / "target" / "javadocs"
    sources = {
        module: root / module / "target" / "reports" / "apidocs"
        for module in MODULES
    }
    missing = [str(source / "index.html") for source in sources.values() if not (source / "index.html").is_file()]
    if missing:
        raise FileNotFoundError("missing module JavaDocs: " + ", ".join(missing))

    if destination.exists():
        shutil.rmtree(destination)
    destination.mkdir(parents=True)

    links = []
    for module, label in MODULES.items():
        shutil.copytree(sources[module], destination / module)
        links.append(f'<li><a href="{module}/index.html">{html.escape(label)}</a></li>')

    generator_resources = root / "shaft-engine" / "src" / "main" / "javadoc" / "resources"
    if generator_resources.is_dir():
        shutil.copytree(
            generator_resources,
            destination / "shaft-engine" / "resources",
            dirs_exist_ok=True,
        )

    fonts_src = root / "shaft-engine" / "src" / "main" / "resources" / "fonts"
    font_face_css = ""
    if fonts_src.is_dir():
        shutil.copytree(
            fonts_src,
            destination / "shaft-engine" / "resources" / "fonts",
            dirs_exist_ok=True,
        )
        font_face_css = (
            "@font-face{font-family:'Caliber Display';src:url('shaft-engine/resources/fonts/CaliberDisplay-Bold.woff2') format('woff2');font-weight:700;font-style:normal;font-display:swap;}"
            "@font-face{font-family:'Caliber Display';src:url('shaft-engine/resources/fonts/CaliberDisplay-SemiBold.woff2') format('woff2');font-weight:600;font-style:normal;font-display:swap;}"
            "@font-face{font-family:'Caliber Text';src:url('shaft-engine/resources/fonts/CaliberText-Medium.woff2') format('woff2');font-weight:500;font-style:normal;font-display:swap;}"
            "@font-face{font-family:'Caliber Text';src:url('shaft-engine/resources/fonts/CaliberText-Regular.woff2') format('woff2');font-weight:400;font-style:normal;font-display:swap;}"
        )

    version = html.escape(project_version(root))
    favicon_uri = (
        "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 32 32'%3E"
        "%3Crect width='32' height='32' rx='7.5' fill='%23FFFFFF' stroke='%23CBD5E1' stroke-width='1'/%3E"
        "%3Cg transform='scale(0.03125)'%3E"
        "%3Cpath fill='%2300335C' d='M 288 256 L 368 176 H 748 L 840 268 V 356 H 696 V 316 H 392 Z'/%3E"
        "%3Cpath fill='%2300335C' d='M 736 768 L 656 848 H 276 L 184 756 V 668 H 328 V 708 H 632 Z'/%3E"
        "%3Cpath fill='%23005596' d='M 184 352 L 256 280 L 840 618 V 672 L 768 744 L 184 406 Z'/%3E"
        "%3C/g%3E%3C/svg%3E"
    )
    emblem_svg = (
        '<svg xmlns="http://www.w3.org/2000/svg" width="44" height="44" viewBox="0 0 1024 1024" '
        'data-geometry="caliber-v1" data-product="shaft" role="img" aria-label="SHAFT Engine">'
        '<rect width="1024" height="1024" rx="220" fill="#FFFFFF"/>'
        '<path fill="#00335C" d="M 288 256 L 368 176 H 748 L 840 268 V 356 H 696 V 316 H 392 Z"/>'
        '<path fill="#00335C" d="M 736 768 L 656 848 H 276 L 184 756 V 668 H 328 V 708 H 632 Z"/>'
        '<path fill="#005596" d="M 184 352 L 256 280 L 840 618 V 672 L 768 744 L 184 406 Z"/>'
        "</svg>"
    )
    (destination / "index.html").write_text(
        "<!doctype html>\n"
        '<html lang="en"><head><meta charset="utf-8">'
        '<meta name="viewport" content="width=device-width,initial-scale=1">'
        f'<link rel="icon" type="image/svg+xml" href="{favicon_uri}">'
        f"<title>SHAFT {version} JavaDocs</title>"
        "<style>"
        f"{font_face_css}"
        "body{margin:0;font-family:'Caliber Text','Lato','Inter',-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;font-synthesis:none;background:#FFFFFF;color:#0F172A;}"
        "h1,h2,h3{font-family:'Caliber Display','Roboto Slab',-apple-system,BlinkMacSystemFont,sans-serif;}"
        "header{background:#00335C;color:#FFFFFF;padding:20px 24px;display:flex;align-items:center;gap:14px;}"
        "main{max-width:960px;margin:24px auto;padding:0 24px;}"
        "a{color:#005596;font-weight:600;text-decoration:none;}a:hover{color:#00335C;text-decoration:underline;}"
        "ul{display:grid;grid-template-columns:repeat(auto-fill,minmax(260px,1fr));gap:10px;list-style:none;padding:0;}"
        "li{border:1px solid #CBD5E1;border-radius:8px;padding:12px 14px;background:#FFFFFF;}"
        "@media (prefers-color-scheme: dark){body{background:#0F172A;color:#FFFFFF;}header{background:#0F172A;border-bottom:1px solid #334155;}li{background:#162033;border-color:#334155;}a{color:#FFFFFF;text-decoration:underline;text-decoration-color:#005596;text-underline-offset:3px;}a:hover{color:#CBD5E1;}}"
        "</style></head><body>"
        f"<header>{emblem_svg}<h1>SHAFT {version} JavaDocs</h1></header>"
        f"<main><ul>{''.join(links)}</ul></main>"
        "</body></html>\n",
        encoding="utf-8",
    )
    return destination


def main() -> int:
    destination = assemble_javadocs()
    print(f"Assembled JavaDocs site: {destination}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
