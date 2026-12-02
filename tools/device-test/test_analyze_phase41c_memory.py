# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import copy
import importlib.util
import math
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("memory", Path(__file__).with_name("analyze_phase41c_memory.py"))
m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)


def batch():
    d={"schemaVersion":1,"contract":"phase41c-memory-v1","runId":"r","iteration":1,"processId":1,"processStartTicks":"1","paneCount":1,"density":1000,"productionCapBytes":100*M,"fixture":{"pdfPageCount":100,"strokeCount":10000,"visiblePageStrokeCount":1000,"pdfKind":"mixed","version":"phase41c-memory-v1","sha256":"a"*64},"completedCycles":30,"failure":None,"records":[]}
    t=10
    for c in range(-2,30):
        for s in m.STAGES:
            alloc={"capBytes":100*M,"grantedBytes":0,"peakGrantedBytes":0,"retiredBytes":0,"leaseCount":0}
            life={"actualAllocatedBytes":0,"delayedRetirementBytes":0,"observedTwoLayerPeakBytes":0,"allocationCount":0,"physicalReleaseCount":0}
            for kind in ("sample","checkpoint"):
                r={"kind":kind,"atNanos":t,"cycle":c,"stage":s,"nativeHeapAllocatedBytes":M,"pssKb":1000,"rssKb":1000,"rssHighWaterKb":1000,"allocator":copy.deepcopy(alloc),"allocationLifetime":copy.deepcopy(life),"measurementOverflowCount":0}
                if kind=="checkpoint":
                    ident=[] if s in ("hidden","closed") else [{"ownerId":"o","noteId":1,"branchId":"b","contentRevision":1}]
                    scale={"scale675":6.75,"scale10":10.}.get(s,1.)
                    r.update(valid=True,identity=ident,inputState=[{"scale":scale,"visibleStrokeCount":1000} for _ in ident],requestedAtNanos=t-2,
                        commonFrame={"drawnAtNanos":t-1,"committedAtNanos":t,"panes":[{"identity":copy.deepcopy(item),"layers":[{"layer":name,"applicability":"applicable","contentValid":True,"requiredArea":1.,"missingArea":0.,"lowArea":0.,"nearHighArea":0.,"invalidContentArea":0.,"highArea":1.} for name in ("pdf","ink")]} for item in ident]})
                d["records"].append(r); t+=10
    return d
M=1024*1024


def lifecycle_batch():
    d = batch()
    d.update(contract="phase41c-memory-v2", acceptanceRevision="phase41c-lifecycle-v3",
             fixturePreparationScope="isolated-before-measured-process;pdf-creator-not-workload",
             persistenceCompletionScope="production-jobs-within-original-close-window-v1")
    d["fixture"].update(version="phase41c-memory-v2", pageWidth=1190, pageHeight=1684, tileFactor=2,
                        preparedByPid=100, preparedProcessStartTicks="100")
    d["persistenceOutcomeScope"] = "process-cumulative-observed-failure-events-v1"
    for r in d["records"]:
        if r["kind"] != "checkpoint":
            continue
        if r["stage"] == "closed":
            r.update(pendingPersistenceJobs=0, persistenceFailureEvents=0, persistenceCancellationEvents=0)
        r.update(accountingCoherent=True, collectionWindowStable=True,
                 collectionStartedAtNanos=r["atNanos"]-1, collectionEndedAtNanos=r["atNanos"]+1,
                 accountingSnapshotAttempts=1, accountingAfterGeneration=0)
        r["allocator"]["generation"] = 0
        if r["stage"] == "edit":
            r.update(beforeContentRevision=0, beforeStrokeCount=1000, restoredStrokeCount=1000, undoSteps=1,
                     edit={"inputAccepted": True, "erasedStrokeCount": 1, "beforeScale": 10,
                           "editInput": {"inputAccepted": True, "admissionObserved": True,
                                         "targetRemoved": True, "inputDispatchCount": 6}})
    return d


