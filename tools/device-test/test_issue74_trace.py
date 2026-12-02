# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
import json
from pathlib import Path
import unittest


MODULE_PATH = Path(__file__).with_name("issue74_trace.py")
SPEC = importlib.util.spec_from_file_location("issue74_trace", MODULE_PATH)
assert SPEC is not None and SPEC.loader is not None
trace = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(trace)


def event(action: str, time: int, *, history=None, stream_id="12", schema_version=1):
    pointers = [{
        "id": 4, "toolType": 1, "x": 10.0, "y": float(time), "touchMajor": 3.0,
        "toolMajor": 3.0, "size": 0.1, "pressure": 1.0, "stylusLike": False,
    }]
    payload = {
        "schemaVersion": schema_version,
        "streamId": stream_id,
        "relativeEventTimeMs": time,
        "action": action,
        "flags": 0,
        "source": 4098,
        "deviceId": 6,
        "deviceName": "SM-X730",
        "actionIndex": 0,
        "pointerCount": 1,
        "pointers": pointers,
        "history": history or [],
        "stylusPresent": False,
        "navigationStateBefore": "Pending",
        "navigationStateAfter": "Dragging" if action == "MOVE" else "Pending",
    }
    if schema_version == 2:
        payload.update({"classification": 0, "edgeFlags": 0, "buttonState": 0, "metaState": 0})
        for pointer in pointers:
            pointer.update({"touchMinor": 2.0, "toolMinor": 2.0, "orientation": 0.0})
        for sample in payload["history"]:
            for pointer in sample["pointers"]:
                pointer.update({
                    "touchMajor": 3.0,
                    "touchMinor": 2.0,
                    "toolMajor": 3.0,
                    "toolMinor": 2.0,
                    "size": 0.1,
                    "pressure": 1.0,
                    "orientation": 0.0,
                })
    return payload


def touchscreen_ranges_record():
    return {
        "schemaVersion": 2,
        "recordType": "touchscreenRanges",
        "deviceId": 6,
        "deviceName": "SM-X730",
        "source": 4098,
        "ranges": {
            "touchMajor": {
                "axis": 4, "source": 4098, "min": 0.0, "max": 10.0,
                "flat": 0.0, "fuzz": 0.0, "resolution": 0.0,
            },
            "touchMinor": None,
            "toolMajor": None,
            "toolMinor": None,
            "size": None,
            "pressure": None,
            "orientation": None,
        },
    }


