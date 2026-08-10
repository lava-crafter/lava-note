#!/usr/bin/env python3
"""Real-device acceptance runner for the debug application only.

It installs debug APKs, runs AndroidJUnitRunner, captures structured artifacts,
and optionally guides a physical-stylus session. It never records video.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import math
import os
from pathlib import Path
import shutil
import statistics
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET
import re


ROOT = Path(__file__).resolve().parents[2]
APP_PACKAGE = "com.lavacrafter.notes.debug"
TEST_PACKAGE = f"{APP_PACKAGE}.test"
RUNNER = "androidx.test.runner.AndroidJUnitRunner"
APP_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
TEST_APK = ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
PDF_PERFORMANCE_TEST_CLASSES = (
    "com.lavacrafter.notes.automation.PdfViewportPerformanceE2eTest",
    "com.lavacrafter.notes.ink.pdf.PdfTileRasterBenchmarkDeviceTest",
)
PDF_REGRESSION_TEST_CLASSES = (
    "com.lavacrafter.notes.ink.pdf.Pdfium203CompatibilityDeviceTest",
    "com.lavacrafter.notes.ink.pdf.PdfiumBackendDeviceIntegrationTest",
    "com.lavacrafter.notes.data.PdfImportDeviceIntegrationTest",
)
PDF_PERFORMANCE_LOG_TAGS = (
    "PageBackgroundRenderer",
    "PdfRenderCoordinator",
)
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
            "timeToFirstHighMs": None,
            "timeTo50PercentHighMs": None,
            "timeTo80PercentHighMs": None,
            "timeTo100PercentHighMs": None,
            "settledDemandRevisionCount": 0,
            "completeDemandRevisionCount": 0,
            "incompleteDemandRevisionCount": 0,
            "demandRevisions": [],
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
            "baseDrawCount": 0,
            "highTileDrawCount": 0,
            "drawCount": 0,
            "drawDurationP50Ms": None,
            "drawDurationP95Ms": None,
            "drawDurationMaxMs": None,
            "drawOver16Count": 0,
            "drawOver32Count": 0,
        },
        "cache": {
            "baseCacheEntries": 0,
            "baseCacheBytes": 0,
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


def _revision_timestamp(fields: dict[str, str]) -> int | None:
    return _int_field(
        fields,
        "demandPublishedUptimeMs",
        "publishedUptimeMs",
        "observedUptimeMs",
        "snapshotUptimeMs",
        "planUptimeMs",
    )


def _convergence_metrics(revisions: dict[int, dict[str, object]]) -> dict[str, object]:
    revision_reports: list[dict[str, object]] = []
    first_high: list[float] = []
    high_50: list[float] = []
    high_80: list[float] = []
    high_100: list[float] = []
    complete_count = 0

    for revision, state in sorted(revisions.items()):
        published = state.get("publishedUptimeMs")
        plan_visible = int(state.get("visibleTileCount") or 0)
        samples = state.get("samples") or []
        sample_list = list(samples) if isinstance(samples, list) else []
        visible = max(
            [plan_visible]
            + [int(sample.get("visibleTileCount") or 0) for sample in sample_list if isinstance(sample, dict)]
        )
        thresholds: dict[str, float | None] = {
            "timeToFirstHighMs": None,
            "timeTo50PercentHighMs": None,
            "timeTo80PercentHighMs": None,
            "timeTo100PercentHighMs": None,
        }
        if published is not None and visible > 0:
            for sample in sorted(sample_list, key=lambda item: int(item.get("uptimeMs") or 0)):
                uptime = sample.get("uptimeMs")
                cached = int(sample.get("cachedVisibleTileCount") or 0)
                missing = int(sample.get("missingVisibleTileCount") or 0)
                has_missing = sample.get("hasMissingVisibleTileCount", True) is True
                if uptime is None:
                    continue
                duration = max(0, int(uptime) - int(published))
                ratio = cached / visible
                if thresholds["timeToFirstHighMs"] is None and cached > 0:
                    thresholds["timeToFirstHighMs"] = float(duration)
                if thresholds["timeTo50PercentHighMs"] is None and ratio >= 0.5:
                    thresholds["timeTo50PercentHighMs"] = float(duration)
                if thresholds["timeTo80PercentHighMs"] is None and ratio >= 0.8:
                    thresholds["timeTo80PercentHighMs"] = float(duration)
                if thresholds["timeTo100PercentHighMs"] is None and ((has_missing and missing == 0) or cached >= visible):
                    thresholds["timeTo100PercentHighMs"] = float(duration)

        is_complete = thresholds["timeTo100PercentHighMs"] is not None
        if is_complete:
            complete_count += 1
        for key, values in (
            ("timeToFirstHighMs", first_high),
            ("timeTo50PercentHighMs", high_50),
            ("timeTo80PercentHighMs", high_80),
            ("timeTo100PercentHighMs", high_100),
        ):
            value = thresholds[key]
            if value is not None:
                values.append(value)
        revision_reports.append({
            "demandRevision": revision,
            "publishedUptimeMs": published,
            "visibleTileCount": visible,
            **thresholds,
            "status": "complete" if is_complete else "incomplete",
        })

    return {
        "timeToFirstHighMs": _rounded(statistics.median(first_high)) if first_high else None,
        "timeTo50PercentHighMs": _rounded(statistics.median(high_50)) if high_50 else None,
        "timeTo80PercentHighMs": _rounded(statistics.median(high_80)) if high_80 else None,
        "timeTo100PercentHighMs": _rounded(statistics.median(high_100)) if high_100 else None,
        "settledDemandRevisionCount": len(revision_reports),
        "completeDemandRevisionCount": complete_count,
        "incompleteDemandRevisionCount": len(revision_reports) - complete_count,
        "demandRevisions": revision_reports,
    }


def parse_pdf_performance_log(logcat: str) -> dict[str, object]:
    """Parse architecture-neutral demand/raster/draw/cache observations from logcat."""
    metrics = empty_pdf_metrics()
    demand_samples: list[dict[str, int]] = []
    revisions: dict[int, dict[str, object]] = {}
    raster_durations: list[float] = []
    draw_durations: list[float] = []
    raster_event_seen = False
    cache_event_seen = False
    raster_summary_fallback: list[dict[str, float | int]] = []
    malformed_lines = 0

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
                "pdfCacheEvent ",
                "renderBatchSummary ",
            )
        )
        if is_pdf_line and not fields:
            malformed_lines += 1
            continue

        if "Skipped" in line:
            match = SKIPPED_FRAMES_RE.search(line)
            if match:
                metrics["frame"]["skippedFrames"] = int(metrics["frame"]["skippedFrames"]) + int(match.group("count"))

        if "pdfDemand " in line:
            phase = fields.get("phase")
            visible = _int_field(fields, "visibleTileCount", "demand")
            cached = _int_field(fields, "cachedVisibleTileCount", "cached")
            missing = _int_field(fields, "missingVisibleTileCount", "missing")
            guard = _int_field(fields, "guardTileCount", "guard")
            if visible is not None or cached is not None or missing is not None or guard is not None:
                sample = {
                    "visibleTileCount": max(0, visible or 0),
                    "cachedVisibleTileCount": max(0, cached or 0),
                    "missingVisibleTileCount": max(0, missing or 0),
                    "guardTileCount": max(0, guard or 0),
                }
                demand_samples.append(sample)
            revision = _int_field(fields, "demandRevision")
            timestamp = _revision_timestamp(fields)
            if revision is not None and revision >= 0:
                state = revisions.setdefault(
                    revision,
                    {"publishedUptimeMs": None, "visibleTileCount": 0, "samples": []},
                )
                if phase == "plan" and timestamp is not None:
                    current = state.get("publishedUptimeMs")
                    state["publishedUptimeMs"] = timestamp if current is None else min(int(current), timestamp)
                    state["visibleTileCount"] = max(int(state.get("visibleTileCount") or 0), visible or 0)
                if phase == "progress" and timestamp is not None:
                    sample = {
                        "uptimeMs": timestamp,
                        "visibleTileCount": max(0, visible or 0),
                        "cachedVisibleTileCount": max(0, cached or 0),
                        "missingVisibleTileCount": max(0, missing or 0),
                        "hasMissingVisibleTileCount": missing is not None,
                    }
                    state_samples = state.get("samples")
                    if isinstance(state_samples, list):
                        state_samples.append(sample)

        if "pdfDrawResult " in line:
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
            draw["baseDrawCount"] = int(draw["baseDrawCount"]) + (_int_field(fields, "baseDrawCount") or 0)
            draw["highTileDrawCount"] = int(draw["highTileDrawCount"]) + (
                _int_field(fields, "highTileDrawCount") or 0
            )

        if "pdfRasterEvent " in line:
            raster_event_seen = True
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
                elif outcome in {"failed", "error"}:
                    raster["rasterFailedCount"] = int(raster["rasterFailedCount"]) + 1

        if "renderBatchSummary " in line and fields.get("kind") == "raster":
            raster_summary_fallback.append({
                "count": _int_field(fields, "count") or 0,
                "avgMs": _float_field(fields, "avgMs") or 0.0,
                "maxMs": _float_field(fields, "maxMs") or 0.0,
                "bytes": _int_field(fields, "bytes") or 0,
            })

        if "pdfCacheEvent " in line:
            cache_event_seen = True
            cache = metrics["cache"]
            event = fields.get("event", "")
            quality = fields.get("quality", "").upper()
            if event == "hit":
                cache["cacheHitCount"] = int(cache["cacheHitCount"]) + 1
            elif event == "miss":
                cache["cacheMissCount"] = int(cache["cacheMissCount"]) + 1
            elif event == "protectedEvictionAttempt" or fields.get("protectedEvictionAttempt", "false").lower() == "true":
                cache["protectedEvictionAttemptCount"] = int(cache["protectedEvictionAttemptCount"]) + 1
            if event == "eviction" and fields.get("evicted", "false").lower() == "true":
                cache["evictionCount"] = int(cache["evictionCount"]) + 1
            entries = _int_field(fields, "entries")
            bytes_value = _int_field(fields, "cacheBytes")
            if entries is not None or bytes_value is not None:
                if quality in {"LOW", "MEDIUM", "BASE"}:
                    cache["baseCacheEntries"] = max(int(cache["baseCacheEntries"]), entries or 0)
                    cache["baseCacheBytes"] = max(int(cache["baseCacheBytes"]), bytes_value or 0)
                if quality in {"HIGH", "NEAR_HIGH"}:
                    cache["highCacheEntries"] = max(int(cache["highCacheEntries"]), entries or 0)
                    cache["highCacheBytes"] = max(int(cache["highCacheBytes"]), bytes_value or 0)

    if not raster_event_seen and raster_summary_fallback:
        raster = metrics["raster"]
        raster["rasterRequestCount"] = sum(int(item["count"]) for item in raster_summary_fallback)
        raster["rasterCompletedCount"] = raster["rasterRequestCount"]
        raster["rasterBytes"] = sum(int(item["bytes"]) for item in raster_summary_fallback)
        raster_durations.extend(
            [float(item["avgMs"]) for item in raster_summary_fallback if float(item["avgMs"]) >= 0]
        )
        raster["rasterDurationMaxMs"] = _rounded(max(float(item["maxMs"]) for item in raster_summary_fallback))

    if not cache_event_seen:
        cache = metrics["cache"]
        cache["cacheHitCount"] = sum(sample["cachedVisibleTileCount"] for sample in demand_samples)
        cache["cacheMissCount"] = sum(sample["missingVisibleTileCount"] for sample in demand_samples)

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

    metrics["convergence"].update(_convergence_metrics(revisions))
    result: dict[str, object] = {
        "metrics": metrics,
        "malformedLogLineCount": malformed_lines,
    }
    # Keep the metric groups at the top level as well: this makes the report easy to inspect and
    # preserves the small parser API used by earlier device-test scripts.
    result.update(metrics)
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


def parse_pdf_performance_events(events_text: str) -> dict[str, object]:
    """Parse structured benchmark events emitted by the opt-in Android tests."""
    tile_samples: list[dict[str, object]] = []
    base_samples: list[dict[str, object]] = []
    malformed = 0
    for line in events_text.splitlines():
        if not line.strip():
            continue
        try:
            payload = json.loads(line)
        except json.JSONDecodeError:
            malformed += 1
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

    high_edge = select_high_tile_edge(tile_samples)
    base_scale = select_base_scale(base_samples)
    return {
        "tileRasterSamples": tile_samples,
        "baseSamples": base_samples,
        "selectedHighTileEdge": high_edge,
        "selectedBaseScale": base_scale,
        "malformedEventLineCount": malformed,
    }


def select_high_tile_edge(samples: list[dict[str, object]]) -> int | None:
    """Apply Phase 3's safety, visible-count, and near-optimal-time decision rule."""
    grouped: dict[int, list[dict[str, object]]] = {}
    for sample in samples:
        edge_number = _json_number(sample.get("tileEdge"))
        scale = _json_number(sample.get("scale"))
        if edge_number is None or scale is None or scale < 6.5:
            continue
        grouped.setdefault(int(edge_number), []).append(sample)
    candidates: list[tuple[int, float]] = []
    for edge, entries in grouped.items():
        if not entries:
            continue
        if any(
            _json_number(entry.get(field)) is None
            for entry in entries
            for field in (
                "visibleTileCount",
                "totalRasterWallMs",
                "rasterFailedCount",
                "nativeRenderFailureCount",
                "maxSingleBitmapBytes",
            )
        ):
            continue
        safe = all(
            (_json_number(entry.get("rasterFailedCount")) or 0) == 0
            and (_json_number(entry.get("nativeRenderFailureCount")) or 0) == 0
            and (_json_number(entry.get("maxSingleBitmapBytes")) or 0) <= 16 * 1024 * 1024
            for entry in entries
        )
        if not safe:
            continue
        visible_counts = [_json_number(entry.get("visibleTileCount")) or 0 for entry in entries]
        if max(visible_counts, default=0) >= 100:
            continue
        wall_times = [_json_number(entry.get("totalRasterWallMs")) for entry in entries]
        valid_wall_times = [value for value in wall_times if value is not None]
        if valid_wall_times:
            candidates.append((edge, statistics.median(valid_wall_times)))
    if not candidates:
        return None
    best_time = min(time_value for _, time_value in candidates)
    near_optimal = [edge for edge, time_value in candidates if time_value <= best_time * 1.10]
    return max(near_optimal)


