#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Compare profileable micro or real-Canvas reports when environments match."""

from __future__ import annotations

import argparse
import importlib.util
import json
import math
import re
from pathlib import Path
from typing import Any

try:
    from canvas_measurement_contract import summarize_measurements, validate_measurement
except ModuleNotFoundError:  # The test harness loads this file by pathname.
    _contract_spec = importlib.util.spec_from_file_location("canvas_measurement_contract", Path(__file__).with_name("canvas_measurement_contract.py"))
    assert _contract_spec is not None and _contract_spec.loader is not None
    _contract = importlib.util.module_from_spec(_contract_spec)
    _contract_spec.loader.exec_module(_contract)
    summarize_measurements, validate_measurement = _contract.summarize_measurements, _contract.validate_measurement


PROVENANCE_FIELDS = (
    "deviceModel", "androidRelease", "orientation", "variant", "refreshRateHz", "thermalStatus",
)
CANVAS_PROVENANCE_FIELDS = PROVENANCE_FIELDS + ("physicalDeviceSerial", "buildFingerprint")
LOWER_IS_BETTER = frozenset((
    "frameIntervalP95Ms", "openMs", "panMs", "eraseMs", "lassoMs", "durationMs",
    "coldOpenMs", "coldCacheScrollMs", "cancellationLatencyMs", "residentBytes", "staleRasterRatio",
    "appendMs", "undoMs", "zoomMs", "fastScrollMs", "exactHighSettleMs", "frameP95Ms",
    "openFrameP95Ms", "operationFrameP95Ms", "mainThreadStallMaxMs",
))


def load_report(path: str | Path) -> dict[str, Any]:
    try:
        payload = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise ValueError(f"Unable to read report {path}: {error}") from error
    if not isinstance(payload, dict):
        raise ValueError(f"Report must be a JSON object: {path}")
    return payload


def _environment(report: dict[str, Any]) -> dict[str, Any]:
    value = report.get("environment")
    return value if isinstance(value, dict) else {}


def _provenance_value(report: dict[str, Any], field: str) -> Any:
    value = _environment(report).get(field)
    if field == "thermalStatus" and isinstance(value, str):
        # The host stores the full `dumpsys thermalservice` output. Temperatures and listener
        # counts change between runs; only the actual throttling status defines this gate.
        match = re.search(r"^Thermal Status:\s*(\d+)\s*$", value, flags=re.MULTILINE)
        return int(match.group(1)) if match else value
    return value


def _scenarios(report: dict[str, Any]) -> list[dict[str, Any]]:
    canvas = report.get("profileCanvasPerformance")
    if isinstance(canvas, dict):
        medians = canvas.get("medianScenarios")
        if isinstance(medians, list):
            return [event for event in medians if isinstance(event, dict)]
    performance = report.get("profilePerformance")
    events = performance.get("events") if isinstance(performance, dict) else None
    return [event for event in events or [] if isinstance(event, dict) and event.get("event") == "scenario-result"]


def _scenario_key(event: dict[str, Any]) -> tuple[object, ...]:
    return tuple(event.get(field) for field in ("scenario", "strokeCount", "pageCount", "dpi", "paneCount"))


def _valid_scenario_keys(report: dict[str, Any]) -> bool:
    for event in _scenarios(report):
        if not isinstance(event.get("scenario"), str) or not event["scenario"].strip(): return False
        for key in ("strokeCount", "pageCount", "dpi", "paneCount"):
            if key in event and (type(event[key]) is not int or event[key] < 0): return False
    return True


def _number(value: object) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    try:
        number = float(value)
    except OverflowError:
        return None
    return number if math.isfinite(number) else None


def _fixture_inventory(measurement: dict[str, Any]) -> set[tuple[Any, ...]] | None:
    inventory = set()
    for workload in measurement.get("workloads", []):
        if not isinstance(workload, dict):
            continue
        fixture = workload.get("fixture")
        sha = fixture.get("sha256") if isinstance(fixture, dict) else None
        if isinstance(fixture, dict) and "sha256" in fixture and (not isinstance(sha, str) or len(sha) != 64 or any(x not in "0123456789abcdefABCDEF" for x in sha)):
            return None
        inventory.add((workload.get("fixtureId"), workload.get("pdfKind"), workload.get("inkKind"), sha))
    return inventory


