# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import run


class MemoryFixturePreparationTest(unittest.TestCase):
    def invoke(self, terminal):
        identity = {"physicalSerial": "device", "fingerprint": "build"}
        calls = []
        event = {"runId": "prep", "step": "profile-canvas-performance", "iteration": 1, "event": terminal}
        def command(*args, **kwargs):
            calls.append(args)
            return subprocess.CompletedProcess(args, 0, json.dumps(event) if "logcat" in args else "OK", "")
        with tempfile.TemporaryDirectory() as tmp, patch.object(run, "command", side_effect=command), \
                patch.object(run, "snapshot_device_identity", return_value=identity), \
                patch.object(run, "verify_device_identity", return_value=(identity, None)):
            result = run.run_profile_workload("adb", "device", "prep", Path(tmp)/"prep.txt",
                "profile-canvas-performance", focused=True, focused_kind="memory-fixture-prep")
        return result, calls

    def test_preparation_terminal_does_not_require_measurement_or_background_cycle(self):
        result, calls = self.invoke("memory-fixture-prepared")
        self.assertTrue(result)
        self.assertFalse(any("cat" in call or "KEYCODE_HOME" in call for call in calls))

    def test_preparation_failure_rejects(self):
        result, _ = self.invoke("profile-canvas-performance-failed")
        self.assertFalse(result)

    def test_failed_preparation_cannot_launch_measured_batch(self):
        identity = {"physicalSerial": "device", "fingerprint": "build"}
        outer = run.run_profile_workload
        with tempfile.TemporaryDirectory() as tmp, patch.object(run, "command") as cmd, \
                patch.object(run, "snapshot_device_identity", return_value=identity), \
                patch.object(run, "run_profile_workload", return_value=False):
            result = outer("adb", "device", "r", Path(tmp)/"run.txt", "profile-canvas-performance",
                           focused=True, focused_kind="memory")
            self.assertFalse(result)
            cmd.assert_not_called()
            events = [json.loads(s) for s in (Path(tmp)/"profile-canvas-performance.jsonl").read_text().splitlines()]
            self.assertTrue(any(e.get("event") == "memory-fixture-preparation" and e["valid"] is False for e in events))

    def test_identity_change_after_preparation_stops_before_measurement(self):
        identity = {"physicalSerial": "device", "fingerprint": "build"}
        outer = run.run_profile_workload
        with tempfile.TemporaryDirectory() as tmp, patch.object(run, "command") as cmd, \
                patch.object(run, "snapshot_device_identity", return_value=identity), \
                patch.object(run, "verify_device_identity", return_value=({}, "changed")), \
                patch.object(run, "run_profile_workload", return_value=True):
            result = outer("adb", "device", "r", Path(tmp)/"run.txt", "profile-canvas-performance",
                           focused=True, focused_kind="memory")
            self.assertFalse(result)
            cmd.assert_not_called()
            events = [json.loads(s) for s in (Path(tmp)/"profile-canvas-performance.jsonl").read_text().splitlines()]
            self.assertTrue(any(e.get("event") == "device-identity" or e.get("phase") == "after-fixture-preparation" for e in events))


if __name__ == "__main__":
    unittest.main()
