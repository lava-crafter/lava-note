# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import json
import tempfile
import unittest
from pathlib import Path

from analyze_vmhwm_semantics import audit_raw, audit_series, run


class VmHwmSemanticsTest(unittest.TestCase):
    def test_drop_while_equal_to_rss_is_consistent(self):
        result = audit_series([(100, 100), (120, 120), (112, 112), (130, 130)])
        self.assertEqual(len(result["decreases"]), 1)
        self.assertEqual(result["decreases"][0]["dropKb"], 8)
        self.assertTrue(result["decreases"][0]["beforeEqualsRss"])
        self.assertFalse(result["predictionRefuted"])

    def test_drop_from_stored_value_refutes(self):
        result = audit_series([(100, 150), (100, 140)])
        self.assertEqual(result["decreasesWithHwmAboveRssBefore"], 1)
        self.assertTrue(result["predictionRefuted"])

    def test_stored_value_is_floor_for_later_samples(self):
        result = audit_series([(100, 150), (160, 160), (149, 149)])
        self.assertEqual(result["storedFloorViolations"][0]["floorKb"], 150)
        self.assertTrue(result["predictionRefuted"])
        self.assertFalse(audit_series([(100, 150), (160, 160), (150, 150)])["predictionRefuted"])

    def test_hwm_below_rss_refutes(self):
        self.assertTrue(audit_series([(100, 99)])["predictionRefuted"])

    def test_bool_and_missing_values_ignored(self):
        data = {"runId": "r", "records": [{"rssKb": True, "rssHighWaterKb": 1}, {"rssKb": 5}]}
        self.assertIsNone(audit_raw(data))

    def test_run_dedupes_identical_files(self):
        raw = {"runId": "r", "processId": 1, "records": [{"rssKb": 10, "rssHighWaterKb": 10},
                                                          {"rssKb": 9, "rssHighWaterKb": 9}]}
        with tempfile.TemporaryDirectory() as tmp:
            for name in ("a.json", "b/c.json"):
                path = Path(tmp, "in", name)
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(json.dumps(raw))
            report = run(Path(tmp, "in"), Path(tmp, "out.json"))
        self.assertEqual(report["totals"]["rawFiles"], 1)
        self.assertEqual(report["files"][0]["paths"], ["a.json", "b/c.json"])
        self.assertEqual(report["totals"]["decreases"], 1)
        self.assertFalse(report["predictionRefuted"])
        self.assertFalse(report["acceptanceEligible"])


if __name__ == "__main__":
    unittest.main()
