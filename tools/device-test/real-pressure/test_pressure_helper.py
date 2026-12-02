#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import pathlib
import subprocess
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent


class PressureHelperTest(unittest.TestCase):
    def test_production_interface_refuses_non_android_allocation(self):
        with tempfile.TemporaryDirectory() as td:
            binary = pathlib.Path(td) / "pressure-host-refusal"
            subprocess.run(["cc", "-std=c11", "-O2", str(HERE / "pressure_helper.c"), "-o", str(binary)], check=True)
            self.assertEqual(3, subprocess.run([binary, "--token", "valid_token"], capture_output=True).returncode)
            self.assertEqual(2, subprocess.run([binary, "--token", "invalid;token"], capture_output=True).returncode)

    def test_production_decisions_with_tiny_fake_backend(self):
        with tempfile.TemporaryDirectory() as td:
            binary = pathlib.Path(td) / "pressure-test-only"
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-DPRESSURE_TEST_MODE", str(HERE / "pressure_helper.c"),
                            "-o", str(binary)], check=True)
            result = subprocess.run([binary, "--decision-tests"], check=True,
                                    capture_output=True, text=True)
            self.assertIn("decision tests passed", result.stdout)
            # Test builds cannot execute the pressure-helper production interface.
            self.assertEqual(subprocess.run([binary, "--token", "valid_token"],
                                            capture_output=True).returncode, 2)


if __name__ == "__main__":
    unittest.main()
