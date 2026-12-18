# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


TOOLS = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("storage_baseline_log", TOOLS / "storage_baseline_log.py")
storage_baseline_log = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(storage_baseline_log)


def line(message, tag="STORAGE_BASELINE"):
    return f"12-15 02:28:48.927 32025 32044 I {tag}: {message}"


class ExtractTest(unittest.TestCase):
    def test_keeps_only_the_measurements(self):
        logcat = "\n".join((
            "--------- beginning of main", line('{"kind":"a"}'), line("{}", tag="OtherTag"), "", line('{"kind":"b"}')))
        self.assertEqual(['{"kind":"a"}', '{"kind":"b"}'], storage_baseline_log.extract(logcat))

    def test_joins_pieces_whatever_is_logged_between_them(self):
        logcat = "\n".join((
            line('~0:0/2:{"kind":"lo'), line('~1:0/2:{"kind":'), line('{"kind":"short"}'), line('~0:1/2:ng"}'), line('~1:1/2:"x: y"}')))
        self.assertEqual(['{"kind":"short"}', '{"kind":"long"}', '{"kind":"x: y"}'], storage_baseline_log.extract(logcat))

    def test_a_lost_piece_is_reported_not_joined(self):
        logcat = "\n".join((line('~3:0/3:{"kind"'), line('~3:2/3:"}')))
        self.assertEqual([{"kind": "truncated-line", "id": 3}],
                         [json.loads(x) for x in storage_baseline_log.extract(logcat)])

    def test_a_lost_piece_is_not_joined_with_the_next_method_s_line_of_the_same_id(self):
        # Ids restart in every test method: line ~0 of the first method lost its middle piece.
        logcat = "\n".join((
            line('~0:0/3:{"a":'), line('~0:2/3:"A"}'),
            line('~0:0/3:{"b":'), line('~0:1/3:"B'), line('~0:2/3:"}')))
        self.assertEqual([{"kind": "truncated-line", "id": 0}, {"b": "B"}],
                         [json.loads(x) for x in storage_baseline_log.extract(logcat)])

    def test_a_line_of_another_piece_count_is_not_joined_with_the_last_one(self):
        # A two-piece line lost its end, the next three-piece line of the same id lost its start.
        logcat = "\n".join((line('~0:0/2:{"a":'), line('~0:1/3:"B'), line('~0:2/3:"}')))
        self.assertEqual([{"kind": "truncated-line", "id": 0}] * 2,
                         [json.loads(x) for x in storage_baseline_log.extract(logcat)])


class ScriptTest(unittest.TestCase):
    """Runs the script against a project whose gradlew records its arguments and leaves a logcat.txt."""

    def run_script(self, *args, exit_code=0, artifacts=True, settings_option=True):
        with tempfile.TemporaryDirectory() as directory:
            project = Path(directory)
            (project / "tools/device-test").mkdir(parents=True)
            (project / "app").mkdir()
            option = "--no-device-settings" if settings_option else ""
            (project / "tools/device-test/run.py").write_text(f"# {option}\n", encoding="utf-8")
            (project / "app/build.gradle.kts").write_text("// noDeviceSettings\n", encoding="utf-8")
            run = project / "run"
            run.mkdir()
            (run / "logcat.txt").write_text(line('{"kind":"a"}') + "\n", encoding="utf-8")
            report = f'echo "Artifacts: {run}"' if artifacts else ":"
            gradlew = project / "gradlew"
            gradlew.write_text(f'#!/bin/sh\necho "$@" > args.txt\n{report}\nexit {exit_code}\n', encoding="utf-8")
            gradlew.chmod(0o755)
            result = subprocess.run(
                [str(TOOLS / "run_storage_baseline.sh"), *args], cwd=project, text=True, capture_output=True,
                env={**os.environ, "PROJECT_DIR": str(project)}, check=False)
            output = project / "out.jsonl"
            if not output.is_file():
                defaults = sorted((project / "build/storage-baseline").glob("run-*.jsonl"))
                output = defaults[0] if defaults else output
            called = project / "args.txt"
            gradle = called.read_text(encoding="utf-8").split() if called.is_file() else None
            return result, gradle, output.read_text() if output.is_file() else None

    def test_runs_the_method_through_device_acceptance_with_the_options(self):
        result, gradle, output = self.run_script("measureBaseline", "out.jsonl", "-Pserial=s", "-PnoDeviceSettings=true")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["deviceAcceptance", "-Psuite=com.lavacrafter.notes.data.StorageBaselineDeviceTest#measureBaseline",
                          "-PnoDeviceSettings=true", "-Pserial=s", "-PnoDeviceSettings=true"], gradle)
        self.assertEqual('{"kind":"a"}\n', output)

    def test_options_alone_keep_the_default_method_and_output(self):
        result, gradle, output = self.run_script("-Pserial=s", "-PnoDeviceSettings=true")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["deviceAcceptance", "-Psuite=com.lavacrafter.notes.data.StorageBaselineDeviceTest",
                          "-PnoDeviceSettings=true", "-Pserial=s", "-PnoDeviceSettings=true"], gradle)
        self.assertEqual('{"kind":"a"}\n', output)

    def test_a_method_followed_by_options_keeps_the_default_output(self):
        result, gradle, output = self.run_script("measureBaseline", "-PnoDeviceSettings=true")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["deviceAcceptance", "-Psuite=com.lavacrafter.notes.data.StorageBaselineDeviceTest#measureBaseline",
                          "-PnoDeviceSettings=true", "-PnoDeviceSettings=true"], gradle)
        self.assertEqual('{"kind":"a"}\n', output)

    def test_device_settings_are_left_alone_unless_an_option_given_later_says_otherwise(self):
        result, gradle, _ = self.run_script("measureBaseline", "out.jsonl", "-PnoDeviceSettings=false")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["-PnoDeviceSettings=true", "-PnoDeviceSettings=false"], gradle[2:])

    def test_a_checkout_that_cannot_leave_the_settings_alone_is_refused(self):
        result, gradle, output = self.run_script("measureBaseline", "out.jsonl", settings_option=False)
        self.assertEqual(2, result.returncode)
        self.assertIn("refusing", result.stderr)
        self.assertIsNone(gradle)
        self.assertIsNone(output)

    def test_a_failed_run_keeps_its_lines_and_its_status(self):
        result, _, output = self.run_script("measureBaseline", "out.jsonl", exit_code=3)
        self.assertEqual(3, result.returncode)
        self.assertEqual('{"kind":"a"}\n', output)

    def test_a_run_without_artifacts_fails(self):
        result, _, output = self.run_script("measureBaseline", "out.jsonl", artifacts=False)
        self.assertEqual(1, result.returncode)
        self.assertIsNone(output)


if __name__ == "__main__":
    unittest.main()
