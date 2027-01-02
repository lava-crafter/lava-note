#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Real-device acceptance and release-like profile workload runner.

It installs debug APKs, runs AndroidJUnitRunner, captures structured artifacts,
and optionally guides a physical-stylus session. It never records video.
"""

from __future__ import annotations

import argparse
import copy
import datetime as dt
import hashlib
import json
import math
import os
from pathlib import Path
from contextlib import contextmanager
import shlex
import shutil
import statistics
import subprocess
import sys
import threading
import tempfile
import time
import xml.etree.ElementTree as ET
import re
import importlib.util

from release_guard import require_not_release


ROOT = Path(__file__).resolve().parents[2]


def _build_tool(name: str) -> Path:
    """The newest SDK build-tools copy of [name], from ANDROID_HOME, ANDROID_SDK_ROOT or local.properties."""
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    properties = ROOT / "local.properties"
    if not sdk and properties.is_file():
        match = re.search(r"^sdk\.dir=(.*)$", properties.read_text(encoding="utf-8"), re.M)
        sdk = match.group(1).strip() if match else None
    if not sdk:
        raise RuntimeError(f"no Android SDK to find {name} in: set ANDROID_HOME or sdk.dir")
    tools = sorted((Path(sdk) / "build-tools").glob(f"*/{name}"), key=lambda tool: [
        int(part) if part.isdigit() else -1 for part in tool.parent.name.replace("-", ".").split(".")
    ])
    if not tools:
        raise RuntimeError(f"no {name} under {sdk}/build-tools")
    return tools[-1]


def apk_package(apk: Path) -> str:
    """The package an APK installs as, read from its manifest."""
    result = subprocess.run(
        [str(_build_tool("aapt2")), "dump", "packagename", str(apk)],
        capture_output=True, text=True, timeout=120,
    )
    if result.returncode != 0 or not result.stdout.strip():
        raise RuntimeError(f"cannot read the package of {apk}:\n{result.stdout}{result.stderr}")
    return result.stdout.strip().splitlines()[-1].strip()


def _file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _load_profile_measurement(event: dict, iteration: int, root: Path | None):
    """Control journals reference existing raw artifacts, never embed another full copy."""
    if isinstance(event.get("measurement"), dict):
        return event["measurement"], None
    name, digest = event.get("measurementFile"), event.get("measurementSha256")
    if root is None or name != f"joint-measurement-{iteration}.json" or not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
        return None, "missing_or_invalid_measurement_reference"
    path = (root / name).resolve()
    if not path.is_relative_to(root.resolve()):
        return None, "measurement_reference_outside_artifacts"
    try:
        if _file_sha256(path) != digest:
            return None, "measurement_reference_hash_mismatch"
        measurement = json.loads(path.read_text(encoding="utf-8"))
        return (measurement, None) if isinstance(measurement, dict) else (None, "measurement_reference_not_object")
    except (OSError, ValueError):
        return None, "measurement_reference_unreadable"


DEBUG_APP_PACKAGE = "com.lavacrafter.notes.debug"
PROFILE_APP_PACKAGE = "com.lavacrafter.notes.profile"
# These are selected once per invocation before any device action. Keeping the active package
# module-level preserves the small command helpers while preventing profile metrics from being
# accidentally collected from an installed debug process.
APP_PACKAGE = DEBUG_APP_PACKAGE
TEST_PACKAGE = f"{DEBUG_APP_PACKAGE}.test"
# Installed next to the app when --connect-apk names its APK.
CONNECT_DEBUG_PACKAGE = "com.lavacrafter.connect.debug"
RUNNER = "androidx.test.runner.AndroidJUnitRunner"
# Set from --timeout-minutes; None lets an instrumentation run take as long as it takes.
INSTRUMENTATION_TIMEOUT_SECONDS: float | None = None
# Appended to instrumentation.txt when the runner stopped a run that took too long.
RUNNER_TIMEOUT_MARKER = "RUNNER_TIMEOUT"
# Output files of the instrumentation runs this process stopped for taking too long.
TIMED_OUT_RUNS: list[str] = []
DEBUG_APP_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
DEBUG_TEST_APK = ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
PROFILE_APP_APK = ROOT / "app/build/outputs/apk/profile/app-profile.apk"
PROFILE_SUITES = frozenset(("profile-baseline", "profile-performance", "profile-canvas-performance"))


def _measurement_contract():
    path = Path(__file__).with_name("canvas_measurement_contract.py")
    spec = importlib.util.spec_from_file_location("canvas_measurement_contract", path)
    if spec is None or spec.loader is None:
        raise ImportError(f"cannot load {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _profile_artifact_transport():
    path = Path(__file__).with_name("profile_artifact_transport.py")
    spec = importlib.util.spec_from_file_location("profile_artifact_transport", path)
    if spec is None or spec.loader is None:
        raise ImportError(f"cannot load {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module
APP_APK = DEBUG_APP_APK
TEST_APK = DEBUG_TEST_APK
PDF_PERFORMANCE_TEST_CLASSES = (
    "com.lavacrafter.notes.automation.PdfViewportPerformanceE2eTest",
    "com.lavacrafter.notes.ink.pdf.PdfTileRasterBenchmarkDeviceTest",
)
PDF_REGRESSION_TEST_CLASSES = (
    "com.lavacrafter.notes.ink.pdf.Pdfium203CompatibilityDeviceTest",
    "com.lavacrafter.notes.ink.pdf.PdfiumBackendDeviceIntegrationTest",
    "com.lavacrafter.notes.ink.pdf.PdfCoordinatorDeviceIntegrationTest",
    "com.lavacrafter.notes.ink.pdf.PdfStationaryConvergenceDeviceTest",
    "com.lavacrafter.notes.ink.pdf.PdfFastScrollTapStopConvergenceDeviceTest",
    "com.lavacrafter.notes.data.PdfImportDeviceIntegrationTest",
)

PDF_MOTION_REGRESSION_TEST_CLASSES = (
    "com.lavacrafter.notes.ink.pdf.PdfFastScrollTapStopConvergenceDeviceTest",
)
RENDER_MEMORY_TEST_CLASSES = (
    "com.lavacrafter.notes.ink.RenderMemoryAllocatorMultiPaneDeviceTest",
    "com.lavacrafter.notes.ink.RenderBitmapLifetimeDeviceTest",
)
PDF_PERFORMANCE_LOG_TAGS = (
    "PageBackgroundRenderer",
    "PdfRenderCoordinator",
)
TARGET_HIGH_ZOOM_SCALE = 6.75
MIN_ACCEPTED_HIGH_ZOOM_SCALE = 6.50
MAX_ACCEPTED_HIGH_ZOOM_SCALE = 7.00
SETTLED_OBSERVATION_MS = 15_000
OBSERVATION_EVENT_GRACE_MS = 250
REQUIRED_TILE_FIXTURES = frozenset(("TEXT_VECTOR", "SCAN_LIKE", "MIXED"))
REQUIRED_TILE_EDGES = frozenset((384, 512, 768, 1024))
ORIENTATION_CHOICES = ("portrait", "landscape")
ORIENTATION_ROTATIONS = {"portrait": "0", "landscape": "1"}
LANDSCAPE_TEST_CLASSES = (
    "com.lavacrafter.notes.HomeComposeUiTest",
    "com.lavacrafter.notes.HomeSidebarComposeUiTest",
    "com.lavacrafter.notes.FolderPaneComposeUiTest",
    "com.lavacrafter.notes.FolderDialogsComposeUiTest",
    "com.lavacrafter.notes.SettingsComposeUiTest",
    "com.lavacrafter.notes.canvas.ui.ColorSettingsPanelComposeUiTest",
    "com.lavacrafter.notes.workspace.ui.WorkspaceChromeHostComposeUiTest",
)
HOME_TEST_CLASSES = (
    "com.lavacrafter.notes.HomeComposeUiTest",
    "com.lavacrafter.notes.HomeSidebarComposeUiTest",
    "com.lavacrafter.notes.FolderPaneComposeUiTest",
    "com.lavacrafter.notes.FolderDialogsComposeUiTest",
)
PREPARE_TEST_CLASSES = (
    "com.lavacrafter.notes.automation.DeviceFixtureGuidedStylusPrepareTest",
    "com.lavacrafter.notes.automation.WorkspaceRecoveryPrepareTest",
    "com.lavacrafter.notes.automation.TrashWorkspacePrepareTest",
    "com.lavacrafter.notes.tasks.TaskEditorProcessRecoveryTest",
    "com.lavacrafter.notes.canvas.clipboard.ClipboardOriginalRestartPrepareTest",
    "com.lavacrafter.notes.canvas.clipboard.ClipboardOriginalRestartAssertTest",
    # Its two halves must run in separate processes: the storage-smoke suite does that.
    "com.lavacrafter.notes.automation.StorageSmokeRestartTest",
    # The same, through the task-reminders-cold suite.
    "com.lavacrafter.notes.tasks.TaskReminderColdDeviceTest",
    # The same, through the sync-state-restart suite: its prepare half leaves a transaction open.
    "com.lavacrafter.notes.data.sync.SyncStateRestartDeviceTest",
)
DEVICE_SETTING_SPECS = {
    "accelerometer_rotation": ("system", "accelerometer_rotation"),
    "user_rotation": ("system", "user_rotation"),
    "stay_on_while_plugged_in": ("global", "stay_on_while_plugged_in"),
    "screensaver_enabled": ("secure", "screensaver_enabled"),
    "screen_off_timeout": ("system", "screen_off_timeout"),
}
DEVICE_SETTING_NAMES = tuple(DEVICE_SETTING_SPECS)
STAY_ON_WHILE_PLUGGED_IN = "7"
SCREEN_SAVER_ENABLED = "0"
SCREEN_OFF_TIMEOUT = "1800000"
LOG_FIELD_RE = re.compile(r"(?P<key>[A-Za-z][A-Za-z0-9_]*)=(?P<value>\"[^\"]*\"|[^\s]+)")
SKIPPED_FRAMES_RE = re.compile(r"\bSkipped\s+(?P<count>\d+)\s+frames?\b", re.IGNORECASE)
JANKED_FRAMES_RE = re.compile(r"\bJanky frames:\s*(?P<count>\d+)", re.IGNORECASE)
TOTAL_FRAMES_RE = re.compile(r"\bTotal frames rendered:\s*(?P<count>\d+)", re.IGNORECASE)
PSS_TOTAL_RE = re.compile(r"\bTOTAL\s+PSS:?\s*(?P<value>[\d,]+)(?:\s*kB)?", re.IGNORECASE)
NATIVE_HEAP_RE = re.compile(r"^\s*Native Heap\s+(?P<value>[\d,]+)", re.IGNORECASE)


def empty_pdf_metrics() -> dict[str, dict[str, object]]:
    return {
        "demand": {
            "visibleTileCount": 0,
            "cachedVisibleTileCount": 0,
            "missingVisibleTileCount": 0,
            "guardTileCount": 0,
            "sampleCount": 0,
        },
        "convergence": {
            "timeToFirstNewHighMs": None,
            "timeToFirstHighMs": None,
            "timeTo50PercentHighMs": None,
            "timeTo80PercentHighMs": None,
            "timeTo100PercentHighMs": None,
            "settledDemandRevisionCount": 0,
            "completeDemandRevisionCount": 0,
            "incompleteDemandRevisionCount": 0,
            "allDemandRevisions": [],
            "demandRevisions": [],
            "representative": {"highZoomSettled": None},
        },
        "raster": {
            "rasterRequestCount": 0,
            "rasterCompletedCount": 0,
            "rasterCanceledBeforeStartCount": 0,
            "rasterFailedCount": 0,
            "rasterDurationP50Ms": None,
            "rasterDurationP95Ms": None,
            "rasterDurationMaxMs": None,
            "rasterBytes": 0,
            "rasterSampleCount": 0,
        },
        "draw": {
            "highTileDrawCount": 0,
            "drawCount": 0,
            "drawDurationP50Ms": None,
            "drawDurationP95Ms": None,
            "drawDurationMaxMs": None,
            "drawOver16Count": 0,
            "drawOver32Count": 0,
        },
        "cache": {
            "highCacheEntries": 0,
            "highCacheBytes": 0,
            "cacheHitCount": 0,
            "cacheMissCount": 0,
            "evictionCount": 0,
            "protectedEvictionAttemptCount": 0,
        },
        "frame": {
            "skippedFrames": 0,
            "gfxinfoJankyFrames": None,
            "gfxinfoTotalFrames": None,
            "crashCount": 0,
            "anrCount": 0,
        },
        "memory": {
            "meminfoTotalPssKb": None,
            "meminfoNativeHeapKb": None,
        },
    }


def _log_fields(line: str) -> dict[str, str]:
    fields: dict[str, str] = {}
    for match in LOG_FIELD_RE.finditer(line):
        value = match.group("value")
        fields[match.group("key")] = value[1:-1] if value.startswith('"') and value.endswith('"') else value
    return fields


def _float_field(fields: dict[str, str], *names: str) -> float | None:
    for name in names:
        value = fields.get(name)
        if value is None or value.lower() in {"null", "none", "nan"}:
            continue
        try:
            number = float(value)
        except (TypeError, ValueError):
            continue
        if math.isfinite(number):
            return number
    return None


def _int_field(fields: dict[str, str], *names: str) -> int | None:
    number = _float_field(fields, *names)
    return int(number) if number is not None else None


def _percentile(values: list[float], percentile: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    index = min(len(ordered) - 1, max(0, math.ceil(len(ordered) * percentile) - 1))
    return round(ordered[index], 3)


def _rounded(value: float | None) -> float | None:
    return round(value, 3) if value is not None else None


def parse_gfxinfo(text: str) -> dict[str, int | None]:
    """Parse the stable frame counters from dumpsys gfxinfo output."""
    janky = None
    total = None
    for line in text.splitlines():
        if janky is None:
            match = JANKED_FRAMES_RE.search(line)
            if match:
                janky = int(match.group("count"))
        if total is None:
            match = TOTAL_FRAMES_RE.search(line)
            if match:
                total = int(match.group("count"))
    return {"jankyFrames": janky, "totalFrames": total}


def parse_meminfo(text: str) -> dict[str, int | None]:
    """Parse PSS and native heap values without depending on localized labels."""
    total_pss = None
    native_heap = None
    for line in text.splitlines():
        if total_pss is None:
            match = PSS_TOTAL_RE.search(line)
            if match:
                total_pss = int(match.group("value").replace(",", ""))
        if native_heap is None:
            match = NATIVE_HEAP_RE.search(line)
            if match:
                native_heap = int(match.group("value").replace(",", ""))
    return {"totalPssKb": total_pss, "nativeHeapKb": native_heap}


def parse_process_cpu_percent(text: str, package_name: str) -> float | None:
    """Read the process percentage from a dumpsys cpuinfo snapshot, if present."""
    match = re.search(
        rf"^\s*\+?(\d+(?:\.\d+)?)%\s+\d+/{re.escape(package_name)}(?::\S+)?",
        text,
        re.MULTILINE,
    )
    return float(match.group(1)) if match else None


def current_commit() -> str | None:
    """Capture the local revision as provenance; a non-git checkout remains reportable."""
    try:
        result = subprocess.run(
            ["git", "-C", str(ROOT), "rev-parse", "HEAD"],
            check=False,
            text=True,
            capture_output=True,
        )
    except (OSError, TypeError):
        return None
    commit = result.stdout.strip()
    return commit if result.returncode == 0 and commit else None


def _revision_timestamp(fields: dict[str, str]) -> int | None:
    return _int_field(fields, "demandPublishedUptimeMs", "observedUptimeMs")


def _within_high_zoom_scale(value: float | None) -> bool:
    return value is not None and MIN_ACCEPTED_HIGH_ZOOM_SCALE <= value <= MAX_ACCEPTED_HIGH_ZOOM_SCALE


def _effective_scale_valid(
    pressure_replan_count: object,
    pressure_replan_awaiting_republish: object,
    target_scale: float | None,
    effective_scale: float | None,
) -> bool:
    if not _within_high_zoom_scale(target_scale):
        return False
    if _within_high_zoom_scale(effective_scale):
        return True
    return (
        pressure_replan_count == 1
        and pressure_replan_awaiting_republish is False
    )


def _demand_identity(fields: dict[str, str]) -> tuple[object, ...] | None:
    note_id = _int_field(fields, "noteId")
    viewport_id = _int_field(fields, "viewportId")
    viewport_generation = _int_field(fields, "viewportGeneration")
    page_index = _int_field(fields, "pageIndex")
    demand_revision = _int_field(fields, "demandRevision")
    if viewport_id is None or viewport_generation is None or page_index is None or demand_revision is None:
        return None
    # A demand revision can remain active across later viewport generations. Keep each
    # generation separate so post-observation revisits cannot invalidate the settled sample.
    return (note_id, viewport_id, viewport_generation, page_index, demand_revision)


def _new_demand_state(fields: dict[str, str]) -> dict[str, object]:
    return {
        "noteId": _int_field(fields, "noteId"),
        "pageIndex": _int_field(fields, "pageIndex"),
        "viewportId": _int_field(fields, "viewportId"),
        "viewportGeneration": _int_field(fields, "viewportGeneration"),
        "motionState": fields.get("motionState"),
        "demandRevision": _int_field(fields, "demandRevision"),
        "targetScale": _float_field(fields, "targetScale"),
        "effectiveScale": _float_field(fields, "effectiveScale"),
        "pressureReplanCount": _int_field(fields, "pressureReplanCount"),
        "pressureReplanAwaitingRepublish": _bool_field(fields, "pressureReplanAwaitingRepublish"),
        "coordinatorMissingVisibleCount": _int_field(fields, "coordinatorMissingVisibleCount"),
        "visibleTileCount": None,
        "initialCachedVisibleTileCount": None,
        "initialMissingVisibleTileCount": None,
        "guardTileCount": None,
        "publishedUptimeMs": None,
        "samples": [],
        "identityComplete": all(
            value is not None
            for value in (
                _int_field(fields, "noteId"),
                _int_field(fields, "pageIndex"),
                _int_field(fields, "viewportId"),
                _int_field(fields, "viewportGeneration"),
                fields.get("motionState"),
                _int_field(fields, "demandRevision"),
                _float_field(fields, "targetScale"),
                _float_field(fields, "effectiveScale"),
            )
        ),
        "inconsistentVisibleDemand": False,
        "inconsistentScale": False,
        "inconsistentIdentity": False,
    }


def _merge_demand_identity(state: dict[str, object], fields: dict[str, str]) -> None:
    for key, value in (
        ("noteId", _int_field(fields, "noteId")),
        ("pageIndex", _int_field(fields, "pageIndex")),
        ("viewportId", _int_field(fields, "viewportId")),
        ("viewportGeneration", _int_field(fields, "viewportGeneration")),
        ("motionState", fields.get("motionState")),
        ("demandRevision", _int_field(fields, "demandRevision")),
        ("targetScale", _float_field(fields, "targetScale")),
        ("effectiveScale", _float_field(fields, "effectiveScale")),
    ):
        if value is None:
            continue
        current = state.get(key)
        if current is None:
            state[key] = value
        elif key in {"targetScale", "effectiveScale"} and float(current) != float(value):
            state["inconsistentScale"] = True
        elif key == "motionState":
            # Motion classification can settle while the viewport generation remains
            # unchanged. It is diagnostic state, not denominator identity.
            state[key] = value
        elif current != value:
            state["inconsistentIdentity"] = True
    for key, value in (
        ("pressureReplanCount", _int_field(fields, "pressureReplanCount")),
        ("pressureReplanAwaitingRepublish", _bool_field(fields, "pressureReplanAwaitingRepublish")),
        ("coordinatorMissingVisibleCount", _int_field(fields, "coordinatorMissingVisibleCount")),
    ):
        if value is not None:
            state[key] = value
    state["identityComplete"] = all(
        state.get(key) is not None
        for key in (
            "noteId",
            "pageIndex",
            "viewportId",
            "viewportGeneration",
            "motionState",
            "demandRevision",
            "targetScale",
            "effectiveScale",
        )
    )


def _merge_visible_count(state: dict[str, object], visible: int | None) -> None:
    if visible is None:
        return
    visible = max(0, visible)
    current = state.get("visibleTileCount")
    if current is None:
        state["visibleTileCount"] = visible
    elif int(current) != visible:
        state["inconsistentVisibleDemand"] = True


def _demand_report(
    state: dict[str, object],
    observation_start: int | None = None,
    observation_end: int | None = None,
) -> dict[str, object]:
    published = state.get("publishedUptimeMs")
    required = int(state.get("visibleTileCount") or 0)
    initial_cached = state.get("initialCachedVisibleTileCount")
    initial_missing = state.get("initialMissingVisibleTileCount")
    initial_cached_int = int(initial_cached) if initial_cached is not None else None
    initial_missing_int = int(initial_missing) if initial_missing is not None else (
        max(0, required - initial_cached_int) if initial_cached_int is not None else None
    )
    raw_samples = state.get("samples") or []
    samples = [sample for sample in raw_samples if isinstance(sample, dict)]
    samples = sorted(samples, key=lambda item: int(item.get("uptimeMs") or 0))
    if published is not None:
        samples = [sample for sample in samples if int(sample.get("uptimeMs") or 0) >= int(published)]
    if observation_start is not None:
        samples = [sample for sample in samples if int(sample.get("uptimeMs") or 0) >= observation_start]
    if observation_end is not None:
        samples = [sample for sample in samples if int(sample.get("uptimeMs") or 0) <= observation_end]
    observed_motion_states = [
        sample.get("motionState")
        for sample in samples
        if sample.get("motionState") is not None
    ]
    motion_state = (
        "SETTLED"
        if "SETTLED" in observed_motion_states
        else observed_motion_states[-1]
        if observed_motion_states
        else state.get("motionState")
    )

    thresholds: dict[str, float | None] = {
        "timeToFirstNewHighMs": None,
        "timeToFirstHighMs": None,
        "timeTo50PercentHighMs": None,
        "timeTo80PercentHighMs": None,
        "timeTo100PercentHighMs": None,
    }
    first_at_end_cached = initial_cached_int
    first_at_end_missing = initial_missing_int
    if published is not None and required > 0:
        initial_for_first = initial_cached_int
        if initial_cached_int is not None and initial_cached_int >= math.ceil(required * 0.50):
            thresholds["timeTo50PercentHighMs"] = 0.0
        if initial_cached_int is not None and initial_cached_int >= math.ceil(required * 0.80):
            thresholds["timeTo80PercentHighMs"] = 0.0
        if initial_cached_int is not None and initial_missing_int == 0 and initial_cached_int >= required:
            thresholds["timeTo100PercentHighMs"] = 0.0
        for sample in samples:
            uptime = _int_field({"value": str(sample.get("uptimeMs"))}, "value")
            if uptime is None:
                continue
            cached_value = _int_field({"value": str(sample.get("cachedVisibleTileCount"))}, "value")
            if cached_value is None:
                continue
            cached = max(0, cached_value)
            missing_raw = sample.get("missingVisibleTileCount")
            missing = None if missing_raw is None else max(0, int(missing_raw))
            first_at_end_cached = cached
            first_at_end_missing = missing if missing is not None else max(0, required - cached)
            duration_origin = observation_start if observation_start is not None else published
            duration = max(0, uptime - int(duration_origin))
            if thresholds["timeToFirstNewHighMs"] is None and initial_for_first is not None and cached > initial_for_first:
                thresholds["timeToFirstNewHighMs"] = float(duration)
                thresholds["timeToFirstHighMs"] = float(duration)
            if thresholds["timeTo50PercentHighMs"] is None and cached >= math.ceil(required * 0.50):
                thresholds["timeTo50PercentHighMs"] = float(duration)
            if thresholds["timeTo80PercentHighMs"] is None and cached >= math.ceil(required * 0.80):
                thresholds["timeTo80PercentHighMs"] = float(duration)
            if thresholds["timeTo100PercentHighMs"] is None and missing is not None and missing == 0 and cached >= required:
                thresholds["timeTo100PercentHighMs"] = float(duration)

    is_complete = thresholds["timeTo100PercentHighMs"] is not None
    completion_ratio = None
    if required > 0 and first_at_end_cached is not None:
        completion_ratio = round(min(1.0, max(0.0, first_at_end_cached / required)), 6)
    report = {
        "noteId": state.get("noteId"),
        "viewportId": state.get("viewportId"),
        "pageIndex": state.get("pageIndex"),
        "viewportGeneration": state.get("viewportGeneration"),
        "motionState": motion_state,
        "demandRevision": state.get("demandRevision"),
        "publishedUptimeMs": published,
        "observationWindowMs": (
            SETTLED_OBSERVATION_MS
            if observation_start is not None and observation_end is not None
            else None
        ),
        "targetScale": state.get("targetScale"),
        "effectiveScale": state.get("effectiveScale"),
        "pressureReplanCount": state.get("pressureReplanCount"),
        "pressureReplanAwaitingRepublish": state.get("pressureReplanAwaitingRepublish"),
        "coordinatorMissingVisibleCount": state.get("coordinatorMissingVisibleCount"),
        "visibleTileCount": required,
        "initialCached": initial_cached_int,
        "initialMissing": initial_missing_int,
        "cachedVisibleTileCount": initial_cached_int,
        "missingVisibleTileCount": initial_missing_int,
        "cachedAtObservationEnd": first_at_end_cached,
        "missingAtObservationEnd": first_at_end_missing,
        "completionRatioAtObservationEnd": completion_ratio,
        "identityComplete": state.get("identityComplete") is True,
        "identityConsistent": state.get("inconsistentIdentity") is not True,
        "visibleDemandConsistent": state.get("inconsistentVisibleDemand") is not True,
        "scaleConsistent": state.get("inconsistentScale") is not True,
        "scaleValid": _effective_scale_valid(
            state.get("pressureReplanCount"),
            state.get("pressureReplanAwaitingRepublish"),
            _float_field({"value": str(state.get("targetScale"))}, "value"),
            _float_field({"value": str(state.get("effectiveScale"))}, "value"),
        ),
        **thresholds,
        "status": "complete" if is_complete else "timeout",
    }
    return report


def _representative_eligible(report: dict[str, object]) -> bool:
    return (
        report.get("identityComplete") is True
        and report.get("motionState") == "SETTLED"
        and report.get("scaleValid") is True
        and report.get("visibleDemandConsistent") is True
        and report.get("scaleConsistent") is True
        and report.get("identityConsistent") is True
        and int(report.get("visibleTileCount") or 0) > 4
    )


def _state_matches_identity(state: dict[str, object], identity: dict[str, object]) -> bool:
    return all(state.get(key) == value for key, value in identity.items())


def _event_number(event: object, field: str) -> float | None:
    if not isinstance(event, dict):
        return None
    return _json_number(event.get(field))


def _settled_start_identity(event: object) -> dict[str, object] | None:
    if not isinstance(event, dict):
        return None
    identity: dict[str, object] = {}
    for field in ("noteId", "pageIndex", "viewportId", "viewportGeneration", "demandRevision"):
        value = _event_number(event, field)
        identity[field] = int(value) if value is not None else None
    return identity


def _identity_is_complete(identity: dict[str, object] | None) -> bool:
    return identity is not None and all(value is not None for value in identity.values())


def _has_incompatible_identity_during_observation(
    revisions: dict[object, dict[str, object]],
    representative_identity: dict[str, object] | None,
    observation_start: int | None,
    observation_end: int | None,
) -> bool:
    if not _identity_is_complete(representative_identity) or observation_start is None or observation_end is None:
        return False
    assert representative_identity is not None
    for state in revisions.values():
        if _state_matches_identity(state, representative_identity):
            continue
        if state.get("noteId") != representative_identity.get("noteId"):
            continue
        state_revision = state.get("demandRevision")
        representative_revision = representative_identity.get("demandRevision")
        if (
            state_revision is not None
            and representative_revision is not None
            and int(state_revision) < int(representative_revision)
        ):
            continue
        samples = state.get("samples")
        sample_times = [
            int(sample["uptimeMs"])
            for sample in samples or []
            if isinstance(sample, dict) and _event_number(sample, "uptimeMs") is not None
        ]
        published = state.get("publishedUptimeMs")
        has_window_sample = any(observation_start <= timestamp <= observation_end for timestamp in sample_times)
        published_in_window = published is not None and observation_start <= int(published) <= observation_end
        # A demand published before the settled start is an older concurrent demand; its
        # progress may legitimately arrive during the observation. Only a newly published
        # incompatible demand (or an unbound sample with no plan evidence) invalidates the
        # representative workload.
        if published_in_window or (published is None and has_window_sample):
            return True
    return False


def _convergence_metrics(
    revisions: dict[object, dict[str, object]],
    observation_start: int | None = None,
    observation_end: int | None = None,
    candidate_end: int | None = None,
    representative_identity: dict[str, object] | None = None,
) -> dict[str, object]:
    candidate_end = observation_end if candidate_end is None else candidate_end
    all_reports = [
        _demand_report(state)
        for _, state in sorted(revisions.items(), key=lambda item: str(item[0]))
    ]
    all_complete_count = sum(report.get("status") == "complete" for report in all_reports)
    representative: dict[str, object] | None = None
    candidate_reports = [
        _demand_report(state, observation_start, observation_end)
        for _, state in sorted(
            revisions.items(),
            key=lambda item: int(item[1].get("publishedUptimeMs") or 0),
        )
        if state.get("publishedUptimeMs") is not None
        and (
            representative_identity is not None
            or observation_start is None
            or int(state["publishedUptimeMs"]) >= observation_start
        )
        and (candidate_end is None or int(state["publishedUptimeMs"]) <= candidate_end)
        and (
            representative_identity is None
            or _state_matches_identity(state, representative_identity)
        )
    ]
    for report in candidate_reports:
        if _representative_eligible(report):
            representative = report
            break

    representative_metrics = representative or {}
    return {
        "timeToFirstNewHighMs": representative_metrics.get("timeToFirstNewHighMs"),
        "timeToFirstHighMs": representative_metrics.get("timeToFirstNewHighMs"),
        "timeTo50PercentHighMs": representative_metrics.get("timeTo50PercentHighMs"),
        "timeTo80PercentHighMs": representative_metrics.get("timeTo80PercentHighMs"),
        "timeTo100PercentHighMs": representative_metrics.get("timeTo100PercentHighMs"),
        "settledDemandRevisionCount": len(all_reports),
        "completeDemandRevisionCount": int(all_complete_count),
        "incompleteDemandRevisionCount": len(all_reports) - int(all_complete_count),
        "allDemandRevisions": all_reports,
        "demandRevisions": all_reports,
        "representative": {"highZoomSettled": representative},
    }


PDF_BASE_LOG_FIELDS = ("baseDrawCount", "baseCacheEntries", "baseCacheBytes", "baseCacheHitCount",
                       "baseCacheMissCount", "baseCacheEvictionCount")


def parse_pdf_performance_log(logcat: str) -> dict[str, object]:
    """Parse architecture-neutral demand/raster/draw/cache observations from logcat."""
    metrics = empty_pdf_metrics()
    demand_samples: list[dict[str, int]] = []
    revisions: dict[object, dict[str, object]] = {}
    raster_durations: list[float] = []
    draw_durations: list[float] = []
    malformed_lines = 0
    malformed_required_lines = 0

    for line in logcat.splitlines():
        if not line.strip():
            continue
        fields = _log_fields(line)
        is_pdf_line = any(
            marker in line
            for marker in (
                "pdfDemand ",
                "pdfDrawResult ",
                "pdfRasterEvent ",
                "pdfState ",
            )
        )
        if is_pdf_line and not fields:
            malformed_lines += 1
            malformed_required_lines += 1
            continue
        if is_pdf_line and any(name in fields for name in PDF_BASE_LOG_FIELDS):
            # The canvas no longer has a whole-page PDF BASE; a log with its fields comes from an older build and
            # would be summed under the HIGH-only schema. Refuse it rather than mix or zero-fill.
            raise ValueError("PDF log with BASE fields from an older build; parse it with the run.py of that build")

        if "Skipped" in line:
            match = SKIPPED_FRAMES_RE.search(line)
            if match:
                metrics["frame"]["skippedFrames"] = int(metrics["frame"]["skippedFrames"]) + int(match.group("count"))

        if "pdfDemand " in line:
            phase = fields.get("phase")
            visible = _int_field(fields, "visibleTileCount")
            cached = _int_field(fields, "cachedVisibleTileCount")
            missing = _int_field(fields, "missingVisibleTileCount")
            guard = _int_field(fields, "guardTileCount")
            revision = _int_field(fields, "demandRevision")
            timestamp = _revision_timestamp(fields)
            required_fields_present = (
                phase in {"plan", "progress", "complete"}
                and revision is not None
                and _int_field(fields, "noteId") is not None
                and _int_field(fields, "pageIndex") is not None
                and _int_field(fields, "viewportId") is not None
                and _int_field(fields, "viewportGeneration") is not None
                and fields.get("motionState") is not None
                and _float_field(fields, "targetScale") is not None
                and _float_field(fields, "effectiveScale") is not None
                and visible is not None
                and guard is not None
                and timestamp is not None
                and (_int_field(fields, "pressureReplanCount") is not None)
                and _int_field(fields, "pressureReplanCount") >= 0
                and _bool_field(fields, "pressureReplanAwaitingRepublish") is not None
            )
            if phase in {"progress", "complete"} and (cached is None or missing is None):
                required_fields_present = False
            if not required_fields_present:
                malformed_required_lines += 1
            if visible is not None or cached is not None or missing is not None or guard is not None:
                sample = {
                    "visibleTileCount": max(0, visible or 0),
                    "cachedVisibleTileCount": max(0, cached or 0),
                    "missingVisibleTileCount": max(0, missing or 0),
                    "guardTileCount": max(0, guard or 0),
                }
                demand_samples.append(sample)
            if required_fields_present and revision is not None and revision >= 0:
                identity = _demand_identity(fields)
                if identity is None:
                    malformed_required_lines += 1
                else:
                    state = revisions.setdefault(identity, _new_demand_state(fields))
                    _merge_demand_identity(state, fields)
                    _merge_visible_count(state, visible)
                    if guard is not None and state.get("guardTileCount") is None:
                        state["guardTileCount"] = max(0, guard)
                    if phase == "plan" and timestamp is not None:
                        current = state.get("publishedUptimeMs")
                        state["publishedUptimeMs"] = timestamp if current is None else min(int(current), timestamp)
                        if cached is not None and state.get("initialCachedVisibleTileCount") is None:
                            state["initialCachedVisibleTileCount"] = max(0, cached)
                        if missing is not None and state.get("initialMissingVisibleTileCount") is None:
                            state["initialMissingVisibleTileCount"] = max(0, missing)
                    if phase in {"progress", "complete"} and timestamp is not None:
                        sample = {
                            "uptimeMs": timestamp,
                            "visibleTileCount": max(0, visible or 0) if visible is not None else None,
                            "cachedVisibleTileCount": max(0, cached or 0) if cached is not None else None,
                            "missingVisibleTileCount": max(0, missing or 0) if missing is not None else None,
                            "hasMissingVisibleTileCount": missing is not None,
                            "motionState": fields.get("motionState"),
                        }
                        state_samples = state.get("samples")
                        if isinstance(state_samples, list):
                            state_samples.append(sample)

        if "pdfDrawResult " in line:
            if not fields:
                malformed_required_lines += 1
            visible = _int_field(fields, "visibleTileCount")
            cached = _int_field(fields, "cachedVisibleTileCount")
            missing = _int_field(fields, "missingVisibleTileCount")
            guard = _int_field(fields, "guardTileCount")
            if visible is not None or cached is not None or missing is not None or guard is not None:
                demand_samples.append({
                    "visibleTileCount": max(0, visible or 0),
                    "cachedVisibleTileCount": max(0, cached or 0),
                    "missingVisibleTileCount": max(0, missing or 0),
                    "guardTileCount": max(0, guard or 0),
                })
            duration = _float_field(fields, "drawDurationMs")
            if duration is not None:
                draw_durations.append(max(0.0, duration))
            draw = metrics["draw"]
            draw["drawCount"] = int(draw["drawCount"]) + 1
            draw["highTileDrawCount"] = int(draw["highTileDrawCount"]) + (
                _int_field(fields, "highTileDrawCount") or 0
            )

        if "pdfRasterEvent " in line:
            if not fields:
                malformed_required_lines += 1
            raster = metrics["raster"]
            native_call = fields.get("nativeCall", "true").lower() == "true"
            canceled_before_start = fields.get("canceledBeforeStart", "false").lower() == "true"
            outcome = fields.get("outcome", "")
            if canceled_before_start:
                raster["rasterCanceledBeforeStartCount"] = int(raster["rasterCanceledBeforeStartCount"]) + 1
            if native_call:
                raster["rasterRequestCount"] = int(raster["rasterRequestCount"]) + 1
                duration = _float_field(fields, "durationMs")
                if duration is not None:
                    raster_durations.append(max(0.0, duration))
                raster["rasterBytes"] = int(raster["rasterBytes"]) + max(0, _int_field(fields, "bytes") or 0)
                if outcome == "completed":
                    raster["rasterCompletedCount"] = int(raster["rasterCompletedCount"]) + 1
                elif outcome in {"failed", "error", "out_of_memory", "invalid_source_or_page"}:
                    raster["rasterFailedCount"] = int(raster["rasterFailedCount"]) + 1

        if "pdfState " in line:
            cache = metrics["cache"]
            for metric, field in (
                ("highCacheEntries", "highCacheEntries"),
                ("highCacheBytes", "highCacheBytes"),
            ):
                value = _int_field(fields, field)
                if value is not None:
                    cache[metric] = max(int(cache[metric]), value)
            for metric, fields_to_sum in (
                ("cacheHitCount", ("highCacheHitCount",)),
                ("cacheMissCount", ("highCacheMissCount",)),
                ("evictionCount", ("highCacheEvictionCount",)),
                ("protectedEvictionAttemptCount", ("protectedEvictionAttemptCount",)),
            ):
                values = [_int_field(fields, field) for field in fields_to_sum]
                if all(value is not None for value in values):
                    cache[metric] = max(int(cache[metric]), sum(int(value) for value in values))

    if demand_samples:
        demand = metrics["demand"]
        demand["visibleTileCount"] = max(sample["visibleTileCount"] for sample in demand_samples)
        demand["cachedVisibleTileCount"] = max(sample["cachedVisibleTileCount"] for sample in demand_samples)
        demand["missingVisibleTileCount"] = max(sample["missingVisibleTileCount"] for sample in demand_samples)
        demand["guardTileCount"] = max(sample["guardTileCount"] for sample in demand_samples)
        demand["sampleCount"] = len(demand_samples)

    raster = metrics["raster"]
    raster["rasterSampleCount"] = len(raster_durations)
    raster["rasterDurationP50Ms"] = _percentile(raster_durations, 0.50)
    raster["rasterDurationP95Ms"] = _percentile(raster_durations, 0.95)
    if raster["rasterDurationMaxMs"] is None and raster_durations:
        raster["rasterDurationMaxMs"] = _rounded(max(raster_durations))

    draw = metrics["draw"]
    draw["drawDurationP50Ms"] = _percentile(draw_durations, 0.50)
    draw["drawDurationP95Ms"] = _percentile(draw_durations, 0.95)
    draw["drawDurationMaxMs"] = _rounded(max(draw_durations)) if draw_durations else None
    draw["drawOver16Count"] = sum(duration > 16.0 for duration in draw_durations)
    draw["drawOver32Count"] = sum(duration > 32.0 for duration in draw_durations)

    convergence = _convergence_metrics(revisions)
    metrics["convergence"].update(convergence)
    inconsistent_keys = [
        state.get("demandRevision")
        for state in revisions.values()
        if state.get("inconsistentVisibleDemand") is True
    ]
    result: dict[str, object] = {
        "metrics": metrics,
        "malformedLogLineCount": malformed_lines,
        "malformedBenchmarkLogLineCount": malformed_required_lines,
        "benchmarkDiagnostics": {
            "inconsistentVisibleDemandRevisions": inconsistent_keys,
            "demandIdentityCount": len(revisions),
        },
        "_demandStates": revisions,
    }
    return result


def _json_number(value: object) -> float | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, (int, float)) and math.isfinite(float(value)):
        return float(value)
    if isinstance(value, str):
        try:
            number = float(value)
        except ValueError:
            return None
        return number if math.isfinite(number) else None
    return None


def _bool_field(fields: dict[str, str], key: str) -> bool | None:
    value = fields.get(key)
    if value is None:
        return None
    normalized = value.lower()
    if normalized == "true":
        return True
    if normalized == "false":
        return False
    return None


def parse_pdf_performance_events(events_text: str) -> dict[str, object]:
    """Parse structured benchmark events emitted by the opt-in Android tests."""
    tile_samples: list[dict[str, object]] = []
    base_samples: list[dict[str, object]] = []
    workload_events: list[dict[str, object]] = []
    malformed = 0
    malformed_required = 0
    for line in events_text.splitlines():
        if not line.strip():
            continue
        try:
            payload = json.loads(line)
        except json.JSONDecodeError:
            malformed += 1
            if "pdf-viewport-performance" in line or "high-zoom" in line:
                malformed_required += 1
            continue
        if not isinstance(payload, dict):
            malformed += 1
            continue
        step = payload.get("step")
        event = payload.get("event")
        if step == "pdf-tile-raster-benchmark" and event == "tile-sample":
            tile_samples.append(payload)
        elif step == "pdf-tile-raster-benchmark" and event == "base-sample":
            base_samples.append(payload)
        elif step == "pdf-viewport-performance":
            workload_events.append(payload)

    final_scale_events = [event for event in workload_events if event.get("event") == "high-zoom-final-scale"]
    settled_start_events = [event for event in workload_events if event.get("event") == "high-zoom-settled-start"]
    settled_end_events = [event for event in workload_events if event.get("event") == "high-zoom-settled-end"]
    invalid_events = [event for event in workload_events if event.get("event") == "benchmark-invalid"]
    workload = {
        "events": workload_events,
        "highZoomFinalScale": final_scale_events[-1] if final_scale_events else None,
        "highZoomSettledStart": settled_start_events[-1] if settled_start_events else None,
        "highZoomSettledEnd": settled_end_events[-1] if settled_end_events else None,
        "benchmarkInvalid": invalid_events[-1] if invalid_events else None,
    }
    required_events = (
        (final_scale_events[-1] if final_scale_events else None, {"actualScale", "targetScale", "withinTolerance"}),
        (
            settled_start_events[-1] if settled_start_events else None,
            {
                "targetScale",
                "persistentViewportScale",
                "noteId",
                "pageIndex",
                "viewportId",
                "viewportGeneration",
                "demandRevision",
                "motionState",
                "effectiveScale",
                "visibleTileCount",
                "cachedVisibleTileCount",
                "missingVisibleTileCount",
                "pressureReplanCount",
                "pressureReplanAwaitingRepublish",
                "coordinatorVisibleRequiredCount",
                "coordinatorMissingVisibleCount",
            },
        ),
        (settled_end_events[-1] if settled_end_events else None, {"observationWindowMs", "targetScale", "persistentViewportScale"}),
    )
    for event_payload, required_fields in required_events:
        if event_payload is None or any(
            field not in event_payload or event_payload.get(field) is None
            for field in required_fields
        ):
            malformed_required += 1
    if isinstance(settled_start_events[-1] if settled_start_events else None, dict):
        settled_start = settled_start_events[-1]
        pressure_replan_count = _json_number(settled_start.get("pressureReplanCount"))
        if (
            ("pressureReplanCount" in settled_start and (
                pressure_replan_count is None
                or int(pressure_replan_count) != pressure_replan_count
                or pressure_replan_count < 0
            ))
            or (
                "pressureReplanAwaitingRepublish" in settled_start
                and not isinstance(settled_start.get("pressureReplanAwaitingRepublish"), bool)
            )
        ):
            malformed_required += 1
    high_edge, selection_reason = select_high_tile_edge_with_reason(tile_samples)
    base_scale = select_base_scale(base_samples)
    return {
        "tileRasterSamples": tile_samples,
        "baseSamples": base_samples,
        "workload": workload,
        "selectedHighTileEdge": high_edge,
        "highTileSelectionReason": selection_reason,
        "selectedBaseScale": base_scale,
        "malformedEventLineCount": malformed,
        "malformedRequiredEventLineCount": malformed_required,
    }


def select_high_tile_edge(samples: list[dict[str, object]]) -> int | None:
    return select_high_tile_edge_with_reason(samples)[0]


def select_high_tile_edge_with_reason(samples: list[dict[str, object]]) -> tuple[int | None, str]:
    """Select HIGH edge from viewport-only raster samples using the fixed-edge rule."""
    viewport_samples = [sample for sample in samples if sample.get("coverageScope") == "VIEWPORT"]
    grouped: dict[int, dict[str, list[dict[str, object]]]] = {}
    for sample in viewport_samples:
        edge_number = _json_number(sample.get("tileEdge"))
        scale = _json_number(sample.get("scale"))
        fixture = sample.get("fixture")
        if (
            edge_number is None
            or scale is None
            or not MIN_ACCEPTED_HIGH_ZOOM_SCALE <= scale <= MAX_ACCEPTED_HIGH_ZOOM_SCALE
            or fixture not in REQUIRED_TILE_FIXTURES
        ):
            continue
        grouped.setdefault(int(edge_number), {}).setdefault(str(fixture), []).append(sample)
    candidates: list[tuple[int, float]] = []
    for edge, by_fixture in grouped.items():
        if set(by_fixture) != set(REQUIRED_TILE_FIXTURES):
            continue
        fixture_medians: list[float] = []
        safe = True
        for fixture_entries in by_fixture.values():
            if any(
                _json_number(entry.get(field)) is None
                for entry in fixture_entries
                for field in (
                    "totalRasterWallMs",
                    "rasterFailedCount",
                    "nativeRenderFailureCount",
                    "maxSingleBitmapBytes",
                )
            ) or any(_json_number(entry.get("oomCount")) is None for entry in fixture_entries):
                safe = False
                break
            if any(
                (_json_number(entry.get("rasterFailedCount")) or 0) > 0
                or (_json_number(entry.get("nativeRenderFailureCount")) or 0) > 0
                or (_json_number(entry.get("oomCount")) or 0) > 0
                or (_json_number(entry.get("maxSingleBitmapBytes")) or 0) > 16 * 1024 * 1024
                or entry.get("invalidBitmapAllocation") is True
                or entry.get("benchmarkValid") is False
                for entry in fixture_entries
            ):
                safe = False
                break
            wall_times = [_json_number(entry.get("totalRasterWallMs")) for entry in fixture_entries]
            valid_wall_times = [value for value in wall_times if value is not None]
            if not valid_wall_times:
                safe = False
                break
            fixture_medians.append(statistics.median(valid_wall_times))
        if safe and len(fixture_medians) == len(REQUIRED_TILE_FIXTURES):
            candidates.append((edge, max(fixture_medians)))
    if not candidates:
        return None, "no safe VIEWPORT candidate covered all required fixtures"
    best_time = min(time_value for _, time_value in candidates)
    near_optimal = [edge for edge, time_value in candidates if time_value <= best_time * 1.10]
    selected = max(near_optimal)
    return selected, "best worst-fixture viewport raster wall time; larger candidates within 10% tolerance are preferred"


def select_base_scale(samples: list[dict[str, object]]) -> float | None:
    readable = [
        _json_number(sample.get("scale"))
        for sample in samples
        if (sample.get("readabilityPass") is True or sample.get("slowScrollReadability") is True)
        and _json_number(sample.get("scale")) is not None
    ]
    return min(readable) if readable else None


def _event_timestamp(event: object) -> int | None:
    if not isinstance(event, dict):
        return None
    value = _json_number(event.get("elapsedRealtimeMs"))
    return int(value) if value is not None else None


def _has_required_tile_samples(benchmark: dict[str, object], reasons: list[str]) -> None:
    tile_samples = benchmark.get("tileRasterSamples")
    if not isinstance(tile_samples, list):
        return
    if not any(sample.get("coverageScope") == "FULL_PAGE" for sample in tile_samples if isinstance(sample, dict)):
        reasons.append("missing_full_page_tile_benchmark")
    viewport_samples = [
        sample for sample in tile_samples
        if isinstance(sample, dict) and sample.get("coverageScope") == "VIEWPORT"
    ]
    viewport_fixtures = {sample.get("fixture") for sample in viewport_samples}
    if not REQUIRED_TILE_FIXTURES.issubset(viewport_fixtures):
        reasons.append("missing_required_viewport_tile_fixture")
    viewport_pairs = {
        (sample.get("fixture"), int(edge))
        for sample in viewport_samples
        if (edge := _json_number(sample.get("tileEdge"))) is not None
    }
    required_viewport_pairs = {
        (fixture, edge)
        for fixture in REQUIRED_TILE_FIXTURES
        for edge in REQUIRED_TILE_EDGES
    }
    if not required_viewport_pairs.issubset(viewport_pairs):
        reasons.append("missing_required_viewport_tile_edge")


def validate_pdf_benchmark(
    parsed_log: dict[str, object],
    benchmark: dict[str, object] | None,
) -> dict[str, object]:
    """Apply correctness validity gates without treating renderer slowness as invalid."""
    benchmark = benchmark or {}
    reasons: list[str] = []
    workload = benchmark.get("workload") if isinstance(benchmark.get("workload"), dict) else {}
    invalid_event = workload.get("benchmarkInvalid") if isinstance(workload, dict) else None
    if isinstance(invalid_event, dict) and invalid_event.get("benchmarkValid") is False:
        invalid_reason = invalid_event.get("reason")
        if isinstance(invalid_reason, str) and invalid_reason:
            reasons.append(invalid_reason)
    final_scale_event = workload.get("highZoomFinalScale") if isinstance(workload, dict) else None
    actual_scale = _json_number(final_scale_event.get("actualScale")) if isinstance(final_scale_event, dict) else None
    target_scale = _json_number(final_scale_event.get("targetScale")) if isinstance(final_scale_event, dict) else None
    within_tolerance = final_scale_event.get("withinTolerance") is True if isinstance(final_scale_event, dict) else False
    if (
        not _within_high_zoom_scale(actual_scale)
        or not _within_high_zoom_scale(target_scale)
        or target_scale != TARGET_HIGH_ZOOM_SCALE
        or not within_tolerance
    ):
        reasons.append("representative_scale_out_of_range" if final_scale_event is not None else "missing_high_zoom_final_scale")

    start_event = workload.get("highZoomSettledStart") if isinstance(workload, dict) else None
    end_event = workload.get("highZoomSettledEnd") if isinstance(workload, dict) else None
    settled_start_identity = _settled_start_identity(start_event)
    if isinstance(start_event, dict):
        if start_event.get("motionState") != "SETTLED":
            reasons.append("settled_start_not_settled")
        if not _identity_is_complete(settled_start_identity):
            reasons.append("settled_start_identity_incomplete")
        start_effective_scale = _event_number(start_event, "effectiveScale")
        start_persistent_scale = _event_number(start_event, "persistentViewportScale")
        if not _effective_scale_valid(
            int(replan_count) if (replan_count := _event_number(start_event, "pressureReplanCount")) is not None else None,
            start_event.get("pressureReplanAwaitingRepublish"),
            start_persistent_scale,
            start_effective_scale,
        ):
            reasons.append("settled_start_scale_out_of_range")
        if (_event_number(start_event, "visibleTileCount") or 0) <= 4:
            reasons.append("settled_start_trivial_demand")
    start_uptime = _event_timestamp(start_event)
    end_uptime = _event_timestamp(end_event)
    declared_window = _json_number(end_event.get("observationWindowMs")) if isinstance(end_event, dict) else None
    if start_uptime is None or end_uptime is None:
        reasons.append("missing_high_zoom_settled_window")
    else:
        if (
            declared_window is None
            or int(declared_window) != SETTLED_OBSERVATION_MS
            or end_uptime < start_uptime
            or end_uptime - start_uptime < SETTLED_OBSERVATION_MS
            or end_uptime - start_uptime > SETTLED_OBSERVATION_MS + OBSERVATION_EVENT_GRACE_MS
        ):
            reasons.append("invalid_high_zoom_observation_window")
        start_scale = _json_number(start_event.get("persistentViewportScale")) if isinstance(start_event, dict) else None
        end_scale = _json_number(end_event.get("persistentViewportScale")) if isinstance(end_event, dict) else None
        if not _within_high_zoom_scale(start_scale) or not _within_high_zoom_scale(end_scale):
            reasons.append("representative_scale_out_of_range")

    demand_states = parsed_log.get("_demandStates")
    if not isinstance(demand_states, dict):
        demand_states = {}
    convergence = _convergence_metrics(
        demand_states,
        observation_start=start_uptime,
        observation_end=end_uptime,
        candidate_end=end_uptime,
        representative_identity=settled_start_identity if isinstance(start_event, dict) else None,
    )
    parsed_log["metrics"]["convergence"] = convergence
    parsed_log["convergence"] = convergence
    representative = convergence["representative"]["highZoomSettled"]
    diagnostics = parsed_log.get("benchmarkDiagnostics")
    if isinstance(start_event, dict) and _identity_is_complete(settled_start_identity):
        inconsistent_demand = any(
            _state_matches_identity(state, settled_start_identity)
            and state.get("inconsistentVisibleDemand") is True
            for state in demand_states.values()
            if isinstance(state, dict)
        )
    else:
        inconsistent_demand = isinstance(diagnostics, dict) and diagnostics.get("inconsistentVisibleDemandRevisions")
    if inconsistent_demand:
        reasons.append("inconsistent_visible_demand")
    if representative is None:
        if not inconsistent_demand:
            all_demands = convergence.get("allDemandRevisions", [])
            candidate_demands = [
                demand for demand in all_demands
                if isinstance(demand, dict)
                and demand.get("publishedUptimeMs") is not None
                and (start_uptime is None or int(demand["publishedUptimeMs"]) >= start_uptime)
                and (end_uptime is None or int(demand["publishedUptimeMs"]) <= end_uptime)
                and int(demand.get("visibleTileCount") or 0) > 4
            ]
            if any(
                demand.get("identityComplete") is not True or demand.get("identityConsistent") is not True
                for demand in candidate_demands
            ):
                reasons.append("incomplete_representative_identity")
            elif candidate_demands and all(int(demand.get("visibleTileCount") or 0) <= 4 for demand in candidate_demands):
                reasons.append("trivial_representative_visible_demand")
            elif isinstance(start_event, dict) and _identity_is_complete(settled_start_identity):
                reasons.append("representative_identity_mismatch")
            else:
                reasons.append("missing_representative_high_zoom_settled")
    else:
        if not representative.get("identityComplete"):
            reasons.append("incomplete_representative_identity")
        if not representative.get("identityConsistent"):
            reasons.append("inconsistent_representative_identity")
        if int(representative.get("visibleTileCount") or 0) <= 4:
            reasons.append("trivial_representative_visible_demand")
        if not representative.get("visibleDemandConsistent"):
            reasons.append("inconsistent_visible_demand")
        if not representative.get("scaleValid"):
            reasons.append("representative_scale_out_of_range")

    if _has_incompatible_identity_during_observation(
        demand_states,
        settled_start_identity,
        start_uptime,
        end_uptime,
    ):
        reasons.append("representative_identity_changed_during_observation")

    if representative is not None and any(
        representative.get(field) is not None and float(representative[field]) > SETTLED_OBSERVATION_MS
        for field in (
            "timeToFirstNewHighMs",
            "timeTo50PercentHighMs",
            "timeTo80PercentHighMs",
            "timeTo100PercentHighMs",
        )
    ):
        reasons.append("milestone_outside_observation_window")

    if int(parsed_log.get("malformedBenchmarkLogLineCount", 0) or 0) > 0:
        reasons.append("malformed_benchmark_required_log_event")
    if int(benchmark.get("malformedRequiredEventLineCount", 0) or 0) > 0:
        reasons.append("malformed_benchmark_required_event")
    _has_required_tile_samples(benchmark, reasons)
    if isinstance(benchmark.get("baseSamples"), list) and not benchmark["baseSamples"]:
        reasons.append("missing_base_benchmark_fixture")
    if isinstance(benchmark.get("tileRasterSamples"), list) and benchmark.get("selectedHighTileEdge") is None:
        reasons.append("no_safe_high_tile_edge")
    if isinstance(benchmark.get("baseSamples"), list) and benchmark.get("selectedBaseScale") is None:
        reasons.append("no_readable_base_scale")

    unique_reasons = list(dict.fromkeys(reasons))
    return {
        "benchmarkValid": not unique_reasons,
        "reason": unique_reasons[0] if unique_reasons else None,
        "reasons": unique_reasons,
        "observationWindowMs": SETTLED_OBSERVATION_MS,
        "actualScale": actual_scale,
        "representative": representative,
    }


_COMMAND_LIMIT = threading.local()


@contextmanager
def commands_within(seconds: float, interrupted: threading.Event):
    """All the commands this thread sends in here together take no longer than [seconds]; none is sent once [interrupted]."""
    _COMMAND_LIMIT.deadline = time.monotonic() + seconds
    _COMMAND_LIMIT.interrupted = interrupted
    try:
        yield
    finally:
        _COMMAND_LIMIT.deadline = _COMMAND_LIMIT.interrupted = None


def command(adb: str, serial: str, *args: str, check: bool = True, text: bool = True, timeout: float | None = None):
    require_not_release([adb, "-s", serial, *args])
    deadline = getattr(_COMMAND_LIMIT, "deadline", None)
    if deadline is not None:
        if _COMMAND_LIMIT.interrupted.is_set():
            raise RuntimeError("the run was interrupted")
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise subprocess.TimeoutExpired([adb, "-s", serial, *args], 0)
        timeout = remaining if timeout is None else min(timeout, remaining)
    return subprocess.run(
        [adb, "-s", serial, *args],
        cwd=ROOT,
        check=check,
        text=text,
        capture_output=True,
        timeout=timeout,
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


def capture_text(adb: str, serial: str, output: Path, *args: str) -> str:
    result = command(adb, serial, *args, check=False, timeout=15.0)
    text = result.stdout + result.stderr
    output.write_text(text, encoding="utf-8")
    return text


def should_sample_device_stats(suite: str) -> bool:
    return suite in {"pdf-performance", "render-memory", *PROFILE_SUITES}


# Detailed meminfo enters ActivityThread.dumpMemInfo, which calls Runtime.gc().
# --local reads memory from system_server without invoking the measured app.
# Its Native Heap first column is PSS; zero Heap Size/Alloc/Free are unavailable,
# not evidence of an empty native heap. Native allocation remains app raw evidence.
MEMINFO_DUMP_ARGS = ("shell", "dumpsys", "meminfo", "--local")


def parse_local_meminfo_attribution(text: str, expected_package: str) -> dict:
    """Descriptive fields from the SAME local dump, never a growth/peak verdict.

    Realtime is elapsedRealtime, unlike Uptime (which excludes deep sleep).
    It marks the dump's start, not an atomic reading or native allocation time.
    Missing/ambiguous identity or categories must not become zero or be pooled.
    """
    headers = re.findall(r"^\s*\*\* MEMINFO in pid (\d+) \[([^\]\n]+)\] \*\*\s*$", text, re.M)
    times = re.findall(r"Uptime:\s*(\d+)\s+Realtime:\s*(\d+)", text)
    summaries = re.split(r"\n\s*App Summary\s*\n", text)
    reasons = []
    pid = package = uptime = realtime = None
    if len(headers) == 1:
        pid, package = int(headers[0][0]), headers[0][1]
        if pid <= 0 or package != expected_package:
            reasons.append("target process/package mismatch")
    else:
        reasons.append("single process identity unavailable")
    if len(times) == 1:
        uptime, realtime = map(int, times[0])
        if realtime < uptime or realtime <= 0:
            reasons.append("invalid device clock")
    else:
        reasons.append("device clock unavailable")
    labels = {
        "javaHeapPssKb": "Java Heap", "nativeHeapSummaryPssKb": "Native Heap",
        "codePssKb": "Code", "stackPssKb": "Stack", "graphicsPssKb": "Graphics",
        "privateOtherPssKb": "Private Other", "systemPssKb": "System",
        "totalPssKb": "TOTAL PSS", "totalSwapPssKb": "TOTAL SWAP PSS",
    }
    categories = {key: None for key in labels}
    if len(summaries) == 2 and len(headers) == 1:
        for key, label in labels.items():
            # App Summary can place TOTAL PSS/RSS/SWAP PSS on one line.
            values = re.findall(r"(?:^|\s)" + re.escape(label) + r":\s*(\d+)(?=\s|$)", summaries[1], re.M)
            if len(values) == 1:
                categories[key] = int(values[0])
    missing = [key for key, value in categories.items() if value is None]
    # Keep a small source excerpt; never retain every full dump or infer heap
    # allocated/free from --local's unavailable zero columns.
    excerpt = ("App Summary\n" + summaries[1])[:4096] if len(summaries) == 2 else None
    return {"scope": "local-host-descriptive-not-atomic-checkpoint-or-allocation",
            "identityAndClockValid": not reasons, "reasons": reasons,
            "processId": pid, "package": package, "deviceUptimeMillis": uptime,
            "deviceElapsedRealtimeMillis": realtime, "categories": categories,
            "missingCategories": missing, "summaryExcerpt": excerpt}


class DeviceStatsSampler:
    """Keep the last live gfxinfo/meminfo snapshot before the test process exits."""

    _COMMANDS = {
        "gfxinfo.txt": ("shell", "dumpsys", "gfxinfo"),
        "meminfo.txt": MEMINFO_DUMP_ARGS,
    }
    COMMAND_TIMEOUT_SECONDS = 5.0
    STOP_TIMEOUT_SECONDS = 6.0  # One in-flight command plus teardown; no next command.

    def __init__(self, adb: str, serial: str, interval_seconds: float = 0.5, *, sample_gfxinfo: bool = True):
        self.adb = adb
        self.serial = serial
        self.interval_seconds = interval_seconds
        self._commands = {name: args for name, args in self._COMMANDS.items()
                          if sample_gfxinfo or name != "gfxinfo.txt"}
        # The workload selects Debug/Profile after module import. Freeze that selected
        # package for this sampler, not the import-time Debug default or a later caller.
        self._app_package = APP_PACKAGE
        self._stop = threading.Event()
        self._lock = threading.Lock()
        self._last_valid: dict[str, str] = {}
        self._peak_memory = {"totalPssKb": None, "nativeHeapKb": None}
        self._memory_samples: list[dict] = []
        self._started = time.monotonic()
        self._thread: threading.Thread | None = None
        self.error: str | None = None

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="pdf-device-stats", daemon=False)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread is not None:
            self._thread.join(timeout=self.STOP_TIMEOUT_SECONDS)
            if self._thread.is_alive():
                raise RuntimeError("device stats sampler did not stop within its bounded deadline")
        if self.error:
            raise RuntimeError(self.error)

    def last_valid(self, name: str) -> str | None:
        with self._lock:
            return self._last_valid.get(name)

    def peak_memory(self) -> dict[str, int | None]:
        with self._lock:
            return dict(self._peak_memory)

    def memory_samples(self) -> list[dict]:
        with self._lock:
            return copy.deepcopy(self._memory_samples)

    def _run(self) -> None:
        while not self._stop.is_set():
            for name, adb_args in self._commands.items():
                if self._stop.is_set():
                    return
                command_started = time.monotonic()
                try:
                    result = command(self.adb, self.serial, *adb_args, self._app_package, check=False,
                        timeout=self.COMMAND_TIMEOUT_SECONDS)
                except Exception as error:
                    self.error = f"sampler command failed: {error}"
                    self._stop.set()
                    return
                command_ended = time.monotonic()
                text = result.stdout + result.stderr
                if result.returncode != 0 and "No process found" not in text:
                    self.error = f"sampler {name} exited {result.returncode}: {text[:512]}"
                    self._stop.set()
                    return
                if result.returncode == 0 and text.strip() and "No process found" not in text:
                    with self._lock:
                        self._last_valid[name] = text
                        if name == "meminfo.txt":
                            parsed = parse_meminfo(text)
                            if any(value is not None for value in parsed.values()):
                                self._memory_samples.append({
                                    "elapsedSeconds": round(command_ended - self._started, 6),
                                    **parsed,
                                    "hostCommandDurationSeconds": round(command_ended - command_started, 6),
                                    "attribution": parse_local_meminfo_attribution(text, self._app_package),
                                })
                            attribution = parse_local_meminfo_attribution(text, self._app_package)
                            if attribution and attribution["identityAndClockValid"]:
                                for metric, value in parsed.items():
                                    current = self._peak_memory.get(metric)
                                    if value is not None and (current is None or value > current):
                                        self._peak_memory[metric] = value
            self._stop.wait(self.interval_seconds)


def device_metadata(adb: str, serial: str) -> dict[str, str]:
    props = {
        "serial": serial,
        # Do not use the adb selector as physical identity: selectors may be transport aliases.
        "physicalDeviceSerial": ["shell", "getprop", "ro.serialno"],
        "manufacturer": ["shell", "getprop", "ro.product.manufacturer"],
        "model": ["shell", "getprop", "ro.product.model"],
        "device": ["shell", "getprop", "ro.product.device"],
        "androidRelease": ["shell", "getprop", "ro.build.version.release"],
        "sdk": ["shell", "getprop", "ro.build.version.sdk"],
        "buildFingerprint": ["shell", "getprop", "ro.build.fingerprint"],
        "buildDisplay": ["shell", "getprop", "ro.build.display.id"],
        "wmSize": ["shell", "wm", "size"],
        "wmDensity": ["shell", "wm", "density"],
        "battery": ["shell", "dumpsys", "battery"],
        "thermalStatus": ["shell", "dumpsys", "thermalservice"],
    }
    return {
        key: value if isinstance(value, str) else command(adb, serial, *value, check=False).stdout.strip()
        for key, value in props.items()
    }


DEVICE_IDENTITY_FIELDS = ("physicalDeviceSerial", "buildFingerprint")


def snapshot_device_identity(adb: str, serial: str) -> dict[str, str]:
    """Read the physical identity, rejecting missing values rather than guessing."""
    identity: dict[str, str] = {}
    failures: list[str] = []
    for field, prop in (("physicalDeviceSerial", "ro.serialno"), ("buildFingerprint", "ro.build.fingerprint")):
        result = command(adb, serial, "shell", "getprop", prop, check=False)
        value = result.stdout.strip()
        if result.returncode != 0 or not value:
            failures.append(f"{field} unavailable")
        else:
            identity[field] = value
    if failures:
        raise RuntimeError("device identity unavailable: " + ", ".join(failures))
    return identity


def verify_device_identity(
    adb: str, serial: str, expected: dict[str, str]
) -> tuple[dict[str, str] | None, str | None]:
    try:
        observed = snapshot_device_identity(adb, serial)
    except RuntimeError as error:
        return None, str(error)
    changed = [field for field in DEVICE_IDENTITY_FIELDS if observed.get(field) != expected.get(field)]
    return observed, ("device identity changed: " + ", ".join(changed)) if changed else None


def _identity_event(
    run_id: str, iteration: int, phase: str, expected: dict[str, str],
    observed: dict[str, str] | None, error: str | None,
) -> dict[str, object]:
    return {
        "runId": run_id, "step": "profile-canvas-performance", "event": "device-identity",
        "iteration": iteration, "phase": phase, "expected": dict(expected),
        "observed": dict(observed) if observed is not None else None,
        "identityValid": error is None, "identityError": error,
    }

def resolve_uid(adb: str, serial: str, package: str | None = None) -> str | None:
    """The uid of [package], or of the app under test."""
    package = package or APP_PACKAGE
    packages = command(
        adb, serial, "shell", "cmd", "package", "list", "packages", "--user", "0", "-U", package,
        check=False,
    ).stdout
    # The filter matches substrings: the app's own test package is listed as well.
    for line in packages.splitlines():
        if match := re.fullmatch(rf"package:{re.escape(package)}\s+uid:(\d+)\s*", line):
            return match[1]
    result = command(adb, serial, "shell", "dumpsys", "package", package, check=False).stdout
    for line in result.splitlines():
        if "userId=" in line:
            return line.split("userId=", 1)[1].split()[0]
        if "appId=" in line:
            return line.split("appId=", 1)[1].split()[0]
    return None


def logcat_uid_option(adb: str, serial: str, *packages: str) -> list[str]:
    """Limits logcat to those of [packages] that are installed; without any there is no limit."""
    uids = [uid for package in packages if (uid := resolve_uid(adb, serial, package))]
    return [f"--uid={','.join(uids)}"] if uids else []


def install_apk(adb: str, serial: str, apk: Path) -> None:
    if not apk.is_file():
        raise FileNotFoundError(f"Missing APK: {apk}")
    result = command(adb, serial, "install", "-r", "-t", str(apk), check=False)
    if result.returncode != 0 or "Success" not in result.stdout:
        raise RuntimeError(f"Failed to install {apk.name}:\n{result.stdout}{result.stderr}")


def install_apks(adb: str, serial: str, include_test_apk: bool) -> None:
    for apk in (APP_APK, TEST_APK) if include_test_apk else (APP_APK,):
        install_apk(adb, serial, apk)


def install_debug_apks(adb: str, serial: str) -> None:
    """Compatibility wrapper for the debug acceptance path."""
    install_apks(adb, serial, include_test_apk=True)


def require_connect_apk(apk: Path) -> None:
    """The release guard judges an APK by its name only: refuse anything but a debug Lava Connect."""
    package = apk_package(apk)
    if package != CONNECT_DEBUG_PACKAGE:
        raise RuntimeError(f"--connect-apk installs only {CONNECT_DEBUG_PACKAGE}; {apk} is {package}")


def orientation_for_suite(suite: str, requested: str | None = None) -> str:
    """Resolve the deterministic default orientation for an acceptance suite."""
    orientation = requested or ("landscape" if suite == "landscape" else "portrait")
    if orientation not in ORIENTATION_CHOICES:
        raise ValueError(f"Unsupported orientation: {orientation}")
    return orientation


def _normalized_setting_value(value: object) -> str:
    if value is None:
        return "null"
    text = str(value).strip()
    return "null" if not text or text.lower() == "null" else text


def _setting_result_value(result: object) -> str:
    value = getattr(result, "stdout", "")
    if isinstance(value, bytes):
        value = value.decode("utf-8", errors="replace")
    return _normalized_setting_value(value)


def _setting_matches(actual: object, expected: object) -> bool:
    return _normalized_setting_value(actual) == _normalized_setting_value(expected)


def snapshot_device_settings(adb: str, serial: str) -> dict[str, str]:
    """Read every device setting the runner may change before making mutations."""
    settings: dict[str, str] = {}
    failures: list[str] = []
    for name, (namespace, key) in DEVICE_SETTING_SPECS.items():
        result = command(adb, serial, "shell", "settings", "get", namespace, key, check=False)
        if result.returncode != 0:
            failures.append(f"{namespace}/{key}: {result.stdout}{result.stderr}")
        else:
            settings[name] = _setting_result_value(result)
    if failures:
        raise RuntimeError("Unable to snapshot device settings: " + "; ".join(failures))
    return settings


def _put_device_setting(adb: str, serial: str, name: str, value: str) -> None:
    namespace, key = DEVICE_SETTING_SPECS[name]
    result = command(adb, serial, "shell", "settings", "put", namespace, key, value, check=False)
    if result.returncode != 0:
        raise RuntimeError(f"Unable to set {namespace}/{key}: {result.stdout}{result.stderr}")


def apply_device_settings(
    adb: str,
    serial: str,
    orientation: str,
    keep_screen_awake: bool = False,
) -> dict[str, str]:
    """Apply the runner settings and return the values requested from the device."""
    if orientation not in ORIENTATION_CHOICES:
        raise ValueError(f"Unsupported orientation: {orientation}")
    requested = {
        "accelerometer_rotation": "0",
        "user_rotation": ORIENTATION_ROTATIONS[orientation],
        "stay_on_while_plugged_in": STAY_ON_WHILE_PLUGGED_IN,
    }
    if keep_screen_awake:
        requested.update({
            "screensaver_enabled": SCREEN_SAVER_ENABLED,
            "screen_off_timeout": SCREEN_OFF_TIMEOUT,
        })

    stay_on = command(adb, serial, "shell", "svc", "power", "stayon", "true", check=False)
    if stay_on.returncode != 0:
        raise RuntimeError(f"Unable to enable stay-awake mode: {stay_on.stdout}{stay_on.stderr}")
    for name, value in requested.items():
        _put_device_setting(adb, serial, name, value)
    return requested


def verify_device_settings(adb: str, serial: str, expected: dict[str, str]) -> bool:
    """Verify the requested setting values after applying them."""
    try:
        actual = snapshot_device_settings(adb, serial)
    except Exception:
        return False
    return all(_setting_matches(actual.get(name), value) for name, value in expected.items())


def _rotation_to_orientation(value: str) -> str | None:
    normalized = value.strip().upper()
    if normalized in {"PORTRAIT", "LANDSCAPE"}:
        return normalized.lower()
    if normalized.startswith("ROTATION_"):
        normalized = normalized.removeprefix("ROTATION_")
    try:
        rotation = int(normalized)
    except ValueError:
        return None
    if rotation in {0, 2, 180}:
        return "portrait"
    if rotation in {1, 3, 90, 270}:
        return "landscape"
    return None


def parse_display_orientation(text: str) -> str | None:
    """Extract the current orientation from dumpsys display/window output."""
    patterns = (
        # Longest alternatives first and a digit guard: ROTATION_270 must never parse as ROTATION_2.
        re.compile(r"\b(?:mRotation|mDisplayRotation)\s*=\s*(ROTATION_(?:90|180|270|[0-3])(?![0-9])|[0-3](?![0-9]))",
                   re.IGNORECASE),
        re.compile(
            r"\bmCurrentOrientation\s*=\s*"
            r"(ROTATION_(?:90|180|270|[0-3])(?![0-9])|portrait|landscape|[0-3](?![0-9]))",
            re.IGNORECASE,
        ),
        re.compile(
            r"\b(?:current_)?(?:orientation|rotation)\s*[:=]\s*"
            r"(ROTATION_(?:90|180|270|[0-3])(?![0-9])|portrait|landscape|(?:90|180|270|[0-3])(?![0-9]))",
            re.IGNORECASE,
        ),
    )
    for pattern in patterns:
        match = pattern.search(text)
        if match:
            orientation = _rotation_to_orientation(match.group(1))
            if orientation is not None:
                return orientation

    dimension_patterns = (
        re.compile(r"\b(?:cur|logical|override|app)\s*=\s*(\d+)\s*x\s*(\d+)", re.IGNORECASE),
        re.compile(r"\b(?:logical|override|app)(?:Width)\s*=\s*(\d+).*?"
                   r"\b(?:logical|override|app)(?:Height)\s*=\s*(\d+)", re.IGNORECASE),
    )
    for pattern in dimension_patterns:
        match = pattern.search(text)
        if match:
            width, height = (int(value) for value in match.groups())
            return "landscape" if width > height else "portrait"
    return None


def read_display_orientation(adb: str, serial: str) -> str | None:
    """Read the live display configuration, falling back across Android dumpsys formats."""
    fallback: str | None = None
    for dump_args in (("shell", "dumpsys", "display"), ("shell", "dumpsys", "window", "displays")):
        result = command(adb, serial, *dump_args, check=False)
        text = f"{result.stdout}{result.stderr}"
        orientation = parse_display_orientation(text)
        if orientation is not None and fallback is None:
            fallback = orientation
        if orientation is not None and re.search(r"\b(?:mRotation|mDisplayRotation)\s*=", text):
            return orientation
    return fallback


def wait_for_orientation(
    adb: str,
    serial: str,
    orientation: str,
    timeout_seconds: float = 10.0,
    poll_seconds: float = 0.25,
) -> None:
    """Wait until Android reports the requested live display orientation."""
    if orientation not in ORIENTATION_CHOICES:
        raise ValueError(f"Unsupported orientation: {orientation}")
    deadline = time.monotonic() + timeout_seconds
    last_orientation: str | None = None
    while True:
        last_orientation = read_display_orientation(adb, serial)
        if last_orientation == orientation:
            return
        if time.monotonic() >= deadline:
            raise RuntimeError(
                f"Device did not reach {orientation} orientation; last observed: {last_orientation}"
            )
        time.sleep(poll_seconds)


def prepare_device(
    adb: str,
    serial: str,
    keep_screen_awake: bool = False,
    orientation: str = "portrait",
    settings: dict[str, str] | None = None,
    applied_settings: dict[str, str] | None = None,
) -> dict[str, str]:
    """Keep Compose activities visible during unattended real-device runs."""
    original = snapshot_device_settings(adb, serial) if settings is None else dict(settings)
    command(adb, serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", check=False)
    command(adb, serial, "shell", "wm", "dismiss-keyguard", check=False)
    command(adb, serial, "shell", "input", "keyevent", "KEYCODE_BACK", check=False)
    command(adb, serial, "shell", "input", "keyevent", "82", check=False)
    requested = apply_device_settings(adb, serial, orientation, keep_screen_awake)
    if applied_settings is not None:
        applied_settings.update(requested)
    if not verify_device_settings(adb, serial, requested):
        raise RuntimeError("Device settings did not reach their requested values")
    if applied_settings is not None:
        applied_settings.update(snapshot_device_settings(adb, serial))
    wait_for_orientation(adb, serial, orientation)
    return original


def restore_device_settings(
    adb: str,
    serial: str,
    settings: dict[str, str],
    restored_status: dict[str, bool] | None = None,
) -> bool:
    """Restore every snapshotted setting and verify each one independently."""
    command_status: dict[str, bool] = {}
    names = [name for name in DEVICE_SETTING_NAMES if name in settings]
    for name in names:
        namespace, key = DEVICE_SETTING_SPECS[name]
        try:
            original = _normalized_setting_value(settings[name])
            if original == "null":
                result = command(adb, serial, "shell", "settings", "delete", namespace, key, check=False)
            else:
                result = command(adb, serial, "shell", "settings", "put", namespace, key, original, check=False)
            command_status[name] = result.returncode == 0
        except Exception:
            command_status[name] = False

    statuses: dict[str, bool] = {}
    for name in names:
        namespace, key = DEVICE_SETTING_SPECS[name]
        try:
            result = command(adb, serial, "shell", "settings", "get", namespace, key, check=False)
            statuses[name] = (
                command_status.get(name) is True
                and result.returncode == 0
                and _setting_matches(_setting_result_value(result), settings[name])
            )
        except Exception:
            statuses[name] = False
    if restored_status is not None:
        restored_status.update(statuses)
    return all(statuses.values()) if statuses else True


def snapshot_task_timezone(adb: str, serial: str) -> dict[str, str]:
    zone = command(adb, serial, "shell", "getprop", "persist.sys.timezone", check=False)
    automatic = command(adb, serial, "shell", "settings", "get", "global", "auto_time_zone", check=False)
    if zone.returncode != 0 or automatic.returncode != 0 or not zone.stdout.strip():
        raise RuntimeError("Cannot snapshot timezone before the task acceptance suite")
    return {"timezone": zone.stdout.strip(), "autoTimeZone": automatic.stdout.strip()}


def restore_task_timezone(adb: str, serial: str, original: dict[str, str]) -> dict[str, bool]:
    # A second, host-side fence also handles test-process death before Kotlin's finally.
    zone = command(adb, serial, "shell", "cmd", "alarm", "set-timezone", original["timezone"], check=False)
    auto_args = ("delete", "global", "auto_time_zone") if original["autoTimeZone"] == "null" else (
        "put", "global", "auto_time_zone", original["autoTimeZone"],
    )
    automatic = command(adb, serial, "shell", "settings", *auto_args, check=False)
    actual = snapshot_task_timezone(adb, serial)
    return {
        "timezoneRestored": zone.returncode == 0 and actual["timezone"] == original["timezone"],
        "autoTimeZoneRestored": automatic.returncode == 0 and actual["autoTimeZone"] == original["autoTimeZone"],
    }


def capture_log_tag_values(adb: str, serial: str) -> dict[str, str]:
    return {
        tag: command(adb, serial, "shell", "getprop", f"log.tag.{tag}", check=False).stdout.strip()
        for tag in PDF_PERFORMANCE_LOG_TAGS
    }


def set_debug_log_tags(adb: str, serial: str) -> dict[str, str]:
    original = capture_log_tag_values(adb, serial)
    changed: list[str] = []
    try:
        for tag in PDF_PERFORMANCE_LOG_TAGS:
            result = command(adb, serial, "shell", "setprop", f"log.tag.{tag}", "DEBUG", check=False)
            if result.returncode != 0:
                raise RuntimeError(f"Unable to enable DEBUG log tag {tag}: {result.stdout}{result.stderr}")
            changed.append(tag)
    except Exception:
        restore_log_tags(adb, serial, {tag: original[tag] for tag in changed})
        raise
    return original


def restore_log_tags(adb: str, serial: str, original: dict[str, str]) -> bool:
    restored = True
    for tag, value in original.items():
        # adb drops an empty positional argument for `shell setprop`, while an empty
        # original property is the normal unset/default state. Send the shell command
        # as one quoted command so the empty value is preserved.
        setprop_command = f"setprop {shlex.quote(f'log.tag.{tag}')} {shlex.quote(value)}"
        result = command(adb, serial, "shell", setprop_command, check=False)
        restored = restored and result.returncode == 0
    return restored


def instrumentation_args(run_id: str, suite: str, extra_args: dict[str, str] | None = None) -> list[str]:
    args = ["-e", "runId", run_id]
    for key, value in (extra_args or {}).items():
        args += ["-e", key, value]
    suite_packages = {
        "workspace": "com.lavacrafter.notes.workspace",
        "data": "com.lavacrafter.notes.data",
    }
    smoke_classes = ",".join((
        "com.lavacrafter.notes.HomeComposeUiTest",
        "com.lavacrafter.notes.SettingsComposeUiTest",
        "com.lavacrafter.notes.ui.toolbar.FloatingNoteToolbarComposeUiTest",
        "com.lavacrafter.notes.workspace.ui.WorkspaceChromeHostComposeUiTest",
        "com.lavacrafter.notes.automation.MainActivityReadingE2eTest",
        "com.lavacrafter.notes.data.PdfImportDeviceIntegrationTest",
        "com.lavacrafter.notes.automation.DeviceFixtureSmokeTest",
    ))
    if suite == "smoke":
        args += ["-e", "class", smoke_classes]
    elif suite == "home":
        args += ["-e", "class", ",".join(HOME_TEST_CLASSES)]
    elif suite == "pdf-performance":
        args += ["-e", "class", ",".join(PDF_PERFORMANCE_TEST_CLASSES), "-e", "pdfPerformance", "true"]
    elif suite == "pdf-regression":
        args += ["-e", "class", ",".join(PDF_REGRESSION_TEST_CLASSES)]
    elif suite == "pdf-motion-regression":
        args += ["-e", "class", ",".join(PDF_MOTION_REGRESSION_TEST_CLASSES)]
    elif suite == "render-memory":
        args += ["-e", "class", ",".join(RENDER_MEMORY_TEST_CLASSES)]
    elif suite == "tasks-phase8":
        args += ["-e", "class", ",".join((
            "com.lavacrafter.notes.tasks.TaskPhase8DeviceTest",
            "com.lavacrafter.notes.tasks.TaskScaleBoardDeviceTest",
        )), "-e", "phase8DeviceSettings", "true"]
    elif suite == "tasks-navigation-phase8":
        args += ["-e", "class", "com.lavacrafter.notes.tasks.TaskNavigationDeviceTest",
                 "-e", "taskWindow", "compact", "-e", "taskFontScale", "1.8",
                 "-e", "taskTheme", "dark", "-e", "taskVisualRun", run_id]
    elif suite == "task-reminders":
        args += ["-e", "class", "com.lavacrafter.notes.tasks.TaskReminderDeviceTest"]
    elif suite == "landscape":
        args += ["-e", "class", ",".join(LANDSCAPE_TEST_CLASSES)]
    elif suite in suite_packages:
        # A package can hold the halves of a cold-start suite too; they only run through that suite.
        args += ["-e", "package", suite_packages[suite], "-e", "notClass", ",".join(PREPARE_TEST_CLASSES)]
    elif suite == "all":
        args += ["-e", "notClass", ",".join(PREPARE_TEST_CLASSES)]
    elif suite != "all":
        args += ["-e", "class", suite]
    return args


def instrumentation_status_codes(transcript: str) -> list[int]:
    """
    The status of every test in order: 1 when it starts, then 0, or -1 and -2 failed, -3 and -4 skipped.
    A test can send a status of its own as well; only those of the runner say how many tests there are.
    """
    codes = []
    of_runner = False
    for line in transcript.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: numtests="):
            of_runner = True
        elif match := re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)\s*", line):
            if of_runner:
                codes.append(int(match[1]))
            of_runner = False
    return codes


def instrumentation_failure_count(transcript: str) -> int:
    return sum(code in (-1, -2) for code in instrumentation_status_codes(transcript))


def instrumentation_transcript_passed(transcript: str) -> bool:
    """
    Decide from the status of the single tests. The summary at the end cannot be relied on alone: with
    many failures it is cut off before "FAILURES!!!".
    """
    if any(marker in transcript for marker in ("FAILURES!!!", "INSTRUMENTATION_FAILED", "shortMsg=Process crashed")):
        return False
    codes = instrumentation_status_codes(transcript)
    if any(code in (-1, -2) for code in codes):
        return False
    started = codes.count(1)
    finished = sum(code <= 0 for code in codes)
    announced = [int(count) for count in re.findall(r"^INSTRUMENTATION_STATUS: numtests=(\d+)\s*$", transcript, re.MULTILINE)]
    return started == finished and finished >= max(announced, default=0)


def every_test_passed(transcript: str) -> bool:
    """Stricter than [instrumentation_transcript_passed]: at least one test ran, and none was skipped."""
    codes = instrumentation_status_codes(transcript)
    return instrumentation_transcript_passed(transcript) and 0 in codes and not any(code in (-3, -4) for code in codes)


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
    timeout = INSTRUMENTATION_TIMEOUT_SECONDS
    try:
        result = command(adb, serial, *args, check=False, timeout=timeout)
    except subprocess.TimeoutExpired as expired:
        partial = "".join(
            part.decode("utf-8", errors="replace") if isinstance(part, bytes) else part
            for part in (expired.stdout, expired.stderr) if part
        )
        note = f"{RUNNER_TIMEOUT_MARKER}: stopped after {timeout:.0f} s"
        # Killing adb leaves the run going on the device; stopping the app ends it, so the
        # device is free for the next run. What the run printed so far is kept either way.
        try:
            command(adb, serial, "shell", "am", "force-stop", APP_PACKAGE, check=False, timeout=30)
        except subprocess.TimeoutExpired:
            note += "; force-stop did not answer within 30 s, the run may still be going"
        output.write_text(f"{partial}\n{note}\n", encoding="utf-8")
        TIMED_OUT_RUNS.append(output.name)
        return False
    transcript = result.stdout + result.stderr
    output.write_text(transcript, encoding="utf-8")
    return result.returncode == 0 and instrumentation_transcript_passed(transcript)


def _measurement_file_path(path: object, run_id: str, iteration: int) -> bool:
    """Accept only the profile app's external files directory and expected name."""
    if not isinstance(path, str):
        return False
    if not isinstance(run_id, str) or "/" in run_id or "\\" in run_id or run_id in {"", ".", ".."}:
        return False
    expected = f"joint-measurement-{run_id}-{iteration}.json"
    prefixes = (
        f"/sdcard/Android/data/{PROFILE_APP_PACKAGE}/files/",
        f"/storage/emulated/0/Android/data/{PROFILE_APP_PACKAGE}/files/",
    )
    return any(path.startswith(prefix) and path[len(prefix):] == expected for prefix in prefixes)


