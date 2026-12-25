# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
import copy
from pathlib import Path
import unittest


SPEC = importlib.util.spec_from_file_location("canvas_measurement_contract", Path(__file__).with_name("canvas_measurement_contract.py"))
assert SPEC and SPEC.loader
contract = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(contract)


def measurement(status="completed", complete=True):
    identity = {"ownerId": "owner", "paneId": "pane", "noteId": 1, "branchId": "branch",
                "contentRevision": 1, "pdfRevision": 1, "geometryRevision": 1, "viewportGeneration": 1,
                "viewport": [0, 0, 100, 100], "liveScale": 1.0, "pdfDemandRevision": 1, "inkDemandRevision": 1}
    layer = lambda name: {"layer": name, "applicability": "applicable", "denominator": "visible-page",
                          "requiredArea": 100.0, "missingArea": 0.0, "lowArea": 0.0, "nearHighArea": 0.0,
                          "highArea": 100.0, "vectorArea": 0.0, "invalidContentArea": 0.0,
                          "allHighTilesComplete": complete, "contentValid": True, "capacity": {key: 1 for key in contract.CAPACITY_KEYS}}
    return {"schemaVersion": 1, "fixtureVersion": "joint-v1", "trajectoryVersion": "input-v1", "thresholdVersion": "baseline-v1",
             "clock": "elapsedRealtimeNanos", "completionSignal": "frameCommit", "minimumStopSamples": 20, "thresholds": dict(contract.THRESHOLDS),
            "stops": [{"stopId": 1, "ownerId": "owner", "paneId": "pane", "noteId": 1, "branchId": "branch",
                       "reason": "open", "source": "fixture", "cacheState": "warm-raster", "stoppedAtNanos": 10,
                       "status": status, "terminalAtNanos": 30, "firstContentFrameAtNanos": 20,
                       "firstNoMissingFrameAtNanos": 30, "missingUntilNanos": 30,
                       "demandPublishedAtNanos": 10, "frameCommittedAtNanos": 30,
                        "frameToken": 1, "failureReason": None, "target": identity, "expectedOwners": ["owner"], "expectedTargets": [identity], "progress": {}}],
             "coldViews": [],
             "frames": [{"frameToken": 1, "drawnAtNanos": 20, "committedAtNanos": 30,
                        "panes": [{"identity": identity, "layers": [layer("pdf"), layer("ink")]}]}],
             "tasks": [{"layer": "pdf", "ownerId": "owner", "demandRevision": 1, "taskId": 1, "stage": "demand", "timestampNanos": 10}],
            "overflowCount": 0, "measurementCost": {"sampleCount": 1, "totalNanos": 20, "maxNanos": 20, "retainedBytesEstimate": 1},
             "workloads": [{"startedAtNanos": 10, "finishedAtNanos": 30, "fixtureId": "fixture", "pdfKind": "pdf", "inkKind": "ink", "paneCount": 1,
                            "noteId": 1, "ownerId": "owner", "fixture": {"name": "fixture"},
                            "requestedScale": 1.0, "actualScale": 1.0, "cacheState": "warm-raster", "processState": "running",
                             "documentState": "open", "nativeHandleState": "valid", "expectedVisibleContent": {"strokeCount": 1, "pageCount": 1, "policy": "fixture", "pageIds": [1], "materializedPageIds": [1]},
                             "observedVisibleContent": {"strokeCount": 1, "pageCount": 1, "policy": "observed", "pageIds": [1], "materializedPageIds": [1]}, "trajectoryId": "trajectory"}]}


