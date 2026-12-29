# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Runs instrumentation tests on two devices at once: run.py --serial <a> --peer-serial <b>.

A run is a sequence of phases. In each phase both devices start their test together, told by the
argument pairRole which of the two they are, and the next phase begins when both have finished. App
data is cleared once, before the first phase. Device settings and the data of Lava Connect are never
touched. Times are taken on this computer, so the two device clocks are never compared.
"""

from __future__ import annotations

from dataclasses import dataclass, field
import datetime as dt
import json
from pathlib import Path
import re
import shutil
import subprocess
import threading
import time
from typing import Callable

from release_guard import require_not_release
import run


@dataclass(frozen=True)
class Phase:
    name: str
    # Class or Class#method for each device; None leaves the device out of this phase.
    a: str | None
    b: str | None
    # Fails the phase unless the tests of both devices ran at the same time.
    must_overlap: bool = False


PAIR_SELF_TEST = "com.lavacrafter.notes.automation.PairSelfTest"
PAIR_SUITES: dict[str, tuple[Phase, ...]] = {
    "pair-selftest": (
        Phase("together", f"{PAIR_SELF_TEST}#roleA", f"{PAIR_SELF_TEST}#roleB", must_overlap=True),
        Phase("next-process", f"{PAIR_SELF_TEST}#secondPhase", f"{PAIR_SELF_TEST}#secondPhase"),
    ),
}

DEFAULT_TIMEOUT_MINUTES = 30.0
# For each device, after the phases: these also apply when the time of the run is used up.
STOP_SECONDS = 30.0
COLLECT_SECONDS = 120.0
SINGLE_DEVICE_OPTIONS = (
    "orientation", "refresh_rate", "iterations", "guided_stylus", "screenshot_on_failure",
    "measurement_retrieval_seconds", "scenarios", "upgrade_from_app_apk", "upgrade_from_test_apk",
)


def check_options(args, error: Callable[[str], None]) -> None:
    """Refuses options that do not fit a run on two devices, or a pair suite on one."""
    if not args.peer_serial:
        if args.suite in PAIR_SUITES:
            error(f"{args.suite} runs on two devices and needs --peer-serial")
        return
    if not args.serial:
        error("--peer-serial needs --serial for the other device")
    if args.suite not in PAIR_SUITES and not all(re.fullmatch(r"\w+(\.\w+)+(#\w+)?", name) for name in args.suite.split(",")):
        error(f"with --peer-serial, --suite is one of {', '.join(PAIR_SUITES)} or names test classes")
    for option in SINGLE_DEVICE_OPTIONS:
        if getattr(args, option) not in (None, False):
            error(f"--{option.replace('_', '-')} does not apply to a run on two devices")


def phases_of(suite: str) -> tuple[Phase, ...]:
    return PAIR_SUITES.get(suite) or (Phase("tests", suite, suite),)


@dataclass
class Device:
    role: str
    serial: str
    directory: Path
    metadata: dict[str, str] = field(default_factory=dict)
    identity: dict[str, str] = field(default_factory=dict)
    # Set once the data of an earlier run is gone, so what is on the device belongs to this run.
    cleared: bool = False
    timed_out: bool = False
    error: str | None = None
    logcat: subprocess.Popen | None = None
    instrumentation: subprocess.Popen | None = None
    # Of the current step: Ctrl-C reaches only the main thread, which passes it on to the device's thread.
    interrupted: threading.Event = field(default_factory=threading.Event)
    transcripts: list[str] = field(default_factory=list)

    def fail(self, step: str, error: Exception) -> None:
        self.error = self.error or f"{step}: {error.__class__.__name__}: {error}"

    def interrupt(self) -> None:
        self.interrupted.set()
        if self.instrumentation is not None:
            self.instrumentation.kill()


def on_both(devices: list[Device], step: str, seconds: float, work: Callable[[Device], None]) -> bool:
    """[work] for both devices at once, each within [seconds]; what fails on one does not stop the other."""
    results = {}
    for device in devices:
        device.interrupted = threading.Event()  # What is brought back after an interrupt still needs commands.

    def guarded(device: Device) -> None:
        results[device.role] = False
        try:
            with run.commands_within(seconds, device.interrupted):
                work(device)
            results[device.role] = True
        except subprocess.TimeoutExpired as error:
            device.timed_out = True
            device.fail(step, error)
        except Exception as error:
            device.fail(step, error)

    threads = [threading.Thread(target=guarded, args=(device,), name=f"device-{device.role}") for device in devices]
    try:
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
    except BaseException:
        for device in devices:
            device.interrupt()
        for thread in threads:
            if thread.is_alive():
                thread.join()
        raise
    return all(results.values())


def prepare(adb: str, device: Device, connect_apk: Path | None) -> None:
    device.metadata = run.device_metadata(adb, device.serial)
    (device.directory / "device.json").write_text(
        json.dumps(device.metadata, ensure_ascii=False, indent=2), encoding="utf-8")
    run.install_debug_apks(adb, device.serial)
    if connect_apk is not None:
        run.install_apk(adb, device.serial, connect_apk)
    run.command(adb, device.serial, "shell", "pm", "clear", run.APP_PACKAGE, check=False)
    device.cleared = True
    run.command(adb, device.serial, "logcat", "-c", check=False)
    uids = run.logcat_uid_option(adb, device.serial, run.APP_PACKAGE, run.CONNECT_DEBUG_PACKAGE)
    with (device.directory / "logcat.txt").open("w", encoding="utf-8") as output:
        device.logcat = subprocess.Popen(
            [adb, "-s", device.serial, "logcat", "-v", "threadtime", *uids],
            cwd=run.ROOT, stdout=output, stderr=subprocess.STDOUT,
        )


def run_test(adb: str, device: Device, run_id: str, phase: Phase, test: str, deadline: float, started: float) -> dict:
    """One test on one device, read while it runs, which is how this computer knows when it began and ended."""
    argv = [
        adb, "-s", device.serial, "shell", "am", "instrument", "-w", "-r",
        *run.instrumentation_args(run_id, test, {"pairRole": device.role}), f"{run.TEST_PACKAGE}/{run.RUNNER}",
    ]
    require_not_release(argv)
    result = {"test": test, "startSeconds": None, "endSeconds": None, "passed": False, "timedOut": False}
    process = subprocess.Popen(
        argv, cwd=run.ROOT, text=True, encoding="utf-8", errors="replace",
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
    )
    device.instrumentation = process
    if device.interrupted.is_set():
        process.kill()

    def stop() -> None:
        if process.poll() is None:
            result["timedOut"] = device.timed_out = True
            process.kill()

    timer = threading.Timer(max(deadline - time.monotonic(), 0), stop)
    timer.start()
    lines: list[str] = []
    status: list[str] = []  # What was printed since the last status code.
    try:
        with (device.directory / f"{phase.name}.txt").open("w", encoding="utf-8") as output:
            for line in process.stdout:
                now = round(time.monotonic() - started, 3)
                output.write(line)
                lines.append(line)
                status.append(line)
                if not line.startswith("INSTRUMENTATION_STATUS_CODE:"):
                    continue
                for code in run.instrumentation_status_codes("".join(status)):
                    if code == 1 and result["startSeconds"] is None:
                        result["startSeconds"] = now
                    elif code <= 0:
                        result["endSeconds"] = now
                status.clear()
            returncode = process.wait()
            if result["timedOut"]:
                output.write(f"\n{run.RUNNER_TIMEOUT_MARKER}: the time of the whole run was used up\n")
    finally:
        timer.cancel()
        if process.poll() is None:
            process.kill()
            process.wait()
        process.stdout.close()
        device.transcripts.append("".join(lines))
    result["passed"] = not result["timedOut"] and returncode == 0 and run.every_test_passed("".join(lines))
    return result


def overlap_seconds(a: dict | None, b: dict | None) -> float | None:
    """How long tests ran on both devices at once; None when a device had none that finished."""
    if a is None or b is None or None in (a["startSeconds"], a["endSeconds"], b["startSeconds"], b["endSeconds"]):
        return None
    return round(max(0.0, min(a["endSeconds"], b["endSeconds"]) - max(a["startSeconds"], b["startSeconds"])), 3)


def run_phase(
    adb: str, devices: list[Device], run_id: str, phase: Phase, record: dict, deadline: float, started: float,
) -> bool:
    def work(device: Device) -> None:
        record[device.role] = run_test(adb, device, run_id, phase, getattr(phase, device.role), deadline, started)

    record["ran"] = True
    taking_part = [device for device in devices if getattr(phase, device.role) is not None]
    completed = on_both(taking_part, f"phase {phase.name}", max(deadline - time.monotonic(), 0), work)
    record["overlapSeconds"] = overlap_seconds(record["a"], record["b"])
    record["passed"] = (
        completed and all(record[device.role]["passed"] for device in taking_part)
        and (not phase.must_overlap or bool(record["overlapSeconds"]))
    )
    return record["passed"]


def finish(adb: str, devices: list[Device]) -> None:
    """Brings back what each device has, however the run ended."""
    try:
        if any(device.timed_out for device in devices):
            # Killing adb leaves the test going on the device.
            on_both(devices, "stopping the app", STOP_SECONDS, lambda device: run.command(
                adb, device.serial, "shell", "am", "force-stop", run.APP_PACKAGE, check=False))
        on_both([device for device in devices if device.cleared], "artifact collection", COLLECT_SECONDS,
                lambda device: run.collect_run_as_artifacts(adb, device.serial, device.directory))
    finally:
        logs = [device.logcat for device in devices if device.logcat is not None]
        for log in logs:
            log.terminate()
        for log in logs:
            try:
                log.wait(timeout=5)
            except subprocess.TimeoutExpired:
                log.kill()
                log.wait()


def device_report(device: Device, phases: tuple[Phase, ...], records: list[dict]) -> dict:
    log = device.directory / "logcat.txt"
    logcat = log.read_text(encoding="utf-8", errors="replace") if log.is_file() else ""
    has_crash = "FATAL EXCEPTION" in logcat or any(
        marker in transcript for transcript in device.transcripts for marker in ("Process crashed", "FATAL EXCEPTION"))
    anr_count = logcat.count(f"ANR in {run.APP_PACKAGE}")
    own = [record[device.role] for phase, record in zip(phases, records) if getattr(phase, device.role) is not None]
    return {
        "serial": device.serial,
        **{key: device.metadata.get(key) for key in ("manufacturer", "model", "androidRelease", "sdk", "buildFingerprint")},
        "physicalDeviceSerial": device.identity.get("physicalDeviceSerial"),
        "passed": device.error is None and not has_crash and anr_count == 0 and all(result and result["passed"] for result in own),
        "failureCount": sum(map(run.instrumentation_failure_count, device.transcripts)),
        "hasCrash": has_crash,
        "anrCount": anr_count,
        "error": device.error,
    }


def run_pair(args) -> int:
    if shutil.which(args.adb) is None:
        raise RuntimeError(f"ADB executable not found: {args.adb}")
    connect_apk = Path(args.connect_apk) if args.connect_apk else None
    if connect_apk is not None:
        run.require_connect_apk(connect_apk)
    run_id = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    artifacts = Path(args.artifacts) if args.artifacts else run.ROOT / "build/test-artifacts" / run_id
    devices = [Device("a", args.serial, artifacts / "a"), Device("b", args.peer_serial, artifacts / "b")]
    for device in devices:
        device.directory.mkdir(parents=True, exist_ok=True)
    print(f"Artifacts: {artifacts}", flush=True)

    phases = phases_of(args.suite)
    records = [
        {"name": phase.name, "ran": False, "passed": False, "mustOverlap": phase.must_overlap,
         "overlapSeconds": None, "a": None, "b": None}
        for phase in phases
    ]
    timeout_minutes = args.timeout_minutes or DEFAULT_TIMEOUT_MINUTES
    started = time.monotonic()
    deadline = started + timeout_minutes * 60.0
    run_error: str | None = None

    def identify(device: Device) -> None:
        device.identity = run.snapshot_device_identity(args.adb, device.serial)

    try:
        ready = on_both(devices, "device identity", deadline - time.monotonic(), identify)
        if ready and devices[0].identity["physicalDeviceSerial"] == devices[1].identity["physicalDeviceSerial"]:
            # One device can be connected twice, for example over USB and over the network.
            raise RuntimeError(f"{args.serial} and {args.peer_serial} are the same device")
        if ready and on_both(devices, "preparation", max(deadline - time.monotonic(), 0),
                             lambda device: prepare(args.adb, device, connect_apk)):
            for phase, record in zip(phases, records):
                passed = run_phase(args.adb, devices, run_id, phase, record, deadline, started)
                print(f"Phase {phase.name}: {'passed' if passed else 'failed'}", flush=True)
                if not passed:
                    if record["overlapSeconds"] == 0 and record["a"]["passed"] and record["b"]["passed"]:
                        run_error = f"phase {phase.name}: the tests did not run on both devices at the same time"
                    break
    except Exception as error:
        run_error = f"{error.__class__.__name__}: {error}"
    finally:
        timed_out = any(device.timed_out for device in devices)
        finish(args.adb, devices)

    if timed_out:
        run_error = f"stopped after {timeout_minutes:g} minutes"
    reports = {device.role: device_report(device, phases, records) for device in devices}
    run_error = run_error or next(
        (f"device {role}: {report['error']}" for role, report in reports.items() if report["error"]), None)
    passed = run_error is None and all(record["passed"] for record in records) and all(
        report["passed"] for report in reports.values())
    (artifacts / "report.json").write_text(json.dumps({
        "kind": "pair",
        "pairReportVersion": 1,
        "runId": run_id,
        "suite": args.suite,
        "passed": passed,
        "error": run_error,
        "durationSeconds": round(time.monotonic() - started, 3),
        "timeoutMinutes": timeout_minutes,
        "timedOut": timed_out,
        "deviceSettingsChanged": False,
        "connectApk": {"path": str(connect_apk), "sha256": run._file_sha256(connect_apk)} if connect_apk else None,
        "phases": records,
        "devices": reports,
    }, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Artifacts: {artifacts}")
    return 0 if passed else 1