MEASUREMENT_RETRIEVAL_SECONDS = 120.0


def _journal_part_sizes(adb: str, serial: str, path: str, timeout: float) -> dict[str, int] | str:
    """Read the size of every part of one journal with a single short command, or say why not."""
    pattern = path[:-5] + "-part-*.json"
    try:
        # adb shell joins its arguments into one device command line, so the format is quoted to stay one
        # argument there; the pattern is left bare for the device shell to expand.
        result = command(adb, serial, "shell", "stat", "-c", "'%n %s'", pattern, check=False, timeout=timeout)
    except subprocess.TimeoutExpired:
        return "timeout"
    if result.returncode != 0:
        return f"exit {result.returncode}"
    sizes: dict[str, int] = {}
    for line in str(result.stdout).splitlines():
        name, _, size = line.strip().rpartition(" ")
        if name and size.isdigit():
            sizes[name.rsplit("/", 1)[-1]] = int(size)
    return sizes


def _retrieve_profile_measurement(
    adb: str, serial: str, event: dict[str, object], run_id: str, iteration: int, artifact: Path,
    budget_seconds: float = MEASUREMENT_RETRIEVAL_SECONDS,
) -> tuple[dict[str, object] | None, str | None]:
    """Retrieve either a legacy report or the bounded checkpoint journal."""
    deadline = time.monotonic() + budget_seconds

    def retrieve(*args: str) -> subprocess.CompletedProcess:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError("measurement_retrieval_budget_exhausted")
        timeout = min(15.0 if args[0] == "shell" else 30.0, remaining)
        return command(adb, serial, *args, check=False, timeout=timeout)

    path = event.get("measurementPath")
    if not _measurement_file_path(path, run_id, iteration):
        return None, "malformed_measurement_path"
    try:
        result = retrieve("shell", "cat", path)
    except (subprocess.TimeoutExpired, TimeoutError):
        return None, "measurement_manifest_retrieval_timeout"
    artifact.write_text(result.stdout, encoding="utf-8")
    if result.returncode != 0:
        return None, "measurement_file_retrieval_failed"
    try:
        value = json.loads(result.stdout)
    except (TypeError, json.JSONDecodeError):
        return None, "malformed_measurement_json"
    if not isinstance(value, dict):
        return None, "measurement_json_not_object"

    # A journal manifest is deliberately tiny and has no caller-controlled path data.
    if "checkpointVersion" in value or "segmentCount" in value:
        if set(value) != {"checkpointVersion", "segmentCount"}:
            return None, "malformed_measurement_manifest"
        if type(value.get("checkpointVersion")) is not int or value["checkpointVersion"] != 1:
            return None, "malformed_measurement_manifest"
        count = value.get("segmentCount")
        if type(count) is not int or not 1 <= count <= 10_000:
            return None, "malformed_measurement_manifest"
        artifact.with_name(f"{artifact.stem}-manifest.json").write_text(result.stdout, encoding="utf-8")
        # Use bounded batches on one sync transport, not hundreds of remote shell round trips.
        # Sources are derived from the validated path, never arbitrary paths in the manifest.
        journal_directory = artifact.with_name(f"{artifact.stem}-journal")
        journal_directory.mkdir(parents=True, exist_ok=True)
        pulled_indexes: set[int] = set()
        retrieval_interrupted = False
        interruption = "timeout"
        if count >= 32:
            transport = _profile_artifact_transport()
            transfer: dict[str, object] = {"segmentCount": count, "budgetSeconds": budget_seconds, "batches": []}
            transfer_path = artifact.with_name(f"{artifact.stem}-transfer.json")
            started = time.monotonic()
            # Sizes first, so a run that cannot read the journal still says how large it was.
            sizes = _journal_part_sizes(adb, serial, path, min(15.0, max(deadline - started, 0.0)))
            if isinstance(sizes, dict) and not sizes:
                sizes = "no parts listed"
            if isinstance(sizes, dict):
                transfer.update(partsListed=len(sizes), totalBytes=sum(sizes.values()),
                                largestPartBytes=max(sizes.values(), default=0))
            else:
                transfer["sizeError"] = sizes
            print(f"measurement journal {artifact.stem}: {count} parts, "
                  f"{transfer.get('totalBytes', 'unknown')} bytes", flush=True)
            # The whole-journal limits used to bound one tar of every part; now that each tar reads one
            # batch, what is left of them goes with each batch so a runaway journal is still stopped.
            compressed_total = decoded_total = 0
            for indexes in transport.journal_batches(count):
                remaining = deadline - time.monotonic()
                batch: dict[str, object] = {"first": indexes[0], "last": indexes[-1]}
                transfer["batches"].append(batch)
                if remaining <= 0:
                    batch["error"] = "budget exhausted"
                    retrieval_interrupted = True
                    break
                batch_started = time.monotonic()
                try:
                    compressed, decoded = transport.pull_gzip_journal(
                        command, adb, serial, path, indexes, journal_directory, timeout=min(60.0, remaining),
                        compressed_allowance=transport.MAX_COMPRESSED_BYTES - compressed_total,
                        decoded_allowance=transport.MAX_JOURNAL_BYTES - decoded_total)
                    compressed_total += compressed
                    decoded_total += decoded
                    batch.update(compressedBytes=compressed, decodedBytes=decoded)
                    pulled_indexes.update(indexes)
                except subprocess.TimeoutExpired:
                    batch["error"] = "timeout"
                    retrieval_interrupted = True
                except RuntimeError as error:
                    batch["error"] = str(error)[:500]
                    retrieval_interrupted = True
                    interruption = "failure"
                batch["seconds"] = round(time.monotonic() - batch_started, 3)
                transfer_path.write_text(json.dumps(transfer, indent=2) + "\n", encoding="utf-8")
                if retrieval_interrupted:
                    # Stop at the first failed batch: no more commands to a device that may be gone.
                    break
            transfer["seconds"] = round(time.monotonic() - started, 3)
            transfer_path.write_text(json.dumps(transfer, indent=2) + "\n", encoding="utf-8")
        for first in range(1, count + 1, 64) if count < 32 else ():
            indexes = list(range(first, min(first + 64, count + 1)))
            sources = [path[:-5] + f"-part-{index:05d}.json" for index in indexes]
            # A failed multi-file pull can still deliver valid earlier parts.
            # Use a fresh destination so leftovers from an older retrieval cannot
            # fill gaps, then validate every delivered part below as usual.
            pull_timed_out = False
            with tempfile.TemporaryDirectory(prefix=f"pull-{first:05d}-", dir=journal_directory) as batch_directory:
                try:
                    retrieve("pull", *sources, batch_directory)
                except (subprocess.TimeoutExpired, TimeoutError):
                    pull_timed_out = True
                for index, source in zip(indexes, sources):
                    name = source.rsplit("/", 1)[-1]
                    delivered = Path(batch_directory) / name
                    if delivered.is_file():
                        shutil.copyfile(delivered, journal_directory / name)
                        shutil.copyfile(delivered, artifact.with_name(f"{artifact.stem}-part-{index:05d}.json"))
                        pulled_indexes.add(index)
            if pull_timed_out or time.monotonic() >= deadline:
                retrieval_interrupted = True
                break
        segments: list[dict[str, object]] = []
        for index in range(1, count + 1):
            segment_path = path[:-5] + f"-part-{index:05d}.json"
            pulled = journal_directory / segment_path.rsplit("/", 1)[-1]
            if retrieval_interrupted and (index not in pulled_indexes or not pulled.is_file()):
                partial, _ = _merge_measurement_segments(segments, artifact, None)
                if partial is not None:
                    artifact.write_text(json.dumps(partial, ensure_ascii=False), encoding="utf-8")
                return partial, (f"compressed_measurement_part_{index:05d}_retrieval_failed" if interruption == "failure"
                                 else f"measurement_part_{index:05d}_retrieval_timeout")
            try:
                part = (subprocess.CompletedProcess([], 0, stdout=pulled.read_text(encoding="utf-8"), stderr="")
                    if index in pulled_indexes and pulled.is_file() else retrieve("shell", "cat", segment_path))
            except (subprocess.TimeoutExpired, TimeoutError):
                partial, _ = _merge_measurement_segments(segments, artifact, None)
                if partial is not None:
                    artifact.write_text(json.dumps(partial, ensure_ascii=False), encoding="utf-8")
                return partial, f"measurement_part_{index:05d}_retrieval_timeout"
            if part.returncode != 0:
                partial, _ = _merge_measurement_segments(segments, artifact, None)
                if partial is not None:
                    artifact.write_text(json.dumps(partial, ensure_ascii=False), encoding="utf-8")
                return partial, f"missing_measurement_part_{index:05d}"
            artifact.with_name(f"{artifact.stem}-part-{index:05d}.json").write_text(
                part.stdout, encoding="utf-8"
            )
            try:
                segment = json.loads(part.stdout)
            except (TypeError, json.JSONDecodeError):
                partial, _ = _merge_measurement_segments(segments, artifact, None)
                if partial is not None:
                    artifact.write_text(json.dumps(partial, ensure_ascii=False), encoding="utf-8")
                return partial, f"malformed_measurement_part_{index:05d}"
            if not isinstance(segment, dict):
                partial, _ = _merge_measurement_segments(segments, artifact, None)
                if partial is not None:
                    artifact.write_text(json.dumps(partial, ensure_ascii=False), encoding="utf-8")
                return partial, f"malformed_measurement_part_{index:05d}"
            segments.append(segment)
        artifact.with_name(f"{artifact.stem}-manifest.json").write_text(result.stdout, encoding="utf-8")
        merged, merge_error = _merge_measurement_segments(segments, artifact, value)
        if merge_error:
            if merged is not None:
                artifact.write_text(json.dumps(merged, ensure_ascii=False), encoding="utf-8")
            return merged, merge_error
        value = merged
        if retrieval_interrupted:
            return value, "measurement_journal_retrieval_timeout"
    else:
        artifact.write_text(result.stdout, encoding="utf-8")
    errors = _measurement_contract().validate_measurement(value)
    if errors:
        return value, "invalid_measurement:" + ";".join(errors[:3])
    return value, None