def _capacity_evidence(measurement: dict[str, Any]) -> tuple[dict[str, set[float]], set[float], list[dict[str, Any]], list[float | None]]:
    local_caps: dict[str, set[float]] = {}
    process_caps: set[float] = set()
    checks: list[dict[str, Any]] = []
    peaks: list[float | None] = []
    for value in [measurement, *measurement.get("frames", [])]:
        if not isinstance(value, dict):
            continue
        if "observedTwoLayerPeakBytes" in value:
            peak = _number(value.get("observedTwoLayerPeakBytes"))
            peaks.append(peak)
        panes = value.get("panes", [])
        for pane in panes if isinstance(panes, list) else []:
            for layer in pane.get("layers", []) if isinstance(pane, dict) else []:
                if not isinstance(layer, dict) or layer.get("applicability") != "applicable":
                    continue
                capacity = layer.get("capacity")
                if not isinstance(capacity, dict):
                    continue
                if "observedTwoLayerPeakBytes" in capacity:
                    peaks.append(_number(capacity["observedTwoLayerPeakBytes"]))
                name = layer.get("layer")
                local = _number(capacity.get("localCacheCapBytes"))
                process = _number(capacity.get("processCapBytes"))
                if local is not None:
                    local_caps.setdefault(name, set()).add(local)
                if process is not None:
                    process_caps.add(process)
                values = [_number(capacity.get(key)) for key in ("actualDisplayedBytes", "inFlightBytes", "delayedRetirementBytes")]
                estimated = _number(capacity.get("estimatedTargetBytes"))
                replacement = _number(capacity.get("nextReplacementBytes"))
                checks.append({"layer": name, "paneId": pane.get("identity", {}).get("paneId") if isinstance(pane, dict) else None,
                    "local": local, "process": process, "upper": estimated + replacement <= local if all(x is not None for x in (estimated, replacement, local)) else False,
                    "observed": sum(values) <= process if all(x is not None for x in (*values, process)) else False})
    return local_caps, process_caps, checks, peaks


