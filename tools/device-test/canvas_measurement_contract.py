# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Fail-closed validation of raw, committed Canvas quality evidence (phase one)."""

from __future__ import annotations

import math
from collections import Counter, defaultdict
from typing import Any

EPSILON = 1e-6
SCHEMA = {"schemaVersion": 1, "fixtureVersion": "joint-v1", "trajectoryVersion": "input-v1",
          "thresholdVersion": "baseline-v1", "clock": "elapsedRealtimeNanos",
          "completionSignal": "frameCommit", "minimumStopSamples": 20}
SUPPORTED_SCHEMA_VERSIONS = (1, 2)
STATUSES = ("completed", "superseded", "suspended", "closed", "timeout")
CACHE_STATES = ("first-open", "cold-raster", "warm-raster")
STAGES = ("demand", "queued", "raster-start", "raster-end", "output-allocated", "admitted", "rejected", "ui-notified",
          "ui-applied", "ui-rejected", "stale", "native-start", "native-end", "notify-dispatched",
          "transition-pending", "transition-finished")
CAPACITY_KEYS = ("visibleTargetTileCount", "estimatedTargetBytes", "localCacheCapBytes", "residentBytes",
                 "actualDisplayedBytes", "displayProtectedBytes", "inFlightBytes", "delayedRetirementBytes",
                   "processCapBytes", "allocatorGrantedBytes", "nextReplacementBytes", "observedTwoLayerPeakBytes",
                   "ownerLayerPeakAllocatedBytes", "ownerLayerLastAllocationPeakBytes", "ownerLayerAllocationCount")
AREAS = ("requiredArea", "missingArea", "lowArea", "nearHighArea", "highArea", "vectorArea", "invalidContentArea")
IDENTITY_STRINGS = ("ownerId", "paneId", "branchId")
IDENTITY_REVISIONS = ("contentRevision", "pdfRevision", "geometryRevision", "viewportGeneration",
                      "pdfDemandRevision", "inkDemandRevision")
THRESHOLDS = {"ordinaryHighFraction": .995, "nearHighFraction": .995,
              "stopP95Nanos": 100_000_000, "stopMaxNanos": 200_000_000,
              "coldFirstContentMaxNanos": 1_000_000_000, "coldJointHighMaxNanos": 2_000_000_000,
              "coldMissingMaxNanos": 1_000_000_000}


def _finite(value: Any) -> bool:
    if type(value) not in (int, float):
        return False
    try:
        return math.isfinite(value)
    except OverflowError:
        return False


def _integer(value: Any, positive: bool = False) -> bool:
    return type(value) is int and (value > 0 if positive else value >= 0) and value <= 2**63 - 1


