# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Verify host-local saving with the plugin uninstalled, restoring it in finally.

Use only the disposable API24 emulator; install matching host/test APKs first.
"""
import argparse
import json
import re
from pathlib import Path
import subprocess
import sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

parser = argparse.ArgumentParser()
parser.add_argument("--adb", default="adb")
parser.add_argument("--serial", required=True)
parser.add_argument("--output", type=Path, required=True)
parser.add_argument("--classes", default="com.lavacrafter.notes.pluginpoc.MathPluginAbsentDeviceTest")
parser.add_argument("--expected-tests", type=int, default=1)
args = parser.parse_args()
adb = [args.adb, "-s", args.serial]
api = subprocess.check_output(adb + ["shell", "getprop", "ro.build.version.sdk"], text=True).strip()
emulator = subprocess.check_output(adb + ["shell", "getprop", "ro.kernel.qemu"], text=True).strip()
if api != "24" or emulator != "1":
    raise SystemExit("This uninstall fixture requires the disposable API24 emulator")
plugin = Path(__file__).resolve().parents[3] / "lava_math_plugin/app/build/outputs/apk/debug/app-debug.apk"
if not plugin.is_file():
    raise SystemExit("Build the matching plugin APK first")
args.output.mkdir(parents=True, exist_ok=True)
passed = False
try:
    result = subprocess.run(adb + ["uninstall", "com.lavacrafter.math.plugin.debug"], capture_output=True, text=True)
    if result.returncode or "Success" not in result.stdout:
        raise SystemExit(result.stdout + result.stderr)
    result = subprocess.run(adb + ["shell", "am", "instrument", "-w", "-e", "class",
        args.classes,
        "com.lavacrafter.notes.debug.test/androidx.test.runner.AndroidJUnitRunner"],
        capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=90)
    output = result.stdout + result.stderr
    (args.output / "tests.txt").write_text(output, encoding="utf-8")
    match = re.search(r"OK \((\d+) tests?\)", output)
    passed = result.returncode == 0 and match is not None and int(match.group(1)) == args.expected_tests
    if not passed:
        print(output)
finally:
    restored = subprocess.run(adb + ["install", "-r", "-t", str(plugin)], capture_output=True, text=True).returncode == 0
    summary = {"api": 24, "pluginUninstalledTest": passed, "pluginReinstalled": restored, "tests": args.expected_tests}
    (args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary))
if not passed or not restored:
    raise SystemExit(1)
