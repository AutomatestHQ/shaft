import json
import unittest
from pathlib import Path

from scheduler.abc_cba import balanced, schedule
from scheduler.inconclusive import verdict


class SchedulerTest(unittest.TestCase):
    def test_abc_cba_is_balanced_and_noise_is_inconclusive(self) -> None:
        rows = schedule(7, rounds=4)
        self.assertTrue(balanced(rows))
        self.assertEqual("INCONCLUSIVE", verdict([1.0, 1.1, 0.9], [1.05, 1.0, 1.2]))
        schema = json.loads(
            (Path(__file__).resolve().parents[1] / "schema" / "benchmark-results-v1.json").read_text()
        )
        self.assertEqual("automatest.bench.results/v1", schema["properties"]["schema"]["const"])


if __name__ == "__main__":
    unittest.main()