class Issue74TraceParserTest(unittest.TestCase):
    def test_parses_complete_event_with_history(self):
        payload = event("MOVE", 16, history=[{
            "relativeEventTimeMs": 8,
            "pointers": [{"id": 4, "x": 10.0, "y": 8.0}],
        }])

        parsed = trace.parse_logcat("D/LongNoteInkExperiment: issue74Trace: " + json.dumps(payload))

        self.assertEqual([payload], parsed)

    def test_accepts_same_millisecond_history_timestamp(self):
        payload = event("MOVE", 16, history=[{
            "relativeEventTimeMs": 16,
            "pointers": [{"id": 4, "x": 10.0, "y": 16.0}],
        }])

        self.assertEqual([payload], trace.parse_logcat("issue74Trace: " + json.dumps(payload)))

    def test_parses_v2_metadata_and_historical_geometry_without_filling_fields(self):
        payload = event("MOVE", 16, schema_version=2, history=[{
            "relativeEventTimeMs": 8,
            "pointers": [{"id": 4, "x": 10.0, "y": 8.0}],
        }])

        parsed = trace.parse_logcat("issue74Trace: " + json.dumps(payload))

        self.assertEqual([payload], parsed)
        self.assertEqual(2, parsed[0]["schemaVersion"])
        self.assertEqual(2.0, parsed[0]["history"][0]["pointers"][0]["touchMinor"])
        v1_payload = event("MOVE", 16, history=[{
            "relativeEventTimeMs": 8,
            "pointers": [{"id": 4, "x": 10.0, "y": 8.0}],
        }])
        self.assertNotIn("touchMinor", v1_payload["history"][0]["pointers"][0])

    def test_v1_device_name_is_optional_and_not_invented(self):
        payloads = [event("DOWN", 0), event("UP", 16)]
        for payload in payloads:
            del payload["deviceName"]

        parsed = trace.parse_logcat("\n".join(
            "issue74Trace: " + json.dumps(payload) for payload in payloads
        ))
        fixture = trace.build_fixture(
            parsed,
            {"12": "ALLOW_SINGLE"},
            "SM-X730",
            enforce_expected_counts=False,
        )

        self.assertEqual(parsed, fixture["streams"][0]["events"])
        self.assertNotIn("deviceName", fixture["streams"][0]["events"][0])

    def test_v2_device_name_is_required(self):
        payload = event("DOWN", 0, schema_version=2)
        del payload["deviceName"]

        with self.assertRaisesRegex(ValueError, "missing event fields.*deviceName"):
            trace.parse_logcat("issue74Trace: " + json.dumps(payload))

    def test_rejects_v2_missing_historical_axis(self):
        payload = event("MOVE", 16, schema_version=2, history=[{
            "relativeEventTimeMs": 8,
            "pointers": [{"id": 4, "x": 10.0, "y": 8.0}],
        }])
        del payload["history"][0]["pointers"][0]["orientation"]

        with self.assertRaisesRegex(ValueError, "incomplete historical pointer"):
            trace.parse_logcat("issue74Trace: " + json.dumps(payload))

    def test_parse_capture_validates_one_time_ranges_and_preserves_zero(self):
        payload = event("DOWN", 0, schema_version=2)
        record = touchscreen_ranges_record()

        events, ranges = trace.parse_capture(
            "issue74Trace: " + json.dumps(record) + "\n" +
            "issue74Trace: " + json.dumps(payload),
        )

        self.assertEqual([payload], events)
        self.assertEqual(0.0, ranges["ranges"]["touchMajor"]["resolution"])
        self.assertIsNone(ranges["ranges"]["touchMinor"])

        omitted_record = touchscreen_ranges_record()
        del omitted_record["ranges"]["orientation"]
        with self.assertRaisesRegex(ValueError, "touchscreen range axes mismatch"):
            trace.parse_capture("issue74Trace: " + json.dumps(omitted_record))

    def test_parser_rejects_nan_and_infinity_numeric_values(self):
        for non_finite in (float("nan"), float("inf")):
            with self.subTest(value=non_finite):
                payload = event("DOWN", 0)
                payload["pointers"][0]["x"] = non_finite

                with self.assertRaisesRegex(ValueError, "invalid pointer field x"):
                    trace.parse_logcat("issue74Trace: " + json.dumps(payload))

    def test_rejects_missing_required_pointer_field(self):
        payload = event("DOWN", 0)
        del payload["pointers"][0]["pressure"]

        with self.assertRaisesRegex(ValueError, "incomplete pointer"):
            trace.parse_logcat("issue74Trace: " + json.dumps(payload))

    def test_rejects_history_that_cannot_be_reconstructed_by_pointer_id(self):
        payload = event("MOVE", 16, history=[{
            "relativeEventTimeMs": 8,
            "pointers": [{"id": 9, "x": 10.0, "y": 8.0}],
        }])

        with self.assertRaisesRegex(ValueError, "historical pointer ids do not match"):
            trace.parse_logcat("issue74Trace: " + json.dumps(payload))

    def test_build_fixture_orders_stream_and_preserves_ground_truth(self):
        events = [event("UP", 32), event("DOWN", 0), event("MOVE", 16)]

        fixture = trace.build_fixture(events, {"12": "ALLOW_SINGLE"}, "SM-X730", enforce_expected_counts=False)

        self.assertEqual(1, fixture["schemaVersion"])
        self.assertEqual("SM-X730", fixture["captureDevice"])
        self.assertEqual("ALLOW_SINGLE", fixture["streams"][0]["label"])
        self.assertEqual([0, 16, 32], [item["relativeEventTimeMs"] for item in fixture["streams"][0]["events"]])

    def test_build_fixture_uses_v2_schema_and_preserves_ranges(self):
        events = [event("DOWN", 0, schema_version=2), event("UP", 16, schema_version=2)]
        ranges = touchscreen_ranges_record()

        fixture = trace.build_fixture(
            events,
            {"12": "ALLOW_SINGLE"},
            "SM-X730",
            enforce_expected_counts=False,
            touchscreen_ranges=ranges,
        )

        self.assertEqual(2, fixture["schemaVersion"])
        self.assertEqual(ranges, fixture["touchscreenRanges"])

    def test_build_fixture_requires_three_of_each_physical_coverage_scenario(self):
        events = []
        labels = {}
        scenarios = (
            [("ALLOW_SINGLE", None)] * 3
            + [("ALLOW_PINCH", None)] * 3
            + [("BLOCK", "palm")] * 3
            + [("BLOCK", "pinky-edge")] * 3
        )
        for label, subtype in scenarios:
            stream_id = str(len(labels) + 1)
            events.extend((event("DOWN", 0, stream_id=stream_id), event("UP", 16, stream_id=stream_id)))
            labels[stream_id] = label if subtype is None else {"label": label, "subtype": subtype}

        fixture = trace.build_fixture(events, labels, "SM-X730")

        self.assertEqual({"ALLOW_SINGLE": 3, "ALLOW_PINCH": 3, "BLOCK": 6}, {
            label: sum(stream["label"] == label for stream in fixture["streams"])
            for label in ("ALLOW_SINGLE", "ALLOW_PINCH", "BLOCK")
        })
        self.assertEqual(["palm"] * 3 + ["pinky-edge"] * 3, [
            stream["subtype"] for stream in fixture["streams"] if stream["label"] == "BLOCK"
        ])

    def test_block_label_requires_physical_contact_subtype(self):
        with self.assertRaisesRegex(ValueError, "requires subtype"):
            trace.build_fixture(
                [event("DOWN", 0), event("UP", 16)],
                {"12": "BLOCK"},
                "SM-X730",
                enforce_expected_counts=False,
            )
