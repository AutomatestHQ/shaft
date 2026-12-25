"""Per-shard SHA-256 content-addressed eval cache (14-day TTL, skip errors/empty)."""

from __future__ import annotations

import hashlib
import json
import math
import os
import re
import tempfile
import time
from pathlib import Path
from typing import Any, Callable


DEFAULT_TTL_SECONDS = 14 * 24 * 60 * 60  # 14 days
_SHA256_HEX_RE = re.compile(r"[0-9a-f]{64}")


def _canonical_json(payload: Any) -> str:
    return json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def _validate_cache_key(key: str) -> str:
    if not isinstance(key, str) or not _SHA256_HEX_RE.fullmatch(key):
        raise ValueError(f"Cache key must be a 64-char lowercase hex SHA-256 digest, got {key!r}")
    return key


def compute_cache_key(
    *,
    provider: str,
    request: Any,
    config: dict[str, Any] | None = None,
    variables: dict[str, Any] | None = None,
    repeat_index: int = 0,
) -> str:
    """Compute a deterministic SHA-256 content key covering provider, request, config, vars, and repeat."""
    envelope = {
        "provider": provider,
        "request": request,
        "config": config or {},
        "vars": variables or {},
        "repeat": int(repeat_index),
    }
    return hashlib.sha256(_canonical_json(envelope).encode("utf-8")).hexdigest()


def _is_cacheable_response(response: dict[str, Any] | None) -> bool:
    if not isinstance(response, dict):
        return False
    if response.get("error"):
        return False
    output = response.get("output")
    tool_calls = response.get("tool_calls")
    has_output = isinstance(output, str) and output.strip() != ""
    has_structured_output = output is not None and not isinstance(output, str) and bool(output)
    has_tools = isinstance(tool_calls, list) and len(tool_calls) > 0
    return has_output or has_structured_output or has_tools


class ContentAddressedEvalCache:
    """File-backed SHA-256 cache partitioned by shard directory to avoid concurrent lock races."""

    def __init__(
        self,
        root_dir: Path,
        *,
        shard: str = "shard-0",
        ttl_seconds: int = DEFAULT_TTL_SECONDS,
        clock: Callable[[], float] = time.time,
    ) -> None:
        safe_shard = "".join(ch if ch.isalnum() or ch in {"-", "_"} else "_" for ch in shard) or "shard-0"
        self.shard_dir = Path(root_dir) / safe_shard
        self.ttl_seconds = max(1, int(ttl_seconds))
        self._clock = clock
        self.hits = 0
        self.misses = 0

    def _entry_path(self, key: str) -> Path:
        validated = _validate_cache_key(key)
        shard_root = self.shard_dir.resolve()
        candidate = (shard_root / validated[:2] / f"{validated}.json").resolve()
        if not candidate.is_relative_to(shard_root):
            raise ValueError(f"Cache path escaped shard directory: {candidate}")
        return candidate

    def get(self, key: str) -> dict[str, Any] | None:
        path = self._entry_path(key)
        if not path.is_file():
            self.misses += 1
            return None
        try:
            record = json.loads(path.read_text(encoding="utf-8"))
            if not isinstance(record, dict):
                self.misses += 1
                return None
            raw_created = record.get("created_at")
            if isinstance(raw_created, bool) or raw_created is None:
                self.misses += 1
                return None
            created_at = float(raw_created)
        except (OSError, json.JSONDecodeError, TypeError, ValueError):
            self.misses += 1
            return None
        if not math.isfinite(created_at):
            self.misses += 1
            return None
        if (self._clock() - created_at) > self.ttl_seconds:
            self.misses += 1
            return None
        response = record.get("response")
        if not _is_cacheable_response(response):
            self.misses += 1
            return None
        self.hits += 1
        return response

    def put(self, key: str, response: dict[str, Any]) -> bool:
        """Persist response atomically; returns False and skips caching on error or empty payloads."""
        path = self._entry_path(key)
        if not _is_cacheable_response(response):
            return False
        path.parent.mkdir(parents=True, exist_ok=True)
        record = {"key": key, "created_at": self._clock(), "response": response}
        payload = json.dumps(record, sort_keys=True, ensure_ascii=False)
        fd, tmp_name = tempfile.mkstemp(prefix=".cache-", suffix=".tmp", dir=str(path.parent))
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                handle.write(payload)
            os.replace(tmp_name, path)
        except Exception:
            if os.path.exists(tmp_name):
                os.unlink(tmp_name)
            raise
        return True

    def get_or_compute(
        self,
        *,
        provider: str,
        request: Any,
        compute: Callable[[], dict[str, Any]],
        config: dict[str, Any] | None = None,
        variables: dict[str, Any] | None = None,
        repeat_index: int = 0,
    ) -> tuple[dict[str, Any], bool]:
        """Return (response, from_cache); never caches errors or empty responses."""
        key = compute_cache_key(
            provider=provider,
            request=request,
            config=config,
            variables=variables,
            repeat_index=repeat_index,
        )
        cached = self.get(key)
        if cached is not None:
            return cached, True
        fresh = compute()
        self.put(key, fresh)
        return fresh, False