def _merge_measurement_segments(
    segments: list[dict[str, object]], artifact: Path, manifest: dict[str, object] | None,
) -> tuple[dict[str, object] | None, str | None]:
    """Merge bounded snapshots while retaining the newest scalar/header values."""
    if not segments:
        return None, "measurement_journal_has_no_segments"
    contract = _measurement_contract()
    for segment in segments:
        if contract.validate_measurement_header(segment) or segment.get("schemaVersion") != segments[0].get("schemaVersion"):
            return dict(segment), "incompatible_measurement_segment_header"
        cost = segment.get("measurementCost")
        if not isinstance(cost, dict) or any(type(cost.get(key)) is not int or not 0 <= cost[key] <= 2**63 - 1 for key in ("sampleCount", "totalNanos", "maxNanos", "retainedBytesEstimate")):
            return dict(segment), "malformed_measurement_segment_cost"
    keyed = {"stops": "stopId", "frames": "frameToken", "workloads": "startedAtNanos", "coldViews": "coldViewId"}
    merged = dict(segments[-1])
    arrays: dict[str, list[dict[str, object]]] = {}
    for field, key in keyed.items():
        items: dict[int, dict[str, object]] = {}
        for segment in segments:
            values = segment.get(field)
            if not isinstance(values, list):
                return merged, f"malformed_measurement_{field}_array"
            segment_ids: set[int] = set()
            for item in values:
                if not isinstance(item, dict) or type(item.get(key)) is not int or isinstance(item.get(key), bool):
                    return merged, f"malformed_measurement_{field}_array"
                if item[key] <= 0 or item[key] in segment_ids:
                    return merged, f"duplicate_or_invalid_measurement_{field}_id"
                segment_ids.add(item[key])
                item = dict(item)
                item[key] = int(item[key])
                items[item[key]] = item
        arrays[field] = list(items.values())
    tasks = []
    for segment in segments:
        values = segment.get("tasks")
        if not isinstance(values, list) or any(not isinstance(item, dict) for item in values):
            return merged, "malformed_measurement_tasks_array"
        tasks.extend(values)
    merged.update(arrays)
    merged["tasks"] = tasks
    # Record-only page-demand timelines; segments before them have none, and each export clears them.
    if any("pageDemands" in segment for segment in segments):
        merged["pageDemands"] = [item for segment in segments for item in segment.get("pageDemands") or []]
        merged["pageDemandOverflowCount"] = sum(segment.get("pageDemandOverflowCount") or 0 for segment in segments)
    # Record-only per-key residency; cleared by each export like pageDemands.
    if any("residencyEvents" in segment for segment in segments):
        merged["residencyEvents"] = [item for segment in segments for item in segment.get("residencyEvents") or []]
        merged["residencyOverflowCount"] = sum(segment.get("residencyOverflowCount") or 0 for segment in segments)
    artifact.write_text(json.dumps(merged, ensure_ascii=False), encoding="utf-8")
    return merged, None


