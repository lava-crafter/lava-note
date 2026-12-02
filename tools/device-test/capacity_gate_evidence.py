# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Side-file evidence for the phase6-capacity-v1 GPU and background gates (never read from the app raw).

Contract phase6-capacity-evidence-v1. The raw memory batch has no GPU counter and no system trim callbacks,
so a host tool must supply them in a separate file bound to the same run, PID and process start ticks.
Everything here is fail-closed: a malformed, unbound, stale or unmatched piece of evidence is insufficient
(never a pass), and only a registered, complete, bound piece can pass or fail a gate.

GPU:        observed max of per-PID gpu_mem_total <= B_gpu + 15F (decision draft 3.2). gpu_mem_total is emitted
            only when the value changes (real trace, Phase 6 §106), so the value in force at a raw record is the
            latest preceding counter however old it is, provided the loss-free trace covers the whole process:
            a counter at or before the first record (or the trace started before the process, value 0 until its
            first change), the trace ends after the last record, and the counter changed at least once in between
            (user decision 2026-10-25, Phase 6 §108; was "the latest preceding counter is at most 100ms old").
Background: 4-5s after a system UI_HIDDEN the app's render caches (allocator granted bytes) <= 4F, and
            PSS after BACKGROUND <= closed stable (decision draft 3.3); the foreground comes back to full
            high quality within 500ms after UI_HIDDEN and 1000ms after BACKGROUND (user decision
            2026-10-24, Phase 6 record 88; was 200ms). UI_HIDDEN PSS is recorded only: HWUI keeps
            60-130MiB beyond closed + 4F there with the caches unchanged (user decision 2026-10-25,
            Phase 6 record 99; was PSS <= closed stable + 4F).
Pressure:   judged on the matrix's own pressure processes (Phase 6 §109), not inside each batch: after each of
            RUNNING_MODERATE / LOW / CRITICAL the first current frame keeps every visible pane full HIGH, no layer
            claims completion it does not show, no own crash or ANR. Ladder thresholds are registered in §115;
            the matrix also requires the separate, same-device/build 2/3-pane real-pressure experiments (§117).
            A ladder alone cannot pass; only the matrix's revalidated real experiments clear that blocker.
B1 target:  engineering target line (decision draft 4.2): per stage, the observed max of native, PSS and RSS
            high water against B + C + [64,96,128] / [128,192,256] / [256,320,384]MiB, B the same-device same-build
            b1-library-method-v3 baseline. Exceeding is not a release failure, but every exceeding stage needs an
            owner explanation covering its bytes, or the excess counts as missing evidence (user decision
            2026-10-25, Phase 6 §108; the old 4.1D bounds are record-only in the capacity matrix).
