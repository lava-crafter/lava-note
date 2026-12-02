# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
from pathlib import Path
import subprocess
import unittest

spec = importlib.util.spec_from_file_location("run_e2e", Path(__file__).with_name("run_e2e.py"))
run_e2e = importlib.util.module_from_spec(spec)
spec.loader.exec_module(run_e2e)


class RunE2eTest(unittest.TestCase):
    def test_simple_names_get_the_automation_package(self):
        self.assertEqual("com.lavacrafter.notes.automation.A", run_e2e.qualify("A"))
        self.assertEqual("com.lavacrafter.notes.automation.A#t", run_e2e.qualify("A#t"))
        self.assertEqual("com.lavacrafter.notes.math.B#t", run_e2e.qualify("com.lavacrafter.notes.math.B#t"))

    def test_groups_expand_in_order_and_keep_actions_and_expected_deaths(self):
        steps = run_e2e.expand([":recovery"])
        self.assertTrue(steps[0].startswith("!com.lavacrafter.notes.pluginpoc."))
        self.assertIn("!com.lavacrafter.notes.automation.MainActivityMathProcessDeathE2eTest#killWhileSaving", steps)
        self.assertEqual("com.lavacrafter.notes.automation.MainActivityMathProcessDeathE2eTest#reopenAfterProcessDeath", steps[-1])
        absent = run_e2e.expand([":absent"])
        self.assertEqual(("@uninstall-plugin", "@install-plugin"), (absent[0], absent[-1]))
        self.assertTrue(all(":" not in step for step in run_e2e.expand([":math"])))
        with self.assertRaises(SystemExit):
            run_e2e.expand([":nope"])

    def test_ok_run_passes(self):
        self.assertEqual((True, "OK (1 test)"), run_e2e.summarize("com.x.A:.\n\nTime: 3.2\n\nOK (1 test)\n"))

    def test_failure_keeps_the_test_frames_and_drops_framework_frames(self):
        transcript = (
            "com.x.A:\nError in t(com.x.A):\n\nTime: 36\nThere was 1 failure:\n1) t(com.x.A)\n"
            "androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 30000 ms\n"
            "\tat androidx.compose.ui.test.Env.waitUntil(ComposeUiTest.android.kt:901)\n"
            "\tat com.x.A.t(A.kt:118)\n\nFAILURES!!!\nTests run: 1,  Failures: 1\n")
        passed, summary = run_e2e.summarize(transcript)
        self.assertFalse(passed)
        self.assertIn("A.kt:118", summary)
        self.assertNotIn("ComposeUiTest.android.kt", summary)
        self.assertTrue(summary.startswith("There was 1 failure"))

    def test_a_run_without_a_result_line_fails(self):
        passed, summary = run_e2e.summarize("INSTRUMENTATION_FAILED: com.x.test/Runner\n")
        self.assertFalse(passed)
        self.assertIn("INSTRUMENTATION_FAILED", summary)

    def test_stop_trace_refuses_a_process_that_is_not_our_session(self):
        calls = []

        def command(adb, serial, *args, check=True, timeout=None):
            calls.append(args)
            out = {"ls": "", "cat": "/system/bin/perfetto\x00-o\x00/data/misc/perfetto-traces/someone-else.pftrace"}
            return subprocess.CompletedProcess(args, 0, stdout=out.get(args[1], ""), stderr="")

        original = run_e2e.runner.command
        run_e2e.runner.command = command
        try:
            with self.assertRaises(RuntimeError):
                run_e2e.stop_trace("adb", "s", 42, "/data/misc/perfetto-traces/ours.pftrace", Path("/nonexistent"))
        finally:
            run_e2e.runner.command = original
        self.assertNotIn(("shell", "kill", "-2", "42"), calls)

    def test_start_trace_needs_a_pid_from_perfetto(self):
        original = run_e2e.adb_with_input
        run_e2e.adb_with_input = lambda *a, **k: subprocess.CompletedProcess(a, 1, stdout="", stderr="bad config")
        try:
            with self.assertRaises(RuntimeError):
                run_e2e.start_trace("adb", "s", "duration_ms: 1", "x")
        finally:
            run_e2e.adb_with_input = original


    def test_start_trace_reads_the_pid_past_other_output(self):
        original = run_e2e.adb_with_input
        run_e2e.adb_with_input = lambda *a, **k: subprocess.CompletedProcess(a, 0, stdout="4242\nwarning: x\n", stderr="")
        try:
            self.assertEqual(4242, run_e2e.start_trace("adb", "s", "duration_ms: 1", "x")[0])
        finally:
            run_e2e.adb_with_input = original

    def test_a_started_session_without_a_pid_is_stopped_by_its_file(self):
        calls = []

        def command(adb, serial, *args, check=True, timeout=None):
            calls.append(args)
            return subprocess.CompletedProcess(args, 0, stdout="", stderr="")

        originals = run_e2e.adb_with_input, run_e2e.runner.command
        run_e2e.adb_with_input = lambda *a, **k: subprocess.CompletedProcess(a, 0, stdout="started\n", stderr="")
        run_e2e.runner.command = command
        try:
            with self.assertRaises(RuntimeError):
                run_e2e.start_trace("adb", "s", "duration_ms: 1", "x")
        finally:
            run_e2e.adb_with_input, run_e2e.runner.command = originals
        path = f"{run_e2e.TRACE_DIR}/x.pftrace"
        self.assertEqual([("shell", "pkill", "-2", "-f", path), ("shell", "rm", "-f", path)], calls)

    def test_stop_trace_turns_an_empty_checksum_into_a_runtime_error(self):
        def command(adb, serial, *args, check=True, timeout=None):
            return subprocess.CompletedProcess(args, 0 if args[0] != "shell" or args[1] != "ls" else 1, stdout="", stderr="")

        original = run_e2e.runner.command
        run_e2e.runner.command = command
        try:
            with self.assertRaises(RuntimeError):
                run_e2e.stop_trace("adb", "s", 42, "/data/misc/perfetto-traces/ours.pftrace", Path("/nonexistent"))
        finally:
            run_e2e.runner.command = original

    def test_arm_apks_are_checked_against_their_sums(self):
        import hashlib
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            arm = Path(tmp)
            for name in run_e2e.APK_NAMES:
                (arm / name).write_bytes(name.encode())
            digests = {name: hashlib.sha256(name.encode()).hexdigest() for name in run_e2e.APK_NAMES}
            self.assertEqual(sorted(digests.values()), sorted(run_e2e.arm_apks(arm).values()))
            (arm / "SHA256SUMS").write_text("".join(f"{d}  {n}\n" for n, d in digests.items()))
            self.assertEqual(2, len(run_e2e.arm_apks(arm)))
            (arm / "app-debug.apk").write_bytes(b"another build")
            with self.assertRaises(SystemExit):
                run_e2e.arm_apks(arm)
            (arm / "app-debug.apk").unlink()
            with self.assertRaises(SystemExit):
                run_e2e.arm_apks(arm)


if __name__ == "__main__":
    unittest.main()