def run_profile_workload(
    adb: str,
    serial: str,
    run_id: str,
    output: Path,
    suite: str,
    refresh_rate: str | None = None,
    iterations: int = 1,
    measurement_retrieval_seconds: float = MEASUREMENT_RETRIEVAL_SECONDS,
    scenarios: tuple[str, ...] | None = None,
) -> bool:
    """Start a profile-only workload and wait for its structured completion marker.

    scenarios limits profile-canvas-performance to those scenarios (see parse_canvas_scenario_filter). An iteration
    whose measurement only fails the measurement contract fails the run but does not stop the later iterations:
    the report keeps every iteration's reasons, and the scenario numbers stay usable for a diagnosis.
    """
    if suite not in PROFILE_SUITES:
        raise ValueError(f"Unsupported profile workload: {suite}")
    configurations = {
        "profile-baseline": (
            "ProfileBaselineActivity", "LavaProfileBaseline", "profile-pdf-baseline",
            "profile-baseline-complete", "profile-baseline-failed", 90.0,
        ),
        "profile-performance": (
            "ProfilePerformanceActivity", "LavaProfilePerformance", "profile-performance",
            "profile-performance-complete", "profile-performance-failed", 300.0,
        ),
        "profile-canvas-performance": (
            "ProfileCanvasPerformanceActivity", "LavaProfileCanvas", "profile-canvas-performance",
            "profile-canvas-performance-complete", "profile-canvas-performance-failed", 2400.0,
        ),
    }
    activity, event_tag, event_step, complete_event, failed_event, timeout_seconds = configurations[suite]
    component = f"{APP_PACKAGE}/com.lavacrafter.notes.automation.{activity}"
    requested_iterations = iterations if suite == "profile-canvas-performance" else 1
    if requested_iterations < 1:
        raise ValueError("Profile workload iterations must be at least one")
    if scenarios is not None and suite != "profile-canvas-performance":
        raise ValueError("Only profile-canvas-performance can be limited to scenarios")
    # The host sends HOME and brings the Activity back only for the background idle scenario.
    needs_background = suite == "profile-canvas-performance" and (
        scenarios is None or "canvas-background-idle" in scenarios
    )
    transcripts: list[str] = []
    all_events: list[dict[str, object]] = []
    all_passed = True
    stopped = False
    expected_identity: dict[str, str] | None = None
    if suite == "profile-canvas-performance":
        try:
            expected_identity = snapshot_device_identity(adb, serial)
            all_events.append(_identity_event(run_id, 0, "baseline", expected_identity, expected_identity, None))
        except RuntimeError as error:
            reason = str(error)
            all_events.append(_identity_event(run_id, 0, "baseline", {}, None, reason))
            transcripts.append(f"device identity guard failed: {reason}\n")
            all_passed = False
            stopped = True

    for iteration in range(1, requested_iterations + 1):
        if stopped:
            break
        if suite == "profile-canvas-performance":
            observed, identity_error = verify_device_identity(adb, serial, expected_identity or {})
            all_events.append(_identity_event(
                run_id, iteration, "before", expected_identity or {}, observed, identity_error,
            ))
            if identity_error:
                transcripts.append(f"device identity guard failed before iteration {iteration}: {identity_error}\n")
                all_passed = False
                break
            command(adb, serial, "shell", "am", "force-stop", APP_PACKAGE, check=False)
        start_args = ["shell", "am", "start", "-W", "-n", component, "--es", "runId", run_id]
        if refresh_rate and suite in {"profile-performance", "profile-canvas-performance"}:
            start_args += ["--es", "targetRefreshHz", refresh_rate]
        if suite == "profile-canvas-performance":
            start_args += ["--ei", "iteration", str(iteration)]
            if scenarios is not None:
                start_args += ["--es", "scenarios", ",".join(scenarios)]
        started = command(adb, serial, *start_args, check=False)
        transcript = started.stdout + started.stderr
        transcripts.append(transcript)
        if started.returncode != 0 or "Error type" in transcript or "Error:" in transcript:
            all_passed = False
            break

        deadline = time.monotonic() + timeout_seconds
        iteration_events: list[dict[str, object]] = []
        observed_event_counts: dict[str, int] = {}
        iteration_path = output.with_name(f"{suite}-iteration-{iteration:02d}.jsonl")
        if suite == "profile-canvas-performance":
            iteration_path.write_text("", encoding="utf-8")
        backgrounded = False
        resumed = False
        while time.monotonic() < deadline:
            dumped = command(
                adb, serial, "shell", "logcat", "-d", "-v", "raw", "-s", f"{event_tag}:I",
                check=False,
            )
            observed = _structured_events(dumped.stdout + dumped.stderr, event_step, run_id)
            window_events = [
                event for event in observed
                if suite != "profile-canvas-performance" or event.get("iteration") == iteration
            ]
            previous_count = len(iteration_events)
            _merge_profile_event_window(iteration_events, observed_event_counts, window_events)
            if suite == "profile-canvas-performance" and len(iteration_events) > previous_count:
                with iteration_path.open("a", encoding="utf-8") as stream:
                    for event in iteration_events[previous_count:]:
                        stream.write(json.dumps(event, ensure_ascii=False) + "\n")
            event_names = {event.get("event") for event in iteration_events}
            if suite == "profile-canvas-performance" and "background-idle-ready" in event_names and not backgrounded:
                home = command(adb, serial, "shell", "input", "keyevent", "KEYCODE_HOME", check=False)
                transcripts.append(home.stdout + home.stderr)
                backgrounded = home.returncode == 0
                if not backgrounded:
                    all_passed = False
                    break
            if suite == "profile-canvas-performance" and "background-idle-observed" in event_names and not resumed:
                resume_args = [
                    "shell", "am", "start", "-W", "-n", component,
                    "--ez", "resumeExisting", "true", "--es", "runId", run_id,
                    "--ei", "iteration", str(iteration),
                ]
                resumed_result = command(adb, serial, *resume_args, check=False)
                transcripts.append(resumed_result.stdout + resumed_result.stderr)
                resumed = resumed_result.returncode == 0
                if not resumed:
                    all_passed = False
                    break
            if complete_event in event_names or failed_event in event_names:
                break
            if suite == "profile-canvas-performance":
                pid = command(adb, serial, "shell", "pidof", APP_PACKAGE, check=False)
                if pid.returncode != 0 or not pid.stdout.strip():
                    all_passed = False
                    break
            time.sleep(0.25)

        all_events.extend(iteration_events)
        if suite == "profile-canvas-performance":
            iteration_path.write_text(
                "\n".join(json.dumps(event, ensure_ascii=False) for event in iteration_events) + "\n",
                encoding="utf-8",
            )
        event_names = {event.get("event") for event in iteration_events}
        iteration_passed = complete_event in event_names and failed_event not in event_names
        contract_only_failure = False
        if suite == "profile-canvas-performance":
            if needs_background:
                iteration_passed = iteration_passed and backgrounded and resumed
            workload_completed = iteration_passed
            measurement_events = [event for event in iteration_events if event.get("event") == "measurement-file"]
            measurement, measurement_error = (
                _retrieve_profile_measurement(
                    adb, serial, measurement_events[0], run_id, iteration,
                    output.with_name(f"joint-measurement-{iteration}.json"),
                    measurement_retrieval_seconds,
                ) if len(measurement_events) == 1 else (None, "missing_or_duplicate_measurement_file_event")
            )
            if measurement_error:
                transcripts.append(f"measurement retrieval failed: {measurement_error}\n")
                iteration_passed = False
                contract_only_failure = workload_completed and measurement_error.startswith("invalid_measurement:")
                all_events.append({
                    "runId": run_id, "step": "profile-canvas-performance", "event": "measurement-error",
                    "iteration": iteration, "measurementError": measurement_error,
                    "measurement": measurement,
                })
            if isinstance(measurement, dict):
                all_events.append({
                    "runId": run_id, "step": "profile-canvas-performance", "event": "joint-measurement",
                    "iteration": iteration, "measurementFile": f"joint-measurement-{iteration}.json",
                    "measurementSha256": _file_sha256(output.with_name(f"joint-measurement-{iteration}.json")),
                    "measurementError": measurement_error,
                })
            # No raw measurement survives into the next iteration's control-event journal.
            measurement = None
            observed, identity_error = verify_device_identity(adb, serial, expected_identity or {})
            all_events.append(_identity_event(
                run_id, iteration, "after", expected_identity or {}, observed, identity_error,
            ))
            if identity_error:
                transcripts.append(f"device identity guard failed after iteration {iteration}: {identity_error}\n")
                iteration_passed = False
                contract_only_failure = False
        all_passed = all_passed and iteration_passed
        if not iteration_passed and not contract_only_failure:
            break

    output.write_text("\n".join(transcripts), encoding="utf-8")
    output.with_name(f"{suite}.jsonl").write_text(
        "\n".join(json.dumps(event, ensure_ascii=False) for event in all_events) + ("\n" if all_events else ""),
        encoding="utf-8",
    )
    return all_passed and len({event.get("iteration") for event in all_events if event.get("event") == complete_event}) >= requested_iterations


