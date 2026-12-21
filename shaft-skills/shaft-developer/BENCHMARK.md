# shaft-developer routing benchmark

The canonical corpus lives in `agent-plugins/shaft-skills/evals/cases.json`.

- Positive cases: one per specialist skill
- Decoys: `expected_skill: null` for non-SHAFT Java, pytest, curl, and unrelated UI tasks
- Thresholds: `case_pass_rate` and `positive_skill_coverage` stay `1.0`

Run:

```bash
python3 scripts/ci/shaft_skill_routing_eval.py --check
```
