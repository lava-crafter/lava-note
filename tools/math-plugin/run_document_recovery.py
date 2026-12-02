# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Run deliberate host-process death followed by independent recovery assertions.

Install the matching Debug/AndroidTest APKs first. Uses synthetic plugin-p4 roots only.
"""
import argparse
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument("--adb", default="adb")
parser.add_argument("--serial", required=True)
parser.add_argument("--output", type=Path, required=True)
args = parser.parse_args()
api = subprocess.check_output(
    [args.adb, "-s", args.serial, "shell", "getprop", "ro.build.version.sdk"], text=True,
).strip()
if api != "24":
    raise SystemExit("The maintained migration acceptance target is API 24")
args.output.mkdir(parents=True, exist_ok=True)
test_class = "com.lavacrafter.notes.pluginpoc.PluginDocumentRecoveryDeviceTest"
runner = "com.lavacrafter.notes.debug.test/androidx.test.runner.AndroidJUnitRunner"

for point in ("BeforeCommit", "AfterCommit"):
    for action in ("kill", "verify"):
        result = subprocess.run(
            [args.adb, "-s", args.serial, "shell", "am", "instrument", "-w", "-e", "class",
             f"{test_class}#{action}{point}", runner],
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=90,
        )
        output = result.stdout + result.stderr
        (args.output / f"{action}-{point}.txt").write_text(output, encoding="utf-8")
        if action == "verify":
            if result.returncode or "OK (1 test)" not in output:
                raise SystemExit(output)
        elif "Process crashed" not in output:
            raise SystemExit(f"Expected host process death at {point}:\n{output}")

summary = {"api": int(api), "recoveryTests": 2, "deliberateProcessDeaths": 2, "passed": True}
(args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
print(json.dumps(summary))
