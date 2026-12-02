# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
from pathlib import Path
import unittest
import copy


MODULE_PATH = Path(__file__).with_name("compare_profile_performance.py")
SPEC = importlib.util.spec_from_file_location("compare_profile_performance", MODULE_PATH)
assert SPEC is not None and SPEC.loader is not None
compare = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(compare)


def report(refresh_rate=120.0, value=10.0):
    return {
        "environment": {
            "deviceModel": "TEST-MODEL", "androidRelease": "16", "orientation": "portrait",
            "variant": "profile", "refreshRateHz": refresh_rate, "thermalStatus": 0,
        },
        "profilePerformance": {"events": [
            {"event": "scenario-result", "scenario": "frame-pacing", "frameIntervalP95Ms": value},
        ]},
    }


def canvas_report(samples=4):
    spec = importlib.util.spec_from_file_location("contract_test", Path(__file__).with_name("test_canvas_measurement_contract.py"))
    module = importlib.util.module_from_spec(spec); spec.loader.exec_module(module)
    item = report()
    item["passed"] = True
    item["environment"].update({"physicalDeviceSerial": "physical", "buildFingerprint": "fingerprint"})
    canvas = {"valid": True, "perRunMeasurements": [], "medianScenarios": [{"scenario": "frame-pacing", "frameP95Ms": 10}]}
    item["profileCanvasPerformance"] = canvas
    for iteration in range(1, 6):
        measurement = module.measurement()
        stop = measurement["stops"][0]
        measurement["stops"] = []
        for cache in ("cold-raster", "warm-raster"):
            for sample in range(samples):
                record = copy.deepcopy(stop)
                record.update({"stopId": len(measurement["stops"]) + 1, "cacheState": cache, "fixtureId": "fixture", "trajectoryId": "ordinary",
                    "requestedScale": 1, "liveScale": 1, "paneCount": 1, "firstContentFrameAtNanos": 30, "firstNoMissingFrameAtNanos": 30})
                for pane in measurement["frames"][0]["panes"]:
                    for layer in pane["layers"]:
                        layer["capacity"] = {"visibleTargetTileCount": 2, "estimatedTargetBytes": 100,
                            "localCacheCapBytes": 256, "residentBytes": 120, "actualDisplayedBytes": 100,
                            "displayProtectedBytes": 100, "inFlightBytes": 20, "delayedRetirementBytes": 10,
                            "processCapBytes": 256, "allocatorGrantedBytes": 130, "nextReplacementBytes": 10,
                            "observedTwoLayerPeakBytes": 200, "ownerLayerPeakAllocatedBytes": 120,
                            "ownerLayerLastAllocationPeakBytes": 120, "ownerLayerAllocationCount": 2}
                measurement["stops"].append(record)
        canvas["perRunMeasurements"].append({"iteration": iteration, "measurement": measurement, "valid": True})
    canvas["measurement"] = {raw: [{"iteration": run["iteration"], **entry} for run in canvas["perRunMeasurements"] for entry in run["measurement"][key]]
        for raw, key in (("rawStops", "stops"), ("rawFrames", "frames"), ("rawTasks", "tasks"), ("rawWorkloads", "workloads"))}
    canvas["measurement"].update({"sumOverflows": 0, "costs": [{"iteration": run["iteration"], **run["measurement"]["measurementCost"]} for run in canvas["perRunMeasurements"]]})
    return item


def refresh_aggregate(item):
    canvas = item["profileCanvasPerformance"]
    runs = canvas["perRunMeasurements"]
    canvas["measurement"] = {raw: [{"iteration": run["iteration"], **entry} for run in runs for entry in run["measurement"][key]]
        for raw, key in (("rawStops", "stops"), ("rawFrames", "frames"), ("rawTasks", "tasks"), ("rawWorkloads", "workloads"))}
    canvas["measurement"].update({"sumOverflows": 0, "costs": [{"iteration": run["iteration"], **run["measurement"]["measurementCost"]} for run in runs]})


def first_open_report():
    item = canvas_report()
    for run in item["profileCanvasPerformance"]["perRunMeasurements"]:
        measurement = run["measurement"]
        for workload in measurement["workloads"]:
            workload["cacheState"] = "first-open"
        stop = measurement["stops"][0]
        measurement["coldViews"] = [{"coldViewId": 1, "ownerId": "owner", "paneId": "pane", "fixtureId": "fixture",
            "workloadId": 1, "cacheState": "first-open", "status": "completed", "target": copy.deepcopy(stop["target"]),
            "requestedAtNanos": 10, "terminalAtNanos": 30, "failureReason": None, "firstContentFrameAtNanos": 20,
            "firstNoMissingFrameAtNanos": 30, "firstJointHighFrameAtNanos": 30, "missingUntilNanos": 30, "frameToken": 1}]
    refresh_aggregate(item)
    return item


