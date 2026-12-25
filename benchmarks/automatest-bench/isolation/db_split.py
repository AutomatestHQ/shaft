"""Train-vs-test gateway DB isolation guard (runtime.json vs test/runtime.json)."""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any


ISOLATION_DIR = Path(__file__).resolve().parent
DEFAULT_TRAIN_DB = ISOLATION_DIR / "runtime.json"
DEFAULT_TEST_DB = ISOLATION_DIR / "test" / "runtime.json"


class DbContaminationError(ValueError):
    """Raised when train and test benchmark DBs overlap, alias, or mismatch roles."""


@dataclass(frozen=True)
class DbIsolationReport:
    train_db_path: str
    test_db_path: str
    train_count: int
    test_count: int
    overlap_scenarios: tuple[str, ...]
    overlap_episodes: tuple[str, ...]
    disjoint: bool

    def to_schema_dict(self) -> dict[str, Any]:
        return {
            "train_db_path": self.train_db_path,
            "test_db_path": self.test_db_path,
            "disjoint": self.disjoint,
            "overlap_count": len(self.overlap_scenarios) + len(self.overlap_episodes),
        }


def _load_db(path: Path, expected_role: str) -> dict[str, Any]:
    if not path.is_file():
        raise DbContaminationError(f"Missing {expected_role} DB file: {path}")
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise DbContaminationError(f"Unreadable {expected_role} DB file {path}: {exc}") from exc
    if not isinstance(data, dict):
        raise DbContaminationError(f"{expected_role} DB root must be a JSON object: {path}")
    if data.get("db_role") != expected_role:
        raise DbContaminationError(
            f"Expected db_role={expected_role!r} in {path}, got {data.get('db_role')!r}"
        )
    namespace = data.get("gateway_namespace")
    if not isinstance(namespace, str) or not namespace.strip():
        raise DbContaminationError(f"{expected_role} DB must specify a non-empty gateway_namespace: {path}")
    episodes = data.get("episodes")
    if not isinstance(episodes, list) or not episodes:
        raise DbContaminationError(f"{expected_role} DB has no episodes: {path}")
    for idx, ep in enumerate(episodes):
        if not isinstance(ep, dict):
            raise DbContaminationError(f"{expected_role} DB episode[{idx}] must be an object: {path}")
        episode_id = ep.get("episode_id")
        scenario_id = ep.get("scenario_id")
        if not isinstance(episode_id, str) or not episode_id.strip():
            raise DbContaminationError(f"{expected_role} DB episode[{idx}] missing non-empty episode_id: {path}")
        if not isinstance(scenario_id, str) or not scenario_id.strip():
            raise DbContaminationError(f"{expected_role} DB episode[{idx}] missing non-empty scenario_id: {path}")
        if ep.get("split") != expected_role:
            raise DbContaminationError(
                f"Contaminated split in {path}: episode {episode_id!r} has split={ep.get('split')!r}"
            )
    return data


def _format_display_path(path: Path, display_root: Path | None) -> str:
    if display_root is None:
        return path.as_posix()
    resolved_root = display_root.resolve()
    if path.is_relative_to(resolved_root):
        return path.relative_to(resolved_root).as_posix()
    return path.as_posix()


def verify_train_test_isolation(
    train_db: Path = DEFAULT_TRAIN_DB,
    test_db: Path = DEFAULT_TEST_DB,
    *,
    display_root: Path | None = None,
) -> DbIsolationReport:
    """Fail closed if train and test gateway DBs share paths, namespaces, episodes, or scenarios."""
    resolved_train = train_db.resolve()
    resolved_test = test_db.resolve()
    if resolved_train == resolved_test:
        raise DbContaminationError(f"Train and test DB resolve to the same file: {resolved_train}")

    train_data = _load_db(resolved_train, "train")
    test_data = _load_db(resolved_test, "test")

    if train_data["gateway_namespace"].strip() == test_data["gateway_namespace"].strip():
        raise DbContaminationError(
            f"Train and test DB share gateway_namespace: {train_data['gateway_namespace']!r}"
        )

    train_scenarios = {ep["scenario_id"] for ep in train_data["episodes"]}
    test_scenarios = {ep["scenario_id"] for ep in test_data["episodes"]}
    train_episodes = {ep["episode_id"] for ep in train_data["episodes"]}
    test_episodes = {ep["episode_id"] for ep in test_data["episodes"]}

    overlap_scenarios = tuple(sorted(train_scenarios & test_scenarios))
    overlap_episodes = tuple(sorted(train_episodes & test_episodes))
    disjoint = not overlap_scenarios and not overlap_episodes
    if not disjoint:
        raise DbContaminationError(
            f"Train/test contamination detected: scenarios={overlap_scenarios}, episodes={overlap_episodes}"
        )

    return DbIsolationReport(
        train_db_path=_format_display_path(resolved_train, display_root),
        test_db_path=_format_display_path(resolved_test, display_root),
        train_count=len(train_data["episodes"]),
        test_count=len(test_data["episodes"]),
        overlap_scenarios=overlap_scenarios,
        overlap_episodes=overlap_episodes,
        disjoint=True,
    )


def select_db_for_mode(mode: str, train_db: Path = DEFAULT_TRAIN_DB, test_db: Path = DEFAULT_TEST_DB) -> Path:
    """Route tuning/DICL exclusively to train DB and evaluation exclusively to held-out test DB."""
    if mode not in {"train", "tune", "dicl", "test", "eval", "benchmark"}:
        raise DbContaminationError(f"Unsupported DB mode: {mode!r}")
    verify_train_test_isolation(train_db, test_db)
    if mode in {"train", "tune", "dicl"}:
        return train_db.resolve()
    return test_db.resolve()
