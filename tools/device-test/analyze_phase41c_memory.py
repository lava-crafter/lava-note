# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Fail-closed legacy joint result plus revised 4.1C lifecycle / 4.1D budget results.

The lifecycle result does not prove the separate pixel/fairness mechanism suite.
Legacy input is never retroactively accepted under the revised scope.
"""
from __future__ import annotations

import argparse
import json
import math
import statistics
from pathlib import Path
import capacity_gate_evidence
from analyze_vmhwm_semantics import audit_series
from closed_memory_policy import POLICY, REVISION as STABILITY_REVISION, PURGEABLE_ACCOUNTING, audit_closed_stability

STAGES = ("open", "cold", "warm", "scale675", "scale10", "edit", "hidden", "restored", "trim", "closed")
MIB = 1024 * 1024
CAPACITY_CONTRACT = "phase6-capacity-v1"
PHASE6_REQUIRED = ("measurementValidity", "phase41cLifecycle", "capacityV1")
PHASE6_RECORD_ONLY = ("phase41dSystemBudget", "fullHighQuality")
# VmHWM may fall only as android15-6.6 task_mem() allows (Phase 6 §49; user decision 2026-10-25, §108);
# was "any decrease is evidence-insufficient".
RSS_HIGH_WATER_METHOD = "vmhwm-kernel-semantics-v1"
RSS_HIGH_WATER_REASON = "evidenceInsufficient: RSS high-water violates the kernel VmHWM semantics"
# Product release gates (decision draft section 3.1), anchored on 8GB and executed on the S11.
CAPACITY_LIMITS_MIB = {"pss": {1: 896, 2: 960, 3: 1024}, "rssHighWater": {1: 1024, 2: 1088, 3: 1152}}
# Gates whose evidence the current trajectory cannot produce (section 3.2-3.4, plan Phase 6 section 77).
CAPACITY_UNMEASURED_GATES = {
    "gpu": "B_gpu baseline and Perfetto gpu_mem_total are not collected; limit is B_gpu + 15F",
    "background": "hidden stage switches to Math inside the foreground app and trim calls RenderMemoryCoordinator "
                  "directly; no system UI_HIDDEN/BACKGROUND callback is recorded",
}
# The RUNNING_* ladder needs its own process (Phase 6 §109): one registered pressure process per group below,
# judged at matrix level; a batch never carries pressure evidence.
PRESSURE_GROUPS = ((1, 5000), (2, 5000), (3, 5000))


def _capacity_gates(data, records, pane, closed=(), evidence=None, explanations=None):
    """phase6-capacity-v1 product gates as an additional assessment, never replacing the 4.1D budget.

    PSS and RSS high water are judged on the observed max of every sample (periodic, checkpoint and
    stable closed). GPU, background and pressure have no input in the current raw format, so they
    stay evidence-insufficient and no field of the raw can turn them into a pass. A bound side file
    (capacity_gate_evidence, phase6-capacity-evidence-v1) can judge GPU, background and the B1 target line
    (with the owner explanations); pressure cannot yet.
    """
    failures, gates = [], {}
    limits_ok = type(pane) is int and pane in (1, 2, 3)
    for gate, field, label in (("pss", "pssKb", "PSS observed max"), ("rssHighWater", "rssHighWaterKb", "RSS high-water")):
        readings = [(r[field], r) for r in records if isinstance(r, dict) and _integer(r.get(field), True)]
        if not limits_ok or not readings:
            gates[gate] = {"status": "evidence-insufficient", "limitMiB": None, "observedMaxMiB": None}
            failures.append(f"evidenceInsufficient: capacity {label} missing or pane count invalid")
            continue
        limit_kb = CAPACITY_LIMITS_MIB[gate][pane] * 1024
        peak_kb, peak = max(readings, key=lambda item: item[0])
        over = sum(kb > limit_kb for kb, _ in readings)
        failed = peak_kb > limit_kb
        gates[gate] = {"status": "fail" if failed else "pass", "limitMiB": limit_kb / 1024,
                       "observedMaxMiB": peak_kb / 1024, "marginMiB": (limit_kb - peak_kb) / 1024,
                       "readingsOverLimit": over, "readingCount": len(readings),
                       "observedAt": {"kind": peak.get("kind"), "cycle": peak.get("cycle"), "stage": peak.get("stage")}}
        if failed:
            failures.append(f"hardlimitfail: capacity {label} {peak_kb / 1024:.1f}MiB exceeds {limit_kb // 1024}MiB")
    hwm_audit, hwm_problem = _rss_high_water_audit(records)
    if hwm_audit is not None:
        gates["rssHighWater"]["semantics"] = hwm_audit
    if hwm_problem is not None:
        gates["rssHighWater"]["status"] = "evidence-insufficient"
        failures.append(f"evidenceInsufficient: capacity {hwm_problem}")
    judged = {}
    if evidence is not None:
        times = [r["atNanos"] for r in records if isinstance(r, dict) and _integer(r.get("atNanos"), True)]
        by_cycle = {}
        for r in closed:
            if isinstance(r, dict) and type(r.get("cycle")) is int and _integer(r.get("pssKb"), True):
                by_cycle.setdefault(r["cycle"], []).append(r["pssKb"])
        closed_kb = [v[0] for c, v in sorted(by_cycle.items()) if c in range(30) and len(v) == 1]
        judged, evidence_failures = capacity_gate_evidence.evaluate(data, times, closed_kb, evidence,
                                                                    records, explanations)
        failures.extend(evidence_failures)
    gates["pressure"] = {"status": "matrix-level", "reason": "judged on the matrix's registered pressure processes"}
    for gate, why in CAPACITY_UNMEASURED_GATES.items():
        if gate in judged:
            gates[gate] = judged[gate]
            continue
        gates[gate] = {"status": "evidence-insufficient", "reason": why}
        failures.append(f"evidenceInsufficient: capacity {gate} gate has no evidence in this raw format")
    if "b1EngineeringTarget" in judged:
        gates["b1EngineeringTarget"] = judged["b1EngineeringTarget"]
    else:
        gates["b1EngineeringTarget"] = {"status": "evidence-insufficient", "blocking": True,
                                        "reason": "needs the same-build B1 baseline and an owner explanation per exceeding stage"}
        failures.append("evidenceInsufficient: capacity b1 engineering target has no baseline evidence")
    return failures, gates



def _integer(v, positive=False):
    return type(v) is int and (v > 0 if positive else v >= 0)


def _rss_high_water_audit(records):
    """(audit or None, problem or None): the §49 falsifiable VmHWM invariants over the stored record order.

    A fall is allowed only from a sample whose VmHWM equals its own VmRSS and never below a value that once
    exceeded its VmRSS; VmHWM below VmRSS, or a high-water reading without the same-snapshot VmRSS, is not trusted.
    """
    rows = [r for r in records if isinstance(r, dict) and _integer(r.get("rssHighWaterKb"), True)]
    if any(not _integer(r.get("rssKb"), True) for r in rows):
        return None, "RSS high-water without the same-record VmRSS"
    audit = audit_series([(r["rssKb"], r["rssHighWaterKb"]) for r in rows])
    summary = {"method": RSS_HIGH_WATER_METHOD, "decreases": len(audit["decreases"]),
               "maxDecreaseKb": max((d["dropKb"] for d in audit["decreases"]), default=0)}
    if audit["predictionRefuted"]:
        return summary, RSS_HIGH_WATER_REASON.removeprefix("evidenceInsufficient: ")
    return summary, None


def _number(v):
    return type(v) in (int, float) and math.isfinite(v)


def _med(xs):
    return statistics.median(xs) if xs else None


def _analyze(data, include_all_reasons=False, capacity_evidence=None, owner_explanations=None):
    reasons, missing = [], []
    scoped = {name: [] for name in ("shared", "quality", "systemBudget")}
    def need(ok, message, absent=False, scope="shared"):
        if not ok:
            (missing if absent else reasons).append(message)
            scoped[scope].append(message)
    if not isinstance(data, dict):
        return {"passed": False, "evidenceInsufficient": True, "reasons": ["schema: batch must be object"], "metrics": {}}
    calibration_mode = data.get("memoryCalibrationMode", "none")
    calibration_diagnostics = data.get("memoryCalibrationDiagnostics", False)
    need(data.get("memoryDiagnosticWindow", "none") == "none" and
         type(data.get("memoryDiagnosticWindow", "none")) is str,
         "evidenceInsufficient: shortened native-owner window is not acceptance evidence", True)
    need(type(calibration_mode) is str and calibration_mode == "none",
         "evidenceInsufficient: memory calibration is not acceptance evidence", True)
    need(type(calibration_diagnostics) is bool and calibration_diagnostics is False,
         "evidenceInsufficient: memory calibration diagnostics are not acceptance evidence", True)
    need(data.get("calibrationTotals") in (None, {}),
         "evidenceInsufficient: calibration totals are not acceptance evidence", True)
    contract = data.get("contract")
    outcome_scope = data.get("persistenceOutcomeScope")
    if "persistenceOutcomeScope" in data:
        need(outcome_scope == "process-cumulative-observed-failure-events-v1",
             "schema: persistence outcome scope")
    elif any(isinstance(r, dict) and (r.get("persistenceFailureEvents", 0) != 0 or r.get("persistenceCancellationEvents", 0) != 0)
             for r in (data.get("records", []) if isinstance(data.get("records", []), list) else [])):
        need(False, "evidenceInsufficient: persistence outcome events lack scope", True)
    is_v2 = contract == "phase41c-memory-v2"
    policy = data.get("closedMeasurementPolicy", "immediate")
    stable = policy == POLICY
    need(type(policy) is str and policy in ("immediate", POLICY), "schema: closed measurement policy")
    revised = data.get("acceptanceRevision") in ("phase41c-lifecycle-v3", STABILITY_REVISION)
    need((data.get("acceptanceRevision") == STABILITY_REVISION) is stable,
         "evidenceInsufficient: closed policy/revision mismatch", True)
    need(data.get("hwuiPurgeableAccounting", PURGEABLE_ACCOUNTING) == PURGEABLE_ACCOUNTING,
         "schema: HWUI purgeable must remain included without deduction")
    need(type(data.get("purgeableDeductedBytes", 0)) is int and data.get("purgeableDeductedBytes", 0) == 0,
         "schema: HWUI purgeable deduction must be zero")
    stable_closed = []
    if stable:
        stability_errors, stable_closed = audit_closed_stability(data)
        for error in stability_errors:
            need(False, error, True)
    else:
        need(data.get("closedStabilityContract") in (None, "") and not data.get("closedStabilityFinal"),
             "evidenceInsufficient: stable closed evidence lacks selected method", True)
    if revised:
        need(data.get("persistenceCompletionScope") == "production-jobs-within-original-close-window-v1",
             "evidenceInsufficient: revised lifecycle persistence completion scope is not registered", True)
    need(data.get("lifecycleReferenceDiagnostics", False) is False,
         "evidenceInsufficient: lifecycle reference diagnostic is not acceptance evidence", True)
    # Older registered APKs predate this marker. New diagnostic clones must
    # report their actual ApplicationInfo flag, not a requested CLI mode.
    debuggable = data.get("profileAppDebuggable", False)
    need(type(debuggable) is bool, "schema: profileAppDebuggable")
    need(debuggable is False,
         "evidenceInsufficient: debuggable Profile clone is not acceptance evidence", True)
    if "lifecycleDiagnosticMode" in data:
        mode = data["lifecycleDiagnosticMode"]
        need(mode in ("none", "full", "memory-only"), "schema: lifecycle diagnostic mode")
        need(data.get("lifecycleReferenceDiagnostics", False) is (mode != "none"),
             "schema: diagnostic mode/marker mismatch")
        need(data.get("lifecycleWeakReferenceDiagnostics") is (mode == "full") and
             data.get("artGcProgressDiagnostics") is (mode == "full" or calibration_mode in ("standard", "checkpoints-only")),
             "schema: diagnostic probe flags")
        need(mode == "none", "evidenceInsufficient: memory diagnostic mode is not acceptance evidence", True)
    else:
        mode = "none"
    for flag in ("lifecycleReferenceDiagnostics", "lifecycleWeakReferenceDiagnostics", "artGcProgressDiagnostics",
                 "sdkBufferReferenceDiagnostics", "sdkNativePointerObserverDiagnostics", "naturalClosedFrameDiagnostics",
                  "inkGraphicsRetirementDiagnostics", "renderNodeTerminalHelperInitialized",
                    "nativeModelIsolationDiagnostics", "meshFormatCopyDiagnostics", "sdkFormatVariantDiagnostics",
                    "nativeConstructionDiagnostics", "closedSettleDiagnostics", "pssComponentDiagnostics",
                    "screenVectorForcePathRendering"):
        value = data.get(flag, False)
        need(type(value) is bool, f"schema: {flag}")
        need(value is False, f"evidenceInsufficient: {flag} diagnostic is not acceptance evidence", True)
    need(data.get("sdkFormatVariant") in (None, ""),
         "evidenceInsufficient: SDK format variant is not acceptance evidence", True)
    need(data.get("nativeConstructionDiagnosticContract") in (None, "") and
         not data.get("nativeConstructionDiagnosticFinal"),
         "evidenceInsufficient: native construction diagnostic is not acceptance evidence", True)
    need(data.get("closedSettleDiagnosticContract") in (None, "") and not data.get("closedSettleDiagnosticFinal"),
         "evidenceInsufficient: closed settle hold is not acceptance evidence", True)
    need(data.get("pssComponentDiagnosticContract") in (None, "") and not data.get("pssComponentDiagnosticFinal"),
         "evidenceInsufficient: PSS component diagnostic is not acceptance evidence", True)
    need(not data.get("inkGraphicsRetirementDiagnosticFinal"),
         "evidenceInsufficient: Graphics retirement diagnostic is not acceptance evidence", True)
    for i, record in enumerate(data.get("records", []) if isinstance(data.get("records", []), list) else []):
        if isinstance(record, dict):
            if "calibrationCost" in record and record["calibrationCost"] not in (None, "", {}, []):
                need(False, f"evidenceInsufficient: record[{i}].calibrationCost is not acceptance evidence", True)
            for field in ("diagnostic", "lifecycleReferences", "lifecycleDiagnosticMemory", "artGcProgressDiagnostic",
                          "sdkBufferReferences", "sdkNativePointers", "naturalClosedFrameDiagnostic", "naturalClosedFrameDiagnosticFinal",
                          "nativeConstructionDiagnostic", "pssComponents"):
                diagnostic = record.get(field)
                need(diagnostic is None or diagnostic == "" or diagnostic == {} or diagnostic == [],
                     f"evidenceInsufficient: record[{i}].{field} diagnostic is not acceptance evidence", True)
    for k, v in (("schemaVersion", 1), ("contract", contract if contract in ("phase41c-memory-v1", "phase41c-memory-v2") else "phase41c-memory-v1"), ("completedCycles", 30)):
        need(data.get(k) == v and type(data.get(k)) is type(v), f"schema: {k}")
    need(type(data.get("runId")) is str and bool(data.get("runId")), "schema: runId")
    for k in ("iteration", "processId"):
        need(_integer(data.get(k), True), f"schema: {k}")
    need(type(data.get("processStartTicks")) is str and bool(data.get("processStartTicks")), "schema: processStartTicks")
    pane, density, cap = data.get("paneCount"), data.get("density"), data.get("productionCapBytes")
    need(type(pane) is int and pane in (1, 2, 3), "schema: paneCount")
    need(type(density) is int and density in (1000, 5000), "schema: density")
    need(_integer(cap, True), "schema: productionCapBytes")
    fixture = data.get("fixture")
    if not isinstance(fixture, dict):
        reasons.append("schema: fixture")
    else:
        need(fixture.get("pdfPageCount") == 100 and type(fixture.get("pdfPageCount")) is int, "schema: fixture.pdfPageCount")
        need(fixture.get("strokeCount") == 10000 and type(fixture.get("strokeCount")) is int, "schema: fixture.strokeCount")
        need(type(fixture.get("visiblePageStrokeCount")) is int and fixture.get("visiblePageStrokeCount") == density, "schema: fixture.visiblePageStrokeCount")
        need(fixture.get("pdfKind") == "mixed" and fixture.get("version") == ("phase41c-memory-v2" if is_v2 else "phase41c-memory-v1"), "schema: fixture identity")
        if is_v2:
            need(data.get("fixturePreparationScope") == "isolated-before-measured-process;pdf-creator-not-workload",
                 "schema: isolated fixture preparation scope")
            need(_integer(fixture.get("preparedByPid"), True) and fixture.get("preparedByPid") != data.get("processId") and
                 type(fixture.get("preparedProcessStartTicks")) is str and bool(fixture.get("preparedProcessStartTicks")),
                 "schema: PDF creator must be an independent process")
            for field, value in (("pageWidth", 1190), ("pageHeight", 1684), ("tileFactor", 2)):
                need(type(fixture.get(field)) is int and fixture.get(field) == value, f"schema: fixture.{field}")
        h = fixture.get("sha256")
        need(type(h) is str and len(h) == 64 and all(c in "0123456789abcdefABCDEF" for c in h), "schema: fixture.sha256")
    need("failure" in data and data.get("failure") is None, "schema: failure must exist and be null")
    records = data.get("records")
    need(isinstance(records, list), "schema: records")
    if not isinstance(records, list): records = []
    valid, seen, times, sample_times = [], set(), [], []
    for i, r in enumerate(records):
        prefix = f"record[{i}]"
        if not isinstance(r, dict): reasons.append(f"schema: {prefix} object"); continue
        kind, cyc, stage, t = r.get("kind"), r.get("cycle"), r.get("stage"), r.get("atNanos")
        need(kind in (("sample", "checkpoint", "closed-stability-sample") if stable else ("sample", "checkpoint")), f"schema: {prefix}.kind")
        need(_integer(t, True), f"schema: {prefix}.atNanos")
        need(type(cyc) is int and cyc in (-2, -1, *range(30)), f"schema: {prefix}.cycle")
        need(type(stage) is str and stage in STAGES, f"schema: {prefix}.stage")
        if _integer(t, True): times.append(t)
        if kind == "sample" and _integer(t, True): sample_times.append(t)
        if type(cyc) is int and cyc in (-2, -1, *range(30)) and stage in STAGES:
            key = (cyc, stage)
            if kind == "checkpoint":
                need(key not in seen, f"schema: duplicate checkpoint {key}")
                seen.add(key)
            valid.append((cyc, stage, kind, r))
        for field in ("nativeHeapAllocatedBytes", "rssKb", "rssHighWaterKb"):
            need(_integer(r.get(field), True), f"schema: {prefix}.{field}")
        need(type(r.get("measurementOverflowCount")) is int and r.get("measurementOverflowCount") == 0,
             f"evidenceInsufficient: {prefix}.measurement overflow", True)
        if "pssKb" in r and r["pssKb"] is not None: need(_integer(r["pssKb"], True), f"schema: {prefix}.pssKb")
        for objname, fields in (("allocator", ("capBytes", "grantedBytes", "peakGrantedBytes", "retiredBytes", "leaseCount")),
                                ("allocationLifetime", ("actualAllocatedBytes", "delayedRetirementBytes", "observedTwoLayerPeakBytes", "allocationCount", "physicalReleaseCount"))):
            obj = r.get(objname)
            need(isinstance(obj, dict), f"schema: {prefix}.{objname}")
            if isinstance(obj, dict):
                for f in fields: need(_integer(obj.get(f)), f"schema: {prefix}.{objname}.{f}")
        if kind == "checkpoint":
            if outcome_scope == "process-cumulative-observed-failure-events-v1" and stage == "closed":
                for field in ("persistenceFailureEvents", "persistenceCancellationEvents"):
                    value = r.get(field)
                    need(_integer(value), f"evidenceInsufficient: {prefix}.{field} missing or invalid", True)
                    if _integer(value): need(value == 0, f"hardlimitfail: {prefix}.{field} nonzero")
            need(r.get("valid") is True, f"hardlimitfail: {prefix} invalid checkpoint")
            need(r.get("accountingCoherent", True) is True, f"evidenceInsufficient: {prefix} accounting snapshot raced", True)
            if revised:
                need(r.get("accountingCoherent") is True and r.get("collectionWindowStable") is True,
                     f"evidenceInsufficient: {prefix} coherent stable checkpoint required", True)
                start, end = r.get("collectionStartedAtNanos"), r.get("collectionEndedAtNanos")
                need(_integer(start, True) and _integer(end, True) and _integer(t, True) and start <= t <= end,
                     f"evidenceInsufficient: {prefix} collection interval", True)
                a = r.get("allocator", {})
                generation = a.get("generation") if isinstance(a, dict) else None
                attempts = r.get("accountingSnapshotAttempts")
                need(_integer(generation) and _integer(r.get("accountingAfterGeneration")) and
                     generation == r.get("accountingAfterGeneration") and _integer(attempts, True) and attempts <= 8,
                     f"evidenceInsufficient: {prefix} accounting bracket", True)
            ident = r.get("identity")
            need(isinstance(ident, list), f"schema: {prefix}.identity")
            if isinstance(ident, list):
                need(len(ident) == (0 if stage in ("hidden", "closed") else pane), f"schema: {prefix}.identity coverage", True)
                owners=[]
                for item in ident:
                    good=isinstance(item,dict) and type(item.get("ownerId")) is str and bool(item.get("ownerId")) and _integer(item.get("noteId"),True) and type(item.get("branchId")) is str and bool(item.get("branchId")) and _integer(item.get("contentRevision"))
                    need(good, f"schema: {prefix}.identity item")
                    if good: owners.append(item["ownerId"])
                need(len(owners)==len(set(owners)),f"schema: {prefix}.duplicate ownerId")
            input_state=r.get("inputState")
            visible=stage not in ("hidden","closed"); count=pane if visible and type(pane) is int else 0
            need(isinstance(input_state,list) and isinstance(ident,list) and len(input_state)==count and len(ident)==count and all(isinstance(x,dict) for x in input_state),f"evidenceInsufficient: {prefix}.inputState coverage",True)
            if visible and isinstance(input_state,list) and type(density) is int:
                target={"open":1.,"cold":1.,"warm":1.,"scale675":6.75,"scale10":10.,"edit":1.,"restored":1.,"trim":1.}.get(stage)
                for state in input_state:
                    scale=state.get("scale"); strokes=state.get("visibleStrokeCount")
                    if target is not None: need(type(scale) in (int,float) and math.isfinite(scale) and scale>0 and abs(scale-target)<=target*.03,f"evidenceInsufficient: {prefix}.scale",True)
                    if stage in ("open","cold","warm","scale675","scale10","edit","restored","trim"): need(type(strokes) is int and strokes==density,f"evidenceInsufficient: {prefix}.visibleStrokeCount",True)
            frame=r.get("commonFrame"); requested=r.get("requestedAtNanos")
            if visible:
                need(isinstance(frame,dict) and _integer(requested,True),f"evidenceInsufficient: {prefix}.frame",True)
                if isinstance(frame,dict):
                    drawn,committed,panes=frame.get("drawnAtNanos"),frame.get("committedAtNanos"),frame.get("panes")
                    need(_integer(drawn,True) and _integer(committed,True) and _integer(requested,True) and drawn>=requested and committed>=drawn and _integer(t,True) and t>=committed,f"evidenceInsufficient: {prefix}.frame time",True)
                    need(isinstance(panes,list) and len(panes)==pane,f"evidenceInsufficient: {prefix}.frame panes",True)
                    if isinstance(panes,list) and isinstance(ident,list):
                        frame_owners = [fp.get("identity", {}).get("ownerId") for fp in panes if isinstance(fp, dict)]
                        need(len(frame_owners) == len(set(frame_owners)), f"evidenceInsufficient: {prefix}.duplicate frame owner", True)
                        for item in ident:
                            fp = next((p for p in panes if isinstance(p,dict) and isinstance(p.get("identity"),dict) and
                                       p["identity"].get("ownerId") == item.get("ownerId")), {})
                            fi=fp.get("identity") if isinstance(fp,dict) else None
                            need(isinstance(fi,dict) and all(fi.get(k)==item.get(k) and type(fi.get(k)) is type(item.get(k)) for k in ("ownerId","noteId","branchId","contentRevision")),f"evidenceInsufficient: {prefix}.frame identity",True)
                            layers=fp.get("layers") if isinstance(fp,dict) else None
                            need(isinstance(layers,list) and len(layers)==2 and {x.get("layer") for x in layers if isinstance(x,dict)} == {"pdf","ink"},f"evidenceInsufficient: {prefix}.layers",True)
                            if isinstance(layers,list):
                                for q in layers:
                                    if not isinstance(q,dict) or q.get("layer") not in ("pdf","ink"): continue
                                    req=q.get("requiredArea"); vals=[q.get(k) for k in ("missingArea","lowArea","nearHighArea","invalidContentArea","highArea")]
                                    valid_content=q.get("contentValid") is True and (q.get("applicability")=="not-applicable" or q.get("applicability")=="applicable" and type(req) in (int,float) and math.isfinite(req) and req>0 and all(type(v) in (int,float) and math.isfinite(v) and v>=0 for v in vals) and vals[0]+vals[3]<=req*1e-6 and sum(vals[1:3])+vals[4]>=req*(1-1e-6))
                                    need(valid_content,f"evidenceInsufficient: {prefix}.{q.get('layer')} current content coverage",True)
                                    high=valid_content and (q.get("applicability")=="not-applicable" or sum(vals[:4])<=req*1e-6 and vals[4]>=req*(1-1e-6))
                                    need(high,f"evidenceInsufficient: {prefix}.{q.get('layer')} quality",True,scope="quality")
            if stage == "closed":
                job_count = r.get("pendingPersistenceJobs")
                if revised and (type(job_count) is not int or job_count < 0):
                    need(False, f"evidenceInsufficient: {prefix}.pendingPersistenceJobs must be a non-negative integer", True)
                elif revised or data.get("persistenceCompletionScope") == "production-jobs-within-original-close-window-v1":
                    need(type(job_count) is int and job_count == 0,
                         f"hardlimitfail: closed persistence work remains")
                a, l = r.get("allocator", {}), r.get("allocationLifetime", {})
                need(a.get("grantedBytes") == 0 and a.get("leaseCount") == 0 and a.get("retiredBytes") == 0 and l.get("actualAllocatedBytes") == 0 and l.get("delayedRetirementBytes") == 0 and l.get("allocationCount") == l.get("physicalReleaseCount"), f"hardlimitfail: closed resources remain")
            if is_v2 and stage == "edit":
                edit = r.get("edit", {})
                admitted = edit.get("editInput", {}) if isinstance(edit, dict) else {}
                before = r.get("beforeContentRevision")
                need(isinstance(edit, dict) and edit.get("inputAccepted") is True and
                     _integer(edit.get("erasedStrokeCount"), True) and edit.get("beforeScale") == 10 and
                     isinstance(admitted, dict) and admitted.get("inputAccepted") is True and
                     admitted.get("admissionObserved") is True and admitted.get("targetRemoved") is True and
                     _integer(r.get("beforeStrokeCount"), True) and _integer(r.get("restoredStrokeCount"), True) and
                     r.get("restoredStrokeCount") == r.get("beforeStrokeCount") and
                     _integer(r.get("undoSteps"), True) and _integer(admitted.get("inputDispatchCount"), True) and
                     r["undoSteps"] <= admitted["inputDispatchCount"] and
                     _integer(before) and isinstance(ident, list) and bool(ident) and
                     all(_integer(i.get("contentRevision")) and i["contentRevision"] > before for i in ident),
                     f"evidenceInsufficient: {prefix}.actual high-scale edit", True)
        alloc=r.get("allocator")
        need(isinstance(alloc,dict) and alloc.get("capBytes") == cap, f"hardlimitfail: allocator cap mismatch")
    need(len(times) == len(records) and times == sorted(times) and len(set(times)) == len(times), "schema: timestamps must strictly increase")
    need(all(b-a <= 2_000_000_000 for a, b in zip(sample_times, sample_times[1:])), "evidenceInsufficient: sample gap exceeds 2s")
    need(len(sample_times)>=2,"evidenceInsufficient: fewer than two samples",True)
    pss_times = [r["atNanos"] for r in records if isinstance(r,dict) and
                 _integer(r.get("atNanos"),True) and _integer(r.get("pssKb"),True)]
    need(all(b-a <= 2_000_000_000 for a,b in zip(pss_times,pss_times[1:])),
         "evidenceInsufficient: PSS sample gap exceeds 2s", True)
    _, hwm_problem = _rss_high_water_audit(records)
    need(hwm_problem is None,f"evidenceInsufficient: {hwm_problem}",True,scope="systemBudget")
    if _integer(cap,True):
        for r in records:
            if not isinstance(r,dict): continue
            a,l=r.get("allocator"),r.get("allocationLifetime")
            if not isinstance(a,dict) or not isinstance(l,dict): continue
            for field in ("grantedBytes","peakGrantedBytes"):
                value=a.get(field)
                if _integer(value): need(value<=cap,f"hardlimitfail: {field} exceeds cap")
            peak=l.get("observedTwoLayerPeakBytes")
            if _integer(peak): need(peak<=cap,"hardlimitfail: controlled peak exceeds cap")
            granted,physical=a.get("grantedBytes"),l.get("actualAllocatedBytes")
            if _integer(granted) and _integer(a.get("retiredBytes")):
                need(a["retiredBytes"]<=granted,"hardlimitfail: retired bytes exceed granted")
            if _integer(l.get("allocationCount")) and _integer(l.get("physicalReleaseCount")):
                need(l["physicalReleaseCount"]<=l["allocationCount"],"hardlimitfail: releases exceed allocations")
            if r.get("accountingCoherent", True) is True and _integer(granted) and _integer(physical):
                need(physical<=granted,"hardlimitfail: physical live exceeds granted")
    cycles = range(-2, 30)
    by = {(c,s): [] for c in cycles for s in STAGES}
    for c,s,k,r in valid:
        by[(c,s)].append((k,r))
    need([(c,s) for c,s,k,r in valid if k=="checkpoint"] == [(c,s) for c in cycles for s in STAGES],
         "evidenceInsufficient: checkpoints must cover two warmup and 30 ordered cycles", True)
    for c in cycles:
        for s in STAGES:
            rows = by[(c,s)]
            need(any(k == "checkpoint" for k,_ in rows), f"evidenceInsufficient: missing checkpoint cycle {c} {s}", True)
            need(any(_integer(r.get("pssKb"),True) and r.get("collectionWindowStable",True) is True for _,r in rows),
                 f"evidenceInsufficient: missing PSS cycle {c} {s}", True)
    bounds = {"pssKb": (128+64*(pane-1))*1024, "nativeHeapAllocatedBytes": (64+32*(pane-1))*MIB, "rssHighWaterKb": (256+64*(pane-1))*1024} if type(pane) is int and pane in (1,2,3) else {}
    for metric, allowance in bounds.items():
        for r in records:
            if not isinstance(r, dict): continue
            value = r.get(metric)
            if _integer(value, True): need(value <= (cap//1024 if metric.endswith("Kb") else cap) + allowance, f"hardlimitfail: {metric} bound",scope="systemBudget")
    immediate_closed = [r for c,s,k,r in valid if s == "closed" and k == "checkpoint"]
    closed = stable_closed if stable else immediate_closed
    first = [r for r in closed if r.get("cycle") in range(5) and _integer(r.get("nativeHeapAllocatedBytes"), True) and _integer(r.get("pssKb"), True)]
    last = [r for r in closed if r.get("cycle") in range(25,30) and _integer(r.get("nativeHeapAllocatedBytes"), True) and _integer(r.get("pssKb"), True)]
    need(len(first) == 5 and len(last) == 5,
         "evidenceInsufficient: closed growth requires five valid native/PSS checkpoints at each endpoint", True)
    if len(first) == len(last) == 5:
        nd = _med([r["nativeHeapAllocatedBytes"] for r in last]) - _med([r["nativeHeapAllocatedBytes"] for r in first])
        pd = _med([r["pssKb"] for r in last]) - _med([r["pssKb"] for r in first])
        need(nd <= 8*MIB, "hardlimitfail: native growth")
        need(pd <= 16*1024, "hardlimitfail: PSS growth")
    else: nd = pd = None
    reasons.extend(missing)
    reasons=list(dict.fromkeys(reasons))
    insufficient=bool(missing) or any(x.startswith(("evidenceInsufficient","schema:")) for x in reasons)
    metric_records=[r for r in records if isinstance(r, dict)]
    maxima={name:max((r[name] for r in metric_records if _integer(r.get(name),True)),default=None)
            for name in ("nativeHeapAllocatedBytes","pssKb","rssKb","rssHighWaterKb")}
    maxima["controlledLifetimePeakBytes"]=max((r.get("allocationLifetime",{}).get("observedTwoLayerPeakBytes") for r in metric_records if isinstance(r.get("allocationLifetime"),dict) and _integer(r["allocationLifetime"].get("observedTwoLayerPeakBytes"))),default=None)
    # Direct schema failures also apply to every scope; never classify by truncated reasons.
    classified = {r for values in scoped.values() for r in values}
    shared = list(dict.fromkeys(scoped["shared"] + [r for r in reasons if r not in classified]))
    def result_for(extra, measurement_only=False):
        failures = list(dict.fromkeys(shared + extra))
        if measurement_only:
            failures = [r for r in failures if r.startswith(("schema:", "evidenceInsufficient:"))]
        return {"passed": not failures, "evidenceInsufficient": any(r.startswith(("schema:", "evidenceInsufficient:")) for r in failures),
                "reasons": failures if include_all_reasons else failures[:15]}
    capacity_failures, capacity_gates = _capacity_gates(data, metric_records, pane, closed, capacity_evidence,
                                                        owner_explanations)
    registration = [] if revised and is_v2 else ["evidenceInsufficient: revised lifecycle contract not registered in this batch"]
    return {"passed": not reasons, "evidenceInsufficient": insufficient, "missingCount":len(missing),
            "assessments": {"measurementValidity": result_for(scoped["systemBudget"], measurement_only=True),
                "phase41cLifecycle": dict(result_for(registration), mechanismEvidenceRequired=True),
                "phase41dSystemBudget": dict(result_for(scoped["systemBudget"]),
                    workloadScope="lifecycle-window" if revised else "joint-high-window",
                    stageAcceptanceAsserted=False),
                "fullHighQuality": result_for(scoped["quality"]),
                "capacityV1": dict(result_for(capacity_failures), contract=CAPACITY_CONTRACT, gates=capacity_gates,
                    scope="observed-max-of-sampled-readings;rss-does-not-cover-gpu;metrics-overlap-not-added")},
            "acceptanceRevision": data.get("acceptanceRevision", "legacy-joint"),
            **({"closedMeasurementPolicy": policy, "hwuiPurgeableAccounting": PURGEABLE_ACCOUNTING, "purgeableDeductedBytes": 0}
               if "closedMeasurementPolicy" in data or "hwuiPurgeableAccounting" in data else {}),
             "reasons": reasons if include_all_reasons else reasons[:15], "metrics": {"nativeGrowthBytes": nd, "pssGrowthKb": pd,
            "observedMax":maxima,"pssScope": "sampled-upper-observation", "rssScope": "rss-kernel-high-water", "allocationScope": "controlled-lifetime"}}


def analyze(data, capacity_evidence=None, owner_explanations=None):
    try:
        return _analyze(data, capacity_evidence=capacity_evidence, owner_explanations=owner_explanations)
    except Exception as exc:
        return {"passed":False,"evidenceInsufficient":True,"missingCount":0,
                "reasons":[f"schema: malformed input ({type(exc).__name__})"],"metrics":{}}


def _pressure(pressure, batch_processes, real_pressure_complete=False):
    """(gates, failures) of the registered pressure processes: [(raw, side file)], one per PRESSURE_GROUPS entry."""
    if not isinstance(pressure, list):
        return [], ["evidenceInsufficient: capacity pressure processes missing"]
    gates, failures, seen = [], [], []
    used_processes = set(batch_processes)
    for raw, evidence in pressure:
        if not isinstance(raw, dict):
            failures.append("schema: pressure raw must be an object")
            continue
        group = (raw.get("paneCount"), raw.get("density"))
        process = (raw.get("processId"), raw.get("processStartTicks"))
        if process in used_processes:
            failures.append("schema: a pressure process must not be a matrix batch or another pressure process")
        used_processes.add(process)
        seen.append(group)
        gate, gate_failures = capacity_gate_evidence.pressure_gate(raw, evidence, real_pressure_complete=real_pressure_complete)
        gates.append(dict(gate, group=list(group)))
        failures.extend(gate_failures)
    if sorted(seen) != sorted(PRESSURE_GROUPS):
        failures.append(f"evidenceInsufficient: capacity pressure needs one process per group {list(PRESSURE_GROUPS)}")
    return gates, list(dict.fromkeys(failures))


def _real_pressure(experiments, capacity_evidence, used_processes):
    from real_pressure import analyze_real_pressure
    if not isinstance(experiments, list):
        return [], ["evidenceInsufficient: capacity real-pressure experiments missing"]
    identities = {(e.get("gpu", {}).get("deviceFingerprint"), e.get("gpu", {}).get("buildIdentity"))
                  for e in capacity_evidence or [] if isinstance(e, dict) and isinstance(e.get("gpu"), dict)}
    problems, gates, groups = [], [], []
    if len(identities) != 1 or any(not v for pair in identities for v in pair):
        problems.append("evidenceInsufficient: real pressure needs one matrix device/build identity")
    used = set(used_processes)
    for raw, phase, host in experiments:
        group = (raw.get("paneCount"), raw.get("density"))
        groups.append(group)
        process = (raw.get("processId"), raw.get("processStartTicks"))
        if process in used:
            problems.append("schema: real pressure needs its own fresh measured process")
        used.add(process)
        if (host.get("deviceFingerprint"), host.get("buildIdentity")) not in identities:
            problems.append("evidenceInsufficient: real pressure device/build differs from matrix")
        gate = analyze_real_pressure(raw, phase, host)
        gates.append(dict(gate, group=list(group)))
        validity = analyze(raw).get("assessments", {})
        if not all(validity.get(s, {}).get("passed") for s in ("measurementValidity", "phase41cLifecycle")):
            problems.append("evidenceInsufficient: real-pressure original trajectory invalid")
        if gate["status"] != "pass":
            prefix = "hardlimitfail" if gate["status"] == "fail" else "evidenceInsufficient"
            problems.append(f"{prefix}: real pressure {group}: {gate['status']}")
    if sorted(groups) != [(2, 5000), (3, 5000)]:
        problems.append("evidenceInsufficient: real pressure needs exactly one 2/3-pane experiment")
    return gates, problems


def _analyze_matrix(batches, capacity_evidence=None, owner_explanations=None, pressure=None, real_pressure=None):
    """``capacity_evidence``, when given, is one side file (or None) per batch in the same order (Phase 6 §102);
    ``owner_explanations`` is the one B1 owner explanation file of the matrix; ``pressure`` is [(raw, side file)]
    of the registered pressure processes (§109)."""
    reasons=[]
    if not isinstance(batches, list): batches=[]; reasons.append("schema: matrix must be list")
    if capacity_evidence is not None and (not isinstance(capacity_evidence, list) or len(capacity_evidence) != len(batches)):
        reasons.append("schema: matrix capacity evidence must be one entry per batch"); capacity_evidence=None
    keys, runs, processes, fixtures = set(), set(), set(), {}
    contracts, geometries, policies = set(), {}, set()
    results=[]
    for n, b in enumerate(batches):
        if not isinstance(b, dict): reasons.append("schema: batch object"); continue
        result=analyze(b, capacity_evidence[n] if capacity_evidence is not None else None, owner_explanations); results.append(result)
        contracts.add(b.get("contract"))
        policies.add(b.get("closedMeasurementPolicy", "immediate"))
        key=(b.get("paneCount"),b.get("density"))
        try: keys.add(key)
        except TypeError: reasons.append("schema: malformed pane/density key"); continue
        run=(b.get("runId"),b.get("iteration"))
        if run in runs: reasons.append("schema: duplicate runId/iteration")
        runs.add(run)
        proc=(b.get("processId"),b.get("processStartTicks"))
        if proc in processes: reasons.append("schema: duplicate process identity")
        processes.add(proc)
        sha=b.get("fixture",{}).get("sha256") if isinstance(b.get("fixture"),dict) else None
        fixture=b.get("fixture",{})
        geometry=tuple(fixture.get(k) for k in ("pageWidth", "pageHeight", "tileFactor")) if isinstance(fixture,dict) else None
        if key in geometries and geometries[key] != geometry: reasons.append("schema: group fixture geometry mismatch")
        geometries[key]=geometry
        if key in fixtures and fixtures[key] != sha: reasons.append("schema: group fixture sha mismatch")
        fixtures[key]=sha
    expected={(p,d) for p in (1,2,3) for d in (1000,5000)}
    if keys != expected: reasons.append("evidenceInsufficient: matrix groups must be six pane/density pairs")
    if len(contracts) > 1: reasons.append("schema: matrix contracts must not be mixed")
    if len(policies) > 1: reasons.append("schema: matrix closed measurement policies must not be mixed")
    for key in expected:
        if sum(isinstance(b,dict) and (b.get("paneCount"),b.get("density"))==key for b in batches) != 3:
            reasons.append(f"evidenceInsufficient: group {key} requires three batches")
    matrix_reasons = list(reasons)
    assessments = {}
    for scope in ("measurementValidity", "phase41cLifecycle", "phase41dSystemBudget", "fullHighQuality", "capacityV1"):
        failures = list(matrix_reasons)
        for result in results:
            assessment = result.get("assessments", {}).get(scope)
            if not isinstance(assessment, dict):
                failures.append("evidenceInsufficient: missing batch assessment")
            elif not assessment.get("passed"):
                failures.extend(assessment.get("reasons", []) or ["evidenceInsufficient: batch assessment failed"])
        failures = list(dict.fromkeys(failures))
        assessments[scope] = {"passed": not failures, "evidenceInsufficient": any(r.startswith(("schema:", "evidenceInsufficient:")) for r in failures), "reasons": failures[:15]}
    assessments["phase41cLifecycle"]["mechanismEvidenceRequired"] = True
    assessments["phase41dSystemBudget"]["stageAcceptanceAsserted"] = False
    assessments["capacityV1"]["contract"] = CAPACITY_CONTRACT
    pressure_processes = {(r.get("processId"), r.get("processStartTicks")) for r, _ in pressure or [] if isinstance(r, dict)}
    real_gates, real_failures = _real_pressure(real_pressure, capacity_evidence, processes | pressure_processes)
    pressure_gates, pressure_failures = _pressure(pressure, processes, real_pressure_complete=not real_failures)
    pressure_failures += real_failures
    if pressure_failures:
        capacity = assessments["capacityV1"]
        capacity["reasons"] = list(dict.fromkeys(capacity["reasons"] + pressure_failures))[:15]
        capacity.update(passed=False, evidenceInsufficient=capacity["evidenceInsufficient"] or any(
            r.startswith(("schema:", "evidenceInsufficient:")) for r in pressure_failures))
    reasons.extend(r for result in results for r in result["reasons"])
    reasons=list(dict.fromkeys(reasons))
    return {"passed":not reasons,"evidenceInsufficient":any("evidenceInsufficient" in r or r.startswith("schema") for r in reasons),"reasons":reasons[:15],"assessments":assessments,
            "phase6CapacityAcceptance":_phase6_acceptance(assessments),
            "metrics":{"batchCount":len(batches),"batches":results,"background":_background_summary(results),
                        "pressure":pressure_gates, "realPressure":real_gates}}


def _phase6_acceptance(assessments):
    """The Phase 6 capacity matrix verdict (user decision 2026-10-25, Phase 6 §108). The legacy joint ``passed``
    is unchanged. The 4.1D bounds were replaced by phase6-capacity-v1 (product gates + B1 target line inside
    capacityV1), and the lifecycle v3 checkpoint records the first current-content frame without waiting for
    HIGH, so both stay reported but do not decide this verdict."""
    failures = list(dict.fromkeys(r for scope in PHASE6_REQUIRED for r in assessments[scope]["reasons"]
                                  if not assessments[scope]["passed"]))
    blocked = [scope for scope in PHASE6_REQUIRED if not assessments[scope]["passed"]]
    return {"passed": not blocked, "required": list(PHASE6_REQUIRED), "recordOnly": list(PHASE6_RECORD_ONLY),
            "failedScopes": blocked, "evidenceInsufficient": any(assessments[s]["evidenceInsufficient"] for s in blocked),
            "reasons": failures[:15]}


def _background_summary(results):
    """Record-only spread of the per-event background results across the matrix; the gate stays per event."""
    by_level = {}
    for result in results:
        gate = result.get("assessments", {}).get("capacityV1", {}).get("gates", {}).get("background", {})
        for event in gate.get("events", []) if isinstance(gate, dict) else []:
            if isinstance(event, dict) and _number(event.get("restoreMs")):
                by_level.setdefault(event.get("level"), []).append(event["restoreMs"])
    summary = {"scope": "record-only;nearest-rank-p95;gate-is-per-event"}
    for level, values in sorted(by_level.items(), key=lambda item: str(item[0])):
        ordered = sorted(values)
        summary[str(level)] = {"count": len(ordered), "maxRestoreMs": ordered[-1],
                               "p95RestoreMs": ordered[max(0, -(-95 * len(ordered) // 100) - 1)]}
    return summary


def analyze_matrix(batches, capacity_evidence=None, owner_explanations=None, pressure=None, real_pressure=None):
    try:
        return _analyze_matrix(batches, capacity_evidence, owner_explanations, pressure, real_pressure)
    except Exception as exc:
        return {"passed": False, "evidenceInsufficient": True,
                "reasons": [f"schema: malformed matrix ({type(exc).__name__})"], "metrics": {}}


def main():
    p=argparse.ArgumentParser(); p.add_argument("--input", required=True); p.add_argument("--output",required=True); p.add_argument("--matrix",action="store_true"); p.add_argument("--capacity-evidence")
    a=p.parse_args()
    try:
        if a.matrix:
            paths=[x for x in sorted(Path(a.input).glob("phase41c-memory-*.json")) if "analysis" not in x.stem]
            value=analyze_matrix([json.loads(x.read_text()) for x in paths])
        else: value=analyze(json.loads(Path(a.input).read_text()),
                            json.loads(Path(a.capacity_evidence).read_text()) if a.capacity_evidence else None)
    except (OSError, ValueError, TypeError):
        value={"passed":False,"evidenceInsufficient":True,"reasons":["schema: missing or malformed input file"],"metrics":{}}
    Path(a.output).write_text(json.dumps(value,indent=2,allow_nan=False)+"\n")
    return 0 if value.get("passed") else 1


if __name__ == "__main__": raise SystemExit(main())
