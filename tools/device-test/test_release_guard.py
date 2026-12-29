# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import run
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
            ["adb", "-s", "x", "uninstall", "com.lavacrafter.connect"],
            ["adb", "-s", "192.0.2.1:5555", "shell", "pm", "clear", "com.lavacrafter.connect"],
            ["adb", "-s", "x", "shell", "am", "force-stop", "com.lavacrafter.connect"],
            ["adb", "-s", "x", "shell", "am", "start", "-n", "com.lavacrafter.connect/.MainActivity"],
            ["adb", "-s", "x", "exec-out", "run-as", "com.lavacrafter.connect", "ls"],
            ["adb", "-s", "x", "shell", "dumpsys package com.lavacrafter.connect; pm clear com.lavacrafter.connect"],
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
            ["adb", "-s", "x", "uninstall", "com.lavacrafter.connect.debug"],
            ["adb", "-s", "x", "shell", "am", "startservice", "-n",
             "com.lavacrafter.connect.debug/com.lavacrafter.connect.sync.SyncTransportService"],
            ["adb", "-s", "x", "shell", "dumpsys", "package", "permission", "com.lavacrafter.notes.debug.permission.SYNC"],
            ["adb", "-s", "x", "shell", "am", "instrument", "-w", "-r", "-e", "class",
             "com.lavacrafter.notes.connect.SyncChannelDeviceTest",
             "com.lavacrafter.notes.debug.test/androidx.test.runner.AndroidJUnitRunner"],
            ["adb", "-s", "x", "shell", "pm list packages -U com.lavacrafter.connect"],
            ["adb", "-s", "x", "shell", "dumpsys", "package", "com.lavacrafter.connect"],
        ):
            self.assertIsNone(release_refusal(argv), argv)

    def test_runner_command_refuses_before_subprocess(self):
        with patch.object(run.subprocess, "run") as subprocess_run:
            with self.assertRaises(ReleasePackageRefused):
                run.command("adb", "x", "shell", "am", "force-stop", "com.lavacrafter.notes")
            with self.assertRaisesRegex(ReleasePackageRefused, "Release package com.lavacrafter.connect;"):
                run.command("adb", "x", "shell", "am", "force-stop", "com.lavacrafter.connect")
            subprocess_run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
