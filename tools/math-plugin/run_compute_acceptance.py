# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Run the focused paired-APK compute suite on API24 and restore device settings."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
parser = argparse.ArgumentParser()
parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
parser.add_argument("--serial", required=True)
parser.add_argument("--output", type=Path, required=True)
parser.add_argument("--classes", default=",".join((
    "com.lavacrafter.notes.math.MathInputClientDeviceTest",
    "com.lavacrafter.notes.pluginpoc.MathPluginExactDeviceTest",
    "com.lavacrafter.notes.pluginpoc.MathPluginComputeDeviceTest",
    "com.lavacrafter.notes.pluginpoc.MathPluginPocDeviceTest",
)))
parser.add_argument("--expected-tests", type=int, default=19)
args = parser.parse_args()
host = Path(__file__).resolve().parents[2]
adb = [args.adb, "-s", args.serial]


def command(*arguments, **kwargs):
    return subprocess.run(adb + list(arguments), capture_output=True, text=True,
                          encoding="utf-8", errors="replace", **kwargs)


if command("shell", "getprop", "ro.build.version.sdk", check=True).stdout.strip() != "24":
    raise SystemExit("API24 required")
apks = [host / "app/build/outputs/apk/debug/app-debug.apk",
        host.parent / "lava_math_plugin/app/build/outputs/apk/debug/app-debug.apk",
        host / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"]
for apk in apks:
    if not apk.is_file():
        raise SystemExit(f"Build matching APKs first: {apk}")
args.output.mkdir(parents=True, exist_ok=True)
sys.path.insert(0, str(host / "tools/device-test"))
spec = importlib.util.spec_from_file_location("lava_device_runner", host / "tools/device-test/run.py")
runner = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = runner
spec.loader.exec_module(runner)
settings = runner.snapshot_device_settings(args.adb, args.serial)
ime = command("shell", "settings", "get", "secure", "show_ime_with_hard_keyboard", check=True).stdout.strip()
passed = restored = False
try:
    runner.prepare_device(args.adb, args.serial, keep_screen_awake=True, settings=settings)
    command("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "1", check=True)
    for apk in apks:
        command("install", "-r", "-t", str(apk), check=True)
    command("shell", "am", "force-stop", "com.lavacrafter.math.plugin.debug", check=True)
    result = command("shell", "am", "instrument", "-w", "-e", "class", args.classes,
                     "com.lavacrafter.notes.debug.test/androidx.test.runner.AndroidJUnitRunner", timeout=300)
    output = result.stdout + result.stderr
    (args.output / "tests.txt").write_text(output, encoding="utf-8")
    match = re.search(r"OK \((\d+) tests?\)", output)
    passed = result.returncode == 0 and match is not None and int(match.group(1)) == args.expected_tests
    if not passed:
        logs = command("logcat", "-d", "-t", "2500", "AndroidRuntime:E", "TestRunner:I", "System.err:W", "*:S")
        (args.output / "failure-logcat.txt").write_text(logs.stdout + logs.stderr, encoding="utf-8")
        print(output)
except subprocess.TimeoutExpired:
    command("shell", "am", "force-stop", "com.lavacrafter.notes.debug")
    raise
finally:
    restored = runner.restore_device_settings(args.adb, args.serial, settings)
    restore_ime = ["delete", "secure", "show_ime_with_hard_keyboard"] if ime == "null" else ["put", "secure", "show_ime_with_hard_keyboard", ime]
    ime_result = command("shell", "settings", *restore_ime)
    restored = restored and ime_result.returncode == 0 and command("shell", "settings", "get", "secure", "show_ime_with_hard_keyboard").stdout.strip() == ime
    summary = {"api": 24, "classes": args.classes, "passed": passed,
               "expectedTests": args.expected_tests, "settingsRestored": restored}
    (args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary))
if not passed or not restored:
    raise SystemExit(1)
