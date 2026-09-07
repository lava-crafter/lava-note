import importlib.util
import json
from pathlib import Path
import unittest


MODULE_PATH = Path(__file__).with_name("issue74_trace.py")
SPEC = importlib.util.spec_from_file_location("issue74_trace", MODULE_PATH)
assert SPEC is not None and SPEC.loader is not None
trace = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(trace)


def event(action: str, time: int, *, history=None):
    return {
        "schemaVersion": 1,
        "streamId": "12",
        "relativeEventTimeMs": time,
        "action": action,
        "flags": 0,
        "source": 4098,
        "deviceId": 6,
        "deviceName": "SM-X730",
        "actionIndex": 0,
        "pointerCount": 1,
        "pointers": [{
            "id": 4, "toolType": 1, "x": 10.0, "y": float(time), "touchMajor": 3.0,
            "toolMajor": 3.0, "size": 0.1, "pressure": 1.0, "stylusLike": False,
        }],
        "history": history or [],
        "stylusPresent": False,
        "navigationStateBefore": "Pending",
        "navigationStateAfter": "Dragging" if action == "MOVE" else "Pending",
    }


class Issue74TraceParserTest(unittest.TestCase):
    def test_parses_complete_event_with_history(self):
        payload = event("MOVE", 16, history=[{
            "relativeEventTimeMs": 8,
            "pointers": [{"id": 4, "x": 10.0, "y": 8.0}],
        }])

        parsed = trace.parse_logcat("D/LongNoteInkExperiment: issue74Trace: " + json.dumps(payload))

        self.assertEqual([payload], parsed)

    def test_rejects_missing_required_pointer_field(self):
        payload = event("DOWN", 0)
        del payload["pointers"][0]["pressure"]

        with self.assertRaisesRegex(ValueError, "incomplete pointer"):
            trace.parse_logcat("issue74Trace: " + json.dumps(payload))

    def test_build_fixture_orders_stream_and_preserves_ground_truth(self):
        events = [event("UP", 32), event("DOWN", 0), event("MOVE", 16)]

        fixture = trace.build_fixture(events, {"12": "ALLOW_SINGLE"}, "SM-X730", enforce_expected_counts=False)

        self.assertEqual("SM-X730", fixture["captureDevice"])
        self.assertEqual("ALLOW_SINGLE", fixture["streams"][0]["label"])
        self.assertEqual([0, 16, 32], [item["relativeEventTimeMs"] for item in fixture["streams"][0]["events"]])