"""
import bisect
import statistics

CONTRACT = "phase6-capacity-evidence-v1"
GPU_SOURCE = "perfetto-gpu-mem-total-v1"
BASELINE_METHOD = "b1-same-batch-v1"
BACKGROUND_SOURCE = "host-home-and-am-send-trim-memory-v1"
CLOCK_TICK_NS = 10_000_000  # USER_HZ 100: /proc/<pid>/stat starttime ticks of BOOTTIME
GPU_HEADROOM_SCREENS = 15
UI_HIDDEN_CACHE_SCREENS = 4
UI_HIDDEN_MEASURE = "app-render-allocator-granted-bytes-v1"
SETTLE_WINDOW_NS = (4_000_000_000, 5_000_000_000)
MAX_RESTORE_NS = {"UI_HIDDEN": 500_000_000, "BACKGROUND": 1_000_000_000}
TRIM_UI_HIDDEN, TRIM_BACKGROUND = 20, 40
PRESSURE_SOURCE = "host-am-send-trim-memory-running-v1"
PRESSURE_LEVELS = ("RUNNING_MODERATE", "RUNNING_LOW", "RUNNING_CRITICAL")
PRESSURE_UNREGISTERED = "the real-pressure experiment evidence is not registered with this matrix"
# Ladder thresholds registered by the user on 2026-10-25 (Phase 6 §115), from the device 2/3-pane ladders (§114.3):
# classes that must be empty 3s after each level, no denied reservation or new render allocation since the
# reading before the callback, and full HIGH again within this time after the pressure ends.
PRESSURE_THRESHOLDS = "phase6-capacity-pressure-thresholds-v1"
PRESSURE_RELEASED = {"RUNNING_MODERATE": (), "RUNNING_LOW": ("otherScale", "hiddenPane"),
                     "RUNNING_CRITICAL": ("prefetchGuard", "otherScale", "hiddenPane")}
PRESSURE_MAX_RECOVERY_MS = 1000
B1_METHOD = "b1-library-method-v3"
EXPLANATION_CONTRACT = "phase6-b1-owner-explanations-v1"
# metric -> (baseline field, raw field unit factor to bytes, per-pane increment MiB for 1/2/3 panes)
B1_METRICS = {"nativeHeapAllocatedBytes": ("nativeHeapAllocatedBytes", 1, (64, 96, 128)),
              "pssKb": ("pssKb", 1024, (128, 192, 256)),
              "rssHighWaterKb": ("rssKb", 1024, (256, 320, 384))}
KIB = 1024
MIB = 1024 * 1024


def _int(value, positive=False):
    return type(value) is int and (value > 0 if positive else value >= 0)


def _text(value):
    return type(value) is str and bool(value)


def _bound(data, evidence):
    problems = []
    if not isinstance(evidence, dict) or evidence.get("contract") != CONTRACT:
        return None, ["evidence file is not phase6-capacity-evidence-v1"]
    for key in ("runId", "processId", "processStartTicks"):
        if evidence.get(key) != data.get(key) or type(evidence.get(key)) is not type(data.get(key)):
            problems.append(f"evidence {key} does not match the raw batch")
    display = evidence.get("display")
    if not (isinstance(display, dict) and _int(display.get("widthPx"), True) and _int(display.get("heightPx"), True)):
        problems.append("evidence display size missing")
        return None, problems
    return display["widthPx"] * display["heightPx"] * 4, problems


def gpu_gate(data, record_times, evidence, screen_bytes):
    """Returns (gate, failures)."""
    gate, failures = {"status": "evidence-insufficient"}, []
    block = evidence.get("gpu")
    if not isinstance(block, dict) or block.get("source") != GPU_SOURCE:
        return gate, ["evidenceInsufficient: capacity gpu evidence missing or not perfetto-gpu-mem-total-v1"]
    problems = []
    if not (_int(block.get("droppedPackets")) and block["droppedPackets"] == 0 and block.get("truncated") is False):
        problems.append("trace dropped packets or truncated")
    for key in ("deviceFingerprint", "buildIdentity"):
        if not _text(block.get(key)):
            problems.append(f"{key} missing")
    base = block.get("baseline")
    if not (isinstance(base, dict) and base.get("method") == BASELINE_METHOD and _int(base.get("bGpuBytes"), True)):
        problems.append("B_gpu baseline missing or not b1-same-batch-v1")
    elif base.get("deviceFingerprint") != block.get("deviceFingerprint") or base.get("buildIdentity") != block.get("buildIdentity"):
        problems.append("B_gpu baseline is from another device or build")
    samples = block.get("samples")
    ok = isinstance(samples, list) and bool(samples) and all(
        isinstance(s, dict) and _int(s.get("atNanos"), True) and _int(s.get("bytes")) for s in samples)
    times = [s["atNanos"] for s in samples] if ok else []
    if not ok or any(a >= b for a, b in zip(times, times[1:])):
        problems.append("counter samples missing, malformed or not strictly increasing")
    trace_start, trace_end = block.get("traceStartNanos"), block.get("traceEndNanos")
    if not (_int(trace_start, True) and _int(trace_end, True) and trace_start < trace_end):
        problems.append("trace bounds missing")
    if not record_times:
        problems.append("raw has no timestamped records")
    ticks = data.get("processStartTicks")
    if not (type(ticks) is str and ticks.isdigit()):
        problems.append("process start ticks missing")
    if not problems:
        first, last = min(record_times), max(record_times)
        carry = bisect.bisect_right(times, first) - 1
        # Before its first change event a process that started after the trace began has no GPU memory.
        if carry < 0 and trace_start > int(ticks) * CLOCK_TICK_NS:
            problems.append("no counter before the first raw record and the trace did not start before the process")
        if trace_end < last:
            problems.append("trace ended before the last raw record")
        if not any(first < t <= last for t in times):
            problems.append("counter never changed between the first and last raw record (event source not shown live)")
    if problems:
        return gate, [f"evidenceInsufficient: capacity gpu {p}" for p in problems]
    in_force = ([samples[carry]["bytes"]] if carry >= 0 else [0]) + \
        [s["bytes"] for s in samples[carry + 1:] if s["atNanos"] <= last]
    observed = max(in_force)
    ages = [t - times[i] for t in record_times if (i := bisect.bisect_right(times, t) - 1) >= 0]
    limit = base["bGpuBytes"] + GPU_HEADROOM_SCREENS * screen_bytes
    gate = {"status": "fail" if observed > limit else "pass", "limitMiB": limit / MIB, "observedMaxMiB": observed / MIB,
            "marginMiB": (limit - observed) / MIB, "bGpuMiB": base["bGpuBytes"] / MIB, "screenMiB": screen_bytes / MIB,
            "maxCounterAgeMs": max(ages, default=0) / 1e6, "samples": len(samples), "carryRule": "last-value-v1"}
    if observed > limit:
        failures.append(f"hardlimitfail: capacity gpu {observed / MIB:.1f}MiB exceeds {limit / MIB:.1f}MiB")
    return gate, failures


def background_gate(data, closed_pss_kb, evidence, screen_bytes):
    """Returns (gate, failures)."""
    gate = {"status": "evidence-insufficient"}
    block = evidence.get("background")
    if not isinstance(block, dict) or block.get("source") != BACKGROUND_SOURCE or not isinstance(block.get("events"), list):
        return gate, ["evidenceInsufficient: capacity background evidence missing or not host-home-and-am-send-trim-memory-v1"]
    if len(closed_pss_kb) != 30:
        return gate, ["evidenceInsufficient: capacity background needs the 30 closed endpoints of the same process"]
    closed_kb = statistics.median(closed_pss_kb)
    problems, failures, seen, results = [], [], set(), []
    for n, event in enumerate(block["events"]):
        level = event.get("level") if isinstance(event, dict) else None
        if level not in ("UI_HIDDEN", "BACKGROUND"):
            problems.append(f"event {n} level unknown")
            continue
        callback, at = event.get("callbackLevel"), event.get("callbackAtNanos")
        want = (_int(callback) and callback == TRIM_UI_HIDDEN) if level == "UI_HIDDEN" else (_int(callback) and callback >= TRIM_BACKGROUND)
        readings = event.get("pssReadings")
        restore = event.get("restore")
        if not (want and _int(at, True) and isinstance(readings, list) and isinstance(restore, dict)
                and _int(restore.get("requestedAtNanos"), True) and _int(restore.get("highAtNanos"), True)
                and restore.get("fullHighQuality") is True and restore["highAtNanos"] >= restore["requestedAtNanos"]
                and all(isinstance(r, dict) and _int(r.get("atNanos"), True) and _int(r.get("pssKb"), True) for r in readings)
                and (level != "UI_HIDDEN" or all(_int(r.get("allocatorGrantedBytes")) for r in readings))):
            problems.append(f"event {n} ({level}) callback, readings or restore evidence malformed")
            continue
        settled = [r for r in readings if at + SETTLE_WINDOW_NS[0] <= r["atNanos"] <= at + SETTLE_WINDOW_NS[1]]
        if not settled:
            problems.append(f"event {n} ({level}) has no PSS reading 4-5s after the callback")
            continue
        reading = max(settled, key=lambda r: r["atNanos"])
        restore_ns = restore["highAtNanos"] - restore["requestedAtNanos"]
        seen.add(level)
        if level == "UI_HIDDEN":
            cache, limit = reading["allocatorGrantedBytes"], UI_HIDDEN_CACHE_SCREENS * screen_bytes
            results.append({"level": level, "pssKb": reading["pssKb"], "pssScope": "record-only",
                            "renderCacheBytes": cache, "renderCacheLimitBytes": limit, "restoreMs": restore_ns / 1e6})
            if cache > limit:
                failures.append(f"hardlimitfail: capacity background UI_HIDDEN render caches {cache / MIB:.1f}MiB "
                                f"exceed {limit / MIB:.1f}MiB")
        else:
            results.append({"level": level, "pssKb": reading["pssKb"], "limitKb": closed_kb, "restoreMs": restore_ns / 1e6})
            if reading["pssKb"] > closed_kb:
                failures.append(f"hardlimitfail: capacity background {level} PSS {reading['pssKb'] / KIB:.1f}MiB "
                                f"exceeds {closed_kb / KIB:.1f}MiB")
        if restore_ns > MAX_RESTORE_NS[level]:
            failures.append(f"hardlimitfail: capacity background {level} restore {restore_ns / 1e6:.0f}ms "
                            f"exceeds {MAX_RESTORE_NS[level] // 1_000_000}ms")
    for level in ("UI_HIDDEN", "BACKGROUND"):
        if level not in seen:
            problems.append(f"no valid {level} event")
    status = "fail" if failures else ("evidence-insufficient" if problems else "pass")
    gate = {"status": status, "closedStablePssMiB": closed_kb / KIB, "uiHiddenMeasure": UI_HIDDEN_MEASURE, "events": results}
    return gate, failures + [f"evidenceInsufficient: capacity background {p}" for p in problems]


def b1_targets(baseline, cap_bytes, pane):
    """Target bytes per raw metric for one pane count (decision draft 4.2)."""
    return {metric: baseline[field] * unit + cap_bytes + increments[pane - 1] * MIB
            for metric, (field, unit, increments) in B1_METRICS.items()}


def b1_gate(data, records, evidence, explanations):
    """Returns (gate, failures). Exceeding stages without a covering owner explanation are missing evidence."""
    gate = {"status": "evidence-insufficient", "blocking": True}
    base, run = evidence.get("b1Baseline"), evidence.get("gpu")
    pane, cap = data.get("paneCount"), data.get("productionCapBytes")
    problems = []
    if not (isinstance(base, dict) and base.get("method") == B1_METHOD and
            all(_int(base.get(field), True) for field, _, _ in B1_METRICS.values())):
        problems.append("B1 baseline missing or not b1-library-method-v3")
    elif not (isinstance(run, dict) and _text(run.get("deviceFingerprint")) and _text(run.get("buildIdentity")) and
              base.get("deviceFingerprint") == run["deviceFingerprint"] and base.get("buildIdentity") == run["buildIdentity"]):
        problems.append("B1 baseline is not bound to this run's device and build")
    if not (_int(pane) and pane in (1, 2, 3) and _int(cap, True)):
        problems.append("pane count or production cap missing")
    if problems:
        return gate, [f"evidenceInsufficient: capacity b1 {p}" for p in problems]
    targets = b1_targets(base, cap, pane)
    exceeded = {}
    for r in records:
        if not isinstance(r, dict) or not isinstance(r.get("stage"), str):
            continue
        for metric, (_, unit, _) in B1_METRICS.items():
            if _int(r.get(metric), True) and r[metric] * unit > targets[metric]:
                key = (r["stage"], metric)
                exceeded[key] = max(exceeded.get(key, 0), r[metric] * unit - targets[metric])
    items, explanation_problem = {}, None
    if exceeded:
        if not (isinstance(explanations, dict) and explanations.get("contract") == EXPLANATION_CONTRACT and
                explanations.get("deviceFingerprint") == base["deviceFingerprint"] and
                explanations.get("buildIdentity") == base["buildIdentity"] and isinstance(explanations.get("items"), list)):
            explanation_problem = "owner explanations missing or not bound to the baseline's device and build"
        else:
            for item in explanations["items"]:
                by_pane = item.get("explainedBytesByPane") if isinstance(item, dict) else None
                if isinstance(by_pane, dict) and all(_text(item.get(k)) for k in ("stage", "metric", "category", "scaling", "necessity")):
                    items[(item["stage"], item["metric"])] = by_pane.get(str(pane))
    unexplained = sorted(key for key, excess in exceeded.items() if not (_int(items.get(key)) and items[key] >= excess))
    gate = {"status": "pass" if not exceeded else ("explained" if not unexplained else "evidence-insufficient"),
            "blocking": True, "baselineMethod": B1_METHOD,
            "targetMiB": {metric: value / MIB for metric, value in targets.items()},
            "exceeded": [{"stage": stage, "metric": metric, "excessMiB": excess / MIB, "explained": (stage, metric) not in unexplained}
                         for (stage, metric), excess in sorted(exceeded.items())]}
    failures = [f"evidenceInsufficient: capacity b1 {explanation_problem}"] if explanation_problem else []
    failures += [f"evidenceInsufficient: capacity b1 {stage} {metric} exceeds the target by "
                 f"{exceeded[(stage, metric)] / MIB:.1f}MiB without a covering owner explanation" for stage, metric in unexplained]
    return gate, failures


def pressure_gate(data, evidence, *, real_pressure_complete=False):
    """One bound ladder. Only the matrix sets real_pressure_complete after revalidating both real experiments."""
    gate = {"status": "evidence-insufficient"}
    if not isinstance(evidence, dict) or evidence.get("contract") != CONTRACT:
        return gate, ["evidenceInsufficient: capacity pressure evidence file is not phase6-capacity-evidence-v1"]
    unbound = [key for key in ("runId", "processId", "processStartTicks")
               if evidence.get(key) != data.get(key) or type(evidence.get(key)) is not type(data.get(key))]
    block = evidence.get("pressure")
    if unbound or not isinstance(block, dict) or block.get("source") != PRESSURE_SOURCE:
        return gate, [f"evidenceInsufficient: capacity pressure evidence unbound ({unbound}) or not {PRESSURE_SOURCE}"]
    problems, failures = list(block.get("problems") or []), []
    steps = block.get("steps") if isinstance(block.get("steps"), list) else []
    if [s.get("level") for s in steps if isinstance(s, dict)] != list(PRESSURE_LEVELS):
        problems.append("the three RUNNING_* steps are not all present")
    for step in steps:
        if not isinstance(step, dict):
            continue
        if step.get("visibleFullHigh") is None:
            problems.append(f"{step.get('level')} has no frame to judge the visible coverage")
        elif step.get("visibleFullHigh") is not True:
            failures.append(f"hardlimitfail: capacity pressure {step.get('level')} lost the visible clear coverage")
        if step.get("falseCompletions"):
            failures.append(f"hardlimitfail: capacity pressure {step.get('level')} reports incomplete layers complete")
        after = step.get("categoriesAfter")
        for category in PRESSURE_RELEASED.get(step.get("level"), ()):
            if not isinstance(after, dict) or type(after.get(category)) is not int:
                problems.append(f"{step.get('level')} has no {category} bytes to judge the release")
            elif after[category] != 0:
                failures.append(f"hardlimitfail: capacity pressure {step.get('level')} kept {after[category]} {category} bytes")
        for key, what in (("deniedSinceBefore", "denied reservations"), ("allocationsSinceBefore", "new render allocations")):
            if type(step.get(key)) is not int:
                problems.append(f"{step.get('level')} has no {key} to judge busy looping")
            elif step[key] != 0:
                failures.append(f"hardlimitfail: capacity pressure {step.get('level')} had {step[key]} {what} within 3s")
    crashes = block.get("crashOrAnr")
    if crashes is None:
        problems.append("host crash/ANR check missing")
    elif crashes:
        failures.append(f"hardlimitfail: capacity pressure own crash or ANR ({len(crashes)})")
    recovery = block.get("recovery")
    if isinstance(recovery, dict) and recovery.get("falseCompletions"):
        failures.append("hardlimitfail: capacity pressure recovery reports incomplete layers complete")
    recovery_ms = recovery.get("recoveryMs") if isinstance(recovery, dict) else None
    if not isinstance(recovery, dict) or recovery.get("fullHighQuality") is not True or type(recovery_ms) not in (int, float):
        problems.append("recovery to full HIGH not shown")
    elif recovery_ms > PRESSURE_MAX_RECOVERY_MS:
        failures.append(f"hardlimitfail: capacity pressure recovery took {recovery_ms:.0f}ms (> {PRESSURE_MAX_RECOVERY_MS}ms)")
    gate = {"status": "fail" if failures else "evidence-insufficient" if problems or not real_pressure_complete else "pass",
            "ladderSafety": "fail" if failures else ("evidence-insufficient" if problems else "pass"),
            "paneCount": block.get("paneCount"), "density": block.get("density"),
            "categoriesBefore": block.get("categoriesBefore"),
            "steps": [{k: s.get(k) for k in ("level", "visibleFullHigh", "categoriesAfter", "deniedDelta",
                                             "deniedSinceBefore", "allocationsSinceBefore")}
                      for s in steps if isinstance(s, dict)],
             "recovery": recovery, "thresholds": PRESSURE_THRESHOLDS,
             "unregistered": None if real_pressure_complete else PRESSURE_UNREGISTERED}
    return gate, failures + [f"evidenceInsufficient: capacity pressure {p}" for p in problems] + \
        ([] if real_pressure_complete else [f"evidenceInsufficient: capacity pressure {PRESSURE_UNREGISTERED}"])


def evaluate(data, record_times, closed_pss_kb, evidence, records=(), explanations=None):
    """Returns ({gate: gate dict}, failures) for the gates this evidence file can judge."""
    screen_bytes, problems = _bound(data, evidence)
    if screen_bytes is None or problems:
        gates = {name: {"status": "evidence-insufficient"} for name in ("gpu", "background", "b1EngineeringTarget")}
        return gates, [f"evidenceInsufficient: capacity {p}" for p in problems]
    gpu, gpu_failures = gpu_gate(data, record_times, evidence, screen_bytes)
    background, background_failures = background_gate(data, closed_pss_kb, evidence, screen_bytes)
    b1, b1_failures = b1_gate(data, records, evidence, explanations)
    return ({"gpu": gpu, "background": background, "b1EngineeringTarget": b1},
            gpu_failures + background_failures + b1_failures)
