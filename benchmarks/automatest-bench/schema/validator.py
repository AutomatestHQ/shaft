"""Zero-dependency Draft 2020-12 validator for benchmark-results-v1.json."""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any


SCHEMA_PATH = Path(__file__).resolve().parent / "benchmark-results-v1.json"
MEAN_MARGIN_RE = re.compile(r"^\d+\.\d+ ± \d+\.\d+ \(n=\d+\)$")


def load_schema(path: Path = SCHEMA_PATH) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def _resolve_ref(ref: str, root_schema: dict[str, Any]) -> dict[str, Any]:
    if not ref.startswith("#/"):
        raise ValueError(f"Unsupported external $ref: {ref}")
    node: Any = root_schema
    for part in ref[2:].split("/"):
        node = node[part]
    if not isinstance(node, dict):
        raise ValueError(f"$ref did not resolve to object schema: {ref}")
    return node


def _matches_type(value: Any, expected: str) -> bool:
    if expected == "object":
        return isinstance(value, dict)
    if expected == "array":
        return isinstance(value, list)
    if expected == "string":
        return isinstance(value, str)
    if expected == "boolean":
        return isinstance(value, bool)
    if expected == "integer":
        return isinstance(value, int) and not isinstance(value, bool)
    if expected == "number":
        return isinstance(value, (int, float)) and not isinstance(value, bool)
    if expected == "null":
        return value is None
    return False


def _validate_node(
    instance: Any,
    schema: dict[str, Any],
    root_schema: dict[str, Any],
    path: str,
    errors: list[str],
) -> None:
    if "$ref" in schema:
        schema = _resolve_ref(schema["$ref"], root_schema)

    if "const" in schema and instance != schema["const"]:
        errors.append(f"{path}: expected const {schema['const']!r}, got {instance!r}")
        return

    if "enum" in schema and instance not in schema["enum"]:
        errors.append(f"{path}: value {instance!r} not in enum {schema['enum']!r}")

    expected_type = schema.get("type")
    if expected_type is not None:
        allowed_types = expected_type if isinstance(expected_type, list) else [expected_type]
        if not any(_matches_type(instance, t) for t in allowed_types):
            errors.append(f"{path}: expected type {expected_type!r}, got {type(instance).__name__}")
            return

    if isinstance(instance, str):
        min_length = schema.get("minLength")
        if min_length is not None and len(instance) < min_length:
            errors.append(f"{path}: string shorter than minLength {min_length}")

    if isinstance(instance, (int, float)) and not isinstance(instance, bool):
        minimum = schema.get("minimum")
        maximum = schema.get("maximum")
        if minimum is not None and instance < minimum:
            errors.append(f"{path}: {instance} < minimum {minimum}")
        if maximum is not None and instance > maximum:
            errors.append(f"{path}: {instance} > maximum {maximum}")

    if isinstance(instance, list):
        min_items = schema.get("minItems")
        if min_items is not None and len(instance) < min_items:
            errors.append(f"{path}: list length {len(instance)} < minItems {min_items}")
        item_schema = schema.get("items")
        if isinstance(item_schema, dict):
            for idx, item in enumerate(instance):
                _validate_node(item, item_schema, root_schema, f"{path}[{idx}]", errors)

    if isinstance(instance, dict):
        required = schema.get("required", [])
        for key in required:
            if key not in instance:
                errors.append(f"{path}: missing required key {key!r}")
        properties = schema.get("properties", {})
        if schema.get("additionalProperties") is False:
            extra = sorted(set(instance.keys()) - set(properties.keys()))
            if extra:
                errors.append(f"{path}: unexpected properties {extra!r}")
        for key, value in instance.items():
            if key in properties:
                _validate_node(value, properties[key], root_schema, f"{path}.{key}", errors)


def validate_results_document(document: dict[str, Any], schema: dict[str, Any] | None = None) -> list[str]:
    """Return a list of validation errors (empty list means valid)."""
    root_schema = schema if schema is not None else load_schema()
    errors: list[str] = []
    _validate_node(document, root_schema, root_schema, "$", errors)

    if isinstance(document, dict):
        if document.get("data_origin") == "synthetic_fixture" and not document.get("disclaimer"):
            errors.append("$.disclaimer: synthetic_fixture documents must include an explicit disclaimer")

        for idx, contender in enumerate(document.get("contenders", [])):
            if not isinstance(contender, dict):
                continue
            if (
                document.get("status") == "CONCLUSIVE"
                and isinstance(contender.get("false_green_d6_rate"), (int, float))
                and not isinstance(contender.get("false_green_d6_rate"), bool)
                and contender["false_green_d6_rate"] > 0
            ):
                errors.append(
                    f"$.contenders[{idx}].false_green_d6_rate: must be 0.0 for CONCLUSIVE status"
                )
            for metric_key in ("pass_at_1", "drift_heal_rate"):
                metric = contender.get(metric_key)
                if isinstance(metric, dict):
                    formatted = metric.get("formatted", "")
                    if not isinstance(formatted, str) or not MEAN_MARGIN_RE.match(formatted):
                        errors.append(
                            f"$.contenders[{idx}].{metric_key}.formatted: must match 'mean ± margin (n=N)'"
                        )
            p50 = contender.get("p50_ms")
            p95 = contender.get("p95_ms")
            if (
                isinstance(p50, (int, float))
                and isinstance(p95, (int, float))
                and not isinstance(p50, bool)
                and not isinstance(p95, bool)
                and p95 < p50
            ):
                errors.append(f"$.contenders[{idx}]: p95_ms ({p95}) must be >= p50_ms ({p50})")

        db_iso = document.get("db_isolation")
        if isinstance(db_iso, dict):
            if db_iso.get("disjoint") is True and db_iso.get("overlap_count", 0) != 0:
                errors.append("$.db_isolation: disjoint=true requires overlap_count == 0")

    return errors
