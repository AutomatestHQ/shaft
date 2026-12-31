# Dashboard delivery

Use when fulfilling `"deliver the shaft dashboard to <Org>"`: branding, theming, verifying UI/UX accessibility, validating one-click Allure ZIP export, and preparing a clean, secret-free dashboard handover package.

## 1. Generic brand extraction

Gather official public brand assets from `<Org>`'s website and design system without copying restricted or private material:

1. **Color tokens:** Extract primary accent, secondary, surface, border, and semantic status colors from official CSS custom properties (`:root`), computed styles, or published brand guidelines. Normalize primary accent to strict `#RRGGBB` hex (`BrandPack.HEX_COLOR`).
2. **Logos (light & dark):** Collect clean official marks for both light and dark surfaces in allowed formats (`.png`, `.jpg`, `.jpeg`, `.webp`, `.svg`). Prefer crisp SVG or high-DPI transparent PNG; verify aspect ratio and safe padding in header/login slots.
3. **Favicon:** Grab the official icon (`.svg` or `.png`/`.ico` reference where supported) and confirm legible rendering at 16x16 and 32x32.
4. **Locale & RTL:** Record primary language(s), `<html lang>` value, and text direction (`ltr` or `rtl`). Verify mirrored layout, icon directionality, and bidirectional handling for mixed code/metric strings when `rtl` applies.

## 2. Configuration & override schema

Check precedence from highest to lowest: **JVM `-D` system properties** > **`--theme-config` JSON** > **`shaft-dashboard.yaml`** > **built-in Caliber defaults** (`#005596`).

### `shaft-dashboard.yaml` (repository root)

Loaded safely via SnakeYAML `SafeConstructor` (`YamlConfigLoader`). Relative asset paths must stay inside the repository root (`toRealPath()` containment; no symlinks escaping root, no absolute paths, no `..`, no backslashes):

```yaml
version: 1
project:
  name: "<Org> QA Dashboard"
  buildTool: auto # auto | maven | gradle
  frameworks: []
  platforms: []
brand:
  title: "<Org> QA Dashboard"
  subtitle: "Quality Engineering Hub"
  accentColor: "#005596" # strict #RRGGBB
  accentHoverColor: "#00335C" # optional light-mode hover #RRGGBB
  accentDarkColor: "#38BDF8" # optional dark-mode accent #RRGGBB
  headerStartColor: "#00335C" # optional light header gradient start
  headerEndColor: "#005596" # optional light header gradient end
  highlightColor: "#CBD5E1" # optional highlight / bright accent
  logo: "branding/logo-light.svg" # .png | .jpg | .jpeg | .webp | .svg
  darkLogo: "branding/logo-dark.svg" # optional dark-surface logo
  favicon: "branding/favicon.svg" # .svg | .png | .ico
  allureCss: "branding/allure-theme.css" # optional contained CSS
  direction: "ltr" # ltr | rtl | auto
  defaultTheme: "system" # system | light | dark
taxonomy: []
parameters: []
classification:
  customTagPatterns: []
hooks: []
```

### `--theme-config` JSON schema

Pass a local JSON file via `shaft-cli dashboard --theme-config <path>` (or Maven `-Dshaft.dashboard.themeConfig=<path>` / standalone JAR) for org-specific delivery bundles without rewriting the target repo's YAML (top-level keys or nested under `"brand"`):

```json
{
  "title": "<Org> QA Dashboard",
  "subtitle": "Quality Engineering Hub",
  "accentColor": "#005596",
  "accentHoverColor": "#00335C",
  "accentDarkColor": "#38BDF8",
  "headerStartColor": "#00335C",
  "headerEndColor": "#005596",
  "highlightColor": "#CBD5E1",
  "logo": "branding/logo-light.svg",
  "darkLogo": "branding/logo-dark.svg",
  "favicon": "branding/favicon.svg",
  "allureCss": "branding/allure-theme.css",
  "direction": "ltr",
  "defaultTheme": "system"
}
```

### System property overrides

Use JVM `-D` flags for ephemeral CI/container overrides or quick branding checks:

| Property | Purpose | Example |
| --- | --- | --- |
| `shaft.dashboard.themeConfig` | Path to theme JSON file (same schema as `--theme-config`) | `-Dshaft.dashboard.themeConfig=/opt/org/theme.json` |
| `shaft.dashboard.brandTitle` | Override header/document brand title | `-Dshaft.dashboard.brandTitle="Acme QA"` |
| `shaft.dashboard.brandLogo` | Override brand logo path | `-Dshaft.dashboard.brandLogo=branding/logo.svg` |
| `shaft.dashboard.brandAccent` | Override primary accent (`#RRGGBB`) | `-Dshaft.dashboard.brandAccent=#0B5CAD` |

Verify effective brand metadata via `GET /api/config` (`brand.title`, `brand.accentColor`, `brand.hasLogo`, `brand.hasDarkLogo`, `brand.hasFavicon`, `brand.direction`, `brand.defaultTheme`) and asset bytes via `GET /api/brand/logo`, `GET /api/brand/logo?mode=dark`, and `GET /api/brand/favicon`.

## 3. Caliber v2.1 UI/UX & WCAG 2.2 AA checklist