def _merge_profile_event_window(
    retained: list[dict[str, object]], seen_counts: dict[str, int],
    observed: list[dict[str, object]],
) -> None:
    """Retain earlier logcat windows without multiplying overlapping replayed records.

    Multiplicity within a window is preserved: two actual identical milestone records must
    still fail duplicate-event validation, rather than being hidden by set deduplication.
    """
    window_counts: dict[str, int] = {}
    for event in observed:
        key = json.dumps(event, sort_keys=True, ensure_ascii=False)
        count = window_counts.get(key, 0) + 1
        window_counts[key] = count
        if count > seen_counts.get(key, 0):
            retained.append(event)
    for key, count in window_counts.items():
        seen_counts[key] = max(seen_counts.get(key, 0), count)


def _structured_events(
    events_text: str,
    step: str,
    run_id: str | None = None,
) -> list[dict[str, object]]:
    events: list[dict[str, object]] = []
    for line in events_text.splitlines():
        start = line.find("{")
        if start < 0:
            continue
        try:
            event = json.loads(line[start:])
        except json.JSONDecodeError:
            continue
        if (
            isinstance(event, dict)
            and event.get("step") == step
            and (run_id is None or event.get("runId") == run_id)
        ):
            events.append(event)
    return events


def parse_profile_baseline_events(events_text: str) -> dict[str, object]:
    events = _structured_events(events_text, "profile-pdf-baseline")
    complete = next((event for event in reversed(events) if event.get("event") == "profile-baseline-complete"), None)
    samples = [event for event in events if event.get("event") == "profile-baseline-sample"]
    valid = (
        isinstance(complete, dict)
        and complete.get("buildType") == "profile"
        and complete.get("profileable") is True
        and len(samples) == 12
        and all(isinstance(event.get("durationMs"), (int, float)) and event["durationMs"] >= 0 for event in samples)
    )
    return {"valid": valid, "sampleCount": len(samples), "complete": complete, "events": events}


def parse_profile_performance_events(events_text: str) -> dict[str, object]:
    """Validate the profileable micro-workload event contract without using debug diagnostics."""
    events = _structured_events(events_text, "profile-performance")
    complete = next((event for event in reversed(events) if event.get("event") == "profile-performance-complete"), None)
    scenarios = [event for event in events if event.get("event") == "scenario-result"]
    expected = {
        "frame-pacing",
        "strokes-50k",
        "math-graph-zoom",
        "pdf-cold-open-scroll",
        "pdf-export",
        "pdf-pane-resident",
        "reading-idle-power",
    }
    observed = {str(event.get("scenario")) for event in scenarios}
    valid = (
        isinstance(complete, dict)
        and complete.get("buildType") == "profile"
        and complete.get("profileable") is True
        and expected <= observed
        and len([event for event in scenarios if event.get("scenario") == "pdf-cold-open-scroll"]) == 3
        and len([event for event in scenarios if event.get("scenario") == "pdf-export"]) == 3
        and len([event for event in scenarios if event.get("scenario") == "pdf-pane-resident"]) == 3
    )
    return {"valid": valid, "scenarioCount": len(scenarios), "complete": complete, "events": events}


