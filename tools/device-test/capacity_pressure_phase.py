# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Host side of the post-trajectory pressure ladder (Phase 6 §109), in its own process (never with the background phase).

The app (contract phase6-capacity-pressure-phase-v1) reopens its panes with caches of every class in place and asks,
step by step, for `am send-trim-memory <pkg> RUNNING_MODERATE / RUNNING_LOW / RUNNING_CRITICAL`; this module answers
exactly those steps and turns the app's phase file into the `pressure` block of phase6-capacity-evidence-v1.
The host re-checks every recorded frame itself. Fail-closed: a missing step, callback, frame or reading leaves the
gate evidence-insufficient.
"""
import re
import time

from capacity_background_phase import _layer_full_high, frame_full_high

PHASE_CONTRACT = "phase6-capacity-pressure-phase-v1"
PRESSURE_SOURCE = "host-am-send-trim-memory-running-v1"
STEP_EVENT = "capacity-pressure-step"
LEVELS = {1: ("RUNNING_MODERATE", 5), 2: ("RUNNING_LOW", 10), 3: ("RUNNING_CRITICAL", 15)}
CATEGORIES = ("visible", "prefetchGuard", "otherScale", "hiddenPane")


class CapacityPressureHost:
    """`collect_case(on_control_window=...)` hook. Each step is answered once, never retried."""

    def __init__(self, command, adb, serial, *, package, clock=time.monotonic):
        self.command, self.adb, self.serial, self.package, self.clock = command, adb, serial, package, clock
        self.actions = []
        self._answered = set()

    def __call__(self, window):
        for event in window.events:
            if event.get("event") != STEP_EVENT:
                continue
            # `step` is the reserved control-event scope field, so the app sends `ladderStep` (Phase 6 §110).
            step, level = event.get("ladderStep"), event.get("level")
            registered = step in LEVELS and level == LEVELS[step][0] and event.get("action") == "send-trim-running"
            seen = step if registered else (step, level, "unregistered")
            if seen in self._answered:
                continue
            self._answered.add(seen)
            record = dict(step=step, level=level, action=event.get("action"), startedAt=self.clock())
            if not registered:
                record["error"] = "unregistered pressure step; not answered"
            else:
                try:
                    result = self.command(self.adb, self.serial, "shell", "am", "send-trim-memory", self.package, level,
                                          check=False, timeout=15)
                    record.update(returncode=result.returncode, stdout=result.stdout[-2000:], stderr=result.stderr[-2000:])
                except Exception as error:  # the app times out on its own step; never raise into collection
                    record["error"] = repr(error)
            record["endedAt"] = self.clock()
            self.actions.append(record)


def own_crash_or_anr(events_log, pid, package):
    """Lines of `logcat -b events` (am_crash / am_anr) that name this PID and package."""
    subject = re.compile(r"(?:am_anr|am_crash).*\[\d+,\s*" + str(int(pid)) + r",\s*" + re.escape(package) + r"(?:,|\])")
    return [line for line in events_log.splitlines() if subject.search(line)]


def false_completions(frame):
    """Layers that claim every HIGH tile complete while the frame does not show them full HIGH."""
    found = []
    panes = frame.get("panes") if isinstance(frame, dict) else None
    for n, pane in enumerate(panes if isinstance(panes, list) else []):
        layers = pane.get("layers") if isinstance(pane, dict) else None
        for layer in layers if isinstance(layers, list) else []:
            if isinstance(layer, dict) and layer.get("allHighTilesComplete") is True and not _layer_full_high(layer):
                found.append(f"pane {n} {layer.get('layer')}")
    return found


def _categories(reading):
    values = reading.get("categories") if isinstance(reading, dict) else None
    if not isinstance(values, dict) or set(values) != set(CATEGORIES) or \
            not all(type(values[k]) is int and values[k] >= 0 for k in CATEGORIES):
        return None
    return values


def _counter(reading, key):
    """Allocator denied count or render allocation count of one reading; None when absent."""
    if not isinstance(reading, dict):
        return None
    if key == "renderAllocation":
        block = reading.get("renderAllocation")
        value = block.get("allocationCount") if isinstance(block, dict) else None
    else:
        value = reading.get(key)
    return value if type(value) is int and value >= 0 else None


def _since(reference, reading, key):
    before, after = _counter(reference, key), _counter(reading, key)
    return None if before is None or after is None else after - before


def pressure_evidence(raw, phase, crash_lines):
    """(side-file dict or None, problems). ``crash_lines`` is the host's own am_crash/am_anr read (None: not read)."""
    problems = []
    if not isinstance(phase, dict) or phase.get("contract") != PHASE_CONTRACT:
        return None, ["capacity phase file is not phase6-capacity-pressure-phase-v1"]
    for key in ("runId", "processId", "processStartTicks", "iteration", "paneCount"):
        if phase.get(key) != raw.get(key) or type(phase.get(key)) is not type(raw.get(key)):
            problems.append(f"pressure phase {key} does not match the raw batch")
    if problems:
        return None, problems
    if phase.get("failure") is not None:
        problems.append(f"pressure phase reported failure: {phase['failure']}")
    setup = phase.get("setup") if isinstance(phase.get("setup"), dict) else {}
    visible = setup.get("visiblePaneCount")
    before = _categories(setup.get("before"))
    if type(visible) is not int or visible < 1 or before is None:
        problems.append("pressure setup (visible panes, categories before) missing")
    steps = []
    # Phase 6 §115 busy-loop rule: counters from the reading before the callback (setup or the previous
    # step's last reading) to this step's last reading, so work right after the callback is not missed.
    reference = setup.get("before")
    for number, (name, level) in LEVELS.items():
        found = [s for s in phase.get("steps") or [] if isinstance(s, dict) and s.get("step") == number]
        if len(found) != 1 or found[0].get("level") != name:
            problems.append(f"step {number} ({name}) missing or ambiguous")
            continue
        s = found[0]
        frame = s.get("firstFrameAfter")
        readings = [r for r in s.get("readings") or [] if isinstance(r, dict)]
        cats = [_categories(r) for r in readings]
        if s.get("callbackLevel") != level or type(s.get("callbackAtNanos")) is not int:
            problems.append(f"step {number} ({name}) has no exact {level} callback")
        if not readings or any(c is None for c in cats):
            problems.append(f"step {number} ({name}) readings missing or malformed")
        requested = s.get("firstFrameRequestedAtNanos")
        steps.append({"level": name, "callbackLevel": s.get("callbackLevel"), "callbackAtNanos": s.get("callbackAtNanos"),
                      # None (unknown) when the visible pane count or the frame itself is missing: insufficient, not lost.
                      "visibleFullHigh": frame_full_high(frame, visible, requested)
                      if type(visible) is int and isinstance(frame, dict) else None,
                      "falseCompletions": false_completions(frame),
                      "categoriesAfter": cats[-1] if cats and cats[-1] is not None else None,
                      "deniedDelta": (readings[-1].get("allocatorDeniedCount", 0) - readings[0].get("allocatorDeniedCount", 0))
                      if readings else None,
                      "deniedSinceBefore": _since(reference, readings[-1], "allocatorDeniedCount") if readings else None,
                      "allocationsSinceBefore": _since(reference, readings[-1], "renderAllocation") if readings else None,
                      "pssKb": [r.get("pssKb") for r in readings]})
        reference = readings[-1] if readings else None
    recovery = phase.get("recovery") if isinstance(phase.get("recovery"), dict) else None
    if recovery is None:
        problems.append("recovery missing")
        recovery_block = None
    else:
        requested, frame = recovery.get("requestedAtNanos"), recovery.get("frame")
        full = frame_full_high(frame, raw["paneCount"], requested) and recovery.get("highAtNanos") == frame.get("committedAtNanos")
        high = recovery.get("highAtNanos")
        recovery_block = {"requestedAtNanos": requested, "highAtNanos": high, "fullHighQuality": full,
                          "recoveryMs": (high - requested) / 1e6 if type(high) is int and type(requested) is int else None,
                          "falseCompletions": false_completions(frame),
                          "categoriesAfterIdle": _categories(recovery.get("afterIdle"))}
    if crash_lines is None:
        problems.append("host crash/ANR check missing")
    evidence = {"contract": "phase6-capacity-evidence-v1", "runId": raw["runId"], "processId": raw["processId"],
                "processStartTicks": raw["processStartTicks"],
                "pressure": {"source": PRESSURE_SOURCE, "phaseContract": PHASE_CONTRACT, "paneCount": raw["paneCount"],
                             "density": raw.get("density"), "visiblePaneCount": visible,
                             "hiddenPaneCount": setup.get("hiddenPaneCount"), "categoriesBefore": before,
                             "steps": steps, "recovery": recovery_block,
                             "crashOrAnr": crash_lines, "trimCallbacks": phase.get("trimCallbacks"), "problems": problems}}
    return evidence, problems
