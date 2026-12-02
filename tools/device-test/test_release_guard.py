# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import collect_profile_memory  # noqa: F401  (import must succeed with the guard wired in)
import run
from command_evidence import CommandEvidence
from release_guard import ReleasePackageRefused, release_refusal, require_not_release


class ReleaseGuardTest(unittest.TestCase):
    def test_refuses_every_mutation_or_read_of_release(self):
        for argv in (
            ["adb", "-s", "TESTSERIAL03", "uninstall", "com.lavacrafter.notes"],
            ["adb", "-s", "x", "shell", "am", "force-stop", "com.lavacrafter.notes"],
            ["adb", "-s", "x", "shell", "pm", "clear", "com.lavacrafter.notes"],
            ["adb", "-s", "x", "shell", "am", "start", "-n", "com.lavacrafter.notes/.MainActivity"],
            ["adb", "-s", "x", "shell", "run-as", "com.lavacrafter.notes", "ls"],
            ["adb", "-s", "x", "shell", "ls /sdcard/Android/data/com.lavacrafter.notes/files"],
            ["adb", "-s", "x", "pull", "/data/data/com.lavacrafter.notes/databases/notes.db", "."],
            ["adb", "-s", "x", "shell", "pidof", "com.lavacrafter.notes"],
            ["/opt/sdk/platform-tools/adb", "shell", "pm list packages com.lavacrafter.notes; pm clear com.lavacrafter.notes"],
            ["adb", "-s", "x", "install", "-r", "out/app-release.apk"],
        ):
            self.assertIsNotNone(release_refusal(argv), argv)
            with self.assertRaises(ReleasePackageRefused):
                require_not_release(argv)

    def test_allows_profile_debug_and_release_metadata(self):
        for argv in (
            ["adb", "-s", "x", "uninstall", "com.lavacrafter.notes.profile"],
            ["adb", "-s", "x", "shell", "am", "start", "-n",
             "com.lavacrafter.notes.profile/com.lavacrafter.notes.automation.ProfileCanvasPerformanceActivity"],
            ["adb", "-s", "x", "shell", "pm", "clear", "com.lavacrafter.notes.debug"],
            ["adb", "-s", "x", "uninstall", "com.lavacrafter.notes.debug.test"],
            ["adb", "-s", "x", "shell", "pm", "list", "packages", "com.lavacrafter.notes"],
            ["adb", "-s", "x", "shell", "pm list packages -U com.lavacrafter.notes"],
            ["adb", "-s", "x", "shell", "dumpsys", "package", "com.lavacrafter.notes"],
            ["adb", "-s", "x", "install", "-r", "candidate-profile.apk"],
            ["aapt2", "dump", "badging", "com.lavacrafter.notes.apk"],
        ):
            self.assertIsNone(release_refusal(argv), argv)

    def test_command_evidence_preserves_refusal_without_executing(self):
        executed = []
        with tempfile.TemporaryDirectory() as tmp:
            evidence = CommandEvidence(Path(tmp) / "commands", execute=lambda *a, **k: executed.append(a))
            with self.assertRaises(ReleasePackageRefused):
                evidence(["adb", "-s", "x", "uninstall", "com.lavacrafter.notes"], timeout=5)
            record = json.loads((Path(tmp) / "commands" / "command-000001.json").read_text())
        self.assertEqual([], executed)
        self.assertTrue(record["error"].startswith("ReleasePackageRefused"))
        self.assertIsNone(record["returncode"])

    def test_runner_command_refuses_before_subprocess(self):
        with patch.object(run.subprocess, "run") as subprocess_run:
            with self.assertRaises(ReleasePackageRefused):
                run.command("adb", "x", "shell", "am", "force-stop", "com.lavacrafter.notes")
            subprocess_run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