class AnalyzerTest(unittest.TestCase):
    def test_short_native_window_cannot_be_disguised_as_full_acceptance(self):
        for value in ("single-cycle", "", True, None):
            d = lifecycle_batch(); d["memoryDiagnosticWindow"] = value
            result = m.analyze(d)
            self.assertFalse(result["assessments"]["phase41cLifecycle"]["passed"])
            self.assertIn("evidenceInsufficient: shortened native-owner window is not acceptance evidence", result["reasons"])

    def test_debuggable_profile_clone_never_becomes_acceptance(self):
        for fixture in (batch, lifecycle_batch):
            for value in (True, 1, "false", None):
                with self.subTest(fixture=fixture.__name__, value=value):
                    d = fixture(); d["profileAppDebuggable"] = value
                    result = m.analyze(d)
                    self.assertFalse(result["passed"])
                    self.assertFalse(result["assessments"]["phase41cLifecycle"]["passed"])
                    self.assertIn("evidenceInsufficient: debuggable Profile clone is not acceptance evidence", result["reasons"])
            d = fixture(); d["profileAppDebuggable"] = False
            self.assertTrue(m.analyze(d)["passed"])

    def test_all_diagnostic_flags_and_actual_record_fields_reject_with_or_without_mode(self):
        for mode in (None, "none"):
            base = lifecycle_batch()
            if mode is not None:
                base.update(lifecycleDiagnosticMode=mode, lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
            for flag in ("sdkBufferReferenceDiagnostics", "sdkNativePointerObserverDiagnostics", "naturalClosedFrameDiagnostics",
                         "lifecycleWeakReferenceDiagnostics", "artGcProgressDiagnostics", "renderNodeTerminalHelperInitialized",
                         "nativeModelIsolationDiagnostics", "meshFormatCopyDiagnostics", "sdkFormatVariantDiagnostics"):
                for value in (True, 1, "false"):
                    with self.subTest(mode=mode, flag=flag, value=value):
                        bad = copy.deepcopy(base); bad[flag] = value
                        self.assertFalse(m.analyze(bad)["assessments"]["phase41cLifecycle"]["passed"])
            for field in ("lifecycleReferences", "lifecycleDiagnosticMemory", "artGcProgressDiagnostic",
                          "naturalClosedFrameDiagnostic", "naturalClosedFrameDiagnosticFinal"):
                bad = copy.deepcopy(base); bad["records"][0][field] = {"scope": "diagnostic"}
                self.assertFalse(m.analyze(bad)["assessments"]["phase41cLifecycle"]["passed"])
            good = copy.deepcopy(base); good["sdkBufferReferenceDiagnostics"] = False
            good["records"][0]["artGcProgressDiagnostic"] = None
            self.assertTrue(m.analyze(good)["assessments"]["phase41cLifecycle"]["passed"])

    def test_missing_outcome_scope_and_malformed_records_fail_without_exception(self):
        d = lifecycle_batch(); d.pop("persistenceOutcomeScope"); d["records"] = None
        self.assertFalse(m.analyze(d)["passed"])

    def test_persistence_outcome_scope_is_fail_closed(self):
        self.assertTrue(m.analyze(lifecycle_batch())["passed"])
        for field, value in (("persistenceFailureEvents", 1), ("persistenceCancellationEvents", 1),
                             ("persistenceFailureEvents", True), ("persistenceCancellationEvents", -1),
                             ("persistenceFailureEvents", "missing")):
            bad = lifecycle_batch()
            row = next(r for r in bad["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed")
            if value == "missing": row.pop(field)
            else: row[field] = value
            self.assertFalse(m.analyze(bad)["assessments"]["phase41cLifecycle"]["passed"])
        for scope in ("unknown", None):
            bad = lifecycle_batch(); bad["persistenceOutcomeScope"] = scope
            self.assertFalse(m.analyze(bad)["passed"])
        bad = lifecycle_batch(); bad.pop("persistenceOutcomeScope")
        row = next(r for r in bad["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed")
        row["persistenceFailureEvents"] = 1
        self.assertFalse(m.analyze(bad)["passed"])

    def test_legacy_missing_diagnostic_mode_and_record_diagnostic(self):
        d = lifecycle_batch(); d["lifecycleDiagnosticMode"] = "none"
        d.pop("lifecycleDiagnosticMode")
        self.assertTrue(m.analyze(d)["passed"])
        d["records"][0]["diagnostic"] = "probe"
        self.assertFalse(m.analyze(d)["passed"])

    def test_memory_only_mode_remains_rejected_even_if_marker_is_removed(self):
        for marker in (True, False):
            d = lifecycle_batch()
            d.update(lifecycleDiagnosticMode="memory-only", lifecycleReferenceDiagnostics=marker,
                     lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
            result = m.analyze(d)["assessments"]["phase41cLifecycle"]
            self.assertFalse(result["passed"])
            self.assertTrue(result["evidenceInsufficient"])
            self.assertIn("evidenceInsufficient: memory diagnostic mode is not acceptance evidence", result["reasons"])

    def test_calibration_flags_and_unstripped_costs_fail_closed(self):
        for key, value in (("memoryCalibrationMode", True), ("memoryCalibrationMode", "standard"),
                           ("memoryCalibrationDiagnostics", "true"), ("memoryCalibrationDiagnostics", [])):
            d = lifecycle_batch(); d[key] = value
            self.assertFalse(m.analyze(d)["passed"], (key, value))
        for header, row in (({"calibrationTotals": {"reads": 1}}, None),
                            ({}, {"calibrationCost": {"bytes": 1}})):
            d = lifecycle_batch(); d.update(header)
            if row is not None: d["records"][0].update(row)
            self.assertFalse(m.analyze(d)["passed"])
        for totals in ([1], [], "unknown", "", True, 1):
            d = lifecycle_batch(); d["calibrationTotals"] = totals
            self.assertFalse(m.analyze(d)["passed"])

    def test_none_mode_preserves_growth_gate_and_rejects_inconsistent_probe_flags(self):
        d = lifecycle_batch()
        d.update(lifecycleDiagnosticMode="none", lifecycleReferenceDiagnostics=False,
                 lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
        self.assertTrue(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"])
        for key, value in (("lifecycleDiagnosticMode", "unknown"), ("lifecycleWeakReferenceDiagnostics", True),
                           ("artGcProgressDiagnostics", True), ("lifecycleReferenceDiagnostics", True)):
            bad = copy.deepcopy(d); bad[key] = value
            self.assertFalse(m.analyze(bad)["assessments"]["phase41cLifecycle"]["passed"])

    def test_graphics_retirement_evidence_never_becomes_acceptance_when_mode_markers_removed(self):
        for values in ({"inkGraphicsRetirementDiagnostics": True},
                       {"inkGraphicsRetirementDiagnosticFinal": {"totalCloseObservedCount": 192}}):
            data = lifecycle_batch()
            data.update(values)
            result = m.analyze(data)["assessments"]["phase41cLifecycle"]
            self.assertFalse(result["passed"])
            self.assertTrue(result["evidenceInsufficient"])

    def test_closed_settle_hold_never_becomes_acceptance_when_mode_markers_removed(self):
        for values in ({"closedSettleDiagnostics": True}, {"closedSettleDiagnosticContract": "phase6-closed-settle-v1"},
                       {"closedSettleDiagnosticFinal": {"captures": []}}):
            data = lifecycle_batch()
            data.update(values)
            result = m.analyze(data)["assessments"]["phase41cLifecycle"]
            self.assertFalse(result["passed"])
            self.assertTrue(result["evidenceInsufficient"])

    def test_registered_persistence_close_barrier_rejects_unfinished_work(self):
        d = lifecycle_batch()
        self.assertTrue(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"])
        for value in ("missing", None, True, False, 1.5, "0", -1, 1):
            bad = copy.deepcopy(d)
            row = next(r for r in bad["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed")
            if value == "missing": row.pop("pendingPersistenceJobs")
            else: row["pendingPersistenceJobs"] = value
            result = m.analyze(bad)
            self.assertFalse(result["assessments"]["phase41cLifecycle"]["passed"])
            if value == "missing" or value is None or type(value) is not int or value < 0:
                self.assertTrue(result["evidenceInsufficient"], value)
                self.assertNotIn("hardlimitfail: closed persistence work remains",
                                 result["assessments"]["phase41cLifecycle"]["reasons"])
        bad = copy.deepcopy(d); bad.pop("persistenceCompletionScope")
        self.assertFalse(m.analyze(bad)["assessments"]["phase41cLifecycle"]["passed"])
        bad = copy.deepcopy(d); bad["persistenceCompletionScope"] = "wrong"
        self.assertFalse(m.analyze(bad)["assessments"]["phase41cLifecycle"]["passed"])
        legacy = batch()
        self.assertTrue(m.analyze(legacy)["passed"])
        legacy["persistenceCompletionScope"] = "production-jobs-within-original-close-window-v1"
        for row in legacy["records"]:
            if row["kind"] == "checkpoint" and row["stage"] == "closed":
                row["pendingPersistenceJobs"] = 0
        self.assertTrue(m.analyze(legacy)["passed"])
        close_row = next(r for r in legacy["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed")
        close_row["pendingPersistenceJobs"] = 1
        self.assertFalse(m.analyze(legacy)["passed"])

    def test_legacy_missing_growth_endpoint_is_not_newly_accepted(self):
        for field in ("nativeHeapAllocatedBytes", "pssKb"):
            for value in ("missing", None):
                for cycle in (0, 25):
                    d = batch()
                    row = next(r for r in d["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed" and r["cycle"] == cycle)
                    if value == "missing": row.pop(field)
                    else: row[field] = value
                    result = m.analyze(d)
                    self.assertFalse(result["passed"], (field, value, cycle))
                    self.assertTrue(result["evidenceInsufficient"], (field, value, cycle))

    def test_growth_thresholds_remain_inclusive_and_unchanged(self):
        for native_delta, pss_delta, expected in ((8*M, 16*1024, True),
                                                  (8*M+1, 16*1024, False),
                                                  (8*M, 16*1024+1, False)):
            d = lifecycle_batch()
            for row in d["records"]:
                if row["stage"] == "closed" and row["cycle"] >= 25:
                    row["nativeHeapAllocatedBytes"] += native_delta
                    row["pssKb"] += pss_delta
            result = m.analyze(d)["assessments"]["phase41cLifecycle"]
            self.assertEqual(expected, result["passed"], (native_delta, pss_delta))
            self.assertFalse(result["evidenceInsufficient"])

    def test_closed_growth_requires_all_valid_endpoint_checkpoints_even_with_samples(self):
        for field in ("nativeHeapAllocatedBytes", "pssKb"):
            for bad_value in ("missing", None, True, "invalid"):
                for endpoint in (range(5), range(25, 30)):
                    d = lifecycle_batch()
                    row = next(r for r in d["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed" and r["cycle"] in endpoint)
                    if bad_value == "missing": row.pop(field)
                    else: row[field] = bad_value
                    self.assertFalse(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"], (field, bad_value, endpoint))
        for endpoint in (range(5), range(25, 30)):
            d = lifecycle_batch()
            rows = [r for r in d["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed" and r["cycle"] in endpoint]
            for r in rows: r.pop("pssKb")
            result = m.analyze(d)
            self.assertFalse(result["assessments"]["phase41cLifecycle"]["passed"])
            self.assertTrue(result["evidenceInsufficient"])
        d = lifecycle_batch()
        for r in d["records"]:
            if r["kind"] == "checkpoint" and r["stage"] == "closed" and r["cycle"] >= 25:
                r["nativeHeapAllocatedBytes"] += 20*M
                r["pssKb"] += 30*1024
        self.assertFalse(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"])
        # Even a real over-limit trajectory cannot pass when an endpoint PSS checkpoint is absent.
        row = next(r for r in d["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed" and r["cycle"] == 25)
        row.pop("pssKb")
        for r in d["records"]:
            if r["kind"] == "sample" and r["stage"] == "closed" and r["cycle"] >= 25:
                r["nativeHeapAllocatedBytes"] += 20*M
                r["pssKb"] += 30*1024
        result = m.analyze(d)
        self.assertFalse(result["passed"])
        self.assertTrue(result["evidenceInsufficient"])

    def test_disk_spooled_storage_does_not_relax_any_lifecycle_gate(self):
        d = lifecycle_batch()
        d["evidenceStorageVersion"] = "disk-spooled-raw-json-v1"
        self.assertTrue(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"])
        d["records"][-1]["allocationLifetime"]["actualAllocatedBytes"] = 1
        self.assertFalse(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"])

    def test_revised_lifecycle_is_independent_of_absolute_budget_but_not_legacy_joint(self):
        d = lifecycle_batch()
        for r in d["records"]:
            r.update(pssKb=10**9, nativeHeapAllocatedBytes=10**12, rssHighWaterKb=10**9)
        result = m.analyze(d)
        self.assertFalse(result["passed"])
        self.assertTrue(result["assessments"]["phase41cLifecycle"]["passed"], result)
        self.assertFalse(result["assessments"]["phase41dSystemBudget"]["passed"])
        self.assertFalse(result["assessments"]["phase41dSystemBudget"]["stageAcceptanceAsserted"])
        self.assertEqual("lifecycle-window", result["assessments"]["phase41dSystemBudget"]["workloadScope"])
        self.assertTrue(result["assessments"]["measurementValidity"]["passed"])
        self.assertTrue(result["assessments"]["phase41cLifecycle"]["mechanismEvidenceRequired"])

    def test_old_batch_is_never_retroactively_accepted_as_revised_lifecycle(self):
        self.assertTrue(m.analyze(batch())["passed"])
        self.assertFalse(m.analyze(batch())["assessments"]["phase41cLifecycle"]["passed"])

    def test_rss_counter_fault_stays_visible_without_masking_lifecycle_evidence(self):
        d = lifecycle_batch()
        d["records"][0]["rssHighWaterKb"] += 1
        result = m.analyze(d)
        self.assertFalse(result["passed"])
        self.assertFalse(result["assessments"]["measurementValidity"]["passed"])
        self.assertFalse(result["assessments"]["phase41dSystemBudget"]["passed"])
        self.assertTrue(result["assessments"]["phase41cLifecycle"]["passed"])
        self.assertEqual(1001, result["metrics"]["observedMax"]["rssHighWaterKb"])

    def test_content_coverage_not_full_high_is_the_lifecycle_frame_gate(self):
        d = lifecycle_batch()
        layer = d["records"][1]["commonFrame"]["panes"][0]["layers"][0]
        layer.update(highArea=0., lowArea=1.)
        r = m.analyze(d)
        self.assertFalse(r["passed"])
        self.assertFalse(r["assessments"]["fullHighQuality"]["passed"])
        self.assertTrue(r["assessments"]["phase41cLifecycle"]["passed"])
        for changes in ({"contentValid": False}, {"missingArea": .1}, {"invalidContentArea": .1}, {"lowArea": float("nan")}):
            bad = copy.deepcopy(d)
            bad["records"][1]["commonFrame"]["panes"][0]["layers"][0].update(changes)
            self.assertFalse(m.analyze(bad)["assessments"]["phase41cLifecycle"]["passed"])

    def test_growth_release_races_and_missing_cycles_still_block_lifecycle(self):
        for mutation in (
            lambda d: d.update(completedCycles=1),
            lambda d: d["records"][1].update(accountingCoherent=False),
            lambda d: d["records"][1].update(collectionWindowStable=False),
            lambda d: d["records"][1].pop("collectionStartedAtNanos"),
            lambda d: d["records"][1].update(accountingAfterGeneration=2),
            lambda d: d["records"][1].update(accountingSnapshotAttempts=9),
            lambda d: d["records"][1]["commonFrame"]["panes"][0]["identity"].update(contentRevision=2),
            lambda d: [r.update(pssKb=30000) for r in d["records"] if r["stage"] == "closed" and r["cycle"] >= 25],
            lambda d: next(r for r in d["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed")["allocator"].update(grantedBytes=1),
            lambda d: next(r for r in d["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed")["allocator"].update(retiredBytes=1),
            lambda d: d["records"][0]["allocationLifetime"].update(physicalReleaseCount=1),
        ):
            d = lifecycle_batch(); mutation(d)
            self.assertFalse(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"])

    def test_matrix_scopes_do_not_accept_missing_groups_or_failed_batches(self):
        r = m.analyze_matrix([lifecycle_batch()])
        self.assertFalse(r["assessments"]["phase41cLifecycle"]["passed"])

    def test_complete_revised_matrix_retains_system_failure_and_rejects_duplicate_process(self):
        batches = []
        for pane in (1, 2, 3):
            for density in (1000, 5000):
                for iteration in (1, 2, 3):
                    d = lifecycle_batch(); pid = len(batches)+1
                    d.update(paneCount=pane, density=density, runId=f"v3-{pane}-{density}",
                             iteration=iteration, processId=pid, processStartTicks=str(pid))
                    d["fixture"]["visiblePageStrokeCount"] = density
                    for row in d["records"]:
                        row["pssKb"] = 10**9
                        if row["kind"] != "checkpoint" or row["stage"] in ("hidden", "closed"):
                            continue
                        identity = [{"ownerId": f"o{i}", "noteId": 1, "branchId": "b", "contentRevision": 1} for i in range(pane)]
                        old = row["commonFrame"]["panes"][0]
                        row["identity"] = identity
                        row["inputState"] = [dict(row["inputState"][0], visibleStrokeCount=density) for _ in identity]
                        row["commonFrame"]["panes"] = [{"identity": copy.deepcopy(i), "layers": copy.deepcopy(old["layers"])} for i in identity]
                        if row["stage"] == "edit":
                            row.update(beforeStrokeCount=density, restoredStrokeCount=density)
                    batches.append(d)
        result = m.analyze_matrix(batches)
        self.assertFalse(result["passed"])
        self.assertTrue(result["assessments"]["phase41cLifecycle"]["passed"], result)
        self.assertFalse(result["assessments"]["phase41dSystemBudget"]["passed"])
        incomplete = copy.deepcopy(batches)
        endpoint = next(r for r in incomplete[0]["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed" and r["cycle"] == 0)
        endpoint.pop("pssKb")
        matrix_result = m.analyze_matrix(incomplete)
        self.assertFalse(matrix_result["assessments"]["phase41cLifecycle"]["passed"])
        self.assertTrue(matrix_result["evidenceInsufficient"])
        batches[1].update(processId=batches[0]["processId"], processStartTicks=batches[0]["processStartTicks"])
        self.assertFalse(m.analyze_matrix(batches)["assessments"]["phase41cLifecycle"]["passed"])

    def test_synthetic_pass_and_scope(self):
        r=m.analyze(batch()); self.assertTrue(r["passed"],r["reasons"]); self.assertEqual(r["metrics"]["pssScope"],"sampled-upper-observation")

    def test_v2_geometry_and_contract_validation(self):
        d=batch(); d.update(contract="phase41c-memory-v2", fixturePreparationScope="isolated-before-measured-process;pdf-creator-not-workload")
        d["fixture"].update(version="phase41c-memory-v2", pageWidth=1190, pageHeight=1684, tileFactor=2,
                            preparedByPid=100, preparedProcessStartTicks="100")
        for row in d["records"]:
            if row["kind"] == "checkpoint" and row["stage"] == "edit":
                row.update(beforeContentRevision=0, beforeStrokeCount=1000, restoredStrokeCount=1000, undoSteps=1,
                           edit={"inputAccepted": True, "erasedStrokeCount": 1,
                    "beforeScale": 10, "editInput": {"inputAccepted": True, "admissionObserved": True, "targetRemoved": True, "inputDispatchCount": 6}})
        self.assertTrue(m.analyze(d)["passed"], m.analyze(d)["reasons"])
        for field, bad in (("restoredStrokeCount", 607), ("restoredStrokeCount", 1001),
                           ("restoredStrokeCount", True), ("undoSteps", 0), ("undoSteps", 7), ("undoSteps", True)):
            invalid = copy.deepcopy(d)
            row = next(r for r in invalid["records"] if r["kind"] == "checkpoint" and r["stage"] == "edit")
            row[field] = bad
            self.assertFalse(m.analyze(invalid)["passed"], (field, bad))
        complete_matrix = []
        for pane in (1, 2, 3):
            for density in (1000, 5000):
                for iteration in (1, 2, 3):
                    candidate = copy.deepcopy(d)
                    pid = len(complete_matrix) + 1
                    candidate.update(paneCount=pane, density=density, iteration=iteration,
                                     runId=f"v2-{pane}-{density}", processId=pid, processStartTicks=str(pid))
                    candidate["fixture"]["visiblePageStrokeCount"] = density
                    for row in candidate["records"]:
                        if row["kind"] != "checkpoint" or row["stage"] in ("hidden", "closed"):
                            continue
                        identities = [{"ownerId":f"o{i}", "noteId":1, "branchId":"b", "contentRevision":1} for i in range(pane)]
                        frame = row["commonFrame"]["panes"][0]
                        state = row["inputState"][0]
                        row.update(identity=identities,
                                   inputState=[dict(state, visibleStrokeCount=density) for _ in identities])
                        row["commonFrame"]["panes"] = [{"identity":copy.deepcopy(i), "layers":copy.deepcopy(frame["layers"])} for i in identities]
                        if row["stage"] == "edit":
                            row.update(beforeStrokeCount=density, restoredStrokeCount=density)
                    complete_matrix.append(candidate)
        self.assertTrue(m.analyze_matrix(complete_matrix)["passed"], m.analyze_matrix(complete_matrix)["reasons"])
        d["fixture"]["pageWidth"] = 595
        self.assertFalse(m.analyze(d)["passed"])
        d=batch(); d.update(contract="phase41c-memory-v2")
        d["fixture"].update(version="phase41c-memory-v2", pageWidth=1190, pageHeight=1684, tileFactor=2)
        matrix=[d]
        other=batch(); other.update(contract="phase41c-memory-v2", runId="r2", iteration=2, processId=2, processStartTicks="2")
        other["fixture"].update(version="phase41c-memory-v2", pageWidth=1190, pageHeight=1684, tileFactor=2)
        matrix.append(other)
        matrix.append(batch())
        self.assertTrue(any("contracts must not be mixed" in reason for reason in m.analyze_matrix(matrix)["reasons"]))

    def test_reject_missing_boolean_nonfinite_and_gap(self):
        d=batch(); del d["runId"]; self.assertFalse(m.analyze(d)["passed"])
        d=batch(); d["records"][0]["nativeHeapAllocatedBytes"]=True; self.assertFalse(m.analyze(d)["passed"])
        d=batch(); d["records"][0]["rssKb"]=float("nan"); self.assertFalse(m.analyze(d)["passed"])
        d=batch(); d["records"][2]["atNanos"]+=3_000_000_000; self.assertFalse(m.analyze(d)["passed"])

    def test_checkpoint_release_limit_growth_and_identity(self):
        for edit in (lambda d:d["records"].remove(next(x for x in d["records"] if x["kind"]=="checkpoint" and x["cycle"]==0 and x["stage"]=="open")),
                     lambda d:next(x for x in d["records"] if x["kind"]=="checkpoint" and x["stage"]=="closed")["allocator"].update(grantedBytes=1)):
            d=batch(); edit(d)
            if m.analyze(d)["passed"]: self.fail("invalid contract passed")
        d=batch()
        for x in d["records"]:
            if x["cycle"]>=25 and x["stage"]=="closed": x["pssKb"]+=20000
        self.assertFalse(m.analyze(d)["passed"])
        d=batch(); next(x for x in d["records"] if x["kind"]=="checkpoint")["identity"][0]["ownerId"]=""; self.assertFalse(m.analyze(d)["passed"])

    def test_duplicate_checkpoint_and_matrix_missing_group(self):
        d=batch(); d["records"].append(copy.deepcopy(next(x for x in d["records"] if x["kind"]=="checkpoint")))
        self.assertFalse(m.analyze(d)["passed"])
        self.assertFalse(m.analyze_matrix([batch()])["passed"])

    def test_malformed_never_raises_and_optional_pss(self):
        for field,value in (("productionCapBytes",None),("productionCapBytes","x"),("paneCount",[])):
            d=batch(); d[field]=value
            self.assertTrue(m.analyze(d)["evidenceInsufficient"])
        d=batch(); d.pop("failure"); self.assertFalse(m.analyze(d)["passed"])
        d=batch()
        for r in d["records"]:
            r["pssKb"]=None
            if r["kind"]=="sample": r.pop("pssKb")
        self.assertFalse(m.analyze(d)["passed"])
        d=batch(); d["records"][0]["cycle"]=[]; self.assertTrue(m.analyze(d)["evidenceInsufficient"])
        d=batch(); d["records"][0]["allocator"]=None; self.assertTrue(m.analyze(d)["evidenceInsufficient"])

    def test_complete_matrix_and_matrix_rejections(self):
        batches=[]
        for pane in (1,2,3):
            for density in (1000,5000):
                for n in range(3):
                    d=batch(); d.update(paneCount=pane,density=density,runId=f"{pane}-{density}-{n}",iteration=n+1,processId=len(batches)+1,processStartTicks=str(len(batches)+1))
                    d["fixture"]["visiblePageStrokeCount"]=density
                    for r in d["records"]:
                        if r["kind"]=="checkpoint" and r["stage"] not in ("hidden","closed"):
                            r["identity"]=[{"ownerId":f"o{i}","noteId":i+1,"branchId":"b","contentRevision":1} for i in range(pane)]
                            r["inputState"]=[{"scale":{"scale675":6.75,"scale10":10.}.get(r["stage"],1.),"visibleStrokeCount":density} for _ in range(pane)]
                            old = r["commonFrame"]["panes"][0]
                            r["commonFrame"]["panes"] = [{"identity":copy.deepcopy(item),"layers":copy.deepcopy(old["layers"])} for item in reversed(r["identity"])]
                    batches.append(d)
        self.assertTrue(m.analyze_matrix(batches)["passed"],m.analyze_matrix(batches)["reasons"])
        bad=copy.deepcopy(batches); bad[1]["processId"]=bad[0]["processId"]; bad[1]["processStartTicks"]=bad[0]["processStartTicks"]
        self.assertFalse(m.analyze_matrix(bad)["passed"])
        bad=copy.deepcopy(batches); bad[0]["records"][0]["nativeHeapAllocatedBytes"]=10**15
        self.assertFalse(m.analyze_matrix(bad)["passed"])
        bad=copy.deepcopy(batches); bad[1]["fixture"]["sha256"]="b"*64
        self.assertFalse(m.analyze_matrix(bad)["passed"])

    def test_warmup_cannot_hide_system_memory_limit_failure(self):
        d = batch()
        warmup = copy.deepcopy(d["records"][0])
        warmup.update(cycle=-2, atNanos=1, pssKb=10**9)
        for r in d["records"]: r["atNanos"] += 1
        d["records"].insert(0, warmup)
        result = m.analyze(d)
        self.assertFalse(result["passed"])
        self.assertIn("hardlimitfail: pssKb bound", result["reasons"])

    def test_malformed_matrix_identity_does_not_escape(self):
        for field in ("runId", "processStartTicks"):
            d = batch(); d[field] = []
            self.assertTrue(m.analyze_matrix([d])["evidenceInsufficient"])

    def test_racing_snapshot_is_not_a_false_leak_but_checkpoint_needs_evidence(self):
        d = batch()
        d["records"][0]["allocationLifetime"]["actualAllocatedBytes"] = 1
        d["records"][0]["accountingCoherent"] = False
        self.assertTrue(m.analyze(d)["passed"])
        d["records"][1]["accountingCoherent"] = False
        self.assertTrue(m.analyze(d)["evidenceInsufficient"])

    def test_actual_trajectory_and_frame_evidence_must_match(self):
        edits = [
            lambda r: r["inputState"][0].update(scale=1.87),
            lambda r: r["inputState"][0].update(scale=float("inf")),
            lambda r: r["inputState"][0].update(visibleStrokeCount=999),
            lambda r: r["commonFrame"].update(drawnAtNanos=r["requestedAtNanos"]-1),
            lambda r: r["commonFrame"].update(committedAtNanos=r["atNanos"]+1),
            lambda r: r["commonFrame"]["panes"][0]["identity"].update(contentRevision=2),
            lambda r: r["commonFrame"]["panes"][0]["identity"].update(ownerId="other"),
            lambda r: r["commonFrame"]["panes"][0]["layers"].pop(),
            lambda r: r["commonFrame"]["panes"][0]["layers"][0].update(contentValid=False),
            lambda r: r.update(commonFrame=None),
            lambda r: r.update(measurementOverflowCount=1),
        ]
        for edit in edits:
            with self.subTest(edit=edit):
                d=batch(); edit(d["records"][1]); self.assertFalse(m.analyze(d)["passed"])
        d=batch(); d["records"]=[r for r in d["records"] if r["cycle"]>=0]
        self.assertFalse(m.analyze(d)["passed"])

    def test_v2_cannot_generate_pdf_in_measured_process(self):
        d=batch(); d.update(contract="phase41c-memory-v2", fixturePreparationScope="isolated-before-measured-process;pdf-creator-not-workload")
        d["fixture"].update(version="phase41c-memory-v2", pageWidth=1190, pageHeight=1684, tileFactor=2,
                            preparedByPid=d["processId"], preparedProcessStartTicks=d["processStartTicks"])
        self.assertFalse(m.analyze(d)["passed"])
        d=batch(); d["records"][1]["stage"]="warm"
        self.assertFalse(m.analyze(d)["passed"])


class PssComponentDiagnosticIsNotAcceptanceTest(unittest.TestCase):
    def test_flag_contract_final_and_record_fields_each_reject_every_assessment_that_needs_evidence(self):
        for mutate in (lambda d: d.update(pssComponentDiagnostics=True),
                       lambda d: d.update(pssComponentDiagnostics=1),
                       lambda d: d.update(pssComponentDiagnosticContract="phase6-pss-components-v1"),
                       lambda d: d.update(pssComponentDiagnosticFinal={"captures": 1}),
                       lambda d: d["records"][0].update(pssComponents={"summaryKb": {}})):
            d = lifecycle_batch()
            mutate(d)
            result = m.analyze(d)
            self.assertFalse(result["assessments"]["phase41cLifecycle"]["passed"])
            self.assertFalse(result["assessments"]["capacityV1"]["passed"])
            self.assertTrue(result["evidenceInsufficient"])
        d = lifecycle_batch()
        d.update(pssComponentDiagnostics=False, pssComponentDiagnosticContract=None)
        self.assertTrue(m.analyze(d)["assessments"]["phase41cLifecycle"]["passed"])


class CapacityV1Test(unittest.TestCase):
    """phase6-capacity-v1 is an added assessment; the 4.1D budget and top-level result stay as they were."""

    def capacity(self, d):
        return m.analyze(d)["assessments"]["capacityV1"]

    def set_peak(self, d, field, kb):
        row = d["records"][len(d["records"]) // 2]
        row[field] = kb
        if field == "rssHighWaterKb":  # keep the kernel high-water counter monotonic
            for later in d["records"][len(d["records"]) // 2:]:
                later[field] = max(later[field], kb)

    def test_synthetic_batch_passes_measured_gates_but_unmeasured_gates_keep_it_open(self):
        result = self.capacity(lifecycle_batch())
        self.assertEqual("phase6-capacity-v1", result["contract"])
        self.assertEqual("pass", result["gates"]["pss"]["status"])
        self.assertEqual("pass", result["gates"]["rssHighWater"]["status"])
        for gate in ("gpu", "background"):
            self.assertEqual("evidence-insufficient", result["gates"][gate]["status"])
        self.assertEqual("matrix-level", result["gates"]["pressure"]["status"])  # own processes (§109)
        self.assertEqual("evidence-insufficient", result["gates"]["b1EngineeringTarget"]["status"])
        self.assertTrue(result["gates"]["b1EngineeringTarget"]["blocking"])
        self.assertFalse(result["passed"])
        self.assertTrue(result["evidenceInsufficient"])

    def test_added_assessment_does_not_change_existing_results(self):
        # PSS 800MiB is above the old provisional bound (cap + 128MiB) yet inside the 1-pane capacity limit.
        d = lifecycle_batch()
        self.set_peak(d, "pssKb", 800 * 1024)
        result = m.analyze(d)
        self.assertEqual(["hardlimitfail: pssKb bound"], result["assessments"]["phase41dSystemBudget"]["reasons"])
        self.assertFalse(result["assessments"]["phase41dSystemBudget"]["passed"])
        self.assertEqual("pass", result["assessments"]["capacityV1"]["gates"]["pss"]["status"])
        clean = m.analyze(lifecycle_batch())
        self.assertTrue(clean["passed"], clean["reasons"])
        self.assertTrue(clean["assessments"]["phase41dSystemBudget"]["passed"])
        self.assertFalse(clean["assessments"]["capacityV1"]["passed"])
        self.assertNotIn("capacity", " ".join(clean["reasons"]))

    def test_pss_and_rss_limits_per_pane_are_inclusive(self):
        limits = {"pssKb": {1: 896, 2: 960, 3: 1024}, "rssHighWaterKb": {1: 1024, 2: 1088, 3: 1152}}
        gate_name = {"pssKb": "pss", "rssHighWaterKb": "rssHighWater"}
        for field, per_pane in limits.items():
            for pane, mib in per_pane.items():
                for delta_kb, status in ((0, "pass"), (1, "fail")):
                    with self.subTest(field=field, pane=pane, deltaKb=delta_kb):
                        d = lifecycle_batch()
                        d["paneCount"] = pane
                        self.set_peak(d, field, mib * 1024 + delta_kb)
                        gate = self.capacity(d)["gates"][gate_name[field]]
                        self.assertEqual(status, gate["status"])
                        self.assertEqual(mib, gate["limitMiB"])

    def test_any_sample_kind_counts_and_every_reading_over_limit_is_reported(self):
        d = lifecycle_batch()
        d["paneCount"] = 3
        for index in (10, 11, 500):
            d["records"][index]["pssKb"] = 1030 * 1024 + index
        d["records"][11]["kind"] = "checkpoint"
        gate = self.capacity(d)["gates"]["pss"]
        self.assertEqual("fail", gate["status"])
        self.assertEqual(3, gate["readingsOverLimit"])
        self.assertEqual({"kind": "sample", "cycle": d["records"][500]["cycle"], "stage": d["records"][500]["stage"]},
                         gate["observedAt"])

    def test_missing_readings_or_bad_pane_are_evidence_insufficient_not_a_pass(self):
        d = lifecycle_batch()
        for row in d["records"]:
            row["pssKb"] = None
        gate = self.capacity(d)["gates"]["pss"]
        self.assertEqual("evidence-insufficient", gate["status"])
        self.assertIsNone(gate["observedMaxMiB"])
        for pane in (0, 4, "3", None, True):
            with self.subTest(pane=pane):
                d = lifecycle_batch()
                d["paneCount"] = pane
                result = self.capacity(d)
                self.assertEqual("evidence-insufficient", result["gates"]["pss"]["status"])
                self.assertEqual("evidence-insufficient", result["gates"]["rssHighWater"]["status"])
                self.assertFalse(result["passed"])

    def test_phase6_matrix_verdict_ignores_only_the_superseded_and_record_only_scopes(self):
        def scopes(failing):
            return {name: {"passed": name not in failing, "evidenceInsufficient": False,
                           "reasons": [f"{name} failed"] if name in failing else []}
                    for name in ("measurementValidity", "phase41cLifecycle", "phase41dSystemBudget", "fullHighQuality", "capacityV1")}
        verdict = m._phase6_acceptance(scopes({"phase41dSystemBudget", "fullHighQuality"}))
        self.assertTrue(verdict["passed"])
        self.assertEqual(["phase41dSystemBudget", "fullHighQuality"], verdict["recordOnly"])
        for required in ("measurementValidity", "phase41cLifecycle", "capacityV1"):
            with self.subTest(required=required):
                verdict = m._phase6_acceptance(scopes({required, "fullHighQuality"}))
                self.assertFalse(verdict["passed"])
                self.assertEqual([required], verdict["failedScopes"])
                self.assertEqual([f"{required} failed"], verdict["reasons"])
        legacy = m.analyze_matrix([lifecycle_batch()])
        self.assertFalse(legacy["phase6CapacityAcceptance"]["passed"])

    def test_rss_high_water_falling_from_above_its_rss_is_not_trusted(self):
        d = lifecycle_batch()
        d["records"][100]["rssHighWaterKb"] = 5000
        gate = self.capacity(d)["gates"]["rssHighWater"]
        self.assertEqual("evidence-insufficient", gate["status"])
        self.assertFalse(m.analyze(d)["assessments"]["measurementValidity"]["passed"])

    def test_rss_high_water_fall_allowed_by_kernel_semantics_is_recorded_not_rejected(self):
        # §49: VmHWM = max(stored, VmRSS) of one snapshot, so it may fall back from a sample where it equalled VmRSS.
        d = lifecycle_batch()
        d["records"][100].update(rssKb=1200, rssHighWaterKb=1200)
        result = m.analyze(d)
        gate = result["assessments"]["capacityV1"]["gates"]["rssHighWater"]
        self.assertEqual("pass", gate["status"])
        self.assertEqual({"method": "vmhwm-kernel-semantics-v1", "decreases": 1, "maxDecreaseKb": 200}, gate["semantics"])
        self.assertTrue(result["assessments"]["measurementValidity"]["passed"], result["reasons"])

    def test_rss_high_water_below_a_stored_floor_or_without_rss_is_not_trusted(self):
        d = lifecycle_batch()
        d["records"][100].update(rssKb=900, rssHighWaterKb=1100)  # stored value above VmRSS: a floor from here on
        d["records"][101].update(rssKb=1050, rssHighWaterKb=1050)
        self.assertEqual("evidence-insufficient", self.capacity(d)["gates"]["rssHighWater"]["status"])
        d = lifecycle_batch()
        del d["records"][100]["rssKb"]
        self.assertEqual("evidence-insufficient", self.capacity(d)["gates"]["rssHighWater"]["status"])

    def test_unmeasured_gates_cannot_be_turned_into_a_pass_by_raw_fields(self):
        d = lifecycle_batch()
        d.update(gpuMemTotalBytes=0, gpuBaselineBytes=0, backgroundTrimObserved=True, backgroundPssKb=1,
                 pressureResult="pass", systemTrimLevel="RUNNING_CRITICAL")
        result = self.capacity(d)
        for gate in ("gpu", "background"):
            self.assertEqual("evidence-insufficient", result["gates"][gate]["status"])
        self.assertEqual("matrix-level", result["gates"]["pressure"]["status"])
        self.assertFalse(result["passed"])

    def test_shared_evidence_failures_apply_to_the_capacity_result(self):
        d = lifecycle_batch()
        d["hwuiPurgeableAccounting"] = "deducted"
        d["purgeableDeductedBytes"] = 1
        reasons = self.capacity(d)["reasons"]
        self.assertIn("schema: HWUI purgeable deduction must be zero", reasons)
        d = lifecycle_batch()
        d["profileAppDebuggable"] = True
        self.assertIn("evidenceInsufficient: debuggable Profile clone is not acceptance evidence",
                      self.capacity(d)["reasons"])

    def test_matrix_carries_the_assessment_and_a_single_batch_cannot_pass_it(self):
        result = m.analyze_matrix([lifecycle_batch()])
        capacity = result["assessments"]["capacityV1"]
        self.assertEqual("phase6-capacity-v1", capacity["contract"])
        self.assertFalse(capacity["passed"])
        self.assertTrue(capacity["evidenceInsufficient"])

    def test_malformed_input_still_never_raises(self):
        for value in (None, [], {"records": None}, {"records": [None, 1, {}]}):
            self.assertFalse(m.analyze(value)["passed"])


if __name__=="__main__": unittest.main()