def compare_reports(baseline: dict[str, Any], candidate: dict[str, Any], tolerance: float = 0.05) -> dict[str, Any]:
    if not isinstance(baseline, dict) or not isinstance(candidate, dict):
        return {"passed": False, "reason": "invalid_report_schema", "comparisons": []}
    if _number(tolerance) is None or tolerance < 0:
        raise ValueError("tolerance must be non-negative")
    canvas_reports = [baseline.get("profileCanvasPerformance"), candidate.get("profileCanvasPerformance")]
    if not _valid_scenario_keys(baseline) or not _valid_scenario_keys(candidate):
        return {"passed": False, "reason": "invalid_scenario_identity", "comparisons": []}
    if any(isinstance(x, dict) for x in canvas_reports):
        if not all(isinstance(x, dict) and ("measurement" in x or "perRunMeasurements" in x) for x in canvas_reports):
            return {"passed": False, "reason": "invalid_measurement_contract", "comparisons": []}
        def extract(report_canvas: dict[str, Any]) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
            runs = report_canvas.get("perRunMeasurements")
            if not isinstance(runs, list) and "measurement" in report_canvas:
                measurement = report_canvas["measurement"]
                return ([measurement], [measurement]) if isinstance(measurement, dict) else ([], [])
            if not isinstance(runs, list) or not runs: return [], []
            if any(
                not isinstance(x, dict)
                or x.get("valid") is not True
                or type(x.get("iteration")) is not int
                or x["iteration"] <= 0
                or not isinstance(x.get("measurement"), dict)
                for x in runs
            ): return [], []
            if len({x["iteration"] for x in runs}) != len(runs): return [], []
            measurements = [x["measurement"] for x in runs]
            # Validate before flattening raw arrays; malformed members must be rejected,
            # never interpreted as iterable evidence or silently skipped.
            if any(validate_measurement(m) for m in measurements): return [], []
            aggregate = report_canvas.get("measurement")
            if not isinstance(aggregate, dict): return [], []
            version = report_canvas.get("reportSchemaVersion", 1)
            if type(version) is not int or version not in (1, 2): return [], []
            if version == 2:
                counts = [{"iteration": item["iteration"], **{key: len(m[key]) for key in
                    ("stops", "frames", "tasks", "workloads", "coldViews")}} for item, m in zip(runs, measurements)]
                if aggregate.get("sampleCounts") != counts: return [], []
                if any(key in aggregate for key in ("rawStops", "rawFrames", "rawTasks", "rawWorkloads")): return [], []
            else:
                flattened = {raw: [{"iteration": item["iteration"], **entry} for item, m in zip(runs, measurements) for entry in m[name]]
                             for raw, name in (("rawStops", "stops"), ("rawFrames", "frames"), ("rawTasks", "tasks"), ("rawWorkloads", "workloads"))}
                if any(aggregate.get(key) != val for key, val in flattened.items()): return [], []
            if aggregate.get("sumOverflows") != sum(m.get("overflowCount", -1) for m in measurements): return [], []
            expected_costs = [{"iteration": item.get("iteration"), **m.get("measurementCost", {})} for item, m in zip(runs, measurements)]
            if aggregate.get("costs") != expected_costs: return [], []
            return measurements, measurements
        extracted = [extract(x) for x in canvas_reports]
        if any(not x[0] for x in extracted): return {"passed": False, "reason": "invalid_measurement_aggregate", "comparisons": []}
        measurements = [x[0][0] for x in extracted]
        if any(validate_measurement(m) for x in extracted for m in x[0]):
            return {"passed": False, "reason": "invalid_measurement_contract", "comparisons": []}
        # Per-run contracts are validated independently, then compared as one raw-stop sample.
        for index, (runs, _) in enumerate(extracted):
            if len(runs) > 1:
                merged = dict(runs[0])
                for key in ("stops", "frames", "tasks", "workloads"):
                    merged[key] = [item for run in runs for item in run.get(key, [])]
                measurements[index] = merged
        # IDs are unique within a run, not across fresh processes. Never join their clocks/IDs
        # again after flattening; the per-run completion joins above are authoritative.
        if any(canvas.get("valid") is not True or report.get("passed") is not True for canvas, report in zip(canvas_reports, (baseline, candidate))):
            return {"passed": False, "reason": "invalid_profile_canvas_report", "comparisons": []}
        versions = [tuple(x.get(k) for k in ("schemaVersion", "fixtureVersion", "trajectoryVersion", "thresholdVersion")) for x in measurements]
        if any(tuple(m.get(k) for k in ("schemaVersion", "fixtureVersion", "trajectoryVersion", "thresholdVersion")) != versions[index]
               for index, (runs, _) in enumerate(extracted) for m in runs):
            return {"passed": False, "reason": "measurement_version_mismatch", "comparisons": []}
        if versions[0] != versions[1]: return {"passed": False, "reason": "measurement_version_mismatch", "comparisons": []}
        fields = CANVAS_PROVENANCE_FIELDS
        def valid_provenance(report: dict[str, Any]) -> bool:
            env = _environment(report)
            return all(isinstance(env.get(f), str) and env[f].strip() for f in fields if f not in ("refreshRateHz", "thermalStatus")) and _number(env.get("refreshRateHz")) is not None and _number(_provenance_value(report, "thermalStatus")) is not None
        if not valid_provenance(baseline) or not valid_provenance(candidate): return {"passed": False, "reason": "missing_provenance", "comparisons": []}
        provenance_mismatches = {field: {"baseline": _provenance_value(baseline, field), "candidate": _provenance_value(candidate, field)} for field in fields if _provenance_value(baseline, field) != _provenance_value(candidate, field)}
        missing_provenance = [field for field in fields if _provenance_value(baseline, field) is None or _provenance_value(candidate, field) is None]
        if missing_provenance:
            return {"passed": False, "reason": "missing_provenance", "fields": missing_provenance, "comparisons": []}
        if provenance_mismatches: return {"passed": False, "reason": "environment_mismatch", "mismatches": provenance_mismatches, "comparisons": []}
        summaries = [summarize_measurements(x["stops"]) for x in measurements]
        for summary, measurement in zip(summaries, measurements):
            minima: dict[str, float] = {}
            for frame in measurement["frames"]:
                for pane in frame["panes"]:
                    for layer in pane["layers"]:
                        if layer.get("applicability") == "applicable" and _number(layer.get("highArea")) is not None:
                            name = layer["layer"]
                            minima[name] = min(minima.get(name, math.inf), float(layer["highArea"]))
            summary["frameLayerMinima"] = minima
        if not summaries[0]["completedLatencyDistributions"] or not summaries[1]["completedLatencyDistributions"]:
            return {"passed": False, "reason": "empty_comparison", "comparisons": [], "baseline": summaries[0], "candidate": summaries[1]}
        comparisons = []
        comparisons.append({"metric": "statusCounts", "baseline": summaries[0]["statusCounts"], "candidate": summaries[1]["statusCounts"], "passed": True})
        baseline_inventory = _fixture_inventory(measurements[0])
        candidate_inventory = _fixture_inventory(measurements[1])
        inventory_passed = bool(baseline_inventory) and bool(candidate_inventory) and baseline_inventory == candidate_inventory
        comparisons.append({"metric": "fixture-inventory", "baseline": sorted(map(str, baseline_inventory or [])),
                            "candidate": sorted(map(str, candidate_inventory or [])), "passed": inventory_passed})
        # A first-open workload is not evidenced by a cold stop: it needs its own
        # requested-time cold view, including explicit failure states.
        for iteration, run in enumerate(extracted[1][0], 1):
            first_open_fixtures = {w.get("fixtureId") for w in run["workloads"] if w.get("cacheState") == "first-open"}
            cold_views = [x for x in run["coldViews"] if x.get("cacheState") == "first-open"]
            for fixture_id in sorted(first_open_fixtures, key=str):
                matching = [x for x in cold_views if x.get("fixtureId") == fixture_id]
                if not matching:
                    comparisons.append({"metric": "first-open-cold-view", "iteration": iteration, "fixtureId": fixture_id, "passed": False, "reason": "missing"})
                for view in matching:
                    requested = _number(view.get("requestedAtNanos"))
                    times = [_number(view.get(key)) for key in ("firstContentFrameAtNanos", "firstNoMissingFrameAtNanos", "firstJointHighFrameAtNanos")]
                    status = view.get("status")
                    passed = (status == "completed" and requested is not None and all(x is not None for x in times)
                              and all(0 <= x - requested <= limit for x, limit in zip(times, (1_000_000_000, 1_000_000_000, 2_000_000_000))))
                    comparisons.append({"metric": "first-open-cold-view", "iteration": iteration, "fixtureId": fixture_id,
                                        "coldViewId": view.get("coldViewId"), "status": status,
                                        "passed": passed, "reason": None if passed else (status if status != "completed" else "threshold-or-missing-evidence")})
        baseline_local, baseline_process, _, baseline_peaks = _capacity_evidence(measurements[0])
        candidate_local, candidate_process, capacity_checks, candidate_peaks = _capacity_evidence(measurements[1])
        for layer in sorted(set(baseline_local) | set(candidate_local)):
            values = candidate_local.get(layer, set())
            baseline_values = baseline_local.get(layer, set())
            comparisons.append({"metric": "local-cache-capacity", "layer": layer,
                                "baseline": sorted(baseline_values), "candidate": sorted(values),
                                "passed": bool(baseline_values) and bool(values) and max(values) <= max(baseline_values)})
        comparisons.append({"metric": "process-capacity", "baseline": sorted(baseline_process),
                            "candidate": sorted(candidate_process),
                            "passed": bool(candidate_process) and bool(baseline_process) and max(candidate_process) <= max(baseline_process)})
        for check in capacity_checks:
            comparisons.append({"metric": "capacity-upper-bound", "layer": check["layer"], "paneId": check["paneId"],
                                "passed": check["upper"], "conclusion": "upper-bound sufficiency check; failure is not proof of minimal infeasibility"})
            comparisons.append({"metric": "capacity-observed-output-accounting", "layer": check["layer"], "paneId": check["paneId"],
                                "passed": check["observed"], "conclusion": "displayed+in-flight-output-upper-bound+retired; may overlap; excludes native/GPU"})
        if baseline_peaks or candidate_peaks:
            peak_ok = bool(candidate_peaks) and bool(candidate_process) and all(x is not None for x in candidate_peaks) and max(candidate_peaks) <= max(candidate_process)
            comparisons.append({"metric": "observed-two-layer-peak", "baseline": baseline_peaks,
                                "candidate": candidate_peaks, "passed": peak_ok,
                                "conclusion": "observed partial lower bound; no whole-native/GPU claim"})
        for rate in ("supersededRate", "timeoutRate"):
            comparisons.append({"metric": rate, "baseline": summaries[0][rate], "candidate": summaries[1][rate], "passed": True})
        for key in sorted(set(summaries[0]["completedLatencyDistributions"]) | set(summaries[1]["completedLatencyDistributions"])):
            before, after = (summaries[i]["completedLatencyDistributions"].get(key) for i in (0, 1))
            sufficient = before is not None and after is not None and before["count"] >= 20 and after["count"] >= 20
            ok = sufficient and after["p95Nanos"] <= before["p95Nanos"] * (1 + tolerance) and after["maxNanos"] <= before["maxNanos"] * (1 + tolerance) and after["p95Nanos"] <= 100_000_000 and after["maxNanos"] <= 200_000_000
            comparisons.append({"group": key, "baseline": before, "candidate": after, "sufficientSamples": sufficient, "passed": ok})
        for index, summary in enumerate(summaries):
            for key, group in summary["groupStatusDistributions"].items():
                comparisons.append({"report": ("baseline", "candidate")[index], "group": key, "metric": "stop-evidence",
                    "statusCounts": group["statusCounts"], "passed": group["count"] >= 20 and group["statusCounts"].get("completed", 0) == group["count"]})
        for measurement in extracted[1][0]:
            by_workload = {w.get("startedAtNanos"): w for w in measurement["workloads"] if isinstance(w.get("startedAtNanos"), int)}
            for workload in by_workload.values():
                if not workload["trajectoryId"].startswith("input-v1:"): continue
                input_result = workload["input"]
                comparisons.append({"metric": "production-input-evidence", "workloadId": workload["startedAtNanos"],
                    "fixtureId": workload["fixtureId"], "trajectoryId": workload["trajectoryId"],
                    "failureReason": workload.get("failureReason") or input_result.get("failureReason"),
                    "passed": input_result.get("inputAccepted") is True and input_result.get("navigationFinished") is True and
                        input_result.get("failureReason") is None and workload.get("failureReason") is None})
            for frame in measurement["frames"]:
                workload = by_workload.get(frame.get("workloadId"), {})
                trajectory = workload.get("trajectoryId", "")
                if not trajectory.startswith("input-v1:"): continue
                for pane in frame["panes"]:
                    for layer in pane["layers"]:
                        if layer["applicability"] == "not-applicable": continue
                        req = layer["requiredArea"]
                        near = trajectory not in ("input-v1:ordinary-pan", "input-v1:write-then-move", "input-v1:erase-neighbours")
                        fraction = (layer["highArea"] + (layer["nearHighArea"] if near else 0)) / req if req > 0 else 0
                        # Extreme thumb jumps have a separate cold/stop gate, not an average.
                        if trajectory != "input-v1:scrollbar-extreme":
                            comparisons.append({"metric": "layer-quality", "frameToken": frame["frameToken"], "paneId": pane["identity"]["paneId"], "layer": layer["layer"],
                                "fraction": fraction, "passed": layer["applicability"] == "applicable" and layer["contentValid"] and layer["missingArea"] == 0 and fraction >= .995})
            cold_stops = [stop for stop in measurement["stops"] if stop["cacheState"] in ("first-open", "cold-raster")]
            if not cold_stops:
                comparisons.append({"metric": "cold-evidence", "passed": False})
            for stop in cold_stops:
                first = stop.get("firstContentFrameAtNanos")
                no_missing = stop.get("firstNoMissingFrameAtNanos")
                complete = stop.get("frameCommittedAtNanos")
                valid = all(_number(x) is not None for x in (first, no_missing, complete))
                comparisons.append({"metric": "cold-stop", "stopId": stop["stopId"], "passed": valid and
                    0 <= first - stop["stoppedAtNanos"] <= 1_000_000_000 and
                    0 <= no_missing - stop["stoppedAtNanos"] <= 1_000_000_000 and
                    0 <= complete - stop["stoppedAtNanos"] <= 2_000_000_000})
        # Retain frame/CPU/power regressions alongside absolute quality and stop gates.
        before_scenarios = {_scenario_key(x): x for x in _scenarios(baseline)}
        after_scenarios = {_scenario_key(x): x for x in _scenarios(candidate)}
        if not before_scenarios or before_scenarios.keys() != after_scenarios.keys():
            comparisons.append({"metric": "scenario-inventory", "passed": False})
        else:
            for key, before in before_scenarios.items():
                after = after_scenarios[key]
                for metric in LOWER_IS_BETTER:
                    if metric not in before and metric not in after: continue
                    a, b = _number(before.get(metric)), _number(after.get(metric))
                    comparisons.append({"metric": metric, "scenario": list(key), "baseline": a, "candidate": b,
                        "passed": a is not None and b is not None and b <= a * (1 + tolerance)})
        return {"passed": all(x["passed"] for x in comparisons), "reason": None, "comparisons": comparisons, "baseline": summaries[0], "candidate": summaries[1]}
    invalid_canvas_reports = [
        label
        for label, report in (("baseline", baseline), ("candidate", candidate))
        if isinstance((canvas := report.get("profileCanvasPerformance")), dict)
        and (canvas.get("valid") is not True or report.get("passed") is not True)
    ]
    if invalid_canvas_reports:
        return {
            "passed": False,
            "reason": "invalid_profile_canvas_report",
            "invalidReports": invalid_canvas_reports,
            "comparisons": [],
        }
    def valid_micro_provenance(report: dict[str, Any]) -> bool:
        env = _environment(report)
        return all(isinstance(env.get(f), str) and env[f].strip() for f in ("deviceModel", "androidRelease", "orientation", "variant")) and _number(env.get("refreshRateHz")) is not None and isinstance(env.get("thermalStatus"), (str, int)) and not isinstance(env.get("thermalStatus"), bool)
    if not valid_micro_provenance(baseline) or not valid_micro_provenance(candidate):
        return {"passed": False, "reason": "missing_provenance", "comparisons": []}
    provenance_mismatches = {
        field: {"baseline": _provenance_value(baseline, field), "candidate": _provenance_value(candidate, field)}
        for field in PROVENANCE_FIELDS
        if _provenance_value(baseline, field) != _provenance_value(candidate, field)
    }
    if provenance_mismatches:
        return {"passed": False, "reason": "environment_mismatch", "mismatches": provenance_mismatches, "comparisons": []}
    baseline_scenarios = {_scenario_key(event): event for event in _scenarios(baseline)}
    candidate_scenarios = {_scenario_key(event): event for event in _scenarios(candidate)}
    if not baseline_scenarios or not candidate_scenarios:
        return {"passed": False, "reason": "empty_comparison", "comparisons": []}
    if baseline_scenarios.keys() != candidate_scenarios.keys():
        return {
            "passed": False,
            "reason": "scenario_mismatch",
            "missingFromCandidate": [list(key) for key in baseline_scenarios.keys() - candidate_scenarios.keys()],
            "missingFromBaseline": [list(key) for key in candidate_scenarios.keys() - baseline_scenarios.keys()],
            "comparisons": [],
        }
    comparisons: list[dict[str, Any]] = []
    for key in sorted(baseline_scenarios, key=str):
        before, after = baseline_scenarios[key], candidate_scenarios[key]
        for metric in LOWER_IS_BETTER:
            baseline_value, candidate_value = _number(before.get(metric)), _number(after.get(metric))
            present = metric in before or metric in after
            if not present:
                continue
            passed = baseline_value is not None and candidate_value is not None and candidate_value <= baseline_value * (1 + tolerance)
            comparisons.append({
                "scenario": list(key), "metric": metric, "baseline": baseline_value,
                "candidate": candidate_value, "passed": passed,
            })
    return {"passed": bool(comparisons) and all(item["passed"] for item in comparisons), "reason": None, "mismatches": {}, "comparisons": comparisons}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--baseline", required=True)
    parser.add_argument("--candidate", required=True)
    parser.add_argument("--tolerance", type=float, default=0.05)
    parser.add_argument("--output")
    args = parser.parse_args()
    result = compare_reports(load_report(args.baseline), load_report(args.candidate), args.tolerance)
    rendered = json.dumps(result, ensure_ascii=False, indent=2)
    if args.output:
        Path(args.output).write_text(rendered, encoding="utf-8")
    print(rendered)
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
