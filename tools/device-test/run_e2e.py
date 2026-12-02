#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Runs androidTest classes on a real device and collects what each run leaves behind.

    tools/device-test/run_e2e.py MainActivityMathSplitPaneE2eTest
    tools/device-test/run_e2e.py --no-build A#prepare @force-stop A#verify
    tools/device-test/run_e2e.py :math :absent :recovery

Each argument is one step, run in order:

    Class[#method]   simple names are taken from com.lavacrafter.notes.automation
    !Class#method    a test whose expected outcome is the death of the app process
    @force-stop      stop the app (host process death between two tests)
    @uninstall-plugin / @install-plugin   remove or reinstall the debug math plugin
    @install-plugin=<apk>                 install another build of it (an A/B baseline)
    :group           a named list of steps (see GROUPS)

With --trace <perfetto text config>, every test step runs inside its own perfetto session (started just
before the step, stopped with SIGINT right after it) and the trace lands in <Step>/trace.pftrace. The
config needs `write_into_file: true`; tools/device-test/perfetto-pr8-contention.txtpb is one.

With --apks DIR, the app and test APKs installed are DIR/app-debug.apk and DIR/app-debug-androidTest.apk (an
A/B arm built from another commit, see tools/device-test/build_pr8_arms.sh) instead of this checkout's build.
DIR/SHA256SUMS, when present, must match them; the checksums go into results.json either way.

Each test step runs on its own, under a time limit, with the device kept awake in portrait and
its settings restored afterwards (the plugin is reinstalled if a run removed it). Per test step,
the artifacts directory gets:

    <Step>/instrument.txt  runner output         <Step>/logcat.txt  logcat of that run
    <Step>/e2e/...         files the test wrote under files/e2e/ (MathE2eDriver writes
                           failure-<test>.png/.txt/-semantics.txt there when a test fails)
    <Step>/timeout.png     screen, and a thread dump in logcat, when the time limit hit

plus results.json. The device is probed first, so a dropped (wireless) adb link fails fast.
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import threading
import time

spec = importlib.util.spec_from_file_location("device_run", Path(__file__).with_name("run.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)

DEFAULT_PACKAGE = "com.lavacrafter.notes.automation"
PLUGIN_PACKAGE = "com.lavacrafter.math.plugin.debug"
PLUGIN_ROOT = runner.ROOT.parent / "lava_math_plugin"
PLUGIN_APK = PLUGIN_ROOT / "app/build/outputs/apk/debug/app-debug.apk"
N = "com.lavacrafter.notes."
GROUPS = {
    # Math device tests that need the plugin (the C2 joint group plus the C3/C4 production tests).
    "math": [N + f"math.{c}" for c in (
        "MathConstructionSolveDeviceTest", "MathEditorSelectionSyncDeviceTest", "MathExactConstraintsDeviceTest",
        "MathExactGeometryDeviceTest", "MathExactLabelsScreenDeviceTest", "MathExactSixExamplesDeviceTest",
        "MathFunctionAnalysisDeviceTest", "MathFunctionHoleExportDeviceTest", "MathAdaptiveSamplingDeviceTest", "MathCurveDeviceTest", "MathCurveExportDeviceTest", "MathDerivativeDeviceTest", "MathPluginRobustnessDeviceTest", "MathExactSolutionDeviceTest",
        "MathFunctionColdExportDeviceTest", "MathFunctionInputDeviceTest", "MathInputClientDeviceTest",
        "MathLiveFunctionDeviceTest", "MathMigrationBaselineDeviceTest", "MathNumericEditorDeviceTest",
        "MathPageNavigationDeviceTest", "MathPaperDeviceIntegrationTest")] +
        [N + f"pluginpoc.{c}" for c in (
            "MathPluginComputeDeviceTest", "MathPluginExactDeviceTest", "MathPluginPocDeviceTest", "MathPluginRenderingDeviceTest")] +
        [N + f"automation.{c}" for c in ("MainActivityMathEmbedSelectionE2eTest", "MainActivityMathExactCanvasE2eTest")] +
        [":c3", ":c4", ":p6", ":p7"],
    "c3": [f"MainActivityMath{c}E2eTest" for c in (
        "ProductionEntry", "EmbedProduction", "SplitPane", "UndoRedo", "Lifecycle", "DataLifecycle", "HighFrequency")],
    "c4": ["MainActivityMathInputE2eTest"],
    "p6": ["MainActivityMathFunctionHoleE2eTest"],
    "p7": ["MainActivityMathPiecewiseE2eTest", "MainActivityNotePageMathE2eTest", "MainActivityMathCoordinatesE2eTest",
           "MainActivityMathCurveE2eTest", "MainActivityMathUndefinedE2eTest",
           "MainActivityMathDerivativeE2eTest", "MainActivityMathViewportPerformanceE2eTest", "MainActivityMathComplexFunctionE2eTest",
           "MainActivityMathExactSolutionE2eTest"],
    # Without the plugin installed; it is reinstalled afterwards.
    "absent": ["@uninstall-plugin"] + [N + c for c in (
        "pluginpoc.MathPluginAbsentDeviceTest", "math.MathFunctionOfflineDeviceTest", "math.MathNumericEditorOfflineDeviceTest",
        "math.MathFunctionExportOfflineDeviceTest", "math.MathConstructionOfflineDeviceTest",
        "automation.MainActivityMathPluginAbsentE2eTest")] + ["@install-plugin"],
    # The app process dies inside a document commit, then a new process recovers.
    "recovery": [f"!{N}pluginpoc.PluginDocumentRecoveryDeviceTest#killBeforeCommit",
                 f"{N}pluginpoc.PluginDocumentRecoveryDeviceTest#verifyBeforeCommit",
                 f"!{N}pluginpoc.PluginDocumentRecoveryDeviceTest#killAfterCommit",
                 f"{N}pluginpoc.PluginDocumentRecoveryDeviceTest#verifyAfterCommit",
                 "!MainActivityMathProcessDeathE2eTest#killWhileSaving",
                 "MainActivityMathProcessDeathE2eTest#reopenAfterProcessDeath"],
}
REMOTE_E2E = f"/sdcard/Android/data/{runner.APP_PACKAGE}/files/e2e"
# Frames from the framework and libraries add nothing when reading why a test failed.
NOISE_FRAME = re.compile(r"^\s+at (androidx\.|org\.junit\.|java\.|android\.|kotlin\.|kotlinx\.|dalvik\.|com\.android\.)")


def qualify(test: str) -> str:
    """`Name` or `Name#method` gets the automation package unless already qualified."""
    name = test.split("#", 1)[0]
    return test if "." in name else f"{DEFAULT_PACKAGE}.{test}"


def expand(steps: list[str], seen: tuple[str, ...] = ()) -> list[str]:
    """Named groups replaced by their steps (recursively); test names qualified."""
    out = []
    for step in steps:
        if step.startswith(":"):
            name = step[1:]
            if name not in GROUPS or name in seen:
                raise SystemExit(f"unknown or recursive group {step}")
            out += expand(GROUPS[name], seen + (name,))
        elif step.startswith("@"):
            out.append(step)
        elif step.startswith("!"):
            out.append("!" + qualify(step[1:]))
        else:
            out.append(qualify(step))
    return out


def summarize(transcript: str) -> tuple[bool, str]:
    """(passed, short text): the OK line, or the failures without framework frames."""
    ok = re.search(r"^OK \(.*\)$", transcript, re.MULTILINE)
    if ok and "FAILURES!!!" not in transcript:
        return True, ok.group(0)
    start = transcript.find("There w")
    body = transcript[start:] if start >= 0 else transcript[-3000:]
    lines = [line for line in body.splitlines() if not NOISE_FRAME.match(line)]
    return False, "\n".join(lines[:60]).strip() or "(no runner output)"


def responsive(adb: str, serial: str, timeout: float = 15) -> bool:
    try:
        return runner.command(adb, serial, "shell", "echo", "ok", check=False, timeout=timeout).stdout.strip() == "ok"
    except subprocess.TimeoutExpired:
        return False


def default_serial(adb: str) -> str:
    serial = os.environ.get("ANDROID_SERIAL")
    if serial:
        return serial
    listed = subprocess.run([adb, "devices"], capture_output=True, text=True, timeout=15).stdout.splitlines()[1:]
    devices = [line.split()[0] for line in listed if line.strip().endswith("device")]
    if len(devices) != 1:
        raise SystemExit(f"pass --serial: adb lists {len(devices)} devices")
    return devices[0]


def build_plugin_only() -> None:
    subprocess.run(["./gradlew", "-q", ":app:assembleDebug"], cwd=PLUGIN_ROOT, check=True)


def build(plugin: bool) -> None:
    """Builds without a device, so a missing device never stalls inside Gradle's installer."""
    subprocess.run(["./gradlew", "-q", ":app:assembleDebug", ":app:assembleDebugAndroidTest"], cwd=runner.ROOT, check=True)
    if plugin:
        subprocess.run(["./gradlew", "-q", ":app:assembleDebug"], cwd=PLUGIN_ROOT, check=True)


def plugin_installed(adb: str, serial: str) -> bool:
    listed = runner.command(adb, serial, "shell", "pm", "list", "packages", "--user", "0", PLUGIN_PACKAGE, check=False, timeout=30).stdout
    return f"package:{PLUGIN_PACKAGE}" in listed.split()


def install_plugin(adb: str, serial: str, apk: Path = PLUGIN_APK) -> None:
    result = runner.command(adb, serial, "install", "-r", "-t", str(apk), check=False, timeout=300)
    if result.returncode != 0 or "Success" not in result.stdout:
        raise RuntimeError(f"install {apk} failed:\n{result.stdout}{result.stderr}")


def run_action(adb: str, serial: str, step: str) -> dict:
    started = time.monotonic()
    if step == "@force-stop":
        ok = runner.command(adb, serial, "shell", "am", "force-stop", runner.APP_PACKAGE, check=False, timeout=30).returncode == 0
    elif step == "@uninstall-plugin":
        runner.command(adb, serial, "uninstall", PLUGIN_PACKAGE, check=False, timeout=120)
        ok = not plugin_installed(adb, serial)
    elif step == "@install-plugin" or step.startswith("@install-plugin="):
        apk = Path(step.split("=", 1)[1]).expanduser() if "=" in step else PLUGIN_APK
        install_plugin(adb, serial, apk)
        ok = plugin_installed(adb, serial)
    else:
        raise SystemExit(f"unknown step {step}")
    return {"test": step, "passed": ok, "timedOut": False, "seconds": round(time.monotonic() - started, 1),
            "summary": "" if ok else f"{step} failed", "crashLines": [], "files": []}


APK_NAMES = ("app-debug.apk", "app-debug-androidTest.apk")


def arm_apks(directory: Path) -> dict[str, str]:
    """{path: sha256} of an arm's two APKs; refuses an arm whose SHA256SUMS does not match them."""
    out = {}
    listed = {}
    sums = directory / "SHA256SUMS"
    if sums.is_file():
        for line in sums.read_text(encoding="utf-8").splitlines():
            digest, _, name = line.strip().partition("  ")
            listed[name] = digest
    for name in APK_NAMES:
        path = directory / name
        if not path.is_file():
            raise SystemExit(f"{path}: missing")
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if listed and listed.get(name) != digest:
            raise SystemExit(f"{path}: sha256 {digest} is not the one in {sums}")
        out[str(path)] = digest
    return out


def install(adb: str, serial: str, apks=(runner.APP_APK, runner.TEST_APK)) -> None:
    for apk in apks:
        result = runner.command(adb, serial, "install", "-r", "-t", str(apk), check=False, timeout=300)
        if result.returncode != 0 or "Success" not in result.stdout:
            raise RuntimeError(f"install {apk.name} failed:\n{result.stdout}{result.stderr}")


TRACE_DIR = "/data/misc/perfetto-traces"


def adb_with_input(adb: str, serial: str, *args: str, text_input: str, timeout: float) -> subprocess.CompletedProcess:
    """runner.command with stdin (perfetto reads its config there); same Release guard."""
    runner.require_not_release([adb, "-s", serial, *args])
    return subprocess.run([adb, "-s", serial, *args], input=text_input, capture_output=True, text=True,
                          timeout=timeout, check=False, cwd=runner.ROOT)


def start_trace(adb: str, serial: str, config: str, name: str) -> tuple[int, str]:
    """One background perfetto session writing to TRACE_DIR/<name>.pftrace; returns (pid, device path)."""
    path = f"{TRACE_DIR}/{name}.pftrace"
    result = adb_with_input(adb, serial, "shell", "perfetto", "--background-wait", "--txt", "-c", "-", "-o", path,
                            text_input=config, timeout=30)
    pids = [line.strip() for line in result.stdout.splitlines() if line.strip().isdigit()]
    if result.returncode == 0 and pids:
        return int(pids[-1]), path
    if result.returncode == 0:
        # Started, but no PID to stop it by: stop it by its output file now, or it keeps tracing (up to the
        # config's duration) over the next steps. pkill -f matches only a command line naming that file.
        runner.command(adb, serial, "shell", "pkill", "-2", "-f", path, check=False, timeout=10)
        runner.command(adb, serial, "shell", "rm", "-f", path, check=False, timeout=10)
    raise RuntimeError(f"perfetto did not start: {(result.stdout + result.stderr)[-400:]}")


def abandon_trace(adb: str, serial: str, path: str) -> None:
    """Best effort, for a step that raised: stop our session by its output file and remove the file."""
    for command in (("pkill", "-2", "-f", path), ("rm", "-f", path)):
        try:
            runner.command(adb, serial, "shell", *command, check=False, timeout=10)
        except Exception as error:  # the device may be gone; the step's own error is what gets raised
            print(f"  trace cleanup failed ({' '.join(command[:1])}: {error})", flush=True)


def stop_trace(adb: str, serial: str, pid: int, path: str, local: Path) -> str:
    """SIGINT our own session (only if its cmdline names our file), wait for it, pull, check, remove."""
    alive = lambda: runner.command(adb, serial, "shell", "ls", f"/proc/{pid}", check=False, timeout=10).returncode == 0
    if alive():
        cmdline = runner.command(adb, serial, "shell", "cat", f"/proc/{pid}/cmdline", check=False, timeout=10).stdout
        if path not in cmdline.replace("\x00", " "):
            raise RuntimeError(f"pid {pid} is not our perfetto session; not signalling it")
        runner.command(adb, serial, "shell", "kill", "-2", str(pid), check=True, timeout=10)
        deadline = time.monotonic() + 60
        while alive():
            if time.monotonic() > deadline:
                raise TimeoutError("perfetto did not stop within 60 s of SIGINT")
            time.sleep(0.5)
    runner.command(adb, serial, "pull", path, str(local), check=True, timeout=600)
    remote = runner.command(adb, serial, "shell", "sha256sum", path, check=True, timeout=60).stdout.split()
    if not remote:
        raise RuntimeError("sha256sum printed nothing for the device trace")
    try:
        digest = hashlib.sha256(local.read_bytes()).hexdigest()
    except OSError as error:
        raise RuntimeError(f"cannot read the pulled trace: {error}") from error
    if digest != remote[0]:
        raise RuntimeError("pulled trace differs from the device file")
    runner.command(adb, serial, "shell", "rm", path, check=False, timeout=30)
    return digest


def collect(action, fallback):
    try:
        return action()
    except subprocess.TimeoutExpired:
        print("  (adb timed out while collecting evidence)", flush=True)
        return fallback


def expected_death(transcript: str) -> bool:
    return "Process crashed" in transcript


def run_class(adb: str, serial: str, test: str, out: Path, run_id: str, timeout: float, expect_death: bool = False) -> dict:
    out.mkdir(parents=True, exist_ok=True)
    collect(lambda: runner.command(adb, serial, "shell", "rm", "-rf", REMOTE_E2E, check=False, timeout=60), None)
    collect(lambda: runner.command(adb, serial, "logcat", "-c", check=False, timeout=60), None)
    args = ["shell", "am", "instrument", "-w", "-e", "runId", run_id, "-e", "class", test,
            f"{runner.TEST_PACKAGE}/{runner.RUNNER}"]
    started = time.monotonic()
    timed_out = False
    try:
        result = runner.command(adb, serial, *args, check=False, timeout=timeout)
        transcript = result.stdout + result.stderr
    except subprocess.TimeoutExpired as expired:
        timed_out = True
        partial = expired.stdout or b""
        transcript = (partial.decode(errors="replace") if isinstance(partial, bytes) else partial) + \
            f"\n[run_e2e] timed out after {timeout:.0f}s\n"
        capture_hang(adb, serial, out)
    (out / "instrument.txt").write_text(transcript, encoding="utf-8")
    # Collecting evidence never fails a run: a slow (wireless) adb only leaves that file out.
    # Logcat can hold bytes that are not UTF-8 (other apps' output); read it as bytes and replace them.
    logcat_text = collect(lambda: subprocess.run([adb, "-s", serial, "logcat", "-d"], capture_output=True,
                                                 timeout=120).stdout.decode("utf-8", errors="replace"), "")
    (out / "logcat.txt").write_text(logcat_text, encoding="utf-8")
    collect(lambda: runner.command(adb, serial, "pull", REMOTE_E2E, str(out), check=False, timeout=180), None)
    passed, summary = summarize(transcript)
    if expect_death:
        passed, summary = expected_death(transcript), ("app process died as expected" if expected_death(transcript) else summary)
    crash = [line for line in logcat_text.splitlines() if "FATAL EXCEPTION" in line or "ANR in" in line]
    files = sorted(str(p.relative_to(out)) for p in (out / "e2e").rglob("*") if p.is_file()) if (out / "e2e").is_dir() else []
    return {"test": test, "passed": passed and not timed_out, "timedOut": timed_out,
            "seconds": round(time.monotonic() - started, 1), "summary": summary, "crashLines": crash[:10], "files": files}


def capture_hang(adb: str, serial: str, out: Path) -> None:
    """What the screen and the app's threads look like when a run never finishes."""
    with (out / "timeout.png").open("wb") as image:
        subprocess.run([adb, "-s", serial, "exec-out", "screencap", "-p"], stdout=image, timeout=60, check=False)
    pid = runner.command(adb, serial, "shell", "pidof", runner.APP_PACKAGE, check=False, timeout=30).stdout.strip()
    if pid:
        runner.command(adb, serial, "shell", "kill", "-3", pid, check=False, timeout=30)
        time.sleep(3)
    runner.command(adb, serial, "shell", "am", "force-stop", runner.APP_PACKAGE, check=False, timeout=30)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("steps", nargs="+", help="tests, @actions and :groups, in order (see above)")
    parser.add_argument("--serial")
    parser.add_argument("--artifacts", type=Path)
    parser.add_argument("--no-build", action="store_true", help="install the APKs already built")
    parser.add_argument("--no-install", action="store_true", help="use the APKs already on the device")
    parser.add_argument("--timeout", type=float, default=600, help="seconds per class")
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    parser.add_argument("--no-device-settings", action="store_true",
                        help="change no device setting and send no wake key (some remote device labs drop the device on svc power)")
    parser.add_argument("--trace", type=Path, help="perfetto text config; each test step is traced into <Step>/trace.pftrace")
    parser.add_argument("--apks", type=Path, help="install DIR/app-debug.apk and DIR/app-debug-androidTest.apk instead of building")
    args = parser.parse_args()

    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    root = args.artifacts or runner.ROOT / "build/device-test" / stamp
    root.mkdir(parents=True, exist_ok=True)
    latest = runner.ROOT / "build/device-test/latest"
    if args.artifacts is None:
        latest.unlink(missing_ok=True)
        latest.symlink_to(root.name)

    steps = expand(args.steps)
    trace_config = args.trace.read_text(encoding="utf-8") if args.trace else None
    if trace_config is not None and "write_into_file: true" not in trace_config:
        raise SystemExit(f"{args.trace}: the config needs write_into_file: true (the session runs in the background)")
    adb, serial = args.adb, args.serial or default_serial(args.adb)
    apks = arm_apks(args.apks) if args.apks else None
    if apks is not None and args.no_install:
        raise SystemExit("--apks installs its APKs; drop --no-install")
    if not args.no_build and not args.no_install and apks is None:
        build(plugin="@install-plugin" in steps)
    elif apks is not None and "@install-plugin" in steps and not args.no_build:
        build_plugin_only()
    if not responsive(adb, serial):
        print(f"device {serial} does not answer adb shell; reconnect it (wireless debugging may need re-pairing)", file=sys.stderr)
        return 2
    if not args.no_install:
        install(adb, serial, [Path(path) for path in apks] if apks is not None else (runner.APP_APK, runner.TEST_APK))

    original = None if args.no_device_settings else runner.snapshot_device_settings(adb, serial)
    if original is not None:
        (root / "original-settings.json").write_text(json.dumps(original, indent=2), encoding="utf-8")
    stop = threading.Event()

    def awake():
        while not stop.wait(15):
            runner.command(adb, serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", check=False, timeout=15)

    results = []
    plugin_present = plugin_installed(adb, serial)
    try:
        if original is not None:
            runner.prepare_device(adb, serial, keep_screen_awake=True, orientation="portrait", settings=original)
            threading.Thread(target=awake, daemon=True).start()
        for index, step in enumerate(steps, 1):
            if step.startswith("@"):
                result = run_action(adb, serial, step)
                name = step
            else:
                test = step.removeprefix("!")
                name = f"{index:02d}-" + test.rsplit(".", 1)[-1].replace("#", "-")
                trace, trace_error = None, None
                if trace_config is not None:
                    try:
                        trace = start_trace(adb, serial, trace_config, f"run-e2e-{stamp}-{index:02d}")
                    except Exception as error:  # a trace never stops the steps that follow
                        trace_error = f"start: {error}"
                try:
                    result = run_class(adb, serial, test, root / name, f"e2e-{stamp}", args.timeout,
                                       expect_death=step.startswith("!"))
                except BaseException:
                    if trace is not None:
                        abandon_trace(adb, serial, trace[1])
                    raise
                if trace is not None:
                    try:
                        result["traceSha256"] = stop_trace(adb, serial, *trace, root / name / "trace.pftrace")
                        result["files"].append("trace.pftrace")
                    except Exception as error:  # a trace never stops the steps that follow
                        trace_error = f"stop: {error}"
                if trace_error is not None:
                    result["traceError"] = trace_error
                    print(f"  trace not recorded ({trace_error})", flush=True)
            results.append(result)
            print(f"{'PASS' if result['passed'] else 'FAIL'} {name} ({result['seconds']}s)", flush=True)
            if not result["passed"]:
                print(result["summary"])
            for line in result["crashLines"]:
                print("  logcat:", line)
            for file in result["files"]:
                print("  ", root / name / file)
    finally:
        stop.set()
        if plugin_present and not plugin_installed(adb, serial):
            install_plugin(adb, serial)
        restored = runner.restore_device_settings(adb, serial, original) if original is not None else None
        (root / "results.json").write_text(json.dumps({"results": results, "settingsRestored": restored, "apks": apks},
                                                      indent=2), encoding="utf-8")
    passed = sum(r["passed"] for r in results if not r["test"].startswith("@"))
    tests = sum(not r["test"].startswith("@") for r in results)
    print(f"{passed}/{tests} test steps passed; artifacts: {root}")
    return 0 if results and all(r["passed"] for r in results) else 1


if __name__ == "__main__":
    sys.exit(main())