class CanvasContractTest(unittest.TestCase):
    def publication_measurement(self):
        value = measurement()
        value["schemaVersion"] = 2
        stop = value["stops"][0]
        stop["finalDemandPublications"] = [{"ownerId": "owner", "layer": layer, "expectedRevision": 1,
            "publishedRevision": 1, "publishedAtNanos": 10, "identity": copy.deepcopy(stop["target"]), "status": "matched"}
            for layer in ("pdf", "ink")]
        return value

    def test_every_stage_that_the_app_records_is_known(self):
        value = measurement()
        task = value["tasks"][0]
        value["tasks"] = [{**task, "layer": "ink", "taskId": index, "stage": stage}
                          for index, stage in enumerate(("ui-rejected", "transition-pending", "transition-finished"))]
        self.assertEqual([], contract.validate_measurement(value))
        value["tasks"][0]["stage"] = "unknown"
        self.assertTrue(contract.validate_measurement(value))

    def test_schema2_requires_exact_owner_layer_publications(self):
        value = self.publication_measurement()
        self.assertEqual([], contract.validate_measurement(value))
        for field, bad in (("ownerId", "other"), ("layer", "pdf"), ("status", "missing"),
                           ("publishedRevision", 2), ("expectedRevision", True), ("publishedAtNanos", 9),
                           ("identity", None)):
            malformed = copy.deepcopy(value)
            malformed["stops"][0]["finalDemandPublications"][1][field] = bad
            self.assertTrue(contract.validate_measurement(malformed), (field, bad))
        value["stops"][0].pop("finalDemandPublications")
        self.assertTrue(contract.validate_measurement(value))

    def test_schema2_retains_missing_publication_as_failure_evidence(self):
        value = self.publication_measurement()
        stop = value["stops"][0]
        stop.update({"status": "timeout", "demandPublishedAtNanos": None, "frameCommittedAtNanos": None, "frameToken": None})
        stop["finalDemandPublications"][1].update({"identity": None, "publishedRevision": None,
            "publishedAtNanos": None, "status": "missing"})
        self.assertEqual([], contract.validate_measurement(value))
        stop["demandPublishedAtNanos"] = 10
        self.assertTrue(contract.validate_measurement(value))

    def test_schema2_stationary_pane_can_retain_only_verified_publications(self):
        value = self.publication_measurement()
        stop = value["stops"][0]
        other = dict(stop["target"], ownerId="stationary", paneId="other")
        stop["expectedOwners"].append("stationary")
        stop["expectedTargets"].append(other)
        pane = copy.deepcopy(value["frames"][0]["panes"][0]); pane["identity"] = other
        value["frames"][0]["panes"].append(pane)
        stop["finalDemandPublications"] += [{"ownerId": "stationary", "layer": layer, "expectedRevision": 1,
            "publishedRevision": 1, "publishedAtNanos": 1, "identity": copy.deepcopy(other), "status": "matched"}
            for layer in ("pdf", "ink")]
        self.assertEqual([], contract.validate_measurement(value))
        stop["finalDemandPublications"][-1]["identity"]["viewportGeneration"] += 1
        self.assertTrue(contract.validate_measurement(value))

    def test_measurement_cost_counts_times_and_bytes_reject_fractional_or_boolean_values(self):
        for key in ("sampleCount", "totalNanos", "maxNanos", "retainedBytesEstimate"):
            for bad in (1.5, True, "100", None):
                value = measurement(); value["measurementCost"][key] = bad
                self.assertTrue(contract.validate_measurement(value), (key, bad))
    def test_output_replacement_peak_has_actual_bytes_region_and_strict_types(self):
        value = measurement()
        task = {"layer": "pdf", "ownerId": "owner", "taskId": 1, "demandRevision": 1,
                "stage": "output-allocated", "timestampNanos": 22, "newOutputBytes": 100,
                "outputBytesBeforeAllocation": 150, "outputBytesAfterAllocation": 250,
                "ownerLayerBytesAfterAllocation": 200, "retiredOutputBytesAtAllocation": 50,
                "allocationOwnerAtRasterStart": "owner", "allocationScope": "output-bitmaps",
                "region": {"kind": "high-tile", "noteId": 1, "pageIndex": 1, "tileX": 0, "tileY": 1, "rasterScale": 10.0}}
        value["tasks"] = [task]
        self.assertEqual([], contract.validate_measurement(value))
        for field, bad in (("outputBytesAfterAllocation", 251), ("newOutputBytes", True),
                           ("ownerLayerBytesAfterAllocation", 251), ("region", {})):
            malformed = copy.deepcopy(value); malformed["tasks"][0][field] = bad
            self.assertTrue(contract.validate_measurement(malformed))

    def test_capacity_bytes_and_tile_counts_are_integers_not_boolean_or_fractional(self):
        for bad in (True, 1.5, "100", None):
            value = measurement(); value["frames"][0]["panes"][0]["layers"][0]["capacity"]["estimatedTargetBytes"] = bad
            self.assertTrue(contract.validate_measurement(value))
    def test_valid_contract_and_summary(self):
        value = measurement()
        self.assertEqual([], contract.validate_measurement(value))
        summary = contract.summarize_measurements(value["stops"])
        self.assertEqual(1, summary["statusCounts"]["completed"])

    def test_old_schema_and_nonfinite_identity_are_rejected(self):
        value = measurement(); value["schemaVersion"] = 0; value["stops"][0]["target"]["liveScale"] = float("nan")
        errors = contract.validate_measurement(value)
        self.assertTrue(any("schemaVersion" in error for error in errors))
        self.assertTrue(any("liveScale" in error for error in errors))

    def test_second_layer_or_first_high_frame_cannot_complete(self):
        value = measurement(complete=False)
        self.assertEqual([], contract.validate_measurement(value))
        value = measurement(); value["frames"][0]["panes"][0]["layers"].pop()
        self.assertTrue(contract.validate_measurement(value))

    def test_failure_states_are_evidence_not_success(self):
        value = measurement(status="timeout")
        self.assertEqual([], contract.validate_measurement(value))
        summary = contract.summarize_measurements(value["stops"])
        self.assertEqual(1, summary["statusCounts"]["timeout"])
        self.assertEqual({}, summary["completedLatencyDistributions"])

    def cold_view(self):
        value = measurement()
        value["coldViews"] = [{"coldViewId": 1, "ownerId": "owner", "paneId": "pane", "fixtureId": "fixture",
                                "workloadId": 1, "cacheState": "cold-raster", "status": "completed",
                                "target": copy.deepcopy(value["stops"][0]["target"]), "requestedAtNanos": 10,
                                "terminalAtNanos": 30, "failureReason": None,
                                "firstContentFrameAtNanos": 20, "firstNoMissingFrameAtNanos": 30,
                                "firstJointHighFrameAtNanos": 30, "missingUntilNanos": 30, "frameToken": 1}]
        return value

    def test_cold_view_requires_strict_typed_terminal_evidence(self):
        value = self.cold_view()
        self.assertEqual([], contract.validate_measurement(value))
        for field, bad in (("coldViewId", "1"), ("workloadId", 0), ("requestedAtNanos", None),
                           ("failureReason", 3), ("firstContentFrameAtNanos", 31)):
            malformed = copy.deepcopy(value)
            malformed["coldViews"][0][field] = bad
            with self.subTest(field=field):
                self.assertTrue(contract.validate_measurement(malformed))

        duplicate = copy.deepcopy(value)
        duplicate["coldViews"].append(copy.deepcopy(duplicate["coldViews"][0]))
        self.assertTrue(contract.validate_measurement(duplicate))

    def test_completed_cold_view_cannot_claim_a_false_or_late_frame(self):
        value = self.cold_view()
        value["coldViews"][0]["frameToken"] = None
        self.assertTrue(contract.validate_measurement(value))

    def test_cold_completion_time_and_malformed_frame_fail_closed(self):
        for field, bad in (("firstJointHighFrameAtNanos", None), ("terminalAtNanos", 40),
                           ("firstNoMissingFrameAtNanos", None)):
            value = self.cold_view(); value["coldViews"][0][field] = bad
            self.assertTrue(contract.validate_measurement(value))
        for bad in (None, {}, [], "bad"):
            value = self.cold_view(); value["frames"][0]["panes"][0]["layers"][0] = bad
            self.assertTrue(contract.validate_measurement(value))

    def test_pending_stop_with_fabricated_terminal_time_is_rejected(self):
        self.assertTrue(contract.validate_measurement(measurement(status="pending")))
        value = self.cold_view()
        value["frames"][0]["panes"][0]["layers"][0]["highArea"] = 0
        value["frames"][0]["panes"][0]["layers"][0]["missingArea"] = 100
        self.assertTrue(contract.validate_measurement(value))

    def test_optional_nulls_are_allowed_only_for_noncompleted_stops(self):
        value = measurement(status="timeout")
        for key in ("demandPublishedAtNanos", "frameCommittedAtNanos", "frameToken"):
            value["stops"][0][key] = None
        self.assertEqual([], contract.validate_measurement(value))
        value = measurement()
        value["stops"][0]["frameCommittedAtNanos"] = None
        self.assertTrue(contract.validate_measurement(value))

    def test_not_applicable_layer_and_second_incomplete_pane(self):
        value = measurement()
        pdf = value["frames"][0]["panes"][0]["layers"][0]
        pdf.update({"applicability": "not-applicable", "requiredArea": 0, "missingArea": 0, "highArea": 0})
        self.assertEqual([], contract.validate_measurement(value))
        value["frames"][0]["panes"].append({"identity": value["stops"][0]["target"], "layers": []})
        self.assertTrue(contract.validate_measurement(value))

    def test_stop_shape_and_identity_fail_closed_without_crashing(self):
        value = measurement()
        value["stops"][0].pop("terminalAtNanos")
        value["stops"][0]["target"]["ownerId"] = "other"
        self.assertTrue(contract.validate_measurement(value))

        value = measurement()
        value["frames"][0]["panes"][0]["layers"][0] = None
        self.assertTrue(contract.validate_measurement(value))

    def test_negative_times_and_non_object_array_members_are_rejected(self):
        value = measurement()
        value["stops"][0]["stoppedAtNanos"] = -1
        value["tasks"].append(None)
        self.assertTrue(contract.validate_measurement(value))

    def test_workload_contract_requires_typed_content_and_timing(self):
        value = measurement()
        workload = value["workloads"][0]
        for field, bad in (("startedAtNanos", 0), ("finishedAtNanos", 9), ("noteId", 0), ("trajectoryId", 1),
                           ("fixture", []), ("ownerId", ""), ("expectedVisibleContent", {}),
                           ("observedVisibleContent", {"strokeCount": 0, "pageCount": 0,
                                                        "pageIds": [0], "materializedPageIds": []})):
            malformed = copy.deepcopy(value)
            malformed["workloads"][0][field] = bad
            with self.subTest(field=field):
                self.assertTrue(contract.validate_measurement(malformed))

    def test_input_v1_workload_requires_bounded_input_evidence(self):
        value = measurement()
        workload = value["workloads"][0]
        workload.update({"trajectoryId": "input-v1:tap", "input": {
            "version": "input-v1", "inputAccepted": True, "source": "driver",
            "trajectoryId": "input-v1:tap", "inputDispatchCount": 1,
            "navigationFinished": True, "startedAtNanos": 10, "finishedAtNanos": 30, "durationMs": 0.02,
            "failureReason": None}})
        self.assertEqual([], contract.validate_measurement(value))
        for field, bad in (("source", ""), ("source", "  "), ("trajectoryId", ""), ("trajectoryId", "input-v0:tap")):
            malformed = copy.deepcopy(value)
            malformed["workloads"][0]["input"][field] = bad
            with self.subTest(field=field, bad=bad):
                self.assertTrue(contract.validate_measurement(malformed))
        workload["input"]["finishedAtNanos"] = 31
        self.assertTrue(contract.validate_measurement(value))

    def test_content_counter_is_nonnegative_but_source_and_layout_hashes_are_signed(self):
        value = measurement()
        value["stops"][0]["target"].update(pdfRevision=-1, geometryRevision=-1)
        self.assertEqual([], contract.validate_measurement(value))
        value["stops"][0]["target"]["contentRevision"] = -1
        self.assertTrue(contract.validate_measurement(value))

    def test_required_stop_fields_are_fail_closed_for_all_malformed_types(self):
        fields = ("stopId", "ownerId", "paneId", "noteId", "branchId", "reason", "source",
                  "stoppedAtNanos", "terminalAtNanos", "demandPublishedAtNanos",
                  "frameCommittedAtNanos", "frameToken", "target", "expectedOwners",
                  "expectedTargets", "progress")
        bad_values = (None, [], {}, "bad", False, float("nan"))
        for field in fields:
            for bad in bad_values:
                value = copy.deepcopy(measurement())
                value["stops"][0][field] = bad
                with self.subTest(field=field, bad=repr(bad)):
                    if (field in ("reason", "source") and bad == "bad") or (field == "progress" and bad == {}):
                        self.assertEqual([], contract.validate_measurement(value))
                    else:
                        self.assertTrue(contract.validate_measurement(value))

    def test_every_nested_required_type_is_rejected_without_crashing(self):
        paths = [("frames", 0, "panes"), ("frames", 0, "panes", 0, "identity"),
                 ("frames", 0, "panes", 0, "layers"), ("frames", 0, "drawnAtNanos"),
                 ("stops", 0, "cacheState"), ("stops", 0, "status"),
                 ("stops", 0, "expectedTargets", 0, "ownerId"), ("tasks", 0, "stage"),
                 ("workloads", 0, "actualScale")]
        for path in paths:
            for bad in (None, [], {}, "bad", False, float("nan")):
                value = copy.deepcopy(measurement())
                parent = value
                for key in path[:-1]: parent = parent[key]
                parent[path[-1]] = bad
                with self.subTest(path=path, bad=repr(bad)):
                    self.assertTrue(contract.validate_measurement(value))

    def test_malformed_raw_collection_boundaries_return_errors(self):
        cases = [
            ("frames", None), ("frames", {}), ("frames", []), ("frames", "bad"), ("frames", False),
            ("stops", None), ("stops", {}), ("stops", []), ("stops", "bad"), ("stops", False),
            ("coldViews", None), ("coldViews", {}), ("coldViews", "bad"), ("coldViews", False),
            ("tasks", None), ("tasks", {}), ("tasks", []), ("tasks", "bad"), ("tasks", False),
            ("workloads", None), ("workloads", {}), ("workloads", []), ("workloads", "bad"), ("workloads", False),
            ("measurementCost", None), ("measurementCost", []), ("measurementCost", "bad"),
            ("measurementCost", False),
        ]
        for field, bad in cases:
            value = measurement(); value[field] = bad
            with self.subTest(field=field, bad=repr(bad)):
                self.assertTrue(contract.validate_measurement(value))

    def test_malformed_nested_containers_and_giant_ints_fail_closed(self):
        cases = [
            (("frames", 0, "panes"), {}), (("frames", 0, "panes"), False),
            (("frames", 0, "panes", 0, "layers"), "bad"),
            (("stops", 0, "expectedTargets"), {}), (("stops", 0, "expectedTargets"), False),
            (("stops", 0, "progress"), {"panes": [{"identity": None}]}),
            (("stops", 0, "progress"), {"panes": [{"layers": [None]}]}),
        ]
        for path, bad in cases:
            value = copy.deepcopy(measurement()); parent = value
            for key in path[:-1]: parent = parent[key]
            parent[path[-1]] = bad
            with self.subTest(path=path, bad=repr(bad)):
                self.assertTrue(contract.validate_measurement(value))
        for path in (("measurementCost", "sampleCount"), ("frames", 0, "drawnAtNanos"),
                     ("stops", 0, "stoppedAtNanos")):
            value = copy.deepcopy(measurement()); parent = value
            for key in path[:-1]: parent = parent[key]
            parent[path[-1]] = 2**63
            self.assertTrue(contract.validate_measurement(value))
        for bad in (float("nan"), float("inf"), float("-inf")):
            value = measurement(); value["measurementCost"]["totalNanos"] = bad
            self.assertTrue(contract.validate_measurement(value))


if __name__ == "__main__":
    unittest.main()
