import json
import tempfile
import unittest
import zipfile
from pathlib import Path
from apex9_energy import compare, snapshot


class EnergyReportTest(unittest.TestCase):
    def setUp(self):
        self.a = dict(intervalId="a", elapsedMs=60_000, counters={"wear.tx.bytes": 200})
        self.b = dict(intervalId="a", elapsedMs=3_660_000, counters={"wear.tx.bytes": 300, "activity.hc.reads": 10})

    def test_rates_and_new_counter(self):
        report = compare(self.b, self.a)
        self.assertEqual(report["perHour"], {"wear.tx.bytes": 100, "activity.hc.reads": 10})

    def test_restarts_resets_and_legacy_lack_of_identity(self):
        for bad in [dict(self.b, intervalId="b"), dict(self.b, elapsedMs=60_000), dict(self.b, counters={})]:
            with self.assertRaises(ValueError):
                compare(bad, self.a)
        legacy = dict(self.b)
        del legacy["intervalId"]
        with self.assertRaises(ValueError):
            compare(legacy, self.a)
        self.assertEqual(compare(legacy)["scope"], "process_lifetime")

    def test_only_energy_is_exported(self):
        with tempfile.TemporaryDirectory() as root:
            file = Path(root) / "data.zip"
            with zipfile.ZipFile(file, "w") as archive:
                archive.writestr("build-provenance.json", json.dumps(dict(energyRuntime=self.b, extra="irrelevant")))
                archive.writestr("therapy.json", "unused")
            self.assertEqual(snapshot(file), self.b)


if __name__ == "__main__":
    unittest.main()
