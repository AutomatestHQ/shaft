"""Optional async-profiler v4.6 JDK 25 allocation gate."""

from __future__ import annotations

import shutil


def allocation_gate() -> dict[str, str]:
    binary = shutil.which("asprof") or shutil.which("profiler.sh")
    if not binary:
        return {"status": "skipped", "skipped_reason": "async-profiler is not installed"}
    return {"status": "ready", "binary": binary, "version": "4.6"}
