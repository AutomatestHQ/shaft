# AutomatestBench (`#8511`)

Reproducible, zero-Maven-dependency empirical benchmark harness for comparing `SHAFT`, `Playwright MCP`, `Browser-Use`, and `raw VLM` contenders across a 30-scenario multi-surface corpus.

## Layout

- `schema/benchmark-results-v1.json` — Draft 2020-12 JSON Schema for published results (`automatest.bench.results/v1`).
- `schema/sample-results-synthetic.json` — Explicitly tagged `"data_origin": "synthetic_fixture"` sample for schema & downstream docs wiring (never measured claims).
- `corpus/scenarios-30.json` — 30 multi-surface scenarios (`15` web incl. `D1–D6` drift & `D6` negative oracles, `10` hybrid incl. vendor-neutral Android NPU/CPU latency lane, `5` fullstack API+DB oracles).
- `isolation/runtime.json` & `isolation/test/runtime.json` — Fail-closed train-vs-test gateway DB split plus SHA-256 per-shard content-addressed eval cache (`14d` TTL, skip errors/empty).
- `scheduler/` — Counterbalanced `ABC-CBA` RMIT scheduler, `mean ± margin (n=N)` 95% CI formatter, and inconclusive-noise blocker.
- `profiler/` — Optional `async-profiler v4.6` JDK 25 allocation gate and hardware-neutral Android NPU/CPU benchmark output parser.
- `evaluators/` — Deterministic `trajectory:*`, duplicate-aware parallel tool `all_of`, `trace-span-*`, `is-refusal` (excluding tool calls), non-invertible `not-` errors, 5-stage Eval Flywheel, NOCA 4-flag dual containment + cross-surface bypass matrix, and `0%` `D6` false-green gate.
- `security-audit/` — Offline defensive OWASP Agentic (`ASI01–ASI10`) self-audit fixtures and runner.

## Quick Verification

```bash
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s benchmarks/automatest-bench/tests
PYTHONDONTWRITEBYTECODE=1 python3 benchmarks/automatest-bench/run_benchmark.py --suite web --validate-only
docker compose -f benchmarks/automatest-bench/docker-compose.yml up --abort-on-container-exit
```

## CI Exit Codes

- `0` — All assertions, DB isolation checks, `D6` negative-oracle checks, and OWASP `ASI01–ASI10` self-audits passed.
- `100` — Deterministic assertion / policy / negative-oracle regression failure.
- `1` — Infrastructure, schema, or train/test DB contamination error.