# Scenario names a profile-canvas-performance run can be limited to (--scenarios), in workload order, with the
# scenario-result events each reports. Mirrors ProfileCanvasScenarioFilter in the profile app. "joint" names the
# joint measurement workloads, which report into the measurement journal only.
CANVAS_SCENARIO_RESULT_COUNTS = {
    "canvas-strokes": 3,
    "history-handoff": 1,
    "canvas-pdf": 3,
    "canvas-mixed": 1,
    "joint": 0,
    "canvas-reading-idle": 1,
    "canvas-hidden-idle": 1,
    "canvas-background-idle": 1,
    "canvas-panes": 3,
}


def parse_canvas_scenario_filter(value: str | None) -> tuple[str, ...] | None:
    """Comma-separated scenario names in workload order; None (absent, blank or every name) is the whole workload."""
    if value is None or not value.strip():
        return None
    requested = {name.strip() for name in value.split(",") if name.strip()}
    unknown = requested - CANVAS_SCENARIO_RESULT_COUNTS.keys()
    if unknown:
        raise ValueError(f"unknown canvas profile scenarios: {', '.join(sorted(unknown))}")
    if not requested:
        raise ValueError("no canvas profile scenario selected")
    if "history-handoff" in requested and "canvas-strokes" not in requested:
        raise ValueError("history-handoff continues the canvas-strokes session and needs canvas-strokes")
    if requested == CANVAS_SCENARIO_RESULT_COUNTS.keys():
        return None
    return tuple(name for name in CANVAS_SCENARIO_RESULT_COUNTS if name in requested)


CANVAS_SCENARIO_CARDINALITY = {
    "canvas-strokes": ("strokeCount", frozenset((1_000, 10_000, 50_000))),
    "canvas-pdf": ("pageCount", frozenset((100, 300, 1_000))),
    "canvas-panes": ("paneCount", frozenset((1, 2, 3))),
}
CANVAS_SINGLE_SCENARIOS = frozenset((
    "history-handoff",
    "canvas-mixed",
    "canvas-reading-idle",
    "canvas-hidden-idle",
    "canvas-background-idle",
))
CANVAS_COUNTER_FIELDS = frozenset((
    "workspaceRouteEntries",
    "canvasScreenEntries",
    "persistentLayerHostCreations",
    "sceneFullBuilds",
    "sceneFastPaths",
    "contentSorts",
    "mathRendererEntries",
    "mathOffscreenSkips",
    "imageRendererEntries",
    "pdfSourceFileChecks",
    "pdfDrawSourceFileChecks",
    "pdfSourceRevisions",
    "pdfDrawSourceRevisions",
    "pdfTilePlans",
    "pdfDrawTilePlans",
    "pdfDraws",
    "pdfRasterCompletions",
    "historyFullCaptures",
    "historyDeltaCaptures",
    "historyRenderFallbacks",
    "suspendedQueueEvents",
    "suspendedRasterEvents",
    "suspendedRetryEvents",
))
# Optional for older Stage A reports; new profiles expose actual History plan and worker counts.
CANVAS_OPTIONAL_COUNTER_FIELDS = frozenset((
    "historyDemandPublications", "historyVisibleHighRequests", "historyGuardHighRequests",
    "historyHighRasterStarts", "historyHighRasterCompletions",
))
CANVAS_REQUIRED_ZERO_COUNTERS = frozenset((
    "pdfDrawSourceFileChecks",
    "pdfDrawSourceRevisions",
    "pdfDrawTilePlans",
))
CANVAS_REQUIRED_POSITIVE_COUNTERS = CANVAS_COUNTER_FIELDS - frozenset((
    "mathOffscreenSkips",
    "suspendedQueueEvents",
    "suspendedRasterEvents",
    "suspendedRetryEvents",
)) - CANVAS_REQUIRED_ZERO_COUNTERS
CANVAS_PROCESS_FIELDS = frozenset((
    "elapsedMs",
    "processCpuTimeMs",
    "processCpuPercent",
    "wakeups",
    "energyCounterNwh",
    "chargeCounterUah",
    "thermalStatusStart",
    "thermalStatusEnd",
))


def _canvas_scenario_key(event: dict[str, object]) -> tuple[object, ...]:
    return tuple(event.get(field) for field in ("scenario", "strokeCount", "pageCount", "paneCount"))


def _numeric_distribution(values: list[float]) -> dict[str, object]:
    return {
        "count": len(values),
        "values": [_rounded(value) for value in values],
        "min": _rounded(min(values)) if values else None,
        "p25": _percentile(values, 0.25),
        "median": _rounded(statistics.median(values)) if values else None,
        "p75": _percentile(values, 0.75),
        "max": _rounded(max(values)) if values else None,
    }


def _flatten_numeric_fields(value: object, prefix: str = "") -> dict[str, float]:
    flattened: dict[str, float] = {}
    if isinstance(value, dict):
        for key, child in value.items():
            child_prefix = f"{prefix}.{key}" if prefix else str(key)
            flattened.update(_flatten_numeric_fields(child, child_prefix))
    else:
        number = _json_number(value)
        if number is not None:
            flattened[prefix] = number
    return flattened


def _canvas_distributions(
    runs: list[dict[str, object]],
) -> tuple[list[dict[str, object]], list[dict[str, object]]]:
    scenarios_by_key: dict[tuple[object, ...], list[dict[str, object]]] = {}
    for run in runs:
        for scenario in run.get("scenarios", []):
            if isinstance(scenario, dict):
                scenarios_by_key.setdefault(_canvas_scenario_key(scenario), []).append(scenario)
    distributions: list[dict[str, object]] = []
    medians: list[dict[str, object]] = []
    identity_fields = ("scenario", "strokeCount", "pageCount", "paneCount")
    ignored_numeric = {"iteration", "elapsedRealtimeMs", *identity_fields[1:]}
    for key, samples in sorted(scenarios_by_key.items(), key=lambda item: str(item[0])):
        metrics: dict[str, list[float]] = {}
        top_level_metrics: dict[str, list[float]] = {}
        for sample in samples:
            for name, number in _flatten_numeric_fields(sample).items():
                if name not in ignored_numeric:
                    metrics.setdefault(name, []).append(number)
            for name, value in sample.items():
                number = _json_number(value)
                if name not in ignored_numeric and number is not None:
                    top_level_metrics.setdefault(name, []).append(number)
        identity = {
            field: samples[0].get(field)
            for field in identity_fields
            if samples[0].get(field) is not None
        }
        distributions.append({
            **identity,
            "sampleCount": len(samples),
            "metrics": {name: _numeric_distribution(values) for name, values in sorted(metrics.items())},
        })
        medians.append({
            **identity,
            **{
                name: _rounded(statistics.median(values))
                for name, values in sorted(top_level_metrics.items())
                if values
            },
        })
    return distributions, medians


def phase1_required_groups() -> set[tuple]:
    """Predeclared descriptive matrix, not a reduction of final quality/performance gates."""
    core = ("ordinary-pan", "manual-fast-pan", "fling-natural", "fling-brake", "scrollbar-medium",
            "scrollbar-extreme", "pinch-6.75-to10", "write-then-move", "erase-neighbours")
    selected = ("ordinary-pan", "manual-fast-pan", "pinch-6.75-to10", "write-then-move", "erase-neighbours")
    groups = {(f"joint-v1:{fixture}", f"input-v1:{trajectory}", 1, cache)
              for fixture in ("fine:dense", "vector:long", "scan:distributed", "mixed:overlap", "fine:large-delete")
              for trajectory in (core if fixture == "fine:dense" else selected)
              for cache in ("cold-raster", "warm-raster")}
    groups.update((None, "input-v1:multi-pane-pan", pane, cache)
                  for pane in (1, 2, 3) for cache in ("cold-raster", "warm-raster"))
    groups.update((None, f"programmatic-evidence-v1:{label}", 1, cache)
                  for label in ("long-document", "pdf-pages-100", "pdf-pages-300", "pdf-pages-1000")
                  for cache in ("cold-raster", "warm-raster"))
    return groups


def _validate_stopped_motion_observations(workload: dict, stop: dict) -> list[str]:
    """Baseline terminal facts, not joint-HIGH supply or committed-frame completion."""
    observations = workload.get("motionStopObservations")
    if not isinstance(observations, list) or len(observations) < 2:
        return ["motion_stopped_observations_missing"]
    generation = stop.get("operationGeneration")
    target = stop.get("target") if isinstance(stop.get("target"), dict) else {}
    source = ("Scrollbar" if workload.get("trajectoryId") in ("input-v1:scrollbar-medium", "input-v1:scrollbar-cancel") else
              "Fling" if workload.get("trajectoryId") in ("input-v1:fling-natural", "input-v1:fling-brake") else "ManualPan")
    reasons = []
    if (type(generation) is not int or generation < 0 or
        stop.get("source") != {"Scrollbar": "scrollbar", "Fling": "fling", "ManualPan": "touch"}[source]):
        reasons.append("motion_stopped_facts_changed")
    times = [_json_number(o.get("observedAtNanos")) if isinstance(o, dict) else None for o in observations]
    stopped = _json_number(stop.get("stoppedAtNanos"))
    published = _json_number(stop.get("firstDemandPublishedAtNanos"))
    if (stopped is None or published is None or any(t is None or t < max(stopped, published) for t in times) or
        any(b <= a for a, b in zip(times, times[1:]) if a is not None and b is not None) or
        times[0] is None or times[-1] is None or times[-1] - times[0] < 200_000_000):
        reasons.append("motion_stopped_observation_window_invalid")
    for observation in observations:
        if not isinstance(observation, dict):
            reasons.append("motion_stopped_facts_changed"); continue
        motion = observation.get("motion") if isinstance(observation.get("motion"), dict) else {}
        layers = motion.get("layers") if isinstance(motion.get("layers"), dict) else {}
        if (observation.get("stopId") != stop.get("stopId") or
            any(observation.get(k) is not False for k in ("navigationActive", "touchNavigationAccepted", "scrollbarAccepted")) or
            motion.get("ownerId") != target.get("ownerId") or motion.get("operationGeneration") != generation or
            motion.get("renderingActive") is not True or
            any(motion.get(k) is not False for k in ("contactActive", "animationActive", "realtimeInk")) or
            set(layers) != {"pdf", "ink"}):
            reasons.append("motion_stopped_facts_changed")
        for layer in ("pdf", "ink"):
            facts = layers.get(layer) if isinstance(layers.get(layer), dict) else {}
            scale = _json_number(target.get("liveScale"))
            if (scale is None or facts.get("viewport") != target.get("viewport") or
                facts.get("operationGeneration") != generation or facts.get("state") != "Settled" or
                facts.get("phase") != "Idle" or facts.get("source") != source or
                any(_json_number(facts.get(k)) != scale for k in ("liveScale", "requestedScale", "appliedScale", "stableScale", "rasterTargetScale"))):
                reasons.append("motion_stopped_facts_changed")
    return sorted(set(reasons))


def parse_profile_canvas_performance_events(
    events_text: str,
    minimum_iterations: int = 5,
    measurement_root: Path | None = None,
) -> dict[str, object]:
    """Validate and summarize repeated real-Canvas profile runs."""
    events = _structured_events(events_text, "profile-canvas-performance")
    grouped: dict[int, list[dict[str, object]]] = {}
    reasons: list[str] = []
    identity_provenance: list[dict[str, object]] = []
    for event in events:
        if event.get("event") == "device-identity":
            identity_provenance.append(event)
            if event.get("phase") == "baseline":
                continue
        iteration_number = _json_number(event.get("iteration"))
        if iteration_number is None or int(iteration_number) != iteration_number or iteration_number < 1:
            reasons.append("invalid_iteration")
            continue
        grouped.setdefault(int(iteration_number), []).append(event)

    runs: list[dict[str, object]] = []
    starts: list[dict[str, object]] = []
    per_run_measurements: list[dict[str, object]] = []
    measurement_errors: list[str] = []
    contract = _measurement_contract()
    # The app reports the scenarios a run was limited to in its start event; absent means the whole workload.
    run_filters: list[tuple[str, ...] | None] = []
    for iteration, iteration_events in sorted(grouped.items()):
        start = next((event for event in iteration_events if event.get("event") == "profile-canvas-performance-start"), None)
        complete = next((event for event in reversed(iteration_events) if event.get("event") == "profile-canvas-performance-complete"), None)
        scenarios = [event for event in iteration_events if event.get("event") == "scenario-result"]
        failed = [event for event in iteration_events if event.get("event") == "profile-canvas-performance-failed"]
        measurement_events = [event for event in iteration_events if event.get("event") == "joint-measurement"]
        identity_events = [event for event in iteration_events if event.get("event") == "device-identity"]
        run_reasons: list[str] = []
        if identity_events:
            phases = {event.get("phase") for event in identity_events}
            if phases != {"before", "after"} or any(event.get("identityValid") is not True for event in identity_events):
                run_reasons.append("device_identity_guard_failed")
        measurement = None
        if len(measurement_events) != 1:
            run_reasons.append("joint_measurement_missing_or_duplicate")
        else:
            measurement, reference_error = _load_profile_measurement(measurement_events[0], iteration, measurement_root)
            measurement_validation = [reference_error] if reference_error else contract.validate_measurement(measurement)
            if measurement_validation:
                run_reasons.append("joint_measurement_invalid")
                measurement_errors.extend(f"iteration {iteration}: {error}" for error in measurement_validation)
            else:
                per_run_measurements.append({"iteration": iteration, "measurement": measurement, "valid": True})
        if not per_run_measurements or per_run_measurements[-1].get("iteration") != iteration:
            # Keep a positional record for failed, timed-out, missing, or malformed runs.
            per_run_measurements.append({"iteration": iteration, "measurement": measurement, "valid": False})
        if not isinstance(start, dict) or start.get("buildType") != "profile" or start.get("profileable") is not True:
            run_reasons.append("invalid_start_event")
        else:
            starts.append(start)
        if not isinstance(complete, dict) or complete.get("buildType") != "profile" or complete.get("profileable") is not True:
            run_reasons.append("invalid_complete_event")
        if failed:
            run_reasons.append("failure_event")
        reported_filter = start.get("scenarioFilter") if isinstance(start, dict) else None
        try:
            if reported_filter is not None and (
                not isinstance(reported_filter, list) or not all(isinstance(name, str) for name in reported_filter)
            ):
                raise ValueError("scenario filter is not a list of names")
            scenario_filter = parse_canvas_scenario_filter(",".join(reported_filter) if reported_filter else None)
        except ValueError:
            run_reasons.append("invalid_scenario_filter")
            scenario_filter = None
        run_filters.append(scenario_filter)

        def selected(name: str) -> bool:
            return scenario_filter is None or name in scenario_filter

        expected_scenario_count = sum(count for name, count in CANVAS_SCENARIO_RESULT_COUNTS.items() if selected(name))
        if len(scenarios) != expected_scenario_count or (
            isinstance(complete, dict) and complete.get("scenarioCount") != expected_scenario_count
        ):
            run_reasons.append("scenario_count_mismatch")

        for scenario_name, (field, all_values) in CANVAS_SCENARIO_CARDINALITY.items():
            expected_values = all_values if selected(scenario_name) else frozenset()
            matching = [scenario for scenario in scenarios if scenario.get("scenario") == scenario_name]
            observed_values = {
                int(value) for scenario in matching
                if (value := _json_number(scenario.get(field))) is not None and int(value) == value
            }
            if len(matching) != len(expected_values) or observed_values != set(expected_values):
                run_reasons.append(f"{scenario_name}_cardinality_mismatch")
        for scenario_name in CANVAS_SINGLE_SCENARIOS:
            if sum(scenario.get("scenario") == scenario_name for scenario in scenarios) != int(selected(scenario_name)):
                run_reasons.append(f"{scenario_name}_cardinality_mismatch")

        pdf_scenarios = [scenario for scenario in scenarios if scenario.get("scenario") == "canvas-pdf"]
        # Phase one retains this legacy scenario in the inventory, but the joint
        # measurement is the evidence for final convergence.  A timeout here is
        # not, by itself, a failed profile run.
        stroke_scenarios = [scenario for scenario in scenarios if scenario.get("scenario") == "canvas-strokes"]
        if any(
            _json_number(scenario.get("persistedStrokeCount")) != _json_number(scenario.get("strokeCount"))
            or (_json_number(scenario.get("documentPageCount")) or 0) < 1
            for scenario in stroke_scenarios
        ):
            run_reasons.append("stroke_fixture_cardinality_invalid")
        if any(_json_number(scenario.get("handoffMissingStrokeCount")) != 0 for scenario in stroke_scenarios):
            run_reasons.append("stroke_handoff_missing")
        handoff = next((scenario for scenario in scenarios if scenario.get("scenario") == "history-handoff"), None)
        if selected("history-handoff") and (
            not isinstance(handoff, dict)
            or _json_number(handoff.get("handoffMissingStrokeCount")) != 0
            or _json_number(handoff.get("blankFrameCount")) != 0
        ):
            run_reasons.append("history_handoff_invalid")
        mixed = next((scenario for scenario in scenarios if scenario.get("scenario") == "canvas-mixed"), None)
        if selected("canvas-mixed") and (not isinstance(mixed, dict) or mixed.get("pdfImageMathHistoryPathHit") is not True):
            run_reasons.append("mixed_production_path_not_hit")
        background = next((scenario for scenario in scenarios if scenario.get("scenario") == "canvas-background-idle"), None)
        hidden = next((scenario for scenario in scenarios if scenario.get("scenario") == "canvas-hidden-idle"), None)
        if selected("canvas-background-idle") and (
            not isinstance(background, dict)
            or background.get("resumed") is not True
            or background.get("activityResumed") is not True
            or background.get("canvasRuntimeResumed") is not True
        ):
            run_reasons.append("background_resume_failed")
        if isinstance(background, dict) and (
            background.get("suspended") is not True
            or background.get("activityStopped") is not True
        ):
            run_reasons.append("background_suspend_failed")
        if selected("canvas-hidden-idle") and (not isinstance(hidden, dict) or hidden.get("resumed") is not True):
            run_reasons.append("hidden_resume_failed")
        if isinstance(hidden, dict) and hidden.get("suspended") is not True:
            run_reasons.append("hidden_suspend_failed")
        pane_scenarios = [scenario for scenario in scenarios if scenario.get("scenario") == "canvas-panes"]
        if any(
            _json_number(scenario.get("runtimeActiveSessionCount")) != _json_number(scenario.get("paneCount"))
            for scenario in pane_scenarios
        ):
            run_reasons.append("pane_runtime_count_mismatch")
        idle_scenarios = [
            scenario for scenario in scenarios
            if scenario.get("scenario") in {"canvas-reading-idle", "canvas-hidden-idle", "canvas-background-idle"}
        ]
        if any(
            not isinstance(scenario.get("process"), dict)
            or not CANVAS_PROCESS_FIELDS.issubset(scenario["process"])
            for scenario in idle_scenarios
        ):
            run_reasons.append("idle_process_metrics_missing")

        counters = complete.get("counters") if isinstance(complete, dict) else None
        if not isinstance(counters, dict) or not CANVAS_COUNTER_FIELDS.issubset(counters):
            run_reasons.append("counter_contract_missing")
        else:
            # A limited run cannot reach every production path, so only the whole workload is held to them.
            if scenario_filter is None and any(
                _json_number(counters.get(field)) is None
                or _json_number(counters.get(field)) <= 0
                for field in CANVAS_REQUIRED_POSITIVE_COUNTERS
            ):
                run_reasons.append("required_production_counter_not_hit")
            if any(
                _json_number(counters.get(field)) is None
                or _json_number(counters.get(field)) != 0
                for field in CANVAS_REQUIRED_ZERO_COUNTERS
            ):
                run_reasons.append("pdf_draw_path_not_cache_only")
        if not isinstance(complete, dict) or complete.get("productionPathHit") is not True:
            run_reasons.append("workspace_canvas_host_path_not_hit")
        runs.append({
            "iteration": iteration,
            "valid": not run_reasons,
            "reasons": list(dict.fromkeys(run_reasons)),
            "start": start,
            "complete": complete,
            "scenarios": scenarios,
            "identity": identity_events,
        })

    expected_iterations = list(range(1, len(runs) + 1))
    if len(runs) < minimum_iterations:
        reasons.append("insufficient_iterations")
    if sorted(grouped) != expected_iterations:
        reasons.append("non_contiguous_iterations")
    if any(not run["valid"] for run in runs):
        reasons.append("invalid_iteration_run")
    if len(set(run_filters)) > 1:
        reasons.append("scenario_filter_changed")
    report_filter = run_filters[0] if len(set(run_filters)) == 1 else None
    if any(scenario_filter is not None for scenario_filter in run_filters):
        # Never a complete profile, so compare_profile_performance.py refuses it like any invalid report.
        reasons.append("partial_scenario_set")
    refresh_rates = [_json_number(start.get("refreshRateHz")) for start in starts]
    valid_refresh_rates = [value for value in refresh_rates if value is not None]
    thermal_statuses = [_json_number(start.get("thermalStatus")) for start in starts]
    valid_thermal_statuses = [value for value in thermal_statuses if value is not None]
    environment_consistent = (
        len(starts) == len(runs)
        and len(valid_refresh_rates) == len(starts)
        and max(valid_refresh_rates, default=0.0) - min(valid_refresh_rates, default=0.0) <= 0.2
        and len(valid_thermal_statuses) == len(starts)
        and len(set(valid_thermal_statuses)) <= 1
    )
    if not environment_consistent:
        reasons.append("profile_environment_changed")

    distributions, median_scenarios = _canvas_distributions(runs)
    raw_names = ("stops", "frames", "tasks", "workloads", "coldViews")
    sample_counts = []
    costs: list[dict[str, object]] = []
    sum_overflows = 0
    for item in per_run_measurements:
        measurement = item["measurement"]
        iteration = item["iteration"]
        if (
            not isinstance(measurement, dict)
            or not isinstance(measurement.get("measurementCost"), dict)
            or not isinstance(measurement.get("overflowCount"), int)
        ):
            continue
        costs.append({"iteration": iteration, **measurement["measurementCost"]})
        sum_overflows += measurement["overflowCount"]
        sample_counts.append({"iteration": iteration, **{name: len(measurement[name])
            for name in raw_names if isinstance(measurement.get(name), list)}})
    schema_versions = {item["measurement"].get("schemaVersion") for item in per_run_measurements if item["valid"]}
    if len(schema_versions) > 1:
        reasons.append("joint_measurement_incompatible_schema")
    aggregate_measurement = {
        "compatibleSchema": bool(per_run_measurements) and all(item["valid"] for item in per_run_measurements) and len(schema_versions) == 1,
        "costs": costs,
        "sumOverflows": sum_overflows,
        "sampleCounts": sample_counts,
    }
    status_summaries = []
    for item in per_run_measurements:
        measurement = item.get("measurement")
        stops = measurement.get("stops") if isinstance(measurement, dict) else []
        status_summaries.append({"iteration": item["iteration"], **contract.summarize_measurements(stops if isinstance(stops, list) else [])})
    capacity_unknown = sum(
        1 for error in measurement_errors if "capacity evidence incomplete" in error
    )
    counter_distributions: dict[str, dict[str, object]] = {}
    for field in sorted(CANVAS_COUNTER_FIELDS | CANVAS_OPTIONAL_COUNTER_FIELDS):
        values = [
            number for run in runs
            if isinstance(run.get("complete"), dict)
            and isinstance(run["complete"].get("counters"), dict)
            and (number := _json_number(run["complete"]["counters"].get(field))) is not None
        ]
        counter_distributions[field] = _numeric_distribution(values)
    measurement_availability = {
        field: sum(
            1
            for run in runs
            for scenario in run.get("scenarios", [])
            if isinstance(scenario, dict)
            and scenario.get("scenario") in {"canvas-reading-idle", "canvas-hidden-idle", "canvas-background-idle"}
            and isinstance(scenario.get("process"), dict)
            and _json_number(scenario["process"].get(field)) is not None
        )
        for field in ("wakeups", "energyCounterNwh", "chargeCounterUah")
    }
    reasons = list(dict.fromkeys(reasons))
    return {
        "reportSchemaVersion": 2,
        "valid": not reasons,
        "reasons": reasons,
        "iterationCount": len(runs),
        "scenarioFilter": list(report_filter) if report_filter is not None else None,
        "scenarioCount": sum(len(run["scenarios"]) for run in runs),
        "productionPathHit": bool(runs) and all(run["valid"] for run in runs),
        "environmentConsistent": environment_consistent,
        "structurallyStable": len(runs) >= minimum_iterations and all(run["valid"] for run in runs),
        "runs": runs,
        "scenarioDistributions": distributions,
        "medianScenarios": median_scenarios,
        "counterDistributions": counter_distributions,
        "measurementAvailability": measurement_availability,
        "perRunMeasurements": per_run_measurements,
        "measurement": aggregate_measurement,
        "statusDistributions": status_summaries,
        "insufficientEvidence": [item for item in status_summaries if item["evidenceInsufficient"]],
        "capacityUnknown": {"count": capacity_unknown, "summary": "capacity evidence incomplete" if capacity_unknown else None},
        "measurementErrors": measurement_errors,
        "identityProvenance": identity_provenance,
        "events": [{key: val for key, val in event.items() if key != "measurement"} for event in events],
    }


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
        adb, serial, run_id, assert_class, artifacts / "instrumentation.txt",
        {assert_argument: "true"},
    )


