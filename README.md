<div align="center">

<p align="center">
  <a href="https://docs.automatest.org/shaft/#gh-light-mode-only"><img src="shaft-engine/src/main/resources/images/shaft-lockup-light.svg#gh-light-mode-only" alt="SHAFT Engine" width="323" height="72"></a><a href="https://docs.automatest.org/shaft/#gh-dark-mode-only"><img src="shaft-engine/src/main/resources/images/shaft-lockup-dark.svg#gh-dark-mode-only" alt="SHAFT Engine" width="323" height="72"></a>
  <br>
  <sub>by <a href="https://www.automatest.org/"><strong>Automatest</strong></a></sub>
</p>

<p align="center">
  <strong>Write the test. SHAFT does the rest.</strong><br>
  One Java 25 engine for web, mobile, API, CLI, database, and desktop with built-in Allure 3 evidence.
</p>

<p align="center">
  <a href="https://github.com/AutomatestHQ/shaft/actions/workflows/pr-gate.yml"><img src="https://img.shields.io/github/actions/workflow/status/AutomatestHQ/shaft/pr-gate.yml?branch=main&style=flat-square&labelColor=0F172A&label=build" alt="Build"></a>
  <a href="https://central.sonatype.com/artifact/io.github.shafthq/shaft-engine"><img src="https://img.shields.io/maven-central/v/io.github.shafthq/shaft-engine?style=flat-square&labelColor=0F172A&color=005596&label=maven" alt="Maven Central"></a>
  <a href="https://docs.automatest.org/shaft/"><img src="https://img.shields.io/badge/docs-docs.automatest.org%2Fshaft-005596?style=flat-square&labelColor=0F172A" alt="Docs"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-00335C?style=flat-square&labelColor=0F172A" alt="License"></a>
</p>

<p align="center">
  <a href="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/shaft/hero-light.gif#gh-light-mode-only"><img src="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/shaft/hero-light.gif#gh-light-mode-only" alt="SHAFT Engine live workflow demo" width="820" height="461"></a><a href="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/shaft/hero-dark.gif#gh-dark-mode-only"><img src="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/shaft/hero-dark.gif#gh-dark-mode-only" alt="SHAFT Engine live workflow demo" width="820" height="461"></a>
</p>

