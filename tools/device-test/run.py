#!/usr/bin/env python3
"""Real-device acceptance runner for the debug application only.

It installs debug APKs, runs AndroidJUnitRunner, captures structured artifacts,
and optionally guides a physical-stylus session. It never records video.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import re


ROOT = Path(__file__).resolve().parents[2]
APP_PACKAGE = "com.lavacrafter.notes.debug"
TEST_PACKAGE = f"{APP_PACKAGE}.test"
RUNNER = "androidx.test.runner.AndroidJUnitRunner"
APP_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
TEST_APK = ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"


def command(adb: str, serial: str, *args: str, check: bool = True, text: bool = True):
    return subprocess.run(
        [adb, "-s", serial, *args],
        cwd=ROOT,
        check=check,
        text=text,
        capture_output=True,
    )


def select_serial(adb: str, requested: str | None) -> str:
    if requested:
        state = command(adb, requested, "get-state").stdout.strip()
        if state != "device":
            raise RuntimeError(f"Device {requested} is not ready: {state}")
        return requested
    output = subprocess.run([adb, "devices"], check=True, text=True, capture_output=True).stdout
    devices = [line.split()[0] for line in output.splitlines()[1:] if line.rstrip().endswith("\tdevice")]
    if len(devices) != 1:
        raise RuntimeError(f"Expected exactly one connected device, found {devices}")
    return devices[0]


def capture_text(adb: str, serial: str, output: Path, *args: str) -> None:
    result = command(adb, serial, *args, check=False)
    output.write_text(result.stdout + result.stderr, encoding="utf-8")


def device_metadata(adb: str, serial: str) -> dict[str, str]:
    props = {
        "serial": serial,
        "manufacturer": ["shell", "getprop", "ro.product.manufacturer"],
        "model": ["shell", "getprop", "ro.product.model"],
        "device": ["shell", "getprop", "ro.product.device"],
        "androidRelease": ["shell", "getprop", "ro.build.version.release"],
        "sdk": ["shell", "getprop", "ro.build.version.sdk"],
        "buildFingerprint": ["shell", "getprop", "ro.build.fingerprint"],
        "wmSize": ["shell", "wm", "size"],
        "wmDensity": ["shell", "wm", "density"],
    }
    return {
        key: value if isinstance(value, str) else command(adb, serial, *value, check=False).stdout.strip()
        for key, value in props.items()
    }


def resolve_uid(adb: str, serial: str) -> str | None:
    packages = command(
        adb, serial, "shell", "cmd", "package", "list", "packages", "--user", "0", "-U", APP_PACKAGE,
        check=False,
    ).stdout
    for token in packages.replace("\r", "").split():
        if token.startswith("uid:"):
            return token.split(":", 1)[1]
    result = command(adb, serial, "shell", "dumpsys", "package", APP_PACKAGE, check=False).stdout
    for line in result.splitlines():
        if "userId=" in line:
            return line.split("userId=", 1)[1].split()[0]
        if "appId=" in line:
            return line.split("appId=", 1)[1].split()[0]
    return None


def install_debug_apks(adb: str, serial: str) -> None:
    for apk in (APP_APK, TEST_APK):
        if not apk.is_file():
            raise FileNotFoundError(f"Missing APK: {apk}")
        result = command(adb, serial, "install", "-r", "-t", str(apk), check=False)
        if result.returncode != 0 or "Success" not in result.stdout:
            raise RuntimeError(f"Failed to install {apk.name}:\n{result.stdout}{result.stderr}")


def prepare_device(adb: str, serial: str) -> None:
    """Keep Compose activities visible during unattended real-device runs."""
    command(adb, serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", check=False)
    command(adb, serial, "shell", "wm", "dismiss-keyguard", check=False)
    command(adb, serial, "shell", "input", "keyevent", "82", check=False)
    command(adb, serial, "shell", "svc", "power", "stayon", "true", check=False)


def instrumentation_args(run_id: str, suite: str, extra_args: dict[str, str] | None = None) -> list[str]:
    args = ["-e", "runId", run_id]
    for key, value in (extra_args or {}).items():
        args += ["-e", key, value]
    suite_packages = {
        "workspace": "com.lavacrafter.notes.workspace",
        "home": "com.lavacrafter.notes",
        "data": "com.lavacrafter.notes.data",
    }
    smoke_classes = ",".join((
        "com.lavacrafter.notes.HomeComposeUiTest",
        "com.lavacrafter.notes.SettingsComposeUiTest",
        "com.lavacrafter.notes.ui.toolbar.FloatingNoteToolbarComposeUiTest",
        "com.lavacrafter.notes.workspace.ui.WorkspaceChromeHostComposeUiTest",
        "com.lavacrafter.notes.workspace.ui.WorkspaceTabBarComposeUiTest",
        "com.lavacrafter.notes.automation.MainActivityReadingE2eTest",
        "com.lavacrafter.notes.data.PdfImportDeviceIntegrationTest",
        "com.lavacrafter.notes.automation.DeviceFixtureSmokeTest",
    ))
    if suite == "smoke":
        args += ["-e", "class", smoke_classes]
    elif suite in suite_packages:
        args += ["-e", "package", suite_packages[suite]]
    elif suite != "all":
        args += ["-e", "class", suite]
    return args


def run_instrumentation(
    adb: str,
    serial: str,
    run_id: str,
    suite: str,
    output: Path,
    extra_args: dict[str, str] | None = None,
) -> bool:
    args = [
        "shell", "am", "instrument", "-w", "-r",
        *instrumentation_args(run_id, suite, extra_args),
        f"{TEST_PACKAGE}/{RUNNER}",
    ]
    result = command(adb, serial, *args, check=False)
    transcript = result.stdout + result.stderr
    output.write_text(transcript, encoding="utf-8")
    failed_markers = ("FAILURES!!!", "INSTRUMENTATION_FAILED", "shortMsg=Process crashed")
    return result.returncode == 0 and not any(marker in transcript for marker in failed_markers)


def run_cold_start_suite(
    adb: str,
    serial: str,
    run_id: str,
    artifacts: Path,
    prepare_class: str,
    assert_class: str,
    assert_argument: str,
) -> bool:
    prepare = run_instrumentation(
        adb,
        serial,
        run_id,
        prepare_class,
        artifacts / "recovery-prepare.txt",
    )
    if not prepare:
        return False
    command(adb, serial, "shell", "am", "force-stop", APP_PACKAGE, check=False)
    return run_instrumentation(
        adb,
        serial,
        run_id,
        assert_class,
        artifacts / "instrumentation.txt",
        {assert_argument: "true"},
    )


def collect_run_as_artifacts(adb: str, serial: str, artifacts: Path) -> None:
    events = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "cat", "files/test-artifacts/events.jsonl", check=False,
    )
    if events.returncode == 0 and events.stdout:
        (artifacts / "events.jsonl").write_text(events.stdout, encoding="utf-8")
    archive = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "tar", "-cf", "-", "files/test-artifacts", check=False, text=False,
    )
    if archive.returncode == 0 and archive.stdout:
        (artifacts / "app-test-artifacts.tar").write_bytes(archive.stdout)
    database = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "cat", "databases/lava_note_database", check=False, text=False,
    )
    if database.returncode == 0 and database.stdout:
        (artifacts / "lava_note_database.sqlite").write_bytes(database.stdout)


def tap_text(adb: str, serial: str, text: str, timeout_seconds: float = 15) -> bool:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        dump = command(adb, serial, "exec-out", "uiautomator", "dump", "/dev/tty", check=False)
        try:
            root = ET.fromstring(dump.stdout)
        except ET.ParseError:
            time.sleep(0.25)
            continue
        for node in root.iter("node"):
            if node.attrib.get("text") != text:
                continue
            bounds = re.fullmatch(r"\[(\d+),(\d+)]\[(\d+),(\d+)]", node.attrib.get("bounds", ""))
            if bounds is None:
                continue
            left, top, right, bottom = map(int, bounds.groups())
            command(adb, serial, "shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2), check=False)
            return True
        time.sleep(0.25)
    return False


def guided_session(adb: str, serial: str, artifacts: Path, log_file: Path) -> None:
    command(
        adb, serial, "shell", "monkey", "-p", APP_PACKAGE,
        "-c", "android.intent.category.LAUNCHER", "1", check=False,
    )
    if not tap_text(adb, serial, "Physical stylus guided note"):
        raise RuntimeError("Unable to open the prepared physical stylus note through UiAutomator")
    print("\n[人工步骤] 已自动打开测试笔记。请使用 S Pen 连续快速书写 20 笔。")
    print("观察是否闪白、消失或重复；完成后回到此终端按 Enter。")
    input()
    answer = input("是否看到笔迹闪白或短暂消失？ [n/once/many]: ").strip() or "unknown"
    log_text = log_file.read_text(encoding="utf-8", errors="replace") if log_file.exists() else ""
    (artifacts / "guided-result.json").write_text(
        json.dumps({
            "physicalStylusVisualResult": answer,
            "finishedStrokeCommitLogCount": log_text.count("commitAndDrainFinishedSdkStrokes"),
            "historyTimeoutRepairLogCount": log_text.count("finished-stroke-history-timeout-repair"),
        }, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial")
    parser.add_argument("--suite", default="smoke")
    parser.add_argument("--artifacts")
    parser.add_argument("--guided-stylus", action="store_true")
    parser.add_argument("--screenshot-on-failure", action="store_true")
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    if shutil.which(args.adb) is None:
        raise RuntimeError(f"ADB executable not found: {args.adb}")
    serial = select_serial(args.adb, args.serial)
    run_id = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    artifacts = Path(args.artifacts) if args.artifacts else ROOT / "build/test-artifacts" / run_id
    artifacts.mkdir(parents=True, exist_ok=True)
    (artifacts / "dumpsys").mkdir(exist_ok=True)
    (artifacts / "device.json").write_text(
        json.dumps(device_metadata(args.adb, serial), ensure_ascii=False, indent=2), encoding="utf-8"
    )

    install_debug_apks(args.adb, serial)
    prepare_device(args.adb, serial)
    command(args.adb, serial, "shell", "pm", "clear", APP_PACKAGE, check=False)
    command(args.adb, serial, "logcat", "-c", check=False)
    uid = resolve_uid(args.adb, serial)
    log_file = (artifacts / "logcat.txt").open("w", encoding="utf-8")
    log_command = [args.adb, "-s", serial, "logcat", "-v", "threadtime"]
    if uid:
        log_command += [f"--uid={uid}"]
    log_process = subprocess.Popen(log_command, cwd=ROOT, text=True, stdout=log_file, stderr=subprocess.STDOUT)
    started = time.monotonic()
    passed = False
    try:
        requested_suite = (
            "com.lavacrafter.notes.automation.DeviceFixtureGuidedStylusPrepareTest"
            if args.guided_stylus else args.suite
        )
        cold_start_suites = {
            "recovery": (
                "com.lavacrafter.notes.automation.WorkspaceRecoveryPrepareTest",
                "com.lavacrafter.notes.automation.MainActivityWorkspaceRecoveryE2eTest",
                "recoveryAssert",
            ),
            "recovery-trash": (
                "com.lavacrafter.notes.automation.TrashWorkspacePrepareTest",
                "com.lavacrafter.notes.automation.MainActivityTrashWorkspaceE2eTest",
                "trashAssert",
            ),
        }
        passed = (
            run_cold_start_suite(args.adb, serial, run_id, artifacts, *cold_start_suites[args.suite])
            if args.suite in cold_start_suites and not args.guided_stylus
            else run_instrumentation(args.adb, serial, run_id, requested_suite, artifacts / "instrumentation.txt")
        )
        if args.guided_stylus:
            guided_session(args.adb, serial, artifacts, artifacts / "logcat.txt")
    finally:
        for name, adb_args in {
            "activity.txt": ("shell", "dumpsys", "activity", "activities"),
            "window.txt": ("shell", "dumpsys", "window", "windows"),
            "display.txt": ("shell", "dumpsys", "display"),
            "gfxinfo.txt": ("shell", "dumpsys", "gfxinfo", APP_PACKAGE),
            "meminfo.txt": ("shell", "dumpsys", "meminfo", APP_PACKAGE),
        }.items():
            capture_text(args.adb, serial, artifacts / "dumpsys" / name, *adb_args)
        collect_run_as_artifacts(args.adb, serial, artifacts)
        if not passed and args.screenshot_on_failure:
            screenshot = command(args.adb, serial, "exec-out", "screencap", "-p", check=False, text=False)
            if screenshot.returncode == 0:
                (artifacts / "failure.png").write_bytes(screenshot.stdout)
        log_process.terminate()
        try:
            log_process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            log_process.kill()
        log_file.close()

    instrumentation = (artifacts / "instrumentation.txt").read_text(encoding="utf-8", errors="replace")
    logcat = (artifacts / "logcat.txt").read_text(encoding="utf-8", errors="replace")
    report = {
        "runId": run_id,
        "serial": serial,
        "suite": args.suite,
        "passed": passed,
        "durationSeconds": round(time.monotonic() - started, 3),
        "videoRecorded": False,
        "failureCount": instrumentation.count("INSTRUMENTATION_STATUS_CODE: -2"),
        "hasCrash": (
            "Process crashed" in instrumentation
            or "FATAL EXCEPTION" in instrumentation
            or "FATAL EXCEPTION" in logcat
        ),
        "anrCount": logcat.count(f"ANR in {APP_PACKAGE}"),
        "historyTimeoutRepairCount": logcat.count("finished-stroke-history-timeout-repair"),
        "sceneMismatchCount": logcat.count("CanvasScene") if "generation mismatch" in logcat else 0,
    }
    (artifacts / "report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"Artifacts: {artifacts}")
    return 0 if passed else 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"device-test failed: {error}", file=sys.stderr)
        raise SystemExit(2)
