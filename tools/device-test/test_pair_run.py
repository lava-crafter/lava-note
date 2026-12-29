# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import io
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import pair_run
import run

# Stands in for adb as a real process, so that the runner's threads, pipes and time limits are what is
# tested. It logs each command, and behaves as behaviour.json says for that serial.
FAKE_ADB = r'''#!%(python)s -IS
import io, json, os, signal, sys, tarfile, time
here = os.path.dirname(os.path.abspath(__file__))
serial, args = sys.argv[2], sys.argv[3:]
with open(here + "/commands.jsonl", "a") as log:
    log.write(json.dumps([serial, args]) + "\n")
with open(here + "/behaviour.json") as file:
    behaviour = json.load(file).get(serial, {})

def say(text):
    sys.stdout.write(text)
    sys.stdout.flush()

def wait_for(marker, seconds=20):
    end = time.monotonic() + seconds
    while not os.path.exists(here + "/" + marker):
        if time.monotonic() > end:
            return False
        time.sleep(0.01)
    return True

def disconnected():
    sys.stderr.write("adb: device '" + serial + "' not found\n")
    sys.exit(1)

gone = here + "/gone-" + serial
if os.path.exists(gone):
    disconnected()
if behaviour.get("hang") == args[0]:
    time.sleep(60)
if behaviour.get("slow") == args[-1]:
    if behaviour.get("interrupts"):
        os.kill(os.getppid(), signal.SIGINT)
    time.sleep(0.5)
if args[0] == "install":
    if behaviour.get("install") == "fails":
        say("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]\n")
        sys.exit(1)
    say("Success\n")
elif args[:2] == ["shell", "getprop"]:
    say(behaviour.get("props", {}).get(args[2], args[2] + " of " + serial) + "\n")
elif args[:5] == ["shell", "cmd", "package", "list", "packages"]:
    say("package:" + args[-1] + " uid:" + ("10300" if "notes" in args[-1] else "10200") + "\n")
elif args[0] == "logcat" and "-c" not in args:
    say(behaviour.get("logcat", "log of " + serial) + "\n")
    time.sleep(60)
elif args[:2] == ["exec-out", "run-as"]:
    if args[3] == "tar":
        stream = io.BytesIO()
        with tarfile.open(fileobj=stream, mode="w"):
            pass
        sys.stdout.buffer.write(stream.getvalue())
    else:
        sys.stderr.write("cat: " + args[4] + ": No such file or directory\n")
        sys.exit(1)
elif args[:3] == ["shell", "am", "instrument"]:
    test = args[args.index("class") + 1]
    step = behaviour.get("tests", {}).get(test, {})
    def status(code):
        say("INSTRUMENTATION_STATUS: numtests=1\nINSTRUMENTATION_STATUS: test=" + test + "\nINSTRUMENTATION_STATUS_CODE: %%d\n" %% code)
    if "after" in step and not wait_for(step["after"]):
        sys.exit("never came: " + step["after"])
    status(1)
    open(here + "/started-" + test + "-" + serial, "w").close()
    if "meets" in step and not wait_for(step["meets"]):
        sys.exit("ran alone, without " + step["meets"])
    if step.get("then") == "disconnects":
        open(gone, "w").close()
        disconnected()
    if step.get("then") == "interrupts":
        os.kill(os.getppid(), signal.SIGINT)
    if step.get("then") in ("hangs", "interrupts"):
        time.sleep(60)
    time.sleep(step.get("seconds", 0))
    status(step.get("status", 0))
    open(here + "/ended-" + test + "-" + serial, "w").close()
    say("INSTRUMENTATION_RESULT: stream=\n\nOK (1 test)\n\nINSTRUMENTATION_CODE: -1\n")
'''

A, B = "SERIAL-A", "192.0.2.7:5555"
PHASES = (
    pair_run.Phase("first", "com.example.PairTest#a", "com.example.PairTest#b", must_overlap=True),
    pair_run.Phase("second", "com.example.PairTest#check", "com.example.PairTest#check"),
)


class PairRunTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)
        self.adb = self.directory / "adb"
        self.adb.write_text(FAKE_ADB % {"python": sys.executable}, encoding="utf-8")
        self.adb.chmod(0o755)
        self.artifacts = self.directory / "artifacts"
        self.apk = self.directory / "some.apk"
        self.apk.write_bytes(b"apk")
        # Both tests of the first phase wait until the other has started: one after the other, they would fail.
        self.meeting = {
            A: {"tests": {"com.example.PairTest#a": {"meets": f"started-com.example.PairTest#b-{B}", "seconds": 0.05}}},
            B: {"tests": {"com.example.PairTest#b": {"meets": f"started-com.example.PairTest#a-{A}", "seconds": 0.05}}},
        }

    def run_pair(self, behaviour, *options, phases=PHASES, package=run.CONNECT_DEBUG_PACKAGE):
        (self.directory / "behaviour.json").write_text(json.dumps(behaviour), encoding="utf-8")
        argv = ["run.py", "--adb", str(self.adb), "--serial", A, "--peer-serial", B, "--suite", "pair-of-two",
                "--artifacts", str(self.artifacts), *options]
        with patch("sys.argv", argv), patch("sys.stdout", new=io.StringIO()), \
                patch.dict(pair_run.PAIR_SUITES, {"pair-of-two": phases}), \
                patch.object(run, "DEBUG_APP_APK", self.apk), patch.object(run, "APP_APK", self.apk), \
                patch.object(run, "TEST_APK", self.apk), patch.object(run, "apk_package", return_value=package):
            code = run.main()
        report = json.loads((self.artifacts / "report.json").read_text(encoding="utf-8"))
        self.assertEqual(0 if report["passed"] else 1, code)
        return report

    def commands(self, serial=None):
        log = self.directory / "commands.jsonl"
        lines = log.read_text(encoding="utf-8").splitlines() if log.is_file() else []
        return [args for owner, args in map(json.loads, lines) if serial in (None, owner)]

    def started_tests(self, serial):
        return [args[args.index("class") + 1] for args in self.commands(serial) if args[:3] == ["shell", "am", "instrument"]]

    def test_both_devices_run_their_role_at_the_same_time_and_then_the_next_phase(self):
        report = self.run_pair(self.meeting)

        self.assertTrue(report["passed"], report)
        self.assertEqual(("pair", 1, False, False, None, 30.0), tuple(report[key] for key in (
            "kind", "pairReportVersion", "timedOut", "deviceSettingsChanged", "connectApk", "timeoutMinutes")))
        self.assertEqual(["com.example.PairTest#a", "com.example.PairTest#check"], self.started_tests(A))
        self.assertEqual(["com.example.PairTest#b", "com.example.PairTest#check"], self.started_tests(B))
        for serial, role in ((A, "a"), (B, "b")):
            runs = [args for args in self.commands(serial) if args[:3] == ["shell", "am", "instrument"]]
            self.assertEqual({role}, {args[args.index("pairRole") + 1] for args in runs})
            self.assertEqual({report["runId"]}, {args[args.index("runId") + 1] for args in runs})
            self.assertEqual(1, self.commands(serial).count(["shell", "pm", "clear", run.APP_PACKAGE]))
            self.assertEqual(f"log of {serial}\n", (self.artifacts / role / "logcat.txt").read_text(encoding="utf-8"))
            self.assertIn("OK (1 test)", (self.artifacts / role / "first.txt").read_text(encoding="utf-8"))
            self.assertTrue((self.artifacts / role / "app-test-artifacts.tar").is_file())
            metadata = json.loads((self.artifacts / role / "device.json").read_text(encoding="utf-8"))
            self.assertEqual(serial, metadata["serial"])
            self.assertEqual(f"ro.product.model of {serial}", report["devices"][role]["model"])
        first, second = report["phases"]
        self.assertGreater(first["overlapSeconds"], 0)
        for role in "ab":
            self.assertLess(first[role]["startSeconds"], first[role]["endSeconds"])
        self.assertLess(max(first[role]["endSeconds"] for role in "ab"), min(second[role]["startSeconds"] for role in "ab"))

    def test_only_the_debug_app_is_changed_and_no_device_setting(self):
        report = self.run_pair(self.meeting, "--connect-apk", str(self.apk))
        self.assertTrue(report["passed"], report)
        self.assertEqual(str(self.apk.resolve()), report["connectApk"]["path"])
        for serial in (A, B):
            self.assertEqual(3, sum(args[0] == "install" for args in self.commands(serial)))
        for args in self.commands():
            if args[0] != "shell":
                self.assertIn(args[0], ("install", "logcat", "exec-out"))
                continue
            # Of these only the size and density of the screen are read.
            self.assertNotIn(args[1], ("settings", "svc", "input", "setprop"))
            self.assertTrue(args[1] != "wm" or args[2:] in (["size"], ["density"]), args)
            if args[1] in ("pm", "am"):
                self.assertNotIn(run.CONNECT_DEBUG_PACKAGE, args)

    def test_without_an_apk_lava_connect_is_not_installed_but_its_log_is_kept(self):
        self.run_pair(self.meeting)
        self.assertEqual(4, sum(args[0] == "install" for args in self.commands()))
        self.assertIn(["logcat", "-v", "threadtime", "--uid=10300,10200"], self.commands(A))

    def test_another_connect_apk_is_refused_before_any_command(self):
        with self.assertRaisesRegex(RuntimeError, "installs only"):
            self.run_pair({}, "--connect-apk", str(self.apk), package="com.lavacrafter.connect")
        self.assertEqual([], self.commands())

    def test_a_failure_on_one_device_ends_the_run_after_that_phase(self):
        for status in (-2, -3, -4):
            with self.subTest(status=status):
                self.meeting[B]["tests"]["com.example.PairTest#b"]["status"] = status
                report = self.run_pair(self.meeting)
                self.assertFalse(report["passed"])
                self.assertTrue(report["phases"][0]["a"]["passed"])
                self.assertFalse(report["phases"][0]["b"]["passed"])
                self.assertEqual((False, None, None), tuple(report["phases"][1][key] for key in ("ran", "a", "b")))
                self.assertEqual(1 if status == -2 else 0, report["devices"]["b"]["failureCount"])
                self.assertNotIn("com.example.PairTest#check", self.started_tests(A) + self.started_tests(B))

    def test_a_device_that_disconnects_does_not_take_the_result_of_the_other(self):
        self.meeting[B]["tests"]["com.example.PairTest#b"]["then"] = "disconnects"
        # The other one finishes only after it is gone.
        self.meeting[A]["tests"]["com.example.PairTest#a"]["meets"] = f"gone-{B}"
        report = self.run_pair(self.meeting)
        self.assertFalse(report["passed"])
        self.assertFalse(report["timedOut"])
        self.assertTrue(report["phases"][0]["a"]["passed"])
        self.assertIsNone(report["devices"]["a"]["error"])
        self.assertTrue((self.artifacts / "a/app-test-artifacts.tar").is_file())
        self.assertIn("not found", report["devices"]["b"]["error"])
        self.assertIn("device b", report["error"])

    def test_the_time_limit_stops_both_devices(self):
        for serial, test in ((A, "a"), (B, "b")):
            self.meeting[serial]["tests"][f"com.example.PairTest#{test}"]["then"] = "hangs"
        began = time.monotonic()
        report = self.run_pair(self.meeting, "--timeout-minutes", "0.1")
        self.assertLess(time.monotonic() - began, 40)
        self.assertFalse(report["passed"])
        self.assertTrue(report["timedOut"])
        self.assertEqual("stopped after 0.1 minutes", report["error"])
        for serial, role in ((A, "a"), (B, "b")):
            self.assertTrue(report["phases"][0][role]["timedOut"])
            self.assertIn(["shell", "am", "force-stop", run.APP_PACKAGE], self.commands(serial))
            self.assertIn(run.RUNNER_TIMEOUT_MARKER, (self.artifacts / role / "first.txt").read_text(encoding="utf-8"))
            self.assertTrue((self.artifacts / role / "app-test-artifacts.tar").is_file())

    def test_the_time_limit_covers_the_preparation(self):
        began = time.monotonic()
        report = self.run_pair({**self.meeting, B: {"hang": "install"}}, "--timeout-minutes", "0.02")
        self.assertLess(time.monotonic() - began, 40)
        self.assertTrue(report["timedOut"])
        self.assertEqual([], self.started_tests(A) + self.started_tests(B))

    def test_collecting_has_its_own_limit_and_the_report_is_written_after_it(self):
        self.meeting[B]["hang"] = "exec-out"
        with patch.object(pair_run, "COLLECT_SECONDS", 1.0):
            report = self.run_pair(self.meeting)
        self.assertFalse(report["passed"])
        self.assertFalse(report["timedOut"])
        self.assertTrue(all(phase["passed"] for phase in report["phases"]))
        self.assertIn("artifact collection: TimeoutExpired", report["devices"]["b"]["error"])

    def interrupt(self, behaviour):
        """Ctrl-C during a run; returns once every process that the run started has ended."""
        processes = []
        popen = subprocess.Popen

        def started(*args, **kwargs):
            processes.append(popen(*args, **kwargs))
            return processes[-1]

        with patch.object(subprocess, "Popen", started), self.assertRaises(KeyboardInterrupt):
            self.run_pair(behaviour)
        self.assertEqual([], [process.args for process in processes if process.poll() is None])

    def test_an_interrupt_during_the_preparation_stops_before_the_devices_are_changed(self):
        self.interrupt({A: {"slow": "ro.product.model", "interrupts": True}, B: {"slow": "ro.product.model"}})
        self.assertEqual({"getprop"}, {args[1] for args in self.commands()})

    def test_an_interrupt_just_before_the_log_starts_leaves_no_log_process(self):
        self.interrupt({A: {"slow": run.CONNECT_DEBUG_PACKAGE, "interrupts": True}, B: {"slow": run.CONNECT_DEBUG_PACKAGE}})
        self.assertEqual([], self.started_tests(A) + self.started_tests(B))

    def test_an_interrupt_during_a_phase_stops_both_tests(self):
        self.meeting[A]["tests"]["com.example.PairTest#a"]["then"] = "interrupts"
        self.meeting[B]["tests"]["com.example.PairTest#b"]["then"] = "hangs"
        began = time.monotonic()
        self.interrupt(self.meeting)
        self.assertLess(time.monotonic() - began, 30)
        self.assertNotIn("com.example.PairTest#check", self.started_tests(A) + self.started_tests(B))

    def test_an_interrupt_while_the_artifacts_are_collected_stops_the_logs(self):
        self.meeting[A].update(slow="files/test-artifacts/events.jsonl", interrupts=True)
        self.interrupt(self.meeting)
        self.assertIn("exec-out", [args[0] for args in self.commands(A)])

    def test_a_failed_install_on_one_device_runs_nothing(self):
        self.meeting[B]["install"] = "fails"
        report = self.run_pair(self.meeting)
        self.assertIn("INSTALL_FAILED_UPDATE_INCOMPATIBLE", report["error"])
        self.assertEqual([], self.started_tests(A) + self.started_tests(B))

    def test_one_device_connected_twice_is_refused_before_it_is_changed(self):
        same = {"props": {"ro.serialno": "ONE"}}
        report = self.run_pair({A: same, B: same})
        self.assertIn("are the same device", report["error"])
        self.assertEqual({"getprop"}, {args[1] for args in self.commands()})

    def test_tests_that_ran_one_after_the_other_fail_a_phase_that_must_overlap(self):
        report = self.run_pair({B: {"tests": {"com.example.PairTest#b": {"after": f"ended-com.example.PairTest#a-{A}"}}}})
        self.assertFalse(report["passed"])
        self.assertTrue(report["phases"][0]["a"]["passed"] and report["phases"][0]["b"]["passed"])
        self.assertEqual(0, report["phases"][0]["overlapSeconds"])
        self.assertIn("at the same time", report["error"])

    def test_a_phase_can_leave_a_device_out(self):
        report = self.run_pair({}, phases=(pair_run.Phase("only-b", None, "com.example.PairTest#b"),))
        self.assertTrue(report["passed"], report)
        self.assertEqual([], self.started_tests(A))
        self.assertIsNone(report["phases"][0]["overlapSeconds"])

    def test_a_crash_in_the_log_fails_the_device(self):
        self.meeting[A]["logcat"] = "E AndroidRuntime: FATAL EXCEPTION: main"
        report = self.run_pair(self.meeting)
        self.assertFalse(report["passed"])
        self.assertTrue(report["devices"]["a"]["hasCrash"])
        self.assertTrue(report["devices"]["b"]["passed"])