def select_base_scale(samples: list[dict[str, object]]) -> float | None:
    readable = [
        _json_number(sample.get("scale"))
        for sample in samples
        if (sample.get("readabilityPass") is True or sample.get("slowScrollReadability") is True)
        and _json_number(sample.get("scale")) is not None
    ]
    return min(readable) if readable else None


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


def capture_text(adb: str, serial: str, output: Path, *args: str) -> str:
    result = command(adb, serial, *args, check=False)
    text = result.stdout + result.stderr
    output.write_text(text, encoding="utf-8")
    return text


class DeviceStatsSampler:
    """Keep the last live gfxinfo/meminfo snapshot before the test process exits."""

    _COMMANDS = {
        "gfxinfo.txt": ("shell", "dumpsys", "gfxinfo", APP_PACKAGE),
        "meminfo.txt": ("shell", "dumpsys", "meminfo", APP_PACKAGE),
    }

    def __init__(self, adb: str, serial: str, interval_seconds: float = 0.5):
        self.adb = adb
        self.serial = serial
        self.interval_seconds = interval_seconds
        self._stop = threading.Event()
        self._lock = threading.Lock()
        self._last_valid: dict[str, str] = {}
        self._thread: threading.Thread | None = None

    def start(self) -> None:
        self._thread = threading.Thread(target=self._run, name="pdf-device-stats", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread is not None:
            self._thread.join(timeout=5)

    def last_valid(self, name: str) -> str | None:
        with self._lock:
            return self._last_valid.get(name)

    def _run(self) -> None:
        while not self._stop.is_set():
            for name, adb_args in self._COMMANDS.items():
                result = command(self.adb, self.serial, *adb_args, check=False)
                text = result.stdout + result.stderr
                if result.returncode == 0 and text.strip() and "No process found" not in text:
                    with self._lock:
                        self._last_valid[name] = text
            self._stop.wait(self.interval_seconds)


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


def prepare_device(adb: str, serial: str, keep_screen_awake: bool = False) -> dict[str, str]:
    """Keep Compose activities visible during unattended real-device runs."""
    display_settings: dict[str, str] = {}
    if keep_screen_awake:
        display_settings = {
            "screensaver_enabled": command(
                adb, serial, "shell", "settings", "get", "secure", "screensaver_enabled", check=False,
            ).stdout.strip(),
            "screen_off_timeout": command(
                adb, serial, "shell", "settings", "get", "system", "screen_off_timeout", check=False,
            ).stdout.strip(),
        }
    command(adb, serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", check=False)
    command(adb, serial, "shell", "wm", "dismiss-keyguard", check=False)
    command(adb, serial, "shell", "input", "keyevent", "KEYCODE_BACK", check=False)
    command(adb, serial, "shell", "input", "keyevent", "82", check=False)
    if keep_screen_awake:
        command(adb, serial, "shell", "settings", "put", "secure", "screensaver_enabled", "0", check=False)
        command(adb, serial, "shell", "settings", "put", "system", "screen_off_timeout", "1800000", check=False)
    command(adb, serial, "shell", "svc", "power", "stayon", "true", check=False)
    return display_settings


def restore_device_settings(adb: str, serial: str, settings: dict[str, str]) -> bool:
    restored = True
    if settings.get("screensaver_enabled") not in {None, "", "null"}:
        result = command(
            adb, serial, "shell", "settings", "put", "secure", "screensaver_enabled",
            settings["screensaver_enabled"], check=False,
        )
        restored = restored and result.returncode == 0
    if settings.get("screen_off_timeout") not in {None, "", "null"}:
        result = command(
            adb, serial, "shell", "settings", "put", "system", "screen_off_timeout",
            settings["screen_off_timeout"], check=False,
        )
        restored = restored and result.returncode == 0
    return restored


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
        result = command(adb, serial, "shell", "setprop", f"log.tag.{tag}", value, check=False)
        restored = restored and result.returncode == 0
    return restored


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
    elif suite == "pdf-performance":
        args += ["-e", "class", ",".join(PDF_PERFORMANCE_TEST_CLASSES), "-e", "pdfPerformance", "true"]
    elif suite == "pdf-regression":
        args += ["-e", "class", ",".join(PDF_REGRESSION_TEST_CLASSES)]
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
    performance_events = command(
        adb, serial, "exec-out", "run-as", APP_PACKAGE,
        "cat", "files/test-artifacts/pdf-performance.jsonl", check=False,
    )
    if performance_events.returncode == 0 and performance_events.stdout:
        (artifacts / "pdf-performance.jsonl").write_text(performance_events.stdout, encoding="utf-8")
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
    device_settings = prepare_device(args.adb, serial, keep_screen_awake=args.suite == "pdf-performance")
    command(args.adb, serial, "shell", "pm", "clear", APP_PACKAGE, check=False)
    command(args.adb, serial, "logcat", "-c", check=False)
    uid = resolve_uid(args.adb, serial)
    started = time.monotonic()
    passed = False
    run_error: str | None = None
    original_log_tags: dict[str, str] | None = None
    log_tags_restored: bool | None = None
    device_settings_restored: bool | None = None
    log_file = None
    log_process = None
    stats_sampler: DeviceStatsSampler | None = None
    try:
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
        log_command = [args.adb, "-s", serial, "logcat", "-v", "threadtime"]
        if uid:
            log_command += [f"--uid={uid}"]
        log_process = subprocess.Popen(
            log_command,
            cwd=ROOT,
            text=True,
            stdout=log_file,
            stderr=subprocess.STDOUT,
        )
        if args.suite == "pdf-performance":
            stats_sampler = DeviceStatsSampler(args.adb, serial)
            stats_sampler.start()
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
    except Exception as error:
        run_error = f"{error.__class__.__name__}: {error}"
    finally:
        try:
            if stats_sampler is not None:
                stats_sampler.stop()
            for name, adb_args in {
                "activity.txt": ("shell", "dumpsys", "activity", "activities"),
                "window.txt": ("shell", "dumpsys", "window", "windows"),
                "display.txt": ("shell", "dumpsys", "display"),
                "gfxinfo.txt": ("shell", "dumpsys", "gfxinfo", APP_PACKAGE),
                "meminfo.txt": ("shell", "dumpsys", "meminfo", APP_PACKAGE),
            }.items():
                captured = capture_text(args.adb, serial, artifacts / "dumpsys" / name, *adb_args)
                sampled = stats_sampler.last_valid(name) if stats_sampler is not None else None
                if sampled is not None and "No process found" in captured:
                    (artifacts / "dumpsys" / name).write_text(sampled, encoding="utf-8")
            collect_run_as_artifacts(args.adb, serial, artifacts)
            if not passed and args.screenshot_on_failure:
                screenshot = command(args.adb, serial, "exec-out", "screencap", "-p", check=False, text=False)
                if screenshot.returncode == 0:
                    (artifacts / "failure.png").write_bytes(screenshot.stdout)
        except Exception as error:
            run_error = run_error or f"artifact collection: {error.__class__.__name__}: {error}"
        finally:
            if log_process is not None:
                log_process.terminate()
                try:
                    log_process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    log_process.kill()
            if log_file is not None:
                log_file.close()
            if original_log_tags is not None:
                log_tags_restored = restore_log_tags(args.adb, serial, original_log_tags)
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
            device_settings_restored = restore_device_settings(args.adb, serial, device_settings)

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
    gfxinfo_text = (
        (artifacts / "dumpsys/gfxinfo.txt").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "dumpsys/gfxinfo.txt").is_file() else ""
    )
    meminfo_text = (
        (artifacts / "dumpsys/meminfo.txt").read_text(encoding="utf-8", errors="replace")
        if (artifacts / "dumpsys/meminfo.txt").is_file() else ""
    )
    has_crash = (
        "Process crashed" in instrumentation
        or "FATAL EXCEPTION" in instrumentation
        or "FATAL EXCEPTION" in logcat
    )
    anr_count = logcat.count(f"ANR in {APP_PACKAGE}")
    gfxinfo = parse_gfxinfo(gfxinfo_text)
    meminfo = parse_meminfo(meminfo_text)
    parsed_log["frame"]["gfxinfoJankyFrames"] = gfxinfo["jankyFrames"]
    parsed_log["frame"]["gfxinfoTotalFrames"] = gfxinfo["totalFrames"]
    parsed_log["frame"]["crashCount"] = 1 if has_crash else 0
    parsed_log["frame"]["anrCount"] = anr_count
    parsed_log["memory"]["meminfoTotalPssKb"] = meminfo["totalPssKb"]
    parsed_log["memory"]["meminfoNativeHeapKb"] = meminfo["nativeHeapKb"]
    final_passed = (
        passed
        and not has_crash
        and anr_count == 0
        and run_error is None
        and (log_tags_restored is not False)
        and (device_settings_restored is not False)
    )
    report = {
        "reportVersion": 2,
        "runId": run_id,
        "serial": serial,
        "suite": args.suite,
        "passed": final_passed,
        "durationSeconds": round(time.monotonic() - started, 3),
        "videoRecorded": False,
        "failureCount": instrumentation.count("INSTRUMENTATION_STATUS_CODE: -2"),
        "hasCrash": has_crash,
        "crashCount": 1 if has_crash else 0,
        "anrCount": anr_count,
        "historyTimeoutRepairCount": logcat.count("finished-stroke-history-timeout-repair"),
        "sceneMismatchCount": logcat.count("CanvasScene") if "generation mismatch" in logcat else 0,
        "error": run_error,
        "debugLogTagsRestored": log_tags_restored,
        "deviceSettingsRestored": device_settings_restored,
        "gfxinfo": gfxinfo,
        "meminfo": meminfo,
        "metrics": parsed_log["metrics"],
        "benchmark": benchmark if args.suite == "pdf-performance" else None,
        "artifacts": {
            "device": "device.json",
            "instrumentation": "instrumentation.txt",
            "logcat": "logcat.txt",
            "events": "events.jsonl",
            "pdfPerformanceEvents": "pdf-performance.jsonl",
            "gfxinfo": "dumpsys/gfxinfo.txt",
            "meminfo": "dumpsys/meminfo.txt",
        },
    }
    (artifacts / "report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"Artifacts: {artifacts}")
    return 0 if final_passed else 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"device-test failed: {error}", file=sys.stderr)
        raise SystemExit(2)
