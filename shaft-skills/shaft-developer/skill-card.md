# shaft-developer skill card

- Name: `shaft-developer`
- License: Apache-2.0
- Hosts: Claude Code, Codex, Gemini CLI, Cursor, Antigravity
- Purpose: route SHAFT Engine authoring, recording, and debugging tasks to the matching specialist reference
- Safety: no secrets in prompts; prefer `shaft-cli tools describe` over pasting the MCP catalog
- Verification: `python3 scripts/ci/shaft_skill_routing_eval.py --check`