# Suites whose prepare half and assert half run in separate processes, stopped in between:
# suite -> (prepare class, assert class, argument that enables the assert class).
COLD_START_SUITES = {
    "clipboard-restart": (
        "com.lavacrafter.notes.canvas.clipboard.ClipboardOriginalRestartPrepareTest",
        "com.lavacrafter.notes.canvas.clipboard.ClipboardOriginalRestartAssertTest",
        "clipboardRestartAssert",
    ),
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
    "storage-smoke": (
        "com.lavacrafter.notes.automation.StorageSmokeRestartTest#prepare",
        "com.lavacrafter.notes.automation.StorageSmokeRestartTest#assertAfterRestart",
        "storageSmokeAssert",
    ),
    "sync-state-restart": (
        "com.lavacrafter.notes.data.sync.SyncStateRestartDeviceTest#prepare",
        "com.lavacrafter.notes.data.sync.SyncStateRestartDeviceTest#assertAfterRestart",
        "syncStateRestartAssert",
    ),
    "task-reminders-cold": (
        "com.lavacrafter.notes.tasks.TaskReminderColdDeviceTest#prepare",
        "com.lavacrafter.notes.tasks.TaskReminderColdDeviceTest#assertAfterRestart",
        "taskReminderColdAssert",
    ),
    # The upgrade half is an ordinary test as well, so a run of every class keeps it and
    # skips only the verify half, which needs this argument.
    "task-phase3-upgrade": (
        "com.lavacrafter.notes.tasks.TaskPhase3UpgradeDeviceTest#upgradeVersion9AndPreserveHiddenMaterialsOnReopen",
        "com.lavacrafter.notes.tasks.TaskPhase3UpgradeDeviceTest#verifyUpgradedDatabaseInNewProcess",
        "phase3UpgradeVerify",
    ),
}


STORAGE_SMOKE_CLASS = "com.lavacrafter.notes.automation.StorageSmokeRestartTest"


def run_storage_upgrade_suite(
    adb: str,
    serial: str,
    run_id: str,
    artifacts: Path,
    from_app_apk: Path,
    from_test_apk: Path,
) -> bool:
    """The storage smoke notes written by an older debug build, then read by this one.

    The older build's app and test APKs are installed over the current ones (data was just
    cleared), its StorageSmokeRestartTest#prepare writes the notes, the process is stopped, and the
    current APKs are installed again with the data kept; this build's assertAfterRestart checks
    both notes in a new process.
    """
    record = {
        "fromAppApk": str(from_app_apk), "fromAppSha256": _file_sha256(from_app_apk),
        "fromTestApk": str(from_test_apk), "fromTestSha256": _file_sha256(from_test_apk),
        "toAppSha256": _file_sha256(APP_APK), "toTestSha256": _file_sha256(TEST_APK),
        "prepareSuccess": False, "upgradeInstalled": False, "assertSuccess": False,
    }

    def save() -> None:
        (artifacts / "storage-upgrade.json").write_text(json.dumps(record, indent=2), encoding="utf-8")

    save()
    # The release guard can only judge an APK by its name, and -r -d would replace any installed
    # package, keeping its data: refuse anything but the debug app and its tests before installing.
    for apk, expected in ((from_app_apk, APP_PACKAGE), (from_test_apk, TEST_PACKAGE)):
        package = apk_package(apk)
        if package != expected:
            raise RuntimeError(f"storage-upgrade installs only {expected} here; {apk} is {package}")
    for apk in (from_app_apk, from_test_apk):
        # -d: the older build may carry a lower versionCode.
        result = command(adb, serial, "install", "-r", "-d", "-t", str(apk), check=False)
        if result.returncode != 0 or "Success" not in result.stdout:
            raise RuntimeError(f"Failed to install {apk}:\n{result.stdout}{result.stderr}")
    record["prepareSuccess"] = run_instrumentation(
        adb, serial, run_id, f"{STORAGE_SMOKE_CLASS}#prepare", artifacts / "upgrade-prepare.txt",
    )
    save()
    if not record["prepareSuccess"]:
        return False
    command(adb, serial, "shell", "am", "force-stop", APP_PACKAGE, check=False)
    install_debug_apks(adb, serial)
    record["upgradeInstalled"] = True
    save()
    record["assertSuccess"] = run_instrumentation(
        adb, serial, run_id, f"{STORAGE_SMOKE_CLASS}#assertAfterRestart", artifacts / "instrumentation.txt",
    )
    save()
    return bool(record["assertSuccess"])


CONNECT_CONTRACT_CLASS = "com.lavacrafter.notes.connect.ConnectContractDeviceTest"
# Every way the two apps can come to be installed together: step -> what it does. "-app" removes one.
CONNECT_CONTRACT_STEPS = (
    ("note-first", ("-note", "-connect", "note", "connect")),
    ("note-reinstalled", ("-note", "note")),
    ("connect-updated", ("connect",)),
    ("note-updated", ("note",)),
    ("connect-first", ("-note", "-connect", "connect", "note")),
    ("connect-reinstalled", ("-connect", "connect")),
)


def run_connect_contract_suite(adb: str, serial: str, run_id: str, artifacts: Path, connect_apk: Path) -> bool:
    """Whether Lava Note and Lava Connect can use each other however they were installed.

    Both declare the permission that guards their services, and whichever was installed first owns it.
    A failed check does not stop the later steps; a failed install does. Both debug apps lose their data.
    """
    apps = {"note": (APP_PACKAGE, APP_APK), "connect": (CONNECT_DEBUG_PACKAGE, connect_apk)}
    packages = [package for package, _ in apps.values()]
    permission = f"{APP_PACKAGE}.permission.SYNC"
    record = {
        "appSha256": _file_sha256(APP_APK), "connectApk": str(connect_apk), "connectSha256": _file_sha256(connect_apk),
        "steps": [{"name": name, "passed": None, "declaredBy": None} for name, _ in CONNECT_CONTRACT_STEPS],
    }
    transcripts = []

    def save() -> None:
        (artifacts / "connect-contract.json").write_text(json.dumps(record, indent=2), encoding="utf-8")

    save()
    for number, (step, (name, actions)) in enumerate(zip(record["steps"], CONNECT_CONTRACT_STEPS), start=1):
        prefix = f"contract-{number}"

        def keep_permission_state(when: str) -> None:
            dump = command(adb, serial, "shell", "dumpsys", "package", "permission", permission, check=False)
            with (artifacts / f"{prefix}-permission.txt").open("a", encoding="utf-8") as stream:
                stream.write(f"=== {when} ===\n{dump.stdout}{dump.stderr}\n")

        command(adb, serial, "logcat", "-c", check=False)
        for index, action in enumerate(actions):
            package, apk = apps[action.removeprefix("-")]
            if action.startswith("-"):
                result = command(adb, serial, "uninstall", package, check=False)
                if result.returncode != 0 or "Success" not in result.stdout:
                    raise RuntimeError(f"Failed to uninstall {package}:\n{result.stdout}{result.stderr}")
            else:
                install_apk(adb, serial, apk)
            if index < len(actions) - 1:
                keep_permission_state(f"after {'uninstalling' if action.startswith('-') else 'installing'} {package}")
        output = artifacts / f"{prefix}-{name}.txt"
        completed = run_instrumentation(
            adb, serial, run_id, CONNECT_CONTRACT_CLASS, output, {"connectContract": "true"},
        )
        keep_permission_state("after the check")
        # The uids can change with every install, so each step reads its own log.
        log = command(
            adb, serial, "logcat", "-d", "-v", "threadtime", *logcat_uid_option(adb, serial, *packages), check=False,
        ).stdout
        (artifacts / f"{prefix}-logcat.txt").write_text(log, encoding="utf-8")
        transcript = output.read_text(encoding="utf-8")
        transcripts.append(transcript)
        declared_by = re.search(r"^INSTRUMENTATION_STATUS: syncPermissionDeclaredBy=(\S+)", transcript, re.M)
        step["declaredBy"] = declared_by[1] if declared_by else None
        step["passed"] = completed and every_test_passed(transcript) and "FATAL EXCEPTION" not in log
        save()
        (artifacts / "instrumentation.txt").write_text("\n".join(transcripts), encoding="utf-8")
    return all(step["passed"] for step in record["steps"])


def run_task_draft_recovery_suite(adb: str, serial: str, run_id: str, artifacts: Path) -> bool:
    test_class = "com.lavacrafter.notes.tasks.TaskEditorProcessRecoveryTest"
    prepare_name = "prepareDraftBeforeHostTerminatesProcess"
    assert_name = "assertDraftAfterHostRestartsProcess"
    cleanup_name = "cleanupFailedDraftRecovery"
    unique_id = re.sub(r"[^a-zA-Z0-9-]", "-", run_id)[:80] or "draft-recovery"

    def invoke(method: str, step: str, output: str) -> tuple[bool, str]:
        transcript_path = artifacts / output
        result = run_instrumentation(
            adb, serial, run_id, f"{test_class}#{method}", transcript_path,
            {"draftRecoveryStep": step, "draftRunId": unique_id},
        )
        transcript = transcript_path.read_text(encoding="utf-8") if transcript_path.exists() else ""
        return result and "OK (1 test)" in transcript, transcript

    report: dict[str, object] = {
        "token": unique_id, "preparePID": None, "assertPID": None,
        "distinctProcess": False, "prepareSuccess": False, "assertSuccess": False,
        "forceStopSuccess": False, "cleanupSuccess": False, "clearBetweenSteps": False,
    }
    outcome = False
    try:
        prepare_success, prepare_log = invoke(prepare_name, "prepare", "draft-recovery-prepare.txt")
        prepare_pid = re.search(r"PHASE3_DRAFT_PREPARED pid=(\d+)", prepare_log)
        report["prepareSuccess"] = prepare_success and prepare_pid is not None
        report["preparePID"] = prepare_pid.group(1) if prepare_pid else None
        if report["prepareSuccess"]:
            force_stop = command(adb, serial, "shell", "am", "force-stop", APP_PACKAGE, check=False)
            report["forceStopSuccess"] = force_stop.returncode == 0
            if report["forceStopSuccess"]:
                assert_success, assert_log = invoke(assert_name, "assert", "instrumentation.txt")
                assert_pid = re.search(r"PHASE3_DRAFT_RECOVERED pid=(\d+)", assert_log)
                report["assertSuccess"] = assert_success and assert_pid is not None
                report["assertPID"] = assert_pid.group(1) if assert_pid else None
                report["distinctProcess"] = bool(
                    prepare_pid and assert_pid and prepare_pid.group(1) != assert_pid.group(1)
                )
    finally:
        cleanup_success, _ = invoke(cleanup_name, "cleanup", "draft-recovery-cleanup.txt")
        report["cleanupSuccess"] = cleanup_success
        (artifacts / "draft-recovery.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    outcome = all(report[key] for key in (
        "prepareSuccess", "forceStopSuccess", "assertSuccess", "distinctProcess", "cleanupSuccess",
    ))
    return bool(outcome)


def collect_run_as_artifacts(adb: str, serial: str, artifacts: Path) -> None:
    if APP_PACKAGE == PROFILE_APP_PACKAGE:
        (artifacts / "collection-status.json").write_text(
            json.dumps({"status": "unsupported_profile_non_debuggable"}, indent=2) + "\n",
            encoding="utf-8",
        )
        return

    missing = []

    def checked_output(result, label: str) -> bytes | None:
        output = result.stdout or b""
        if isinstance(output, str):
            output = output.encode("utf-8")
        error_text = (result.stderr or b"").decode("utf-8", errors="replace") if isinstance(result.stderr or b"", bytes) else (result.stderr or "")
        # Some Debug suites never create these optional files. Keep that legacy
        # case explicit, without treating permission/dump/format failures as success.
        combined = output[:512].decode("utf-8", errors="replace") + error_text
        # exec-out can merge remote stderr into stdout and report exit zero.
        # Recognize only this optional artifact's exact missing-path diagnostic;
        # do not strip an error prefix and accept the remaining bytes as a tar.
        optional_path = {"events": ("cat", "files/test-artifacts/events.jsonl"),
                         "performance events": ("cat", "files/test-artifacts/pdf-performance.jsonl"),
                         "artifact archive": ("tar", "files/test-artifacts"),
                         "database": ("cat", "databases/lava_note_database")}[label]
        missing_line = f"{optional_path[0]}: {optional_path[1]}: No such file or directory"
        if combined.splitlines() and combined.splitlines()[0] == missing_line and not error_text.strip():
            missing.append(label)
            return None
        if result.returncode != 0 and "No such file or directory" in combined and "run-as:" not in combined:
            missing.append(label)
            return None
        if result.returncode != 0 or error_text.strip() or b"run-as: package not debuggable" in output.lower() or "run-as: package not debuggable" in error_text.lower():
            raise RuntimeError(f"Failed to collect {label}: {error_text or output[:200]!r}")
        return output

    events = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "cat", "files/test-artifacts/events.jsonl", check=False,
    )
    event_data = checked_output(events, "events")
    if event_data:
        (artifacts / "events.jsonl").write_bytes(event_data)
    performance_events = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "cat", "files/test-artifacts/pdf-performance.jsonl", check=False,
    )
    performance_data = checked_output(performance_events, "performance events")
    if performance_data:
        (artifacts / "pdf-performance.jsonl").write_bytes(performance_data)
    archive = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "tar", "-cf", "-", "files/test-artifacts", check=False, text=False,
    )
    import io
    import tarfile
    archive_data = checked_output(archive, "artifact archive")
    if archive_data is not None:
        try:
            with tarfile.open(fileobj=io.BytesIO(archive_data), mode="r:") as tar:
                tar.getmembers()
        except (tarfile.TarError, OSError) as exc:
            raise RuntimeError("Invalid app-test-artifacts tar archive") from exc
        if not archive_data:
            raise RuntimeError("Empty app-test-artifacts tar archive")
        (artifacts / "app-test-artifacts.tar").write_bytes(archive_data)
    database = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "cat", "databases/lava_note_database", check=False, text=False,
    )
    database_data = checked_output(database, "database")
    if database_data:
        if not database_data.startswith(b"SQLite format 3\x00"):
            raise RuntimeError("Invalid SQLite database header")
        (artifacts / "lava_note_database.sqlite").write_bytes(database_data)
    (artifacts / "collection-status.json").write_text(json.dumps({
        "status": "partial_missing_optional" if missing else "collected",
        "missingOptionalArtifacts": missing}, indent=2) + "\n", encoding="utf-8")


def tap_text(adb: str, serial: str, text: str, timeout_seconds: float = 15) -> bool:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        dump = command(adb, serial, "exec-out", "uiautomator", "dump", "/dev/tty", check=False)
        root = _parse_uiautomator_hierarchy(dump.stdout)
        if root is None:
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


def _parse_uiautomator_hierarchy(output: str) -> ET.Element | None:
    """Extract XML when device builds append diagnostics after the hierarchy."""
    xml_start = output.find("<?xml")
    xml_end = output.rfind("</hierarchy>")
    if xml_start < 0 or xml_end < xml_start:
        return None
    try:
        return ET.fromstring(output[xml_start:xml_end + len("</hierarchy>")])
    except ET.ParseError:
        return None


