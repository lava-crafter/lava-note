#!/usr/bin/env python3
"""Collect the debug-only #74 MotionEvent trace into a replay fixture.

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
from collections import Counter
from pathlib import Path
from typing import Any


TRACE_PREFIX = "issue74Trace: "
SCHEMA_VERSION = 1
VALID_LABELS = frozenset(("ALLOW_SINGLE", "ALLOW_PINCH", "BLOCK"))
VALID_BLOCK_SUBTYPES = frozenset(("palm", "pinky-edge"))
EXPECTED_COUNTS = {"ALLOW_SINGLE": 3, "ALLOW_PINCH": 3, "BLOCK": 6}
EXPECTED_BLOCK_SUBTYPE_COUNTS = {"palm": 3, "pinky-edge": 3}
REQUIRED_EVENT_FIELDS = frozenset((
    "schemaVersion", "streamId", "relativeEventTimeMs", "action", "flags", "source",
    "deviceId", "actionIndex", "pointerCount", "pointers", "history", "stylusPresent",
    "navigationStateBefore", "navigationStateAfter",
))
REQUIRED_POINTER_FIELDS = frozenset((
    "id", "toolType", "x", "y", "touchMajor", "toolMajor", "size", "pressure", "stylusLike",
))
REQUIRED_HISTORICAL_FIELDS = frozenset(("relativeEventTimeMs", "pointers"))
REQUIRED_HISTORICAL_POINTER_FIELDS = frozenset(("id", "x", "y"))


def _require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def _validate_event(event: Any, line_number: int) -> dict[str, Any]:
    _require(isinstance(event, dict), f"trace line {line_number}: JSON payload must be an object")
    missing = REQUIRED_EVENT_FIELDS - event.keys()
    _require(not missing, f"trace line {line_number}: missing event fields {sorted(missing)}")
    _require(event["schemaVersion"] == SCHEMA_VERSION, f"trace line {line_number}: unsupported schema version")
    _require(isinstance(event["streamId"], str) and event["streamId"] != "untracked", f"trace line {line_number}: untracked stream")
    _require(isinstance(event["relativeEventTimeMs"], int) and event["relativeEventTimeMs"] >= 0, f"trace line {line_number}: invalid relative event time")
    _require(isinstance(event["pointerCount"], int) and event["pointerCount"] >= 0, f"trace line {line_number}: invalid pointer count")
    _require(isinstance(event["pointers"], list) and len(event["pointers"]) == event["pointerCount"], f"trace line {line_number}: pointer count mismatch")
    _require(isinstance(event["history"], list), f"trace line {line_number}: history must be an array")
    for pointer in event["pointers"]:
        _require(isinstance(pointer, dict) and not (REQUIRED_POINTER_FIELDS - pointer.keys()), f"trace line {line_number}: incomplete pointer")
    pointer_ids = [pointer["id"] for pointer in event["pointers"]]
    _require(len(pointer_ids) == len(set(pointer_ids)), f"trace line {line_number}: duplicate pointer id")
    for history in event["history"]:
        _require(isinstance(history, dict) and not (REQUIRED_HISTORICAL_FIELDS - history.keys()), f"trace line {line_number}: incomplete history")
        _require(isinstance(history["relativeEventTimeMs"], int), f"trace line {line_number}: invalid historical time")
        _require(isinstance(history["pointers"], list) and len(history["pointers"]) == event["pointerCount"], f"trace line {line_number}: historical pointer count mismatch")
        for pointer in history["pointers"]:
            _require(isinstance(pointer, dict) and not (REQUIRED_HISTORICAL_POINTER_FIELDS - pointer.keys()), f"trace line {line_number}: incomplete historical pointer")
        historical_pointer_ids = [pointer["id"] for pointer in history["pointers"]]
        _require(len(historical_pointer_ids) == len(set(historical_pointer_ids)), f"trace line {line_number}: duplicate historical pointer id")
        _require(set(historical_pointer_ids) == set(pointer_ids), f"trace line {line_number}: historical pointer ids do not match current pointers")
    historical_times = [history["relativeEventTimeMs"] for history in event["history"]]
    _require(historical_times == sorted(historical_times), f"trace line {line_number}: historical samples are not ordered")
    _require(all(time <= event["relativeEventTimeMs"] for time in historical_times), f"trace line {line_number}: historical sample is newer than current event")
    return event


def parse_logcat(logcat: str) -> list[dict[str, Any]]:
    """Extract and validate per-event JSON records from arbitrary logcat formatting."""
    events: list[dict[str, Any]] = []
    for line_number, line in enumerate(logcat.splitlines(), start=1):
        if TRACE_PREFIX not in line:
            continue
        payload = line.split(TRACE_PREFIX, 1)[1]
        try:
            decoded = json.loads(payload)
        except json.JSONDecodeError as error:
            raise ValueError(f"trace line {line_number}: invalid JSON: {error.msg}") from error
        events.append(_validate_event(decoded, line_number))
    return events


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


def build_fixture(events: list[dict[str, Any]], labels: dict[str, Any], device: str, *, enforce_expected_counts: bool = True) -> dict[str, Any]:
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
    return {"schemaVersion": SCHEMA_VERSION, "captureDevice": device, "streams": streams, "auxiliaryEvents": auxiliary_events}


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
        fixture = build_fixture(parse_logcat(args.logcat.read_text()), _load_labels(args.labels), args.device)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(fixture, indent=2, sort_keys=True) + "\n")


if __name__ == "__main__":
    main()
