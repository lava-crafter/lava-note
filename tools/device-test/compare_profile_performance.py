#!/usr/bin/env python3
"""Compare profileable micro or real-Canvas reports when environments match."""

from __future__ import annotations

import argparse
import json
import math
import re
from pathlib import Path
from typing import Any


PROVENANCE_FIELDS = (
    "deviceModel", "androidRelease", "orientation", "variant", "refreshRateHz", "thermalStatus",
)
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


def _number(value: object) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    number = float(value)
    return number if math.isfinite(number) else None


def compare_reports(baseline: dict[str, Any], candidate: dict[str, Any], tolerance: float = 0.05) -> dict[str, Any]:
    if tolerance < 0:
        raise ValueError("tolerance must be non-negative")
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
    provenance_mismatches = {
        field: {"baseline": _provenance_value(baseline, field), "candidate": _provenance_value(candidate, field)}
        for field in PROVENANCE_FIELDS
        if _provenance_value(baseline, field) != _provenance_value(candidate, field)
    }
    if provenance_mismatches:
        return {"passed": False, "reason": "environment_mismatch", "mismatches": provenance_mismatches, "comparisons": []}
    baseline_scenarios = {_scenario_key(event): event for event in _scenarios(baseline)}
    candidate_scenarios = {_scenario_key(event): event for event in _scenarios(candidate)}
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
            if baseline_value is None and candidate_value is None:
                continue
            passed = baseline_value is not None and candidate_value is not None and candidate_value <= baseline_value * (1 + tolerance)
            comparisons.append({
                "scenario": list(key), "metric": metric, "baseline": baseline_value,
                "candidate": candidate_value, "passed": passed,
            })
    return {"passed": all(item["passed"] for item in comparisons), "reason": None, "mismatches": {}, "comparisons": comparisons}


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