def _string(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _array(value: Any) -> list:
    return value if isinstance(value, list) else []


def _visible_content(value: Any, path: str, errors: list[str], observed: bool = False) -> None:
    if not isinstance(value, dict):
        errors.append(f"{path} must be an object")
        return
    for key in ("strokeCount", "pageCount"):
        if not _integer(value.get(key)):
            errors.append(f"{path}.{key} must be a non-negative integer")
    if not observed and not _string(value.get("policy")):
        errors.append(f"{path}.policy must be a non-empty string")
    if observed:
        for key in ("pageIds", "materializedPageIds"):
            ids = value.get(key)
            if not isinstance(ids, list) or not all(_integer(item, True) for item in ids):
                errors.append(f"{path}.{key} must be a list of positive integers")


def _workload(value: Any, path: str, errors: list[str]) -> None:
    if not isinstance(value, dict):
        errors.append(f"{path} must be an object")
        return
    started, finished = value.get("startedAtNanos"), value.get("finishedAtNanos")
    if not _integer(started, True):
        errors.append(f"{path}.startedAtNanos must be a positive integer")
    if not _integer(finished) or (_integer(started, True) and finished < started):
        errors.append(f"{path}.finishedAtNanos must be an integer at or after startedAtNanos")
    for key in ("fixtureId", "trajectoryId", "ownerId", "pdfKind", "inkKind",
                "processState", "documentState", "nativeHandleState"):
        if not _string(value.get(key)):
            errors.append(f"{path}.{key} must be a non-empty string")
    if value.get("cacheState") not in CACHE_STATES:
        errors.append(f"{path}.cacheState is invalid")
    for key in ("requestedScale", "actualScale"):
        if not _finite(value.get(key)) or value[key] <= 0:
            errors.append(f"{path}.{key} must be finite and positive")
    if not _integer(value.get("paneCount"), True):
        errors.append(f"{path}.paneCount must be positive")
    if not _integer(value.get("noteId"), True):
        errors.append(f"{path}.noteId must be positive")
    if not isinstance(value.get("fixture"), dict):
        errors.append(f"{path}.fixture must be an object")
    _visible_content(value.get("expectedVisibleContent"), path + ".expectedVisibleContent", errors)
    _visible_content(value.get("observedVisibleContent"), path + ".observedVisibleContent", errors, observed=True)
    if "failureReason" in value and value["failureReason"] is not None and not isinstance(value["failureReason"], str):
        errors.append(f"{path}.failureReason must be a string or null")
    trajectory = value.get("trajectoryId")
    if isinstance(trajectory, str) and trajectory.startswith("input-v1:"):
        input_value = value.get("input")
        if not isinstance(input_value, dict):
            errors.append(f"{path}.input must be an object for input-v1 trajectories")
            return
        if input_value.get("version") != "input-v1":
            errors.append(f"{path}.input.version must be input-v1")
        if type(input_value.get("inputAccepted")) is not bool:
            errors.append(f"{path}.input.inputAccepted must be boolean")
        for key in ("source", "trajectoryId"):
            if not _string(input_value.get(key)):
                errors.append(f"{path}.input.{key} must be a non-empty string")
        input_trajectory = input_value.get("trajectoryId")
        if isinstance(input_trajectory, str) and not input_trajectory.startswith("input-v1:"):
            errors.append(f"{path}.input.trajectoryId must use input-v1")
        if not _integer(input_value.get("inputDispatchCount")):
            errors.append(f"{path}.input.inputDispatchCount must be non-negative")
        if type(input_value.get("navigationFinished")) is not bool:
            errors.append(f"{path}.input.navigationFinished must be boolean")
        if not _finite(input_value.get("durationMs")) or input_value["durationMs"] < 0:
            errors.append(f"{path}.input.durationMs must be finite and non-negative")
        input_start, input_finished = input_value.get("startedAtNanos"), input_value.get("finishedAtNanos")
        if not _integer(input_start) or not _integer(input_finished) or input_finished < input_start:
            errors.append(f"{path}.input time window is invalid")
        elif _integer(started, True) and _integer(finished) and (input_start < started - 1_000_000 or input_finished > finished):
            errors.append(f"{path}.input time window is outside workload")
        if "failureReason" in input_value and input_value["failureReason"] is not None and not isinstance(input_value["failureReason"], str):
            errors.append(f"{path}.input.failureReason must be a string or null")


def _identity(value: Any, path: str, errors: list[str]) -> bool:
    before = len(errors)
    if not isinstance(value, dict):
        errors.append(f"{path} must be an object")
        return False
    for key in IDENTITY_STRINGS:
        if not _string(value.get(key)):
            errors.append(f"{path}.{key} must be a non-empty string")
    if not _integer(value.get("noteId"), True):
        errors.append(f"{path}.noteId must be positive")
    for key in IDENTITY_REVISIONS:
        if type(value.get(key)) is not int or not -(2**63) <= value[key] <= 2**63 - 1 or (key in ("contentRevision", "viewportGeneration", "pdfDemandRevision", "inkDemandRevision") and value[key] < 0):
            errors.append(f"{path}.{key} must be an integer revision")
    scale = value.get("liveScale")
    if not _finite(scale) or scale <= 0:
        errors.append(f"{path}.liveScale must be finite and positive")
    rect = value.get("viewport")
    if not isinstance(rect, list) or len(rect) != 4 or not all(_finite(x) for x in rect) or rect[2] <= rect[0] or rect[3] <= rect[1]:
        errors.append(f"{path}.viewport must be a positive finite rectangle")
    return len(errors) == before


def _layer(value: Any, path: str, errors: list[str]) -> None:
    if not isinstance(value, dict):
        errors.append(f"{path} must be an object")
        return
    for key, choices in (("layer", ("pdf", "ink")), ("applicability", ("applicable", "not-applicable", "unknown")),
                         ("denominator", ("visible-page", "content-bounds", "unknown"))):
        if value.get(key) not in choices:
            errors.append(f"{path}.{key} is invalid")
    numbers_valid = all(_finite(value.get(key)) and value[key] >= 0 for key in AREAS)
    if not numbers_valid:
        errors.append(f"{path} area fields must be finite non-negative numbers")
    else:
        req = value["requiredArea"]
        if value["vectorArea"] > value["highArea"] + max(EPSILON, req * EPSILON):
            errors.append(f"{path}.vectorArea exceeds highArea")
        total = sum(value[key] for key in AREAS if key not in ("requiredArea", "vectorArea"))
        if value.get("applicability") == "applicable" and (req <= 0 or abs(total - req) > max(EPSILON, req * EPSILON)):
            errors.append(f"{path} area buckets do not sum to positive requiredArea")
        if value.get("applicability") == "not-applicable" and any(value[key] != 0 for key in AREAS):
            errors.append(f"{path} not-applicable areas must be empty")
    for key in ("allHighTilesComplete", "contentValid"):
        if type(value.get(key)) is not bool:
            errors.append(f"{path}.{key} must be boolean")
    capacity = value.get("capacity")
    if not isinstance(capacity, dict):
        errors.append(f"{path}.capacity must be an object")
    elif value.get("applicability") == "applicable" and any(not _integer(capacity.get(key)) for key in CAPACITY_KEYS):
        errors.append(f"{path} capacity evidence incomplete")


def _frame(value: Any, path: str, errors: list[str]) -> None:
    if not isinstance(value, dict):
        errors.append(f"{path} must be an object")
        return
    if not _integer(value.get("frameToken"), True):
        errors.append(f"{path}.frameToken must be positive")
    if not _integer(value.get("drawnAtNanos")):
        errors.append(f"{path}.drawnAtNanos must be a non-negative integer")
    if "committedAtNanos" not in value or (value["committedAtNanos"] is not None and not _integer(value["committedAtNanos"])):
        errors.append(f"{path}.committedAtNanos must be an integer or null")
    if _integer(value.get("drawnAtNanos")) and _integer(value.get("committedAtNanos")) and value["committedAtNanos"] < value["drawnAtNanos"]:
        errors.append(f"{path} commit precedes draw")
    panes = value.get("panes")
    if not isinstance(panes, list) or not panes:
        errors.append(f"{path}.panes must be non-empty")
    owners = []
    for i, pane in enumerate(_array(panes)):
        p = f"{path}.panes[{i}]"
        if not isinstance(pane, dict):
            errors.append(f"{p} must be an object")
            continue
        if _identity(pane.get("identity"), p + ".identity", errors):
            owners.append(pane["identity"]["ownerId"])
        layers = pane.get("layers")
        if not isinstance(layers, list) or len(layers) != 2 or not all(isinstance(x, dict) for x in layers) or sorted(str(x.get("layer")) for x in layers) != ["ink", "pdf"]:
            errors.append(f"{p}.layers must contain pdf and ink")
        for j, layer in enumerate(_array(layers)):
            _layer(layer, f"{p}.layers[{j}]", errors)
    if len(owners) != len(set(owners)):
        errors.append(f"{path} pane owners must be unique")


def _progress(value: Any, path: str, errors: list[str]) -> None:
    """Check containers consumed by downstream progress reporting."""
    if not isinstance(value, dict):
        errors.append(f"{path} must be an object")
        return
    panes = value.get("panes")
    if panes is None:
        return
    if not isinstance(panes, list):
        errors.append(f"{path}.panes must be a list")
        return
    for i, pane in enumerate(panes):
        pane_path = f"{path}.panes[{i}]"
        if not isinstance(pane, dict):
            errors.append(f"{pane_path} must be an object")
            continue
        if "identity" in pane and not isinstance(pane["identity"], dict):
            errors.append(f"{pane_path}.identity must be an object")
        layers = pane.get("layers")
        if layers is None:
            continue
        if not isinstance(layers, list):
            errors.append(f"{pane_path}.layers must be a list")
            continue
        for j, layer in enumerate(layers):
            layer_path = f"{pane_path}.layers[{j}]"
            if not isinstance(layer, dict):
                errors.append(f"{layer_path} must be an object")
                continue
            if "capacity" in layer and not isinstance(layer["capacity"], dict):
                errors.append(f"{layer_path}.capacity must be an object")


def _complete_layer(layer: dict) -> bool:
    if layer["applicability"] == "not-applicable":
        return layer["contentValid"]
    req = layer["requiredArea"]
    return layer["applicability"] == "applicable" and layer["contentValid"] and req > 0 and sum(layer[x] for x in ("missingArea", "lowArea", "nearHighArea", "invalidContentArea")) <= req * EPSILON and layer["highArea"] >= req * (1 - EPSILON)


def _output_allocation(task: dict, path: str, errors: list[str]) -> None:
    fields = ("newOutputBytes", "outputBytesBeforeAllocation", "outputBytesAfterAllocation",
              "ownerLayerBytesAfterAllocation", "retiredOutputBytesAtAllocation")
    if not all(_integer(task.get(key)) for key in fields) or task.get("newOutputBytes") == 0:
        errors.append(f"{path} output allocation byte evidence invalid")
    elif task["outputBytesAfterAllocation"] != task["outputBytesBeforeAllocation"] + task["newOutputBytes"] or max(task["ownerLayerBytesAfterAllocation"], task["retiredOutputBytesAtAllocation"]) > task["outputBytesAfterAllocation"]:
        errors.append(f"{path} output allocation byte evidence disagrees")
    if not _string(task.get("allocationScope")) or "allocationOwnerAtRasterStart" not in task or (task["allocationOwnerAtRasterStart"] is not None and not _string(task["allocationOwnerAtRasterStart"])):
        errors.append(f"{path} allocation scope missing or invalid")
    region = task.get("region")
    if not isinstance(region, dict) or region.get("kind") not in ("page-base", "high-tile", "unknown"):
        errors.append(f"{path}.region invalid")
    elif region["kind"] != "unknown":
        if not _integer(region.get("pageIndex")) or "noteId" not in region or (region["noteId"] is not None and not _integer(region["noteId"], True)):
            errors.append(f"{path}.region page identity invalid")
        if region["kind"] == "high-tile" and (not _integer(region.get("tileX")) or not _integer(region.get("tileY")) or not _finite(region.get("rasterScale")) or region["rasterScale"] <= 0):
            errors.append(f"{path}.region tile identity invalid")


def _nullable_time(value: Any, start: int, end: int) -> bool:
    return value is None or (_integer(value) and start <= value <= end)


def validate_measurement_header(value: dict) -> list[str]:
    errors = []
    for key, expected in SCHEMA.items():
        if key == "schemaVersion":
            if type(value.get(key)) is not int or value[key] not in SUPPORTED_SCHEMA_VERSIONS:
                errors.append(f"{key} must be one of {SUPPORTED_SCHEMA_VERSIONS}")
        elif type(value.get(key)) is not type(expected) or value[key] != expected:
            errors.append(f"{key} must be {expected!r}")
    if value.get("thresholds") != THRESHOLDS:
        errors.append("thresholds must match baseline-v1")
    return errors


def _final_publications(stop: dict, path: str, errors: list[str]) -> None:
    entries = stop.get("finalDemandPublications")
    targets = {x["ownerId"]: x for x in stop["expectedTargets"]}
    expected = {(owner, layer) for owner in targets for layer in ("pdf", "ink")}
    if not isinstance(entries, list) or len(entries) != len(expected):
        errors.append(f"{path}.finalDemandPublications must contain each owner/layer")
        return
    seen, matched = set(), []
    for i, entry in enumerate(entries):
        p = f"{path}.finalDemandPublications[{i}]"
        if not isinstance(entry, dict) or not _string(entry.get("ownerId")) or entry.get("layer") not in ("pdf", "ink"):
            errors.append(f"{p} owner/layer invalid")
            continue
        if any(field not in entry for field in ("expectedRevision", "publishedRevision", "publishedAtNanos", "identity", "status")):
            errors.append(f"{p} publication fields missing")
        key = (entry["ownerId"], entry["layer"])
        if key not in expected or key in seen:
            errors.append(f"{p} unexpected or duplicate owner/layer")
            continue
        seen.add(key)
        target = targets[key[0]]
        revision_key = key[1] + "DemandRevision"
        if not _integer(entry.get("expectedRevision")) or entry["expectedRevision"] != target[revision_key]:
            errors.append(f"{p} expected revision disagrees")
        identity, stamp = entry.get("identity"), entry.get("publishedAtNanos")
        if identity is None:
            status = "missing"
            if entry.get("publishedRevision") is not None or stamp is not None:
                errors.append(f"{p} missing publication has event evidence")
        else:
            if not _identity(identity, p + ".identity", errors): continue
            if not _integer(entry.get("publishedRevision")) or entry["publishedRevision"] != identity[revision_key]:
                errors.append(f"{p} published revision disagrees")
            if not _integer(stamp) or stamp > stop["terminalAtNanos"]:
                errors.append(f"{p} publication time invalid")
                continue
            same_view = all(identity[k] == target[k] for k in
                (*IDENTITY_STRINGS, "noteId", "contentRevision", "pdfRevision", "geometryRevision", "viewportGeneration", "viewport", "liveScale"))
            status = "view-or-content-mismatch" if not same_view else (
                "revision-mismatch" if identity[revision_key] != target[revision_key] else (
                    "before-stop" if key[0] == stop["ownerId"] and stamp < stop["stoppedAtNanos"] else "matched"))
            if status == "matched": matched.append(stamp)
        if entry.get("status") != status: errors.append(f"{p} status disagrees with evidence")
    derived = max(matched) if seen == expected and len(matched) == len(expected) else None
    if stop.get("demandPublishedAtNanos") != derived:
        errors.append(f"{path} final demand time disagrees with owner/layer publications")
    if stop.get("status") == "completed" and derived is None:
        errors.append(f"{path} completed stop lacks matching final publications")


def _cold_view(value: Any, path: str, frames: list[Any], errors: list[str]) -> None:
    before_errors = len(errors)
    if not isinstance(value, dict):
        errors.append(f"{path} must be an object")
        return
    for key in ("ownerId", "paneId", "fixtureId"):
        if not _string(value.get(key)):
            errors.append(f"{path}.{key} must be a non-empty string")
    if not _integer(value.get("coldViewId"), True):
        errors.append(f"{path}.coldViewId must be positive")
    if not _integer(value.get("workloadId"), True):
        errors.append(f"{path}.workloadId must be positive")
    if value.get("cacheState") not in ("first-open", "cold-raster"):
        errors.append(f"{path}.cacheState is invalid")
    status = value.get("status")
    if status not in STATUSES:
        errors.append(f"{path}.status is invalid")
    requested = value.get("requestedAtNanos")
    terminal = value.get("terminalAtNanos")
    if not _integer(requested):
        errors.append(f"{path}.requestedAtNanos must be a non-negative integer")
    if not _integer(terminal):
        errors.append(f"{path}.terminalAtNanos must be a non-negative integer")
    if _integer(requested) and _integer(terminal) and terminal < requested:
        errors.append(f"{path} terminal time precedes request")
    if "failureReason" not in value or (value["failureReason"] is not None and not isinstance(value["failureReason"], str)):
        errors.append(f"{path}.failureReason must be a string or null")
    target = value.get("target")
    target_valid = _identity(target, path + ".target", errors)
    if target_valid and any(value.get(key) != target.get(key) for key in ("ownerId", "paneId")):
        errors.append(f"{path} identity disagrees with target")
    for key in ("firstContentFrameAtNanos", "firstNoMissingFrameAtNanos", "firstJointHighFrameAtNanos", "missingUntilNanos"):
        if key not in value:
            errors.append(f"{path}.{key} is required")
        elif _integer(requested) and _integer(terminal) and not _nullable_time(value[key], requested, terminal):
            errors.append(f"{path}.{key} must be null or between request and terminal")
    if "frameToken" not in value or (value.get("frameToken") is not None and not _integer(value.get("frameToken"), True)):
        errors.append(f"{path}.frameToken must be a positive integer or null")
    if status != "completed" or len(errors) != before_errors:
        return
    frame = next((x for x in frames if isinstance(x, dict) and x.get("frameToken") == value.get("frameToken")), None)
    frame_errors: list[str] = []
    if frame is not None: _frame(frame, path + ".frame", frame_errors)
    good = target_valid and frame is not None and not frame_errors and _integer(frame.get("committedAtNanos"))
    if good:
        pane = next((x for x in frame.get("panes", []) if isinstance(x, dict) and x.get("identity", {}).get("ownerId") == value["ownerId"]), None)
        good = pane is not None and pane.get("identity") == target and any(x.get("applicability") == "applicable" for x in pane.get("layers", [])) and all(_complete_layer(x) for x in pane.get("layers", []))
        good = good and _integer(requested) and _integer(terminal) and requested <= frame["drawnAtNanos"] <= frame["committedAtNanos"] == terminal == value.get("firstJointHighFrameAtNanos")
        good = good and all(_integer(value.get(k)) and value[k] <= terminal for k in ("firstContentFrameAtNanos", "firstNoMissingFrameAtNanos"))
    if not good:
        errors.append(f"{path} completed cold view lacks an exact, fully high committed target pane")


def validate_measurement(value: Any) -> list[str]:
    errors: list[str] = []
    if not isinstance(value, dict):
        return ["measurement must be an object"]
    errors.extend(validate_measurement_header(value))
    for key in ("stops", "frames", "tasks", "workloads"):
        if not isinstance(value.get(key), list) or not value[key]:
            errors.append(f"{key} must be a non-empty list")
    if not isinstance(value.get("coldViews"), list):
        errors.append("coldViews must be a list")
    if type(value.get("overflowCount")) is not int or value["overflowCount"] != 0:
        errors.append("overflowCount must be zero")
    cost = value.get("measurementCost")
    if not isinstance(cost, dict) or any(not _integer(cost.get(key)) for key in ("sampleCount", "totalNanos", "maxNanos", "retainedBytesEstimate")):
        errors.append("measurementCost fields must be non-negative integers")
    # Reject non-finite extras too; an unknown/native metric cannot silently poison a report.
    def scan(item: Any, path: str) -> None:
        if type(item) in (int, float) and not _finite(item):
            errors.append(f"{path} is non-finite")
        elif type(item) is int and not -(2**63) <= item <= 2**63 - 1:
            errors.append(f"{path} is outside signed 64-bit range")
        elif isinstance(item, dict):
            for key, child in item.items(): scan(child, f"{path}.{key}")
        elif isinstance(item, list):
            for i, child in enumerate(item): scan(child, f"{path}[{i}]")
    scan(value, "measurement")
    for i, stop in enumerate(_array(value.get("stops"))):
        p = f"stops[{i}]"
        if not isinstance(stop, dict):
            errors.append(f"{p} must be an object")
            continue
        if not _integer(stop.get("stopId"), True): errors.append(f"{p}.stopId must be positive")
        for key in ("ownerId", "paneId", "branchId", "reason", "source"):
            if not _string(stop.get(key)): errors.append(f"{p}.{key} must be a non-empty string")
        if not _integer(stop.get("noteId"), True): errors.append(f"{p}.noteId must be positive")
        if stop.get("cacheState") not in CACHE_STATES: errors.append(f"{p}.cacheState is invalid")
        if stop.get("status") not in STATUSES: errors.append(f"{p}.status is invalid")
        if stop.get("status") == "pending": errors.append(f"{p} pending is not terminal evidence")
        if not _integer(stop.get("stoppedAtNanos")): errors.append(f"{p}.stoppedAtNanos must be known")
        if not _integer(stop.get("terminalAtNanos")): errors.append(f"{p}.terminalAtNanos must be known")
        for key in ("firstContentFrameAtNanos", "firstNoMissingFrameAtNanos", "missingUntilNanos"):
            if key not in stop:
                errors.append(f"{p}.{key} is required")
            elif _integer(stop.get("stoppedAtNanos")) and _integer(stop.get("terminalAtNanos")) and not _nullable_time(stop[key], stop["stoppedAtNanos"], stop["terminalAtNanos"]):
                errors.append(f"{p}.{key} must be null or between stop and terminal")
        for key in ("demandPublishedAtNanos", "frameCommittedAtNanos", "frameToken", "failureReason"):
            if key not in stop: errors.append(f"{p}.{key} is required")
            elif key == "failureReason" and stop[key] is not None and not isinstance(stop[key], str): errors.append(f"{p}.failureReason must be a string or null")
            elif key != "failureReason" and stop[key] is not None and not _integer(stop[key], key == "frameToken"): errors.append(f"{p}.{key} must be an integer or null")
        if _integer(stop.get("stoppedAtNanos")) and _integer(stop.get("terminalAtNanos")) and stop["terminalAtNanos"] < stop["stoppedAtNanos"]:
            errors.append(f"{p} terminal time precedes stop")
        target_valid = _identity(stop.get("target"), p + ".target", errors)
        if target_valid and any(stop.get(key) != stop["target"].get(key) for key in ("ownerId", "paneId", "noteId", "branchId")):
            errors.append(f"{p} identity disagrees with target")
        _progress(stop.get("progress"), p + ".progress", errors)
        owners = stop.get("expectedOwners")
        owners_valid = isinstance(owners, list) and bool(owners) and all(_string(x) for x in owners)
        if not owners_valid or len(owners) != len(set(owners)):
            errors.append(f"{p}.expectedOwners must be non-empty and unique")
        targets = stop.get("expectedTargets")
        if not isinstance(targets, list) or not targets: errors.append(f"{p}.expectedTargets must be non-empty")
        valid_targets = isinstance(targets, list) and bool(targets) and all([_identity(x, f"{p}.expectedTargets[{j}]", errors) for j, x in enumerate(_array(targets))])
        if owners_valid and valid_targets:
            indexed = {x["ownerId"]: x for x in targets}
            if len(indexed) != len(targets) or set(indexed) != set(owners) or (target_valid and indexed.get(stop["target"]["ownerId"]) != stop["target"]):
                errors.append(f"{p} expected target identities disagree")
    for i, frame in enumerate(_array(value.get("frames"))): _frame(frame, f"frames[{i}]", errors)
    cold_views = value.get("coldViews") if isinstance(value.get("coldViews"), list) else []
    for i, cold in enumerate(cold_views):
        _cold_view(cold, f"coldViews[{i}]", _array(value.get("frames")), errors)
    cold_ids = [x["coldViewId"] for x in cold_views if isinstance(x, dict) and _integer(x.get("coldViewId"), True)]
    if len(cold_ids) != len(set(cold_ids)):
        errors.append("coldViewId values must be unique")
    for field, key in (("frames", "frameToken"), ("stops", "stopId")):
        ids = [x[key] for x in _array(value.get(field)) if isinstance(x, dict) and _integer(x.get(key), True)]
        if len(ids) != len(set(ids)): errors.append(f"{key} values must be unique")
    for i, task in enumerate(_array(value.get("tasks"))):
        if not isinstance(task, dict): errors.append(f"tasks[{i}] must be an object"); continue
        if task.get("layer") not in ("pdf", "ink") or task.get("stage") not in STAGES: errors.append(f"tasks[{i}] layer/stage is invalid")
        if not _string(task.get("ownerId")): errors.append(f"tasks[{i}].ownerId must be known")
        for key in ("taskId", "demandRevision", "timestampNanos"):
            if not _integer(task.get(key)): errors.append(f"tasks[{i}].{key} must be a non-negative integer")
        if task.get("stage") == "output-allocated": _output_allocation(task, f"tasks[{i}]", errors)
    for i, item in enumerate(_array(value.get("workloads"))):
        _workload(item, f"workloads[{i}]", errors)
    # Only typed, structurally consistent evidence can reach the completion join.
    if errors: return errors
    frames = {f["frameToken"]: f for f in value["frames"]}
    for i, stop in enumerate(value["stops"]):
        if value["schemaVersion"] == 2: _final_publications(stop, f"stops[{i}]", errors)
        if stop["status"] != "completed": continue
        frame = frames.get(stop["frameToken"])
        good = bool(frame) and all(_integer(stop.get(key)) for key in ("demandPublishedAtNanos", "frameCommittedAtNanos"))
        if good:
            good = _integer(frame["committedAtNanos"]) and stop["terminalAtNanos"] == stop["frameCommittedAtNanos"] == frame["committedAtNanos"] and stop["stoppedAtNanos"] <= stop["demandPublishedAtNanos"] <= frame["drawnAtNanos"] <= frame["committedAtNanos"]
            panes = {p["identity"]["ownerId"]: p for p in frame["panes"]}
            targets = {x["ownerId"]: x for x in stop["expectedTargets"]}
            good = good and set(panes) == set(targets)
            for owner, target in targets.items():
                pane = panes.get(owner)
                good = good and pane is not None and pane["identity"] == target
                if pane is not None:
                    good = good and any(x["applicability"] == "applicable" for x in pane["layers"]) and all(_complete_layer(x) for x in pane["layers"])
        if not good: errors.append(f"stops[{i}] completed stop lacks an exact, fully high committed frame")
    return errors


def summarize_measurements(stops: list[dict[str, Any]]) -> dict[str, Any]:
    statuses = Counter()
    groups: dict[str, list[float]] = defaultdict(list)
    all_groups: dict[str, Counter] = defaultdict(Counter)
    lower_bounds = []
    for stop in _array(stops):
        if not isinstance(stop, dict) or stop.get("status") not in STATUSES: continue
        status = stop["status"]
        statuses[status] += 1
        # Actual scales are separately retained. Requested scale groups avoid float jitter pooling failures away.
        key = "|".join(str(stop.get(x, "unknown")) for x in ("cacheState", "source", "fixtureId", "trajectoryId", "paneId", "requestedScale", "paneCount"))
        all_groups[key][status] += 1
        if status == "completed" and _integer(stop.get("frameCommittedAtNanos")) and _integer(stop.get("stoppedAtNanos")):
            latency = stop["frameCommittedAtNanos"] - stop["stoppedAtNanos"]
            if latency >= 0: groups[key].append(latency)
        elif status in ("timeout", "budget-blocked") and _integer(stop.get("terminalAtNanos")) and _integer(stop.get("stoppedAtNanos")):
            lower_bounds.append({"stopId": stop.get("stopId"), "group": key, "latencyLowerBoundNanos": stop["terminalAtNanos"] - stop["stoppedAtNanos"]})
    distributions = {}
    for key, times in groups.items():
        ordered = sorted(times)
        distributions[key] = {"count": len(times), "minNanos": ordered[0], "p95Nanos": ordered[math.ceil(len(times) * .95) - 1], "maxNanos": ordered[-1]}
    total = sum(statuses.values())
    group_statuses = {key: {"count": sum(counts.values()), "statusCounts": dict(counts), "evidenceInsufficient": sum(counts.values()) < 20} for key, counts in all_groups.items()}
    return {"statusCounts": dict(statuses), "supersededRate": statuses["superseded"] / total if total else 0,
            "timeoutRate": statuses["timeout"] / total if total else 0, "completedLatencyDistributions": distributions,
            "groupStatusDistributions": group_statuses, "timeoutLatencyLowerBounds": lower_bounds,
            "sampleCount": total, "evidenceInsufficient": total < 20}
