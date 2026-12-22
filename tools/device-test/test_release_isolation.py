# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
import zipfile


class ReleaseIsolationTest(unittest.TestCase):
    def run_check(self, payload, release=False):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "fixture.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("classes.dex", payload)
            return subprocess.run([sys.executable, str(Path(__file__).with_name("verify_release_isolation.py")),
                str(apk)] + (["--release"] if release else []), capture_output=True, text=True)

    PROFILE_ONLY = (b"ProfileBaselineActivity", b"ProfileCanvasPerformanceActivity", b"ProfilePerformanceActivity")

    def test_profile_may_include_profile_activities(self):
        for marker in self.PROFILE_ONLY:
            with self.subTest(marker=marker):
                self.assertEqual(self.run_check(marker).returncode, 0)

    def test_release_rejects_every_profile_activity(self):
        for marker in self.PROFILE_ONLY:
            with self.subTest(marker=marker):
                self.assertNotEqual(self.run_check(marker, release=True).returncode, 0)

    def test_existing_debug_markers_still_rejected_in_both(self):
        for release in (False, True):
            for marker in (b"DebugTestDiagnostics", b"com.lavacrafter.connect.debug"):
                with self.subTest(marker=marker, release=release):
                    self.assertNotEqual(self.run_check(marker, release).returncode, 0)

    def test_release_without_automation_allowed(self):
        self.assertEqual(self.run_check(b"production-only", release=True).returncode, 0)


if __name__ == "__main__":
    unittest.main()