def guided_session(adb: str, serial: str, artifacts: Path, log_file: Path) -> None:
    command(
        adb, serial, "shell", "am", "start", "-W", "-n",
        f"{APP_PACKAGE}/com.lavacrafter.notes.MainActivity", check=False,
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


def write_device_settings_artifact(
    output: Path,
    orientation: str,
    original: dict[str, str],
    applied: dict[str, str],
    restored: dict[str, bool],
    device_settings_restored: bool,
) -> None:
    output.write_text(
        json.dumps(
            {
                "orientation": orientation,
                "original": original,
                "applied": applied,
                "restored": restored,
                "deviceSettingsRestored": device_settings_restored,
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial")
    parser.add_argument("--peer-serial",
                        help="run on two devices at once: --serial is role a and this one role b (see pair_run.py)")
    parser.add_argument("--suite", default="smoke")
    parser.add_argument("--orientation", choices=ORIENTATION_CHOICES)
    parser.add_argument("--refresh-rate", type=float)
    parser.add_argument("--iterations", type=int)
    parser.add_argument("--artifacts")
    parser.add_argument("--guided-stylus", action="store_true")
    parser.add_argument("--screenshot-on-failure", action="store_true")
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    parser.add_argument("--no-device-settings", action="store_true",
                        help="change no device setting (some remote device labs drop the device on svc power); settings are read only")
    parser.add_argument("--timeout-minutes", type=float,
                        help="stop an instrumentation run after this many minutes and record it as failed; "
                             "with --peer-serial, the whole run (default 30)")
    parser.add_argument("--measurement-retrieval-seconds", type=float,
                        help="profile-canvas-performance: time allowed to read one iteration's measurement "
                             f"from the device (default {MEASUREMENT_RETRIEVAL_SECONDS:g})")
    parser.add_argument("--scenarios",
                        help="profile-canvas-performance: run only these comma-separated scenarios "
                             f"({', '.join(CANVAS_SCENARIO_RESULT_COUNTS)}); the report is marked partial")
    parser.add_argument("--upgrade-from-app-apk",
                        help="storage-upgrade: the older debug app APK that writes the notes")
    parser.add_argument("--upgrade-from-test-apk",
                        help="storage-upgrade: the older debug test APK built with it")
    parser.add_argument("--connect-apk",
                        help="a debug APK of Lava Connect to install next to the app; connect-contract needs it")
    args = parser.parse_args()
    import pair_run  # It imports this module.
    pair_run.check_options(args, parser.error)
    if args.iterations is not None and args.iterations < 1:
        parser.error("--iterations must be at least 1")
    if args.timeout_minutes is not None and args.timeout_minutes <= 0:
        parser.error("--timeout-minutes must be positive")
    if args.measurement_retrieval_seconds is not None and args.measurement_retrieval_seconds <= 0:
        parser.error("--measurement-retrieval-seconds must be positive")
    if args.scenarios is not None:
        if args.suite != "profile-canvas-performance":
            parser.error("--scenarios applies only to profile-canvas-performance")
        try:
            args.scenarios = parse_canvas_scenario_filter(args.scenarios)
        except ValueError as error:
            parser.error(f"--scenarios: {error}")
    if args.suite == "storage-upgrade":
        for option, value in (("--upgrade-from-app-apk", args.upgrade_from_app_apk), ("--upgrade-from-test-apk", args.upgrade_from_test_apk)):
            if not value or not Path(value).is_file():
                parser.error(f"storage-upgrade needs {option} naming an existing APK")
        # adb runs in the repository root, not where run.py was started (Gradle starts it in app/).
        args.upgrade_from_app_apk = str(Path(args.upgrade_from_app_apk).resolve())
        args.upgrade_from_test_apk = str(Path(args.upgrade_from_test_apk).resolve())
    if args.suite == "connect-contract" and not args.connect_apk:
        parser.error("connect-contract needs --connect-apk")
    if args.connect_apk is not None:
        if args.suite in PROFILE_SUITES or args.guided_stylus:
            parser.error("--connect-apk does not apply to profile suites and --guided-stylus")
        if not Path(args.connect_apk).is_file():
            parser.error("--connect-apk must name an existing APK")
        args.connect_apk = str(Path(args.connect_apk).resolve())
    args.orientation = orientation_for_suite(args.suite, args.orientation)
    return args


def main() -> int:
    global APP_PACKAGE, TEST_PACKAGE, APP_APK, TEST_APK, INSTRUMENTATION_TIMEOUT_SECONDS
    args = parse_args()
    if getattr(args, "peer_serial", None):
        import pair_run
        return pair_run.run_pair(args)
    timeout_minutes = getattr(args, "timeout_minutes", None)
    INSTRUMENTATION_TIMEOUT_SECONDS = timeout_minutes * 60.0 if timeout_minutes else None
    profile_workload = args.suite in PROFILE_SUITES
    profile_baseline = args.suite == "profile-baseline"
    profile_performance = args.suite == "profile-performance"
    profile_canvas_performance = args.suite == "profile-canvas-performance"
    if profile_workload:
        APP_PACKAGE = PROFILE_APP_PACKAGE
        APP_APK = PROFILE_APP_APK
        # A non-debuggable profileable app never receives a debug instrumentation target.
        TEST_PACKAGE = ""
        TEST_APK = Path()
    orientation = orientation_for_suite(args.suite, getattr(args, "orientation", None))
    if shutil.which(args.adb) is None:
        raise RuntimeError(f"ADB executable not found: {args.adb}")
    connect_apk = Path(args.connect_apk) if getattr(args, "connect_apk", None) else None
    if connect_apk is not None:
        require_connect_apk(connect_apk)
    serial = select_serial(args.adb, args.serial)
    run_id = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    artifacts = Path(args.artifacts) if args.artifacts else ROOT / "build/test-artifacts" / run_id
    artifacts.mkdir(parents=True, exist_ok=True)
    (artifacts / "dumpsys").mkdir(exist_ok=True)
    # Printed now as well as at the end, so a caller still finds logcat.txt when the run raises.
    print(f"Artifacts: {artifacts}", flush=True)
    started = time.monotonic()
    passed = False
    run_error: str | None = None
    original_log_tags: dict[str, str] | None = None
    log_tags_restored: bool | None = None
    device_settings_restored = False
    device_settings: dict[str, str] = {}
    applied_device_settings: dict[str, str] = {}
    restored_device_settings = {name: False for name in DEVICE_SETTING_NAMES}
    settings_snapshot_complete = False
    task_timezone: dict[str, str] | None = None
    log_file = None
    log_process = None
    stats_sampler: DeviceStatsSampler | None = None
    device: dict[str, str] = {}

    def note_error(prefix: str, error: BaseException) -> None:
        nonlocal run_error
        run_error = run_error or f"{prefix}: {error.__class__.__name__}: {error}"

    try:
        # This is deliberately the first device operation that can precede a
        # mutation. Every subsequent install, setting change, and test cleanup
        # remains inside this outer try/finally pair.
        device_settings = snapshot_device_settings(args.adb, serial)
        settings_snapshot_complete = True
        if args.suite == "tasks-phase8":
            task_timezone = snapshot_task_timezone(args.adb, serial)
            (artifacts / "task-timezone-settings.json").write_text(json.dumps({"original": task_timezone, "restored": False}, indent=2))
        write_device_settings_artifact(
            artifacts / "device-settings.json",
            orientation,
            device_settings,
            applied_device_settings,
            restored_device_settings,
            False,
        )
        device = device_metadata(args.adb, serial)
        (artifacts / "device.json").write_text(json.dumps(device, ensure_ascii=False, indent=2), encoding="utf-8")

        if profile_workload:
            install_apks(args.adb, serial, include_test_apk=False)
        else:
            install_debug_apks(args.adb, serial)
        if connect_apk is not None:
            install_apk(args.adb, serial, connect_apk)
        if not getattr(args, "no_device_settings", False): prepare_device(
            args.adb,
            serial,
            keep_screen_awake=args.suite in {"pdf-performance", "tasks-phase8", "task-draft-recovery", *PROFILE_SUITES},
            orientation=orientation,
            settings=device_settings,
            applied_settings=applied_device_settings,
        )
        # Once, before the suite: what the last one left can break the next, and the steps of a suite that
        # stops the process in between need what the step before them wrote.
        command(args.adb, serial, "shell", "pm", "clear", APP_PACKAGE, check=False)
        command(args.adb, serial, "logcat", "-c", check=False)
        uid_option = logcat_uid_option(
            args.adb, serial, APP_PACKAGE, *((CONNECT_DEBUG_PACKAGE,) if connect_apk is not None else ()),
        )

        if args.suite == "pdf-performance":
            original_log_tags = set_debug_log_tags(args.adb, serial)
            (artifacts / "debug-log-tags.json").write_text(
                json.dumps(
                    {"tags": {tag: "DEBUG" for tag in PDF_PERFORMANCE_LOG_TAGS}, "original": original_log_tags, "restored": False},
                    ensure_ascii=False,
                    indent=2,
                ),
                encoding="utf-8",
            )

        log_file = (artifacts / "logcat.txt").open("w", encoding="utf-8")
        log_command = [args.adb, "-s", serial, "logcat", "-v", "threadtime", *uid_option]
        log_process = subprocess.Popen(
            log_command,
            cwd=ROOT,
            text=True,
            stdout=log_file,
            stderr=subprocess.STDOUT,
        )
        if should_sample_device_stats(args.suite):
            stats_sampler = DeviceStatsSampler(args.adb, serial, sample_gfxinfo=True)
            stats_sampler.start()
        requested_suite = (
            "com.lavacrafter.notes.automation.DeviceFixtureGuidedStylusPrepareTest"
            if args.guided_stylus else args.suite
        )
        passed = (
            run_profile_workload(
                args.adb,
                serial,
                run_id,
                artifacts / f"{args.suite}.txt",
                args.suite,
                str(args.refresh_rate) if args.refresh_rate is not None else None,
                getattr(args, "iterations", None) or (5 if profile_canvas_performance else 1),
                getattr(args, "measurement_retrieval_seconds", None) or MEASUREMENT_RETRIEVAL_SECONDS,
                getattr(args, "scenarios", None),
            )
            if profile_workload else
            run_task_draft_recovery_suite(args.adb, serial, run_id, artifacts)
            if args.suite == "task-draft-recovery" and not args.guided_stylus
            else run_storage_upgrade_suite(
                args.adb, serial, run_id, artifacts,
                Path(args.upgrade_from_app_apk), Path(args.upgrade_from_test_apk),
            )
            if args.suite == "storage-upgrade" and not args.guided_stylus
            else run_connect_contract_suite(args.adb, serial, run_id, artifacts, connect_apk)
            if args.suite == "connect-contract"
            else run_cold_start_suite(args.adb, serial, run_id, artifacts, *COLD_START_SUITES[args.suite])
            if args.suite in COLD_START_SUITES and not args.guided_stylus
            else run_instrumentation(args.adb, serial, run_id, requested_suite, artifacts / "instrumentation.txt")
        )
        if args.guided_stylus:
            guided_session(args.adb, serial, artifacts, artifacts / "logcat.txt")
    except Exception as error:
        note_error("device test", error)
    finally:
        if stats_sampler is not None:
            try:
                stats_sampler.stop()
            except Exception as error:
                note_error("stats collection", error)
            try:
                (artifacts / "dumpsys" / "meminfo-samples.json").write_text(
                    json.dumps({
                        "scope": "poll-observed-lower-bound-not-continuous-peak",
                        "pollDelaySeconds": stats_sampler.interval_seconds,
                        "thresholdsEvaluated": False,
                        "collectionMode": "system-server-local-no-app-dump",
                        "nativeHeapScope": "native-heap-pss-kib-not-allocated-bytes",
                        "attributionScope": "same-local-dump-pid/device-realtime/categories;descriptive-only-not-atomic-checkpoint",
                        "samples": stats_sampler.memory_samples(),
                    }, indent=2), encoding="utf-8",
                )
            except Exception as error:
                note_error("stats collection", error)

        policy = {"gfxinfoEnabled": True, "gfxinfoSkipReason": None,
                      "meminfoCollectionMode": "system-server-local-no-app-dump"}
        try:
            (artifacts / "dumpsys" / "collection-policy.json").write_text(json.dumps(policy, indent=2), encoding="utf-8")
        except Exception as error:
            note_error("stats policy collection", error)
        for name, adb_args in {
            "activity.txt": ("shell", "dumpsys", "activity", "activities"),
            "window.txt": ("shell", "dumpsys", "window", "windows"),
            "display.txt": ("shell", "dumpsys", "display"),
            "gfxinfo.txt": ("shell", "dumpsys", "gfxinfo", APP_PACKAGE),
            "meminfo.txt": (*MEMINFO_DUMP_ARGS, APP_PACKAGE),
            "cpuinfo.txt": ("shell", "dumpsys", "cpuinfo"),
        }.items():
            if name == "gfxinfo.txt" and not policy["gfxinfoEnabled"]:
                continue
            try:
                captured = capture_text(args.adb, serial, artifacts / "dumpsys" / name, *adb_args)
                sampled = stats_sampler.last_valid(name) if stats_sampler is not None else None
                if sampled is not None and "No process found" in captured:
                    (artifacts / "dumpsys" / name).write_text(sampled, encoding="utf-8")
            except Exception as error:
                note_error(f"artifact collection ({name})", error)

        try:
            collect_run_as_artifacts(args.adb, serial, artifacts)
        except Exception as error:
            note_error("application artifact collection", error)

        if args.suite == "tasks-navigation-phase8":
            try:
                copied = command(args.adb, serial, "pull",
                                 f"/sdcard/Android/data/{APP_PACKAGE}/files/phase4-visual",
                                 str(artifacts / "navigation-visual"), check=False)
                if copied.returncode != 0:
                    raise RuntimeError("Task navigation screenshots could not be collected")
            except Exception as error:
                note_error("task navigation screenshot collection", error)

        if not passed and args.screenshot_on_failure:
            try:
                screenshot = command(args.adb, serial, "exec-out", "screencap", "-p", check=False, text=False)
                if screenshot.returncode == 0:
                    (artifacts / "failure.png").write_bytes(screenshot.stdout)
            except Exception as error:
                note_error("failure screenshot", error)

        if log_process is not None:
            try:
                log_process.terminate()
            except Exception as error:
                note_error("logcat termination", error)
            try:
                try:
                    log_process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    try:
                        log_process.kill()
                        log_process.wait(timeout=5)
                    except Exception as error:
                        note_error("logcat kill", error)
            except Exception as error:
                note_error("logcat close", error)

        if log_file is not None:
            try:
                log_file.close()
            except Exception as error:
                note_error("logcat file close", error)

        if original_log_tags is not None:
            try:
                log_tags_restored = restore_log_tags(args.adb, serial, original_log_tags)
                if log_tags_restored is False:
                    note_error("log tag restoration", RuntimeError("one or more log tags were not restored"))
            except Exception as error:
                log_tags_restored = False
                note_error("log tag restoration", error)
            try:
                (artifacts / "debug-log-tags.json").write_text(
                    json.dumps(
                        {
                            "tags": {tag: "DEBUG" for tag in PDF_PERFORMANCE_LOG_TAGS},
                            "original": original_log_tags,
                            "restored": log_tags_restored,
                        },
                        ensure_ascii=False,
                        indent=2,
                    ),
                    encoding="utf-8",
                )
            except Exception as error:
                note_error("debug log tag artifact", error)

        if settings_snapshot_complete and getattr(args, "no_device_settings", False):
            # Nothing was changed, so nothing is restored.
            device_settings_restored = True
            restored_device_settings.update({name: True for name in DEVICE_SETTING_NAMES})
        elif settings_snapshot_complete:
            try:
                device_settings_restored = restore_device_settings(
                    args.adb,
                    serial,
                    device_settings,
                    restored_status=restored_device_settings,
                ) and all(restored_device_settings.get(name) is True for name in DEVICE_SETTING_NAMES)
                if not device_settings_restored:
                    note_error("device settings restoration", RuntimeError("one or more settings were not restored"))
            except Exception as error:
                device_settings_restored = False
                note_error("device settings restoration", error)

        if task_timezone is not None:
            timezone_status: dict[str, bool] = {"timezoneRestored": False, "autoTimeZoneRestored": False}
            try:
                timezone_status = restore_task_timezone(args.adb, serial, task_timezone)
                if not all(timezone_status.values()):
                    note_error("task timezone restoration", RuntimeError("timezone settings not restored"))
            except Exception as error:
                note_error("task timezone restoration", error)
            device_settings_restored = device_settings_restored and all(timezone_status.values())
            (artifacts / "task-timezone-settings.json").write_text(json.dumps({
                "original": task_timezone, "restored": timezone_status,
                "allRestored": all(timezone_status.values()),
            }, indent=2))

        try:
            write_device_settings_artifact(
                artifacts / "device-settings.json",
                orientation,
                device_settings,
                applied_device_settings,
                restored_device_settings,
                device_settings_restored,
            )
        except Exception as error:
            note_error("device settings artifact", error)

    instrumentation = (
        (artifacts / "instrumentation.txt").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "instrumentation.txt").is_file() else ""
    )
    logcat = (
        (artifacts / "logcat.txt").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "logcat.txt").is_file() else ""
    )
    parsed_log = parse_pdf_performance_log(logcat)
    events_text = (
        (artifacts / "events.jsonl").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "events.jsonl").is_file() else ""
    )
    performance_events_text = (
        (artifacts / "pdf-performance.jsonl").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "pdf-performance.jsonl").is_file() else ""
    )
    benchmark = parse_pdf_performance_events("\n".join((events_text, performance_events_text)))
    benchmark_validity = validate_pdf_benchmark(parsed_log, benchmark) if args.suite == "pdf-performance" else None
    profile_baseline_events_text = (
        (artifacts / "profile-baseline.jsonl").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "profile-baseline.jsonl").is_file() else ""
    )
    profile_baseline_result = parse_profile_baseline_events(profile_baseline_events_text) if profile_baseline else None
    profile_performance_events_text = (
        (artifacts / "profile-performance.jsonl").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "profile-performance.jsonl").is_file() else ""
    )
    profile_performance_result = parse_profile_performance_events(profile_performance_events_text) if profile_performance else None
    profile_canvas_performance_events_text = (
        (artifacts / "profile-canvas-performance.jsonl").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "profile-canvas-performance.jsonl").is_file() else ""
    )
    profile_canvas_performance_result = parse_profile_canvas_performance_events(
        profile_canvas_performance_events_text,
        minimum_iterations=getattr(args, "iterations", None) or 5,
        measurement_root=artifacts,
    ) if profile_canvas_performance else None
    if args.suite == "pdf-performance" and run_error is not None and benchmark_validity is not None:
        benchmark_validity["benchmarkValid"] = False
        reasons = list(benchmark_validity.get("reasons") or [])
        reasons.append("device_test_runner_error")
        benchmark_validity["reasons"] = list(dict.fromkeys(reasons))
        benchmark_validity["reason"] = benchmark_validity["reasons"][0]
    if args.suite == "pdf-performance" and benchmark_validity is not None:
        reasons = list(benchmark_validity.get("reasons") or [])
        if log_tags_restored is False:
            reasons.append("debug_log_tags_not_restored")
        if device_settings_restored is False:
            reasons.append("device_settings_not_restored")
        if reasons:
            benchmark_validity["benchmarkValid"] = False
            benchmark_validity["reasons"] = list(dict.fromkeys(reasons))
            benchmark_validity["reason"] = benchmark_validity["reasons"][0]
    if benchmark_validity is not None:
        benchmark["benchmarkValid"] = benchmark_validity["benchmarkValid"]
        benchmark["benchmarkValidity"] = benchmark_validity
    gfxinfo_text = (
        (artifacts / "dumpsys/gfxinfo.txt").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "dumpsys/gfxinfo.txt").is_file() else ""
    )
    meminfo_text = (
        (artifacts / "dumpsys/meminfo.txt").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "dumpsys/meminfo.txt").is_file() else ""
    )
    cpuinfo_text = (
        (artifacts / "dumpsys/cpuinfo.txt").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "dumpsys/cpuinfo.txt").is_file() else ""
    )
    has_crash = (
        "Process crashed" in instrumentation
        or "FATAL EXCEPTION" in instrumentation
        or "FATAL EXCEPTION" in logcat
    )
    anr_count = logcat.count(f"ANR in {APP_PACKAGE}")
    gfxinfo = parse_gfxinfo(gfxinfo_text)
    meminfo = parse_meminfo(meminfo_text)
    peak_meminfo = stats_sampler.peak_memory() if stats_sampler is not None else {
        "totalPssKb": None,
        "nativeHeapKb": None,
    }
    # A short profile workload can finish before the asynchronous sampler's first polling cycle.
    # The final live dumpsys sample remains a valid lower bound for the observed peak.
    for metric, value in meminfo.items():
        peak_value = peak_meminfo.get(metric)
        if value is not None and (peak_value is None or value > peak_value):
            peak_meminfo[metric] = value
    process_cpu_percent = parse_process_cpu_percent(cpuinfo_text, APP_PACKAGE)
    parsed_log["metrics"]["frame"]["gfxinfoJankyFrames"] = gfxinfo["jankyFrames"]
    parsed_log["metrics"]["frame"]["gfxinfoTotalFrames"] = gfxinfo["totalFrames"]
    parsed_log["metrics"]["frame"]["crashCount"] = 1 if has_crash else 0
    parsed_log["metrics"]["frame"]["anrCount"] = anr_count
    parsed_log["metrics"]["memory"]["meminfoTotalPssKb"] = meminfo["totalPssKb"]
    parsed_log["metrics"]["memory"]["meminfoNativeHeapKb"] = meminfo["nativeHeapKb"]
    instrumentation_passed = passed
    if args.suite == "pdf-performance":
        benchmark_valid = bool(benchmark_validity and benchmark_validity.get("benchmarkValid"))
        final_passed = instrumentation_passed and benchmark_valid and not has_crash and anr_count == 0 and run_error is None
    elif profile_workload:
        profile_result = (
            profile_baseline_result if profile_baseline
            else profile_canvas_performance_result if profile_canvas_performance
            else profile_performance_result
        )
        benchmark_valid = bool(profile_result and profile_result.get("valid"))
        final_passed = (
            instrumentation_passed
            and benchmark_valid
            and not has_crash
            and anr_count == 0
            and run_error is None
            and (log_tags_restored is not False)
            and (device_settings_restored is not False)
        )
    else:
        benchmark_valid = None
        final_passed = (
            instrumentation_passed
            and not has_crash
            and anr_count == 0
            and run_error is None
            and (log_tags_restored is not False)
            and (device_settings_restored is not False)
        )
    report = {
        "reportVersion": 4,
        "runId": run_id,
        "serial": serial,
        "suite": args.suite,
        "orientation": orientation,
        "instrumentationPassed": None if profile_workload else instrumentation_passed,
        "profileDriverPassed": passed if profile_workload else None,
        "benchmarkValid": benchmark_valid,
        "passed": final_passed,
        "durationSeconds": round(time.monotonic() - started, 3),
        "videoRecorded": False,
        "failureCount": instrumentation_failure_count(instrumentation),
        "hasCrash": has_crash,
        "crashCount": 1 if has_crash else 0,
        "anrCount": anr_count,
        "historyTimeoutRepairCount": logcat.count("finished-stroke-history-timeout-repair"),
        "sceneMismatchCount": logcat.count("CanvasScene") if "generation mismatch" in logcat else 0,
        "error": run_error,
        "debugLogTagsRestored": log_tags_restored,
        "deviceSettingsRestored": device_settings_restored,
        "deviceSettingsChanged": not getattr(args, "no_device_settings", False),
        "instrumentationTimeoutMinutes": timeout_minutes,
        # Any run, the prepare steps' included (recovery-prepare.txt, upgrade-prepare.txt).
        "instrumentationTimedOut": bool(TIMED_OUT_RUNS),
        "instrumentationTimedOutRuns": list(TIMED_OUT_RUNS),
        "statsCollectionPolicy": policy,
        "gfxinfo": gfxinfo,
        "meminfo": meminfo,
        "peakMeminfo": peak_meminfo,
        "peakMeminfoScope": "package-run-poll-lower-bound",
        "processCpuPercent": process_cpu_percent,
        "metrics": parsed_log["metrics"],
        "benchmark": benchmark if args.suite == "pdf-performance" else None,
        "profileBaseline": profile_baseline_result,
        "profilePerformance": profile_performance_result,
        "profileCanvasPerformance": profile_canvas_performance_result,
        "environment": {
            "variant": "profile" if profile_workload else "debug",
            "deviceModel": device.get("model"),
            "physicalDeviceSerial": device.get("physicalDeviceSerial"),
            "buildFingerprint": device.get("buildFingerprint"),
            "androidRelease": device.get("androidRelease"),
            "orientation": orientation,
            "battery": device.get("battery"),
            "thermalStatus": device.get("thermalStatus"),
            "refreshRateHz": next(
                (
                    event.get("refreshRateHz")
                    for event in (
                        (profile_canvas_performance_result or profile_performance_result or profile_baseline_result or {}).get("events", [])
                    )
                    if isinstance(event, dict)
                    and (
                        event.get("scenario") == "frame-pacing"
                        or event.get("event") == "profile-canvas-performance-start"
                    )
                    and event.get("refreshRateHz") is not None
                ),
                next(
                    (
                        event.get("refreshRateHz")
                        for event in (profile_baseline_result or {}).get("events", [])
                        if isinstance(event, dict) and event.get("refreshRateHz") is not None
                    ),
                    None,
                ),
            ),
            "commit": current_commit(),
            "artifactPath": str(artifacts.resolve()),
        },
        "artifacts": {
            "device": "device.json",
            "deviceSettings": "device-settings.json",
            "instrumentation": "instrumentation.txt",
            "logcat": "logcat.txt",
            "events": "events.jsonl",
            "pdfPerformanceEvents": "pdf-performance.jsonl",
            "profileBaselineEvents": "profile-baseline.jsonl",
            "profilePerformanceEvents": "profile-performance.jsonl",
            "profileCanvasPerformanceEvents": "profile-canvas-performance.jsonl",
            "gfxinfo": "dumpsys/gfxinfo.txt",
            "meminfo": "dumpsys/meminfo.txt",
            "cpuinfo": "dumpsys/cpuinfo.txt",
        },
    }
    # One raw owner (perRunMeasurements), streamed compactly. Human-readable summaries are separate.
    with (artifacts / "report.json").open("w", encoding="utf-8") as stream:
        if args.suite == "profile-canvas-performance":
            json.dump(report, stream, ensure_ascii=False, separators=(",", ":"))
        else:
            json.dump(report, stream, ensure_ascii=False, indent=2)
    print(f"Artifacts: {artifacts}")
    return 0 if final_passed else 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"device-test failed: {error}", file=sys.stderr)
        raise SystemExit(2)