class ProfilePerformanceComparisonTest(unittest.TestCase):
    def test_compact_report_keeps_per_run_contract_and_count_checks(self):
        before = canvas_report()
        canvas = before["profileCanvasPerformance"]
        canvas["reportSchemaVersion"] = 2
        aggregate = canvas["measurement"]
        for key in ("rawStops", "rawFrames", "rawTasks", "rawWorkloads"): aggregate.pop(key)
        aggregate["sampleCounts"] = [{"iteration": run["iteration"], **{key: len(run["measurement"][key])
            for key in ("stops", "frames", "tasks", "workloads", "coldViews")}} for run in canvas["perRunMeasurements"]]
        self.assertTrue(compare.compare_reports(before, copy.deepcopy(before))["passed"])
        after = copy.deepcopy(before)
        after["profileCanvasPerformance"]["measurement"]["sampleCounts"][0]["stops"] += 1
        self.assertEqual("invalid_measurement_aggregate", compare.compare_reports(before, after)["reason"])
        after = copy.deepcopy(before)
        after["profileCanvasPerformance"]["perRunMeasurements"][0]["measurement"]["frames"] = []
        self.assertFalse(compare.compare_reports(before, after)["passed"])

    def test_failed_production_input_cannot_pass_even_with_complete_frames(self):
        before = canvas_report(); after = copy.deepcopy(before)
        workload = after["profileCanvasPerformance"]["perRunMeasurements"][0]["measurement"]["workloads"][0]
        workload.update({"trajectoryId": "input-v1:ordinary-pan", "failureReason": "input-not-accepted",
                         "input": {"version": "input-v1", "inputAccepted": False, "source": "touch", "trajectoryId": "input-v1:pan", "inputDispatchCount": 5,
                                   "navigationFinished": True, "startedAtNanos": 10, "finishedAtNanos": 30, "durationMs": .00002, "failureReason": "input-not-accepted"}})
        refresh_aggregate(after)
        result = compare.compare_reports(before, after)
        self.assertFalse(result["passed"])
        gates = [x for x in result["comparisons"] if x.get("metric") == "production-input-evidence"]
        self.assertEqual(1, len(gates), result.get("reason"))
        self.assertFalse(gates[0]["passed"])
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

        self.assertFalse(result["passed"])
        self.assertEqual("invalid_measurement_contract", result["reason"])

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
        self.assertEqual("invalid_measurement_contract", result["reason"])

    def test_rejects_empty_comparison_and_nonfinite_tolerance(self):
        empty = report(); empty["profilePerformance"]["events"] = []
        result = compare.compare_reports(empty, empty)
        self.assertFalse(result["passed"])
        self.assertEqual("empty_comparison", result["reason"])
        with self.assertRaises(ValueError):
            compare.compare_reports(report(), report(), tolerance=float("nan"))
        with self.assertRaises(ValueError):
            compare.compare_reports(report(), report(), tolerance=float("inf"))

    def test_rejects_malformed_or_empty_canvas_runs(self):
        baseline = report(); candidate = report()
        for item in (baseline, candidate):
            item.pop("profilePerformance")
            item["profileCanvasPerformance"] = {"measurement": {}}
        self.assertEqual("invalid_measurement_contract", compare.compare_reports(baseline, candidate)["reason"])

        for item in (baseline, candidate):
            item["profileCanvasPerformance"] = {"perRunMeasurements": [], "measurement": {}}
        self.assertEqual("invalid_measurement_aggregate", compare.compare_reports(baseline, candidate)["reason"])

    def test_host_aggregate_and_reused_ids_across_processes_are_validated_per_run(self):
        before = canvas_report()
        result = compare.compare_reports(before, copy.deepcopy(before))
        self.assertTrue(result["passed"], result.get("reason"))

    def test_rejects_invalid_per_run_valid_flags(self):
        for valid in (False, None, "true"):
            with self.subTest(valid=valid):
                before = canvas_report()
                before["profileCanvasPerformance"]["perRunMeasurements"][0]["valid"] = valid
                result = compare.compare_reports(before, copy.deepcopy(before))
                self.assertFalse(result["passed"])
                self.assertEqual("invalid_measurement_aggregate", result["reason"])

        before = canvas_report()
        before["profileCanvasPerformance"]["perRunMeasurements"][0].pop("valid")
        result = compare.compare_reports(before, copy.deepcopy(before))
        self.assertFalse(result["passed"])
        self.assertEqual("invalid_measurement_aggregate", result["reason"])

    def test_rejects_invalid_or_duplicate_per_run_iterations(self):
        for iteration in (0, -1, True, False):
            with self.subTest(iteration=iteration):
                before = canvas_report()
                before["profileCanvasPerformance"]["perRunMeasurements"][0]["iteration"] = iteration
                result = compare.compare_reports(before, copy.deepcopy(before))
                self.assertFalse(result["passed"])
                self.assertEqual("invalid_measurement_aggregate", result["reason"])

        before = canvas_report()
        runs = before["profileCanvasPerformance"]["perRunMeasurements"]
        runs[1]["iteration"] = runs[0]["iteration"]
        result = compare.compare_reports(before, copy.deepcopy(before))
        self.assertFalse(result["passed"])
        self.assertEqual("invalid_measurement_aggregate", result["reason"])

    def test_insufficient_stop_samples_fail_not_skip(self):
        item = canvas_report(samples=1)
        self.assertFalse(compare.compare_reports(item, item)["passed"])

    def test_absolute_latency_and_tampered_aggregate_fail(self):
        before = canvas_report()
        after = copy.deepcopy(before)
        after["profileCanvasPerformance"]["measurement"]["rawStops"].pop()
        self.assertEqual("invalid_measurement_aggregate", compare.compare_reports(before, after)["reason"])

    def test_malformed_scenario_identity_returns_failure_not_exception(self):
        item = report(); item["profilePerformance"]["events"][0]["scenario"] = []
        self.assertEqual("invalid_scenario_identity", compare.compare_reports(item, item)["reason"])

    def test_first_open_requires_completed_cold_view_and_absolute_thresholds(self):
        baseline = first_open_report()
        missing = copy.deepcopy(baseline)
        for run in missing["profileCanvasPerformance"]["perRunMeasurements"]:
            run["measurement"]["coldViews"] = []
        refresh_aggregate(missing)
        self.assertFalse(compare.compare_reports(baseline, missing)["passed"])
        slow = copy.deepcopy(baseline)
        for run in slow["profileCanvasPerformance"]["perRunMeasurements"]:
            view = run["measurement"]["coldViews"][0]
            view["status"] = "timeout"
            view["failureReason"] = "deadline"
        refresh_aggregate(slow)
        self.assertFalse(compare.compare_reports(baseline, slow)["passed"])

    def test_later_run_cold_evidence_cannot_borrow_first_run(self):
        baseline = first_open_report()
        self.assertTrue(compare.compare_reports(baseline, baseline)["passed"])
        missing = copy.deepcopy(baseline)
        missing["profileCanvasPerformance"]["perRunMeasurements"][1]["measurement"]["coldViews"] = []
        refresh_aggregate(missing)
        result = compare.compare_reports(baseline, missing)
        self.assertFalse(result["passed"])
        self.assertTrue(any(x.get("metric") == "first-open-cold-view" and x.get("iteration") == 2 and not x["passed"] for x in result["comparisons"]))

    def test_nested_physical_peak_and_malformed_hash_cannot_be_skipped(self):
        baseline = canvas_report()
        after = copy.deepcopy(baseline)
        for run in after["profileCanvasPerformance"]["perRunMeasurements"]:
            for layer in run["measurement"]["frames"][0]["panes"][0]["layers"]:
                layer["capacity"]["observedTwoLayerPeakBytes"] = layer["capacity"]["processCapBytes"] * 2
        refresh_aggregate(after)
        result = compare.compare_reports(baseline, after)
        self.assertFalse(result["passed"])
        self.assertTrue(any(x.get("metric") == "observed-two-layer-peak" and not x["passed"] for x in result["comparisons"]))
        for sha in (None, [], {}, "changed"):
            malformed = copy.deepcopy(baseline)
            for run in malformed["profileCanvasPerformance"]["perRunMeasurements"]:
                run["measurement"]["workloads"][0]["fixture"] = {"sha256": sha}
            refresh_aggregate(malformed)
            self.assertFalse(compare.compare_reports(baseline, malformed)["passed"])

    def test_capacity_caps_replacements_and_fixture_hash_are_compared(self):
        baseline = canvas_report()
        raised = copy.deepcopy(baseline)
        for run in raised["profileCanvasPerformance"]["perRunMeasurements"]:
            for frame in run["measurement"]["frames"]:
                for layer in frame["panes"][0]["layers"]:
                    layer["capacity"]["localCacheCapBytes"] = 512
                    layer["capacity"]["processCapBytes"] = 512
        refresh_aggregate(raised)
        self.assertFalse(compare.compare_reports(baseline, raised)["passed"])

        overcap = copy.deepcopy(baseline)
        for run in overcap["profileCanvasPerformance"]["perRunMeasurements"]:
            for frame in run["measurement"]["frames"]:
                for layer in frame["panes"][0]["layers"]:
                    layer["capacity"]["nextReplacementBytes"] = 200
        refresh_aggregate(overcap)
        self.assertFalse(compare.compare_reports(baseline, overcap)["passed"])

        hashed = copy.deepcopy(baseline)
        for run in hashed["profileCanvasPerformance"]["perRunMeasurements"]:
            run["measurement"]["workloads"][0]["fixture"] = {"sha256": "changed"}
        refresh_aggregate(hashed)
        self.assertFalse(compare.compare_reports(baseline, hashed)["passed"])


if __name__ == "__main__":
    unittest.main()
