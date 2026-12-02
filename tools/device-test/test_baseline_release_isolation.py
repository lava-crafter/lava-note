# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
import zipfile


class BaselineIsolationTest(unittest.TestCase):
    def run_check(self, payload, release=False):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "fixture.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("classes.dex", payload)
            return subprocess.run([sys.executable, str(Path(__file__).with_name("verify_release_isolation.py")),
                str(apk)] + (["--release"] if release else []), capture_output=True, text=True)

    def test_profile_can_include_baseline_collector(self):
        self.assertEqual(self.run_check(b"ProfileLibraryMemoryBaselineActivity").returncode, 0)

    def test_release_rejects_every_profile_baseline_marker(self):
        for marker in (b"ProfileLibraryMemoryBaselineActivity", b"ProfileLibraryBaselinePreparationActivity", b"ProfileLibraryBaselineState",
                       b"ProfileLibraryBaselineWindow", b"ProfileLibraryBaselineReadiness", b"phase6-library-baseline-v1"):
            with self.subTest(marker=marker):
                self.assertNotEqual(self.run_check(marker, release=True).returncode, 0)

    def test_existing_debug_markers_still_rejected_in_both(self):
        for release in (False, True):
            self.assertNotEqual(self.run_check(b"DebugTestDiagnostics", release).returncode, 0)

    def test_release_without_automation_allowed(self):
        self.assertEqual(self.run_check(b"production-only", release=True).returncode, 0)

    def test_stable_closed_collectors_are_profile_only(self):
        for marker in (b"ProfileClosedStability", b"phase6-closed-stability-v1", b"phase41c-lifecycle-stable-closed-v1"):
            self.assertEqual(self.run_check(marker).returncode, 0)
            self.assertNotEqual(self.run_check(marker, release=True).returncode, 0)


if __name__ == "__main__":
    unittest.main()
