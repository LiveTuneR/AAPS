"""Exercise the actual Room SELECT predicates using an isolated SQLite memory database."""
import re
import sqlite3
import unittest
from contextlib import closing
from pathlib import Path


DAO = Path(__file__).resolve().parents[2] / "database/impl/src/commonMain/kotlin/app/aaps/database/daos"


def query(name, method):
    source = (DAO / (name + "Dao.kt")).read_text(encoding="utf-8")
    match = re.search(r'@Query\("([^"]+)"\)\s+suspend fun ' + method + r"\(", source)
    if not match:
        raise AssertionError(f"Missing {name}.{method}")
    return re.sub(r"\$TABLE_(HEART_RATE|STEPS_COUNT)", "observations", match[1])


class ActivityQueriesTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute("CREATE TABLE observations (id INTEGER, timestamp INTEGER, isValid INTEGER, referenceId INTEGER)")
        self.db.executemany("INSERT INTO observations VALUES(?,?,?,?)", [
            (1, 100, 1, None), (2, 200, 1, None), (3, 300, 0, None), (4, 400, 1, 2)
        ])

    def ids(self, name, method):
        with closing(self.db.execute(query(name, method), dict(timestamp=100, startMillis=100,
                    endMillis=500, since=1, until=500, limit=10, offset=0))) as result:
            return [r[0] for r in result]

    def test_only_valid_current_rows_reach_observers(self):
        for stream in ("HeartRate", "StepsCount"):
            for method in ("getFromTime", "getFromTimeToTime"):
                self.assertEqual(self.ids(stream, method), [1, 2])

    def test_newest_invalid_steps_cannot_displace_the_latest_real_record(self):
        for method in ("getLastStepsCountFromTime", "getLastStepsCountFromTimeToTime"):
            self.assertEqual(self.ids("StepsCount", method), [2])

    def test_export_still_sees_invalidations_and_versions(self):
        for stream in ("HeartRate", "StepsCount"):
            self.assertCountEqual(self.ids(stream, "getNewEntriesSince"), [1, 2, 3, 4])


if __name__ == "__main__":
    unittest.main()
