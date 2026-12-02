# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import json
import gzip
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import run
from test_analyze_phase41c_memory import lifecycle_batch


class MemoryTriageCollectionTest(unittest.TestCase):
    def test_policy_is_only_for_profile_memory_not_fixture_or_other_suites(self):
        self.assertFalse(run.memory_stats_policy("profile-canvas-performance", True, "memory")["gfxinfoEnabled"])
        for suite, focused, kind in [("profile-canvas-performance", False, "memory"),
                ("profile-canvas-performance", True, "memory-fixture-prep"),
                ("profile-canvas-performance", True, "joint"), ("render-memory", True, "memory")]:
            self.assertTrue(run.memory_stats_policy(suite, focused, kind)["gfxinfoEnabled"])

    def test_memory_sampler_only_meminfo_and_timeout_remains_an_error(self):
        sampler = run.DeviceStatsSampler("adb", "device", sample_gfxinfo=False)
        with patch.object(run, "command", side_effect=subprocess.TimeoutExpired("meminfo", 5)) as cmd:
            sampler._run()
        self.assertEqual((*run.MEMINFO_DUMP_ARGS, run.APP_PACKAGE), cmd.call_args.args[2:])
        with self.assertRaisesRegex(RuntimeError, "sampler command failed"):
            sampler.stop()
        self.assertIn("gfxinfo.txt", run.DeviceStatsSampler("adb", "device")._commands)

    def test_auxiliary_error_is_explicit_and_illegal_path_does_not_call_adb(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(run, "command") as cmd:
            output = Path(tmp) / "run.txt"
            e = run._collect_memory_frame_evidence("adb", "s", [
                {"event": "measurement-file", "measurementPath": "/etc/passwd"}], "r", 1, output)
            self.assertFalse(e["valid"])
            self.assertEqual("malformed_measurement_path", e["measurementError"])
            cmd.assert_not_called()
            e = run._collect_memory_frame_evidence("adb", "s", [], "r", 1, output)
            self.assertEqual("missing_or_duplicate_measurement_file_event", e["measurementError"])

    def test_each_iteration_preserves_frames_before_next_force_stop_even_on_failure(self):
        for terminal in ("measurement-focused-complete", "profile-canvas-performance-failed"):
            with self.subTest(terminal=terminal), tempfile.TemporaryDirectory() as tmp:
                output = Path(tmp) / "run.txt"
                calls = []
                current = [0]
                def command(*args, **kwargs):
                    calls.append(args)
                    text = "OK"
                    if "start" in args:
                        current[0] += 1
                    elif "logcat" in args:
                        base = {"runId": "r", "step": "profile-canvas-performance", "iteration": current[0]}
                        text = "\n".join(json.dumps(base | e) for e in [
                            {"event": "measurement-file", "measurementPath": f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-{current[0]}.json"},
                            {"event": terminal}])
                    elif "cat" in args or "gzip" in args:
                        data = lifecycle_batch()
                        data.update(runId="r", iteration=current[0], lifecycleDiagnosticMode="none",
                                    lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
                        text = json.dumps(data)
                        if "gzip" in args:
                            text = gzip.compress(text.encode())
                    return subprocess.CompletedProcess(args, 0, text, "")
                def retrieve(*args):
                    calls.append(("frame-retrieval", current[0]))
                    args[-1].write_text("{}")
                    return {}, "invalid_measurement:partial-frame-triage"
                outer = run.run_profile_workload
                with patch.object(run, "command", side_effect=command), \
                        patch.object(run, "run_profile_workload", return_value=True), \
                        patch.object(run, "_retrieve_profile_measurement", side_effect=retrieve), \
                        patch.object(run, "verify_device_identity", return_value=({}, None)):
                    passed = outer("adb", "s", "r", output, "profile-canvas-performance",
                        focused=True, focused_kind="memory", iterations=2, memory_acceptance="phase41c-lifecycle")
                self.assertEqual(terminal == "measurement-focused-complete", passed)
                events = [json.loads(s) for s in output.with_name("profile-canvas-performance.jsonl").read_text().splitlines()]
                evidence = [e for e in events if e["event"] == "memory-frame-evidence"]
                self.assertEqual([1, 2], [e["iteration"] for e in evidence])
                self.assertTrue(all(not e["valid"] and e["measurementSha256"] for e in evidence))
                stops = [n for n, c in enumerate(calls) if "force-stop" in c]
                self.assertLess(calls.index(("frame-retrieval", 1)), stops[-1])


if __name__ == "__main__":
    unittest.main()
