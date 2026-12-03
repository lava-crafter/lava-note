#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Collect the debug-only palm-rejection MotionEvent trace into a replay fixture.

Usage after the 12 physical gestures on SM-X730:
  adb logcat -d -v raw LongNoteInkExperiment:D '*:S' > /tmp/issue74-logcat.txt
  python3 tools/device-test/issue74_trace.py collect \
      --logcat /tmp/issue74-logcat.txt --labels labels.json \
      --device SM-X730 --output app/src/test/resources/issue74/hardware-traces/sm-x730.json

``labels.json`` maps every finger-candidate trace stream id to ALLOW_SINGLE, ALLOW_PINCH, or BLOCK.
BLOCK entries also record whether the physical contact was a palm or pinky edge.
The collector refuses incomplete or malformed captures rather than silently creating a weak
regression fixture.
"""

from __future__ import annotations

import argparse
import json
import math
from collections import Counter
from pathlib import Path
from typing import Any


TRACE_PREFIX = "issue74Trace: "
SCHEMA_VERSION = 2
SUPPORTED_SCHEMA_VERSIONS = frozenset((1, 2))
TOUCHSCREEN_RANGES_RECORD_TYPE = "touchscreenRanges"
TOUCHSCREEN_RANGE_AXES = frozenset((
    "touchMajor", "touchMinor", "toolMajor", "toolMinor", "size", "pressure", "orientation",
))
VALID_LABELS = frozenset(("ALLOW_SINGLE", "ALLOW_PINCH", "BLOCK"))
VALID_BLOCK_SUBTYPES = frozenset(("palm", "pinky-edge"))
EXPECTED_COUNTS = {"ALLOW_SINGLE": 3, "ALLOW_PINCH": 3, "BLOCK": 6}
EXPECTED_BLOCK_SUBTYPE_COUNTS = {"palm": 3, "pinky-edge": 3}
REQUIRED_EVENT_FIELDS = frozenset((
    "schemaVersion", "streamId", "relativeEventTimeMs", "action", "flags", "source",
    "deviceId", "actionIndex", "pointerCount", "pointers", "history", "stylusPresent",
    "navigationStateBefore", "navigationStateAfter",
))
V2_EVENT_FIELDS = frozenset(("classification", "edgeFlags", "buttonState", "metaState", "deviceName"))
REQUIRED_POINTER_FIELDS = frozenset((
    "id", "toolType", "x", "y", "touchMajor", "toolMajor", "size", "pressure", "stylusLike",
))
V2_POINTER_FIELDS = frozenset(("touchMinor", "toolMinor", "orientation"))
REQUIRED_HISTORICAL_FIELDS = frozenset(("relativeEventTimeMs", "pointers"))
REQUIRED_HISTORICAL_POINTER_FIELDS = frozenset(("id", "x", "y"))
V2_HISTORICAL_POINTER_FIELDS = frozenset((
    "touchMajor", "touchMinor", "toolMajor", "toolMinor", "size", "pressure", "orientation",
))
REQUIRED_RANGE_FIELDS = frozenset(("axis", "source", "min", "max", "flat", "fuzz", "resolution"))


def _require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def _is_int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_number_or_null(value: Any) -> bool:
    return value is None or (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(float(value))
    )


def _validate_number_fields(payload: dict[str, Any], fields: frozenset[str], line_number: int, context: str) -> None:
    for field in fields:
        _require(
            _is_number_or_null(payload[field]),
            f"trace line {line_number}: invalid {context} field {field}",
        )


def _validate_pointer(pointer: Any, required_fields: frozenset[str], line_number: int, context: str) -> None:
    _require(isinstance(pointer, dict), f"trace line {line_number}: incomplete {context}")
    missing = required_fields - pointer.keys()
    _require(not missing, f"trace line {line_number}: incomplete {context}")
    for field in ("id", "toolType") if context == "pointer" else ("id",):
        _require(_is_int(pointer[field]), f"trace line {line_number}: invalid {context} field {field}")
    if context == "pointer":
        _require(isinstance(pointer["stylusLike"], bool), f"trace line {line_number}: invalid pointer field stylusLike")
        _validate_number_fields(
            pointer,
            frozenset(("x", "y", "touchMajor", "toolMajor", "size", "pressure")) |
            (V2_POINTER_FIELDS if V2_POINTER_FIELDS <= required_fields else frozenset()),
            line_number,
            context,
        )
    else:
        _validate_number_fields(
            pointer,
            frozenset(("x", "y")) |
            (V2_HISTORICAL_POINTER_FIELDS if V2_HISTORICAL_POINTER_FIELDS <= required_fields else frozenset()),
            line_number,
            context,
        )


def _validate_event(event: Any, line_number: int) -> dict[str, Any]:
    _require(isinstance(event, dict), f"trace line {line_number}: JSON payload must be an object")
    _require(_is_int(event.get("schemaVersion")), f"trace line {line_number}: unsupported schema version")
    schema_version = event["schemaVersion"]
    _require(schema_version in SUPPORTED_SCHEMA_VERSIONS, f"trace line {line_number}: unsupported schema version")
    missing = (REQUIRED_EVENT_FIELDS | (V2_EVENT_FIELDS if schema_version == 2 else frozenset())) - event.keys()
    _require(not missing, f"trace line {line_number}: missing event fields {sorted(missing)}")
    _require(isinstance(event["streamId"], str) and event["streamId"] != "untracked", f"trace line {line_number}: untracked stream")
    _require(_is_int(event["relativeEventTimeMs"]) and event["relativeEventTimeMs"] >= 0, f"trace line {line_number}: invalid relative event time")
    _require(_is_int(event["pointerCount"]) and event["pointerCount"] >= 0, f"trace line {line_number}: invalid pointer count")
    for field in ("flags", "source", "deviceId", "actionIndex"):
        _require(_is_int(event[field]), f"trace line {line_number}: invalid event field {field}")
    _require(isinstance(event["action"], str), f"trace line {line_number}: invalid action")
    for field in ("stylusPresent",):
        _require(isinstance(event[field], bool), f"trace line {line_number}: invalid event field {field}")
    for field in ("navigationStateBefore", "navigationStateAfter"):
        _require(isinstance(event[field], str), f"trace line {line_number}: invalid event field {field}")
    if "deviceName" in event:
        _require(event["deviceName"] is None or isinstance(event["deviceName"], str), f"trace line {line_number}: invalid device name")
    if schema_version == 2:
        _require(event["classification"] is None or _is_int(event["classification"]), f"trace line {line_number}: invalid classification")
        for field in ("edgeFlags", "buttonState", "metaState"):
            _require(_is_int(event[field]), f"trace line {line_number}: invalid event field {field}")
    _require(isinstance(event["pointers"], list) and len(event["pointers"]) == event["pointerCount"], f"trace line {line_number}: pointer count mismatch")
    _require(isinstance(event["history"], list), f"trace line {line_number}: history must be an array")
    for pointer in event["pointers"]:
        _validate_pointer(
            pointer,
            REQUIRED_POINTER_FIELDS | (V2_POINTER_FIELDS if schema_version == 2 else frozenset()),
            line_number,
            "pointer",
        )
    pointer_ids = [pointer["id"] for pointer in event["pointers"]]
    _require(len(pointer_ids) == len(set(pointer_ids)), f"trace line {line_number}: duplicate pointer id")
    for history in event["history"]:
        _require(isinstance(history, dict) and not (REQUIRED_HISTORICAL_FIELDS - history.keys()), f"trace line {line_number}: incomplete history")
        _require(_is_int(history["relativeEventTimeMs"]) and history["relativeEventTimeMs"] >= 0, f"trace line {line_number}: invalid historical time")
        _require(isinstance(history["pointers"], list) and len(history["pointers"]) == event["pointerCount"], f"trace line {line_number}: historical pointer count mismatch")
        for pointer in history["pointers"]:
            _validate_pointer(
                pointer,
                REQUIRED_HISTORICAL_POINTER_FIELDS | (V2_HISTORICAL_POINTER_FIELDS if schema_version == 2 else frozenset()),
                line_number,
                "historical pointer",
            )
        historical_pointer_ids = [pointer["id"] for pointer in history["pointers"]]
        _require(len(historical_pointer_ids) == len(set(historical_pointer_ids)), f"trace line {line_number}: duplicate historical pointer id")
        _require(set(historical_pointer_ids) == set(pointer_ids), f"trace line {line_number}: historical pointer ids do not match current pointers")
    historical_times = [history["relativeEventTimeMs"] for history in event["history"]]
    _require(historical_times == sorted(historical_times), f"trace line {line_number}: historical samples are not ordered")
    _require(all(time <= event["relativeEventTimeMs"] for time in historical_times), f"trace line {line_number}: historical sample is newer than current event")
    return event


def _validate_touchscreen_ranges(payload: Any, line_number: int) -> dict[str, Any]:
    _require(isinstance(payload, dict), f"trace line {line_number}: touchscreen ranges must be an object")
    required = frozenset(("schemaVersion", "recordType", "deviceId", "deviceName", "source", "ranges"))
    missing = required - payload.keys()
    _require(not missing, f"trace line {line_number}: missing touchscreen range fields {sorted(missing)}")
    _require(payload["schemaVersion"] == 2, f"trace line {line_number}: touchscreen ranges require schema version 2")
    _require(payload["recordType"] == TOUCHSCREEN_RANGES_RECORD_TYPE, f"trace line {line_number}: invalid touchscreen range record type")
    _require(_is_int(payload["deviceId"]), f"trace line {line_number}: invalid touchscreen range device id")
    _require(payload["deviceName"] is None or isinstance(payload["deviceName"], str), f"trace line {line_number}: invalid touchscreen range device name")
    _require(_is_int(payload["source"]), f"trace line {line_number}: invalid touchscreen range source")
    _require(isinstance(payload["ranges"], dict), f"trace line {line_number}: touchscreen ranges must be an object")
    _require(set(payload["ranges"]) == TOUCHSCREEN_RANGE_AXES, f"trace line {line_number}: touchscreen range axes mismatch")
    for axis_name, range_payload in payload["ranges"].items():
        if range_payload is None:
            continue
        _require(isinstance(range_payload, dict), f"trace line {line_number}: invalid touchscreen range {axis_name}")
        missing = REQUIRED_RANGE_FIELDS - range_payload.keys()
        _require(not missing, f"trace line {line_number}: incomplete touchscreen range {axis_name}")
        _require(_is_int(range_payload["axis"]), f"trace line {line_number}: invalid touchscreen range axis {axis_name}")
        _require(_is_int(range_payload["source"]), f"trace line {line_number}: invalid touchscreen range source {axis_name}")
        _validate_number_fields(
            range_payload,
            frozenset(("min", "max", "flat", "fuzz", "resolution")),
            line_number,
            f"touchscreen range {axis_name}",
        )
    return payload


def parse_capture(logcat: str) -> tuple[list[dict[str, Any]], dict[str, Any] | None]:
    """Extract validated event records and the optional one-time touchscreen range record."""
    events: list[dict[str, Any]] = []
    touchscreen_ranges: dict[str, Any] | None = None
    for line_number, line in enumerate(logcat.splitlines(), start=1):
        if TRACE_PREFIX not in line:
            continue
        payload = line.split(TRACE_PREFIX, 1)[1]
        try:
            decoded = json.loads(payload)
        except json.JSONDecodeError as error:
            raise ValueError(f"trace line {line_number}: invalid JSON: {error.msg}") from error
        if isinstance(decoded, dict) and decoded.get("recordType") == TOUCHSCREEN_RANGES_RECORD_TYPE:
            _require(touchscreen_ranges is None, f"trace line {line_number}: duplicate touchscreen range record")
            touchscreen_ranges = _validate_touchscreen_ranges(decoded, line_number)
        else:
            events.append(_validate_event(decoded, line_number))
    return events, touchscreen_ranges


def parse_logcat(logcat: str) -> list[dict[str, Any]]:
    """Extract and validate per-event JSON records from arbitrary logcat formatting."""
    return parse_capture(logcat)[0]


def _normalize_labels(payload: Any) -> dict[str, dict[str, str]]:
    _require(isinstance(payload, dict), "labels must be a JSON object mapping stream id to label")
    labels: dict[str, dict[str, str]] = {}
    for stream_id, entry in payload.items():
        if isinstance(entry, str):
            label = entry
            subtype = None
        elif isinstance(entry, dict):
            label = entry.get("label")
            subtype = entry.get("subtype")
        else:
            raise ValueError(f"invalid label for stream {stream_id}: expected string or object")
        _require(label in VALID_LABELS, f"invalid label for stream {stream_id}: {label!r}")
        if label == "BLOCK":
            _require(subtype in VALID_BLOCK_SUBTYPES, f"BLOCK stream {stream_id} requires subtype palm or pinky-edge")
        else:
            _require(subtype is None, f"non-BLOCK stream {stream_id} must not have a subtype")
        labels[str(stream_id)] = {"label": label}
        if subtype is not None:
            labels[str(stream_id)]["subtype"] = subtype
    return labels


def _load_labels(path: Path) -> dict[str, dict[str, str]]:
    return _normalize_labels(json.loads(path.read_text()))


def build_fixture(
    events: list[dict[str, Any]],
    labels: dict[str, Any],
    device: str,
    *,
    enforce_expected_counts: bool = True,
    touchscreen_ranges: dict[str, Any] | None = None,
) -> dict[str, Any]:
    _require(events, "no issue74Trace records found")
    event_schema_versions = {event.get("schemaVersion") for event in events}
    _require(all(_is_int(version) for version in event_schema_versions), "unsupported event schema version")
    _require(event_schema_versions <= SUPPORTED_SCHEMA_VERSIONS, "unsupported event schema version")
    _require(len(event_schema_versions) == 1, "mixed event schema versions are not supported")
    fixture_schema_version = next(iter(event_schema_versions))
    if touchscreen_ranges is not None:
        _require(fixture_schema_version == 2, "touchscreen ranges require schema version 2 events")
        _validate_touchscreen_ranges(touchscreen_ranges, 0)
    labels = _normalize_labels(labels)
    grouped: dict[str, list[dict[str, Any]]] = {}
    for event in events:
        grouped.setdefault(event["streamId"], []).append(event)
    _require(grouped, "no issue74Trace records found")
    primary_stream_ids = {
        stream_id for stream_id, stream_events in grouped.items()
        if any(not pointer["stylusLike"] for event in stream_events for pointer in event["pointers"])
    }
    _require(primary_stream_ids == set(labels), "labels must cover exactly the finger-candidate streams")
    streams: list[dict[str, Any]] = []
    auxiliary_events: list[dict[str, Any]] = []
    for stream_id, stream_events in grouped.items():
        stream_events.sort(key=lambda event: event["relativeEventTimeMs"])
        if stream_id not in primary_stream_ids:
            auxiliary_events.extend(stream_events)
            continue
        _require(stream_events[0]["action"] == "DOWN", f"stream {stream_id} does not start with DOWN")
        _require(stream_events[-1]["action"] in {"UP", "CANCEL"}, f"stream {stream_id} does not terminate")
        stream = {"id": stream_id, "label": labels[stream_id]["label"], "events": stream_events}
        if "subtype" in labels[stream_id]:
            stream["subtype"] = labels[stream_id]["subtype"]
        streams.append(stream)
    streams.sort(key=lambda stream: int(stream["id"]) if stream["id"].isdigit() else stream["id"])
    counts = Counter(stream["label"] for stream in streams)
    if enforce_expected_counts:
        _require(dict(counts) == EXPECTED_COUNTS, f"expected 3 single, 3 pinch, 6 block traces; got {dict(counts)}")
        block_subtype_counts = Counter(stream.get("subtype") for stream in streams if stream["label"] == "BLOCK")
        _require(
            dict(block_subtype_counts) == EXPECTED_BLOCK_SUBTYPE_COUNTS,
            f"expected 3 palm and 3 pinky-edge BLOCK traces; got {dict(block_subtype_counts)}",
        )
    fixture = {
        "schemaVersion": fixture_schema_version,
        "captureDevice": device,
        "streams": streams,
        "auxiliaryEvents": auxiliary_events,
    }
    if touchscreen_ranges is not None:
        fixture["touchscreenRanges"] = touchscreen_ranges
    return fixture


def main() -> None:
    parser = argparse.ArgumentParser(description="Build a validated #74 hardware trace replay fixture.")
    subparsers = parser.add_subparsers(dest="command", required=True)
    collect = subparsers.add_parser("collect")
    collect.add_argument("--logcat", type=Path, required=True)
    collect.add_argument("--labels", type=Path, required=True)
    collect.add_argument("--device", required=True)
    collect.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "collect":
        events, touchscreen_ranges = parse_capture(args.logcat.read_text())
        fixture = build_fixture(
            events,
            _load_labels(args.labels),
            args.device,
            touchscreen_ranges=touchscreen_ranges,
        )
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(fixture, indent=2, sort_keys=True) + "\n")


if __name__ == "__main__":
    main()