**Upgrade to SHAFT Engine** · ▶ [Watch 100-second overview](https://docs.automatest.org/shaft/start/overview) · [3.5-minute walkthrough](https://docs.automatest.org/shaft/start/quick-start) · [Star on GitHub](https://github.com/AutomatestHQ/shaft)

</div>

## Quickstart

### Deterministic (1-liner)

Install rootless JDK `25`+, AppCDS-accelerated `shaft-cli`, `shaft-mcp` (219 tools across all 6 surfaces), and `shaft-skills`:

```bash
curl -fsSL "https://github.com/AutomatestHQ/shaft/releases/latest/download/install.sh" | bash
```

<details>
<summary>Windows PowerShell</summary>

```powershell
irm "https://github.com/AutomatestHQ/shaft/releases/latest/download/install.ps1" | iex
```

</details>

### Agentic (1-liner)

```text
Inspect my OS, download and run https://github.com/AutomatestHQ/shaft/releases/latest/download/install.sh (or install.ps1 on Windows) to install shaft-mcp, shaft-cli, and shaft-skills, then verify without modifying any secrets.
```

## Why SHAFT

- **No plumbing.** Managed Selenium BiDi, Playwright, and Appium `11.1.0` drivers, synchronized actions, and smart waits.
- **One fluent API.** Web, mobile, REST/GraphQL/SSE/gRPC, database, CLI/SSH & file, and native desktop in the same test.
- **Built-in agentic ecosystem.** `shaft-doctor` root-cause triage, explainable `shaft-heal` diffs, `@eN` inspector refs, `explore`, hybrid `capture`/`replay`, and AST `codegen` across TestNG, JUnit 6, and Cucumber 8.
- **Evidence by default.** Steps, traces, screenshots, and logs land in an Allure `3.34.1` report and `ExecutionSummaryReport` v2 on every run.
- **Scale by configuration.** Local headed/headless (`Xvfb`, `-no-window`, `simctl`), Grid, BrowserStack, or LambdaTest.
- **Open and trusted.** MIT licensed, on Maven Central, with public coverage.

## How it works

Test intent and configuration enter SHAFT's orchestration layer, fan out across the execution surfaces you need, and come back as unified evidence.

```mermaid
flowchart LR
    accTitle: SHAFT execution and evidence workflow
    accDescr: Test intent and configuration enter SHAFT orchestration, run across Web, Mobile, API, and Native execution surfaces, and produce unified evidence.
    I[Test intent] --> S[SHAFT orchestration]
    C[Configuration] --> S
    S --> W[Web]
    S --> M[Mobile]
    S --> A[API]
    S --> N[Native, CLI, and Database]
    W --> E[Unified evidence]
    M --> E
    A --> E
    N --> E
```

## Java / Maven

**[Generate your first project](https://docs.automatest.org/shaft/)** and run `mvn test`. Already on Maven? Add `io.github.shafthq:shaft-engine` (version from the Maven Central badge):

```xml
<dependency>
    <groupId>io.github.shafthq</groupId>
    <artifactId>shaft-engine</artifactId>
    <version>${shaft.version}</version>
</dependency>
```

```java
SHAFT.GUI.WebDriver driver = new SHAFT.GUI.WebDriver();
driver.browser().navigateToURL("https://docs.automatest.org/shaft/")
      .and().element().assertThat(By.cssSelector("h1")).isVisible();
driver.quit();
```

Run `mvn test`. The Allure report opens with every step, screenshot, and log.

## Execution Dashboard

Launch the local-first Caliber v2.1 execution dashboard (`shaft-dashboard`) for zero-config TestNG/JUnit/Cucumber discovery, live SSE logs, one-click **Allure `.zip`** archive export, Properties Studio, and native custom branding via `--theme-config` or `shaft-dashboard.yaml`:

```bash
shaft-cli dashboard
# or via Maven: mvn io.github.shafthq:shaft-dashboard-maven-plugin:start
```

<p align="center">
  <a href="https://raw.githubusercontent.com/AutomatestHQ/.github/c1ccbe81d6cb791b317c3de8ccfcc24e15546a33/profile/assets/heroes/shaft/dashboard-light.gif#gh-light-mode-only"><img src="https://raw.githubusercontent.com/AutomatestHQ/.github/c1ccbe81d6cb791b317c3de8ccfcc24e15546a33/profile/assets/heroes/shaft/dashboard-light.gif#gh-light-mode-only" alt="SHAFT Execution Dashboard live walkthrough in Light Mode" width="820" height="461"></a><a href="https://raw.githubusercontent.com/AutomatestHQ/.github/c1ccbe81d6cb791b317c3de8ccfcc24e15546a33/profile/assets/heroes/shaft/dashboard-dark.gif#gh-dark-mode-only"><img src="https://raw.githubusercontent.com/AutomatestHQ/.github/c1ccbe81d6cb791b317c3de8ccfcc24e15546a33/profile/assets/heroes/shaft/dashboard-dark.gif#gh-dark-mode-only" alt="SHAFT Execution Dashboard live walkthrough in Dark Mode" width="820" height="461"></a>
</p>

Explore full configuration, RBAC, and theming options in the [Execution Dashboard guide & walkthrough video](https://docs.automatest.org/shaft/guides/execution-dashboard).

## Video Walkthroughs

**100-second overview** — install, write a test, and inspect unified Allure evidence:

https://github.com/user-attachments/assets/d27c0768-8925-4c31-90c2-72c5e1dcd293

<details>
<summary>3.5-minute full walkthrough — multi-surface execution and business value</summary>

https://github.com/user-attachments/assets/cbf6a1fd-b9fe-463b-9aca-53dbff754d30

</details>

## Automatest Ecosystem

**SHAFT Engine** is built by **[Automatest](https://www.automatest.org/)** ([GitHub @AutomatestHQ](https://github.com/AutomatestHQ) · [Docs Portal](https://docs.automatest.org/)) alongside:

- **[Chaos Engine](https://github.com/AutomatestHQ/chaos-engine)** ([Docs](https://docs.automatest.org/chaos/)) — Engineering and QA harness for AI coding agents paired with `shaft-skills`, `shaft-cli`, and `shaft-mcp`.
- **[Chaos Terminal](https://github.com/AutomatestHQ/chaos-terminal)** — Companion mobile and desktop agent terminal for zero-trust mTLS coding sessions.
- **[Chaos Cut](https://github.com/AutomatestHQ/chaos-cut)** — Agentic video, motion-graphics, and studio audio production engine.

## Where to next

- **Docs & API:** [User Guide](https://docs.automatest.org/shaft/) · [JavaDocs](https://automatesthq.github.io/shaft/) · [Docs Portal](https://docs.automatest.org/)
- **AI agents:** [AGENTS.md](AGENTS.md) · start with `$shaft-developer`, then [MCP tools](shaft-skills/shaft-developer/references/shaft-mcp-tools.md) or [CLI commands](shaft-skills/shaft-developer/references/shaft-cli-commands.md)
- **Contributing:** [CONTRIBUTING.md](CONTRIBUTING.md) · [Code of Conduct](CODE_OF_CONDUCT.md) · [Security](SECURITY.md) · [Open an issue](https://github.com/AutomatestHQ/shaft/issues) · [Sponsor](https://github.com/sponsors/MohabMohie)

**For AI Agents:** [llms.txt](llms.txt) · [AGENTS.md](AGENTS.md) · [docs llms.txt](https://docs.automatest.org/shaft/llms.txt)

<sub>BrowserStack, LambdaTest, Applitools, and JetBrains have provided tooling or open-source program support. This is support for the project, not a claim of financial sponsorship, customer status, or endorsement.</sub>
