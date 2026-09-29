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

    def test_rejects_different_thermal_status(self):
        baseline = report()
        candidate = report()
        baseline["environment"]["thermalStatus"] = 0
        candidate["environment"]["thermalStatus"] = 2

        result = compare.compare_reports(baseline, candidate)

        self.assertFalse(result["passed"])
        self.assertEqual("environment_mismatch", result["reason"])

    def test_dumpsys_thermal_status_ignores_volatile_temperatures_but_not_throttling(self):
        baseline = report()
        candidate = report()
        baseline["environment"]["thermalStatus"] = "ThermalEventListeners: callbacks: 3\nThermal Status: 0\nTemperature: 25.7"
        candidate["environment"]["thermalStatus"] = "ThermalEventListeners: callbacks: 6\nThermal Status: 0\nTemperature: 33.1"
        self.assertTrue(compare.compare_reports(baseline, candidate)["passed"])

        candidate["environment"]["thermalStatus"] = "Thermal Status: 2\nTemperature: 33.1"
        mismatch = compare.compare_reports(baseline, candidate)
        self.assertEqual("environment_mismatch", mismatch["reason"])
        self.assertEqual({"baseline": 0, "candidate": 2}, mismatch["mismatches"]["thermalStatus"])

    def test_unparseable_thermal_status_does_not_match_a_known_status(self):
        baseline = report()
        candidate = report()
        baseline["environment"]["thermalStatus"] = "Thermal Status: 0"
        candidate["environment"]["thermalStatus"] = "status unavailable"
        self.assertEqual("environment_mismatch", compare.compare_reports(baseline, candidate)["reason"])

    def test_allows_matching_environment_within_tolerance(self):
        result = compare.compare_reports(report(value=10.0), report(value=10.4), tolerance=0.05)
        self.assertTrue(result["passed"])

    def test_compares_real_canvas_medians_with_stroke_cardinality(self):
        baseline = report()
        candidate = report()
        baseline.pop("profilePerformance")
        candidate.pop("profilePerformance")
        baseline["passed"] = True
        candidate["passed"] = True
        baseline["profileCanvasPerformance"] = {"valid": True, "medianScenarios": [
            {"scenario": "canvas-strokes", "strokeCount": 1_000, "appendMs": 10.0},
            {"scenario": "canvas-strokes", "strokeCount": 10_000, "appendMs": 20.0},
        ]}
        candidate["profileCanvasPerformance"] = {"valid": True, "medianScenarios": [
            {"scenario": "canvas-strokes", "strokeCount": 1_000, "appendMs": 10.4},
            {"scenario": "canvas-strokes", "strokeCount": 10_000, "appendMs": 20.8},
        ]}

        result = compare.compare_reports(baseline, candidate, tolerance=0.05)

        self.assertTrue(result["passed"])
        self.assertEqual(2, len(result["comparisons"]))

    def test_rejects_invalid_real_canvas_report(self):
        baseline = report()
        candidate = report()
        baseline.pop("profilePerformance")
        candidate.pop("profilePerformance")
        baseline.update({
            "passed": True,
            "profileCanvasPerformance": {"valid": True, "medianScenarios": []},
        })
        candidate.update({
            "passed": False,
            "profileCanvasPerformance": {"valid": False, "medianScenarios": []},
        })

        result = compare.compare_reports(baseline, candidate)

        self.assertFalse(result["passed"])
        self.assertEqual("invalid_profile_canvas_report", result["reason"])
        self.assertEqual(["candidate"], result["invalidReports"])


if __name__ == "__main__":
    unittest.main()