class PairOptionsTest(unittest.TestCase):
    def parse(self, *options):
        with patch("sys.argv", ["run.py", *options]), patch("sys.stderr"):
            return run.parse_args()

    def test_a_pair_run_takes_a_pair_suite_or_test_classes(self):
        both = ("--serial", A, "--peer-serial", B, "--no-device-settings")
        self.assertEqual("pair-selftest", self.parse(*both, "--suite", "pair-selftest").suite)
        classes = "com.example.OneTest#method,com.example.OtherTest"
        self.assertEqual((pair_run.Phase("tests", classes, classes),), pair_run.phases_of(self.parse(*both, "--suite", classes).suite))

    def test_options_that_do_not_fit_are_refused(self):
        both = ("--serial", A, "--peer-serial", B, "--suite", "pair-selftest")
        for options in (
            ("--suite", "pair-selftest"),
            ("--suite", "pair-selftest", "--serial", A),
            ("--suite", "pair-selftest", "--peer-serial", B),
            ("--serial", A, "--peer-serial", B),
            ("--serial", A, "--peer-serial", B, "--suite", "storage-smoke"),
            (*both, "--orientation", "portrait"),
            (*both, "--guided-stylus"),
            (*both, "--iterations", "2"),
            (*both, "--upgrade-from-app-apk", "old.apk"),
        ):
            with self.subTest(options=options), self.assertRaises(SystemExit):
                self.parse(*options)

    def test_every_test_that_a_pair_suite_names_exists(self):
        root = run.ROOT / "app/src/androidTest/java"
        for phases in pair_run.PAIR_SUITES.values():
            for test in (test for phase in phases for test in (phase.a, phase.b) if test):
                name, _, method = test.partition("#")
                source = (root / (name.replace(".", "/") + ".kt")).read_text(encoding="utf-8")
                self.assertTrue(not method or re.search(rf"@Test(\([^)]*\))? fun {method}\(", source), test)


if __name__ == "__main__":
    unittest.main()
