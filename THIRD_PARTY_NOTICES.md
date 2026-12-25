# Third-Party Notices & Clean-Room Attribution

SHAFT maintains a strict `+0` mandatory runtime dependency firewall for clean-room design
adoptions. No source code was copied from the upstream references below; their published
specifications, protocols, or security advisories informed SHAFT's pure-JDK 25 implementations:

- **`vercel-labs/skills`** (`v1.12.2`, MIT License) — `skills-lock.json` v2 `computedHash`
  framing specification and offline skill synchronization contract (`SkillLockV2Hasher`,
  `SkillsCommand`, `scripts/ci/skill_forge_interop.py`).
- **`kajisho5/ffmpeg-skill`** (`v4.40.44`, MIT License) & Kajiyama (`doi:10.5281/zenodo.23720216`) —
  SPEC CLI-to-MCP schema drift verification, `core12` / `SHAFT_MCP_FULL` / `SHAFT_MCP_READ_ONLY`
  context-budget tiering, 3-state VDC (`measured | not_measured | unverified`) failure-video
  post-processing, and single-file offline HTML mark-and-copy review page pattern.
- **`onlook-dev/onlook`** (`v2.0.2`, Apache-2.0 License) — read-only DOM-to-source AST provenance
  resolution (`DomSourceProvenance`, `DomSourceProvenanceResolver`) and defensive BOLA/IDOR
  verification inspired by `CVE-2026-65013`.
- **`usestrix/strix`** (`v1.8.1`, Apache-2.0 License) — PoC-verified allowlisted DAST assertions
  and SARIF 2.1.0 redacted evidence reporting (`com.shaft.validation.security`).
- **`agentclientprotocol/agent-client-protocol`** (`schema-v1.39.1`, Apache-2.0 License),
  **`anomalyco/opencode`** (`v2.6.7`, MIT License), & **`Kilo-Org/kilocode`** (`v7.11.2`, MIT License) —
  per-call batched MCP authorization (`McpBatchPolicyEnforcer`), ACP `-32003` quota error mapping
  (`AcpErrorMapper`), and hardened git/config subprocess hygiene (`AutobotGitProcessSanitizer`).
