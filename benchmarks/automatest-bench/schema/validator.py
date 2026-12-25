"""Zero-dependency Draft 2020-12 validator for benchmark-results-v1.json."""

from __future__ import annotations

import json
import math
import re
from pathlib import Path
from typing import Any


SCHEMA_PATH = Path(__file__).resolve().parent / "benchmark-results-v1.json"
MEAN_MARGIN_RE = re.compile(r"^\d+\.\d+ ± \d+\.\d+ \(n=\d+\)$")

_TYPE_CHECKERS = {
    "object": lambda v: isinstance(v, dict),
    "array": lambda v: isinstance(v, list),
    "string": lambda v: isinstance(v, str),
    "boolean": lambda v: isinstance(v, bool),
    "integer": lambda v: isinstance(v, int) and not isinstance(v, bool),
    "number": lambda v: isinstance(v, (int, float)) and not isinstance(v, bool),
    "null": lambda v: v is None,
}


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


def _is_finite_number(value: Any) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def _matches_type(value: Any, expected: str) -> bool:
    checker = _TYPE_CHECKERS.get(expected)
    return checker(value) if checker is not None else False


def _validate_number(instance: int | float, schema: dict[str, Any], path: str, errors: list[str]) -> None:
    if not math.isfinite(instance):
        errors.append(f"{path}: non-finite numeric value {instance!r} is not allowed")
        return
    minimum = schema.get("minimum")
    maximum = schema.get("maximum")
    if minimum is not None and instance < minimum:
        errors.append(f"{path}: {instance} < minimum {minimum}")
    if maximum is not None and instance > maximum:
        errors.append(f"{path}: {instance} > maximum {maximum}")


def _validate_list(
    instance: list[Any],
    schema: dict[str, Any],
    root_schema: dict[str, Any],
    path: str,
    errors: list[str],
) -> None:
    min_items = schema.get("minItems")
    if min_items is not None and len(instance) < min_items:
        errors.append(f"{path}: list length {len(instance)} < minItems {min_items}")
    item_schema = schema.get("items")
    if isinstance(item_schema, dict):
        for idx, item in enumerate(instance):
            _validate_node(item, item_schema, root_schema, f"{path}[{idx}]", errors)


def _validate_object(
    instance: dict[str, Any],
    schema: dict[str, Any],
    root_schema: dict[str, Any],
    path: str,
    errors: list[str],
) -> None:
    for key in schema.get("required", []):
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
    elif isinstance(instance, (int, float)) and not isinstance(instance, bool):
        _validate_number(instance, schema, path, errors)
    elif isinstance(instance, list):
        _validate_list(instance, schema, root_schema, path, errors)
    elif isinstance(instance, dict):
        _validate_object(instance, schema, root_schema, path, errors)


def _validate_contender_semantics(
    idx: int,
    contender: Any,
    doc_status: Any,
    errors: list[str],
) -> None:
    if not isinstance(contender, dict):
        return
    false_green = contender.get("false_green_d6_rate")
    if doc_status == "CONCLUSIVE" and _is_finite_number(false_green) and false_green > 0:
        errors.append(f"$.contenders[{idx}].false_green_d6_rate: must be 0.0 for CONCLUSIVE status")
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
    if _is_finite_number(p50) and _is_finite_number(p95) and p95 < p50:
        errors.append(f"$.contenders[{idx}]: p95_ms ({p95}) must be >= p50_ms ({p50})")


def _validate_document_semantics(document: dict[str, Any], errors: list[str]) -> None:
    doc_status = document.get("status")
    if document.get("data_origin") == "synthetic_fixture":
        disclaimer = document.get("disclaimer")
        if not isinstance(disclaimer, str) or not disclaimer.strip():
            errors.append("$.disclaimer: synthetic_fixture documents must include a non-empty disclaimer")
        if doc_status == "CONCLUSIVE":
            errors.append("$.status: synthetic_fixture documents must not claim CONCLUSIVE status")

    for idx, contender in enumerate(document.get("contenders", [])):
        _validate_contender_semantics(idx, contender, doc_status, errors)

    db_iso = document.get("db_isolation")
    if isinstance(db_iso, dict):
        if db_iso.get("disjoint") is True and db_iso.get("overlap_count", 0) != 0:
            errors.append("$.db_isolation: disjoint=true requires overlap_count == 0")
        if doc_status == "CONCLUSIVE" and db_iso.get("disjoint") is False:
            errors.append("$.db_isolation: CONCLUSIVE status requires disjoint=true")


def validate_results_document(document: dict[str, Any], schema: dict[str, Any] | None = None) -> list[str]:
    """Return a list of validation errors (empty list means valid)."""
    root_schema = schema if schema is not None else load_schema()
    errors: list[str] = []
    _validate_node(document, root_schema, root_schema, "$", errors)
    if isinstance(document, dict):
        _validate_document_semantics(document, errors)
    return errors
