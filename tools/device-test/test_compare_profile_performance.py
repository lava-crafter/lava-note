import importlib.util
from pathlib import Path
import unittest


MODULE_PATH = Path(__file__).with_name("compare_profile_performance.py")
SPEC = importlib.util.spec_from_file_location("compare_profile_performance", MODULE_PATH)
assert SPEC is not None and SPEC.loader is not None
compare = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(compare)


def report(refresh_rate=120.0, value=10.0):
    return {
        "environment": {
            "deviceModel": "TEST-MODEL", "androidRelease": "16", "orientation": "portrait",
            "variant": "profile", "refreshRateHz": refresh_rate,
        },
        "profilePerformance": {"events": [
            {"event": "scenario-result", "scenario": "frame-pacing", "frameIntervalP95Ms": value},
        ]},
    }


class ProfilePerformanceComparisonTest(unittest.TestCase):
    def test_rejects_different_refresh_rate(self):
        result = compare.compare_reports(report(), report(refresh_rate=60.0))
        self.assertFalse(result["passed"])
        self.assertEqual("environment_mismatch", result["reason"])

    def test_allows_matching_environment_within_tolerance(self):
        result = compare.compare_reports(report(value=10.0), report(value=10.4), tolerance=0.05)
        self.assertTrue(result["passed"])


if __name__ == "__main__":
    unittest.main()