Verify in both light and dark modes (`#dashboard-theme-select`: `light` | `dark` | `system`) and at desktop + narrow viewports before handover:

- **Interactivity:** Navigation tabs, filters, search, suite/matrix selectors, diff view, log stream, theme switcher, and Allure export button work without console errors, layout shift, or clipped labels.
- **Text contrast (WCAG 2.2 AA):** Normal text `>= 4.5:1`; large text (`>= 18pt` or `14pt` bold) `>= 3:1` against resolved light/dark surfaces and brand accent fills.
- **Non-text contrast (SC 1.4.11):** Buttons, inputs, toggles, focus indicators, status badges, and chart/progress boundaries maintain `>= 3:1` against adjacent colors.
- **Keyboard & focus:** Full Tab/Shift+Tab/Enter/Escape flow reaches every interactive control; visible non-obscured focus ring (`>= 3:1`); logical DOM order matching visual reading order (LTR and RTL).
- **Semantics & assistive tech:** Valid `<html lang>` and `dir`, unique landmark/control accessible names, alt text on brand logo (or decorative empty `alt` when adjacent title names `<Org>`), and live-region announcements for run/export status updates.
- **Target size & motion:** Interactive targets meet WCAG 2.2 SC 2.5.8 (`>= 24x24` CSS px); respect `prefers-reduced-motion`.
- **No brand clipping:** Light/dark logos and favicon render cleanly with zero distortion, halo artifacts, or overflow in narrow headers.

## 4. One-click Allure ZIP export verification

Validate the one-click export endpoint end-to-end against a populated workspace (`allure-results/` or `target/allure-results/`):

1. Start the dashboard (`shaft-cli dashboard --no-open --port 18765`) or confirm running instance via `GET /api/health`.
2. Request `GET /api/results/allure-export` and verify:
   - HTTP `200 OK` with `Content-Type: application/zip` and `Content-Disposition: attachment; ...`.
   - Non-empty archive; `unzip -t` passes with zero CRC or truncation errors.
   - `unzip -l` contains the expected generated Allure report/result entries with **zero** absolute paths, `..` traversal segments, or stray workspace files.
   - Report opens cleanly offline in a headless browser with images/attachments intact and `<Org>` branding applied where configured.
3. Run `shaft-cli dashboard --self-test --json` to confirm HTTP security, config loading, secrets store, scheduler, and diff checks pass; verify `shaft-cli dashboard --generate-allure --json` succeeds when standalone HTML generation is requested.
4. For empty workspaces, confirm the endpoint fails gracefully with an informative non-200 status rather than emitting a broken or empty ZIP.

## 5. Secret hygiene

- **Never commit or ship secrets:** Exclude auth config files (`--auth-config`), API tokens, cookies, passwords, `.env` files, and generated Allure reports/ZIPs from git and delivery tarballs.
- **Fail-closed team bind:** Loopback (`127.0.0.1`) is the default. Non-loopback `--bind` requires `--auth-mode` (`token` | `basic` | `oidc`) and an external `--auth-config` path; never weaken or bypass this check.
- **Scan before delivery:** Scan theme JSON, custom CSS, YAML config, and exported Allure ZIP contents (including base64-encoded attachments/widgets) for tokens, JWTs, credentials, or internal hostnames before handing the bundle to `<Org>`.
- **No unverified claims:** Never echo secret values in logs or handover notes; record exact verification commands and exit codes instead.

## Valid examples

- Deliver the SHAFT dashboard to an enterprise portal by extracting its official hex palette, light/dark SVG logos, and favicon into a `--theme-config` JSON file, then verifying `GET /api/config` and `GET /api/brand/logo?mode=dark`.
- Prepare an RTL Arabic/English branded handover using `"direction": "rtl"` and `"defaultTheme": "system"`, confirming WCAG 2.2 AA / SC 1.4.11 contrast in both light and dark modes.
- Verify one-click Allure ZIP export via `GET /api/results/allure-export`, testing `unzip -t` integrity, offline report rendering, and `403`/`404` handling before handover.

## Boundary

- **Do NOT use for** one-shot non-dashboard CLI automation or `shaft-cli guide search` (route to [cli.md](cli.md) instead).
- **Do NOT use for** engineering-facing execution/failure reconciliation reports from raw Allure results (route to [execution-reporting.md](execution-reporting.md) instead).

## Done Criteria

- [ ] `<Org>` brand tokens, light/dark logos, favicon, and locale/RTL direction are extracted from official sources and validated (`#RRGGBB`, repo-contained paths).
- [ ] `shaft-dashboard.yaml`, `--theme-config` JSON, and `shaft.dashboard.*` overrides load cleanly and reflect in `GET /api/config` / `GET /api/brand/logo`.
- [ ] Caliber v2.1 UI/UX interactivity and WCAG 2.2 AA / SC 1.4.11 checks pass in light and dark modes (plus RTL when applicable).
- [ ] `GET /api/results/allure-export` returns a valid, secret-free ZIP archive and `shaft-cli dashboard --self-test --json` passes.
- [ ] Zero plaintext secrets, uncontained asset paths, or unrelated file edits were introduced.
