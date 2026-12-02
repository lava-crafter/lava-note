# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Host side of the post-trajectory capacity background phase (Phase 6 §84).

The app (contract phase6-capacity-background-phase-v1) runs two rounds after the final 2+30 raw:
HOME -> the system's own UI_HIDDEN, and HOME -> `am send-trim-memory BACKGROUND`, each followed by a
return to the foreground. This module answers the app's step events with exactly those commands
and turns the app's separate phase file into the `background` block of phase6-capacity-evidence-v1
(capacity_gate_evidence.py). Fail-closed: a missing round, callback, reading or restore leaves the
gate evidence-insufficient; the host re-checks full high quality on the recorded frame itself.
"""
import time

from capacity_gate_evidence import BACKGROUND_SOURCE, CONTRACT as EVIDENCE_CONTRACT

PHASE_CONTRACT = "phase6-capacity-background-phase-v1"
STEP_EVENT = "capacity-phase-step"
ACTIONS = ("home", "send-trim-background", "resume")
LEVELS = {1: "UI_HIDDEN", 2: "BACKGROUND"}


class CapacityPhaseHost:
    """`collect_case(on_control_window=...)` hook. Each (round, action) is answered once, never retried."""

    def __init__(self, command, adb, serial, *, package, component, run_id, iteration, clock=time.monotonic):
        self.command, self.adb, self.serial = command, adb, serial
        self.package, self.component, self.run_id, self.iteration = package, component, run_id, iteration
        self.clock = clock
        self.actions = []
        self._answered = set()

    def argv(self, action):
        if action == "home":
            # The system HOME intent: the same stop/UI_HIDDEN transition as the HOME key, no input injection.
            return ("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
        if action == "send-trim-background":
            return ("shell", "am", "send-trim-memory", self.package, "BACKGROUND")
        return ("shell", "am", "start", "-W", "-n", self.component, "--ez", "resumeExisting", "true",
                "--es", "runId", self.run_id, "--ei", "iteration", str(self.iteration))

    def __call__(self, window):
        for event in window.events:
            if event.get("event") != STEP_EVENT:
                continue
            key = (event.get("round"), event.get("action"))
            registered = key[0] in LEVELS and key[1] in ACTIONS and event.get("level") == LEVELS[key[0]] and \
                (key[1] != "send-trim-background" or key[0] == 2)
            # A malformed step must not consume the key of the registered step it resembles.
            seen = key if registered else (key, event.get("level"), "unregistered")
            if seen in self._answered:
                continue
            self._answered.add(seen)
            record = dict(round=key[0], level=event.get("level"), action=key[1], startedAt=self.clock())
            if not registered:
                record["error"] = "unregistered capacity step; not answered"
            else:
                try:
                    result = self.command(self.adb, self.serial, *self.argv(key[1]), check=False, timeout=15)
                    record.update(returncode=result.returncode, stdout=result.stdout[-2000:], stderr=result.stderr[-2000:])
                except Exception as error:  # the app times out on its own step; never raise into collection
                    record["error"] = repr(error)
            record["endedAt"] = self.clock()
            self.actions.append(record)


def _number(value):
    return type(value) in (int, float) and value == value and value not in (float("inf"), float("-inf"))


def _layer_full_high(layer):
    """analyze_phase41c_memory quality scope, applied to one restore frame layer."""
    if not isinstance(layer, dict) or layer.get("contentValid") is not True:
        return False
    if layer.get("applicability") == "not-applicable":
        return True
    required = layer.get("requiredArea")
    values = [layer.get(k) for k in ("missingArea", "lowArea", "nearHighArea", "invalidContentArea", "highArea")]
    if layer.get("applicability") != "applicable" or not _number(required) or required <= 0 or \
            not all(_number(v) and v >= 0 for v in values):
        return False
    return sum(values[:4]) <= required * 1e-6 and values[4] >= required * (1 - 1e-6)


def frame_full_high(frame, panes, requested_at):
    if not isinstance(frame, dict) or not isinstance(frame.get("panes"), list) or len(frame["panes"]) != panes:
        return False
    drawn, committed = frame.get("drawnAtNanos"), frame.get("committedAtNanos")
    if not (type(drawn) is int and type(committed) is int and type(requested_at) is int and
            requested_at <= drawn <= committed):
        return False
    owners = [p.get("identity", {}).get("ownerId") for p in frame["panes"] if isinstance(p, dict)]
    if len(owners) != panes or len(set(owners)) != panes:
        return False
    for pane in frame["panes"]:
        layers = pane.get("layers")
        if not isinstance(layers, list) or len(layers) != 2 or \
                {x.get("layer") for x in layers if isinstance(x, dict)} != {"pdf", "ink"}:
            return False
        if not all(_layer_full_high(layer) for layer in layers):
            return False
    return True


def background_evidence(raw, phase):
    """(side-file dict or None, problems). Only bound, registered rounds become gate events."""
    problems = []
    if not isinstance(phase, dict) or phase.get("contract") != PHASE_CONTRACT:
        return None, ["capacity phase file is not phase6-capacity-background-phase-v1"]
    for key in ("runId", "processId", "processStartTicks", "iteration", "paneCount"):
        if phase.get(key) != raw.get(key) or type(phase.get(key)) is not type(raw.get(key)):
            problems.append(f"capacity phase {key} does not match the raw batch")
    if problems:
        return None, problems
    if phase.get("failure") is not None:
        problems.append(f"capacity phase reported failure: {phase['failure']}")
    events = []
    rounds = phase.get("rounds") if isinstance(phase.get("rounds"), list) else []
    for expected_round, level in LEVELS.items():
        found = [r for r in rounds if isinstance(r, dict) and r.get("round") == expected_round]
        if len(found) != 1 or found[0].get("level") != level:
            problems.append(f"round {expected_round} ({level}) missing or ambiguous")
            continue
        r = found[0]
        restore = r.get("restore") if isinstance(r.get("restore"), dict) else {}
        requested = restore.get("requestedAtNanos")
        full = frame_full_high(restore.get("frame"), raw["paneCount"], requested)
        high_at = restore.get("highAtNanos")
        if full and high_at != restore["frame"].get("committedAtNanos"):
            full = False
        events.append({"level": level, "callbackLevel": r.get("callbackLevel"), "callbackAtNanos": r.get("callbackAtNanos"),
                       "pssReadings": [{"atNanos": x.get("atNanos"), "pssKb": x.get("pssKb"),
                                        "allocatorGrantedBytes": x.get("allocatorGrantedBytes")}
                                       for x in r.get("pssReadings") or [] if isinstance(x, dict)],
                       "restore": {"requestedAtNanos": requested, "highAtNanos": high_at, "fullHighQuality": full,
                                   "requestedAtScope": restore.get("requestedAtScope")}})
    evidence = {"contract": EVIDENCE_CONTRACT, "runId": raw["runId"], "processId": raw["processId"],
                "processStartTicks": raw["processStartTicks"], "display": phase.get("display"),
                "background": {"source": BACKGROUND_SOURCE, "events": events,
                               "phaseContract": PHASE_CONTRACT, "trimCallbacks": phase.get("trimCallbacks"),
                               "problems": problems}}
    return evidence, problems
