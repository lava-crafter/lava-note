# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import subprocess
import tempfile
import unittest
from pathlib import Path

from capacity_background_phase import CapacityPhaseHost, PHASE_CONTRACT, background_evidence, frame_full_high
from capacity_gate_evidence import evaluate
from collect_profile_memory import collect_case
from profile_control_events import ControlWindow

PACKAGE = "com.lavacrafter.notes.profile"
COMPONENT = PACKAGE + "/com.lavacrafter.notes.automation.ProfileCanvasPerformanceActivity"
S = 1_000_000_000


def layer(name, high=100.0, low=0.0):
    return {"layer": name, "applicability": "applicable", "contentValid": True, "requiredArea": 100.0,
            "missingArea": 0.0, "lowArea": low, "nearHighArea": 0.0, "invalidContentArea": 0.0, "highArea": high}


def frame(drawn, panes=3, low=0.0):
    return {"drawnAtNanos": drawn, "committedAtNanos": drawn + 4_000_000,
            "panes": [{"identity": {"ownerId": f"o{i}"}, "layers": [layer("pdf", 100.0 - low, low), layer("ink")]}
                      for i in range(panes)]}


def phase_round(n, level, callback_at, pss_kb, restore_ms=120, low=0.0, cache_bytes=40 * 1024 * 1024):
    requested = callback_at + 6 * S
    f = frame(requested + restore_ms * 1_000_000 - 4_000_000, low=low)
    return {"round": n, "level": level, "callbackLevel": 20 if level == "UI_HIDDEN" else 40,
            "callbackAtNanos": callback_at,
            "pssReadings": [{"atNanos": callback_at + o * 1_000_000, "pssKb": pss_kb, "allocatorGrantedBytes": cache_bytes}
                            for o in (500, 4000, 4500, 4900)],
            "restore": {"requestedAtNanos": requested, "requestedAtScope": "app-observed-first-return-callback",
                        "highAtNanos": f["committedAtNanos"], "frame": f, "appFullHighQuality": low == 0.0}}


RAW = {"runId": "cap-memory", "iteration": 1, "processId": 4321, "processStartTicks": "777", "paneCount": 3}


def phase(**override):
    value = dict(contract=PHASE_CONTRACT, runId="cap-memory", iteration=1, processId=4321, processStartTicks="777",
                 paneCount=3, display={"widthPx": 2560, "heightPx": 1600}, failure=None,
                 rounds=[phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024), phase_round(2, "BACKGROUND", 200 * S, 400 * 1024)],
                 trimCallbacks={"count": 3})
    value.update(override)
    return value


class Result:
    def __init__(self, returncode=0):
        self.returncode, self.stdout, self.stderr = returncode, "Status: ok", ""


class CapacityPhaseHostTest(unittest.TestCase):
    def window(self, *events):
        return ControlWindow("", [dict(e, event="capacity-phase-step") for e in events], 0.0, ())

    def test_each_registered_step_is_answered_once_with_its_own_command(self):
        calls = []
        host = CapacityPhaseHost(lambda adb, serial, *args, **kw: calls.append(args) or Result(), "adb", "s",
                                 package=PACKAGE, component=COMPONENT, run_id="cap-memory", iteration=1, clock=lambda: 0.0)
        steps = [dict(round=1, level="UI_HIDDEN", action="home"), dict(round=1, level="UI_HIDDEN", action="resume"),
                 dict(round=2, level="BACKGROUND", action="home"), dict(round=2, level="BACKGROUND", action="send-trim-background")]
        host(self.window(*steps[:2]))
        host(self.window(*steps))  # repeated logcat snapshot: no second command for an answered step
        self.assertEqual(4, len(calls))
        self.assertIn("android.intent.category.HOME", calls[0])
        self.assertNotIn("input", calls[0])
        self.assertIn("resumeExisting", calls[1])
        self.assertEqual(("shell", "am", "send-trim-memory", PACKAGE, "BACKGROUND"), calls[3])

    def test_unregistered_steps_are_recorded_not_answered_and_failures_never_raise(self):
        calls = []
        def failing(adb, serial, *args, **kw):
            calls.append(args)
            raise subprocess.TimeoutExpired(args, 15)
        host = CapacityPhaseHost(failing, "adb", "s", package=PACKAGE, component=COMPONENT,
                                 run_id="cap-memory", iteration=1, clock=lambda: 0.0)
        host(self.window(dict(round=1, level="UI_HIDDEN", action="send-trim-background"),
                         dict(round=3, level="UI_HIDDEN", action="home"),
                         dict(round=1, level="BACKGROUND", action="home"),
                         dict(round=1, level="UI_HIDDEN", action="home")))
        self.assertEqual(1, len(calls))
        self.assertEqual(4, len(host.actions))
        self.assertTrue(all("error" in a for a in host.actions))


class BackgroundEvidenceTest(unittest.TestCase):
    def gate(self, value, closed_kb=450 * 1024):
        evidence, problems = background_evidence(RAW, value)
        if evidence is None:
            return None, problems
        gates, failures = evaluate(RAW, [1], [closed_kb] * 30, evidence)
        return gates["background"], failures

    def test_bound_two_round_phase_reaches_the_gate(self):
        gate, failures = self.gate(phase())
        self.assertEqual("pass", gate["status"], failures)
        # UI_HIDDEN is allowed closed + 4F; BACKGROUND must be at or below closed.
        gate, failures = self.gate(phase(rounds=[phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024),
                                                 phase_round(2, "BACKGROUND", 200 * S, 460 * 1024)]))
        self.assertEqual("fail", gate["status"])
        self.assertTrue(any("BACKGROUND PSS" in f for f in failures))
        # UI_HIDDEN is judged on the render caches the phase carries through, not on PSS (record 99).
        gate, failures = self.gate(phase(rounds=[phase_round(1, "UI_HIDDEN", 100 * S, 900 * 1024, cache_bytes=63 * 1024 * 1024),
                                                 phase_round(2, "BACKGROUND", 200 * S, 400 * 1024)]))
        self.assertEqual("fail", gate["status"])
        self.assertTrue(any("UI_HIDDEN render caches" in f for f in failures), failures)

    def test_slow_or_low_quality_restore_is_not_a_pass(self):
        gate, failures = self.gate(phase(rounds=[phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024, restore_ms=501),
                                                 phase_round(2, "BACKGROUND", 200 * S, 400 * 1024)]))
        self.assertEqual("fail", gate["status"])
        gate, _ = self.gate(phase(rounds=[phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024, low=5.0),
                                          phase_round(2, "BACKGROUND", 200 * S, 400 * 1024)]))
        self.assertEqual("evidence-insufficient", gate["status"])

    def test_unbound_missing_or_failed_phases_are_insufficient(self):
        evidence, problems = background_evidence(RAW, phase(processStartTicks="778"))
        self.assertIsNone(evidence)
        self.assertTrue(problems)
        gate, _ = self.gate(phase(rounds=[phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024)]))
        self.assertEqual("evidence-insufficient", gate["status"])
        no_callback = phase_round(2, "BACKGROUND", 200 * S, 400 * 1024)
        no_callback.update(callbackLevel=None, callbackAtNanos=None, pssReadings=[])
        gate, _ = self.gate(phase(rounds=[phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024), no_callback],
                                  failure="capacity round 2: no BACKGROUND callback"))
        self.assertEqual("evidence-insufficient", gate["status"])

    def test_app_verdict_is_not_trusted(self):
        bad = phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024, low=5.0)
        bad["restore"]["appFullHighQuality"] = True
        self.assertFalse(frame_full_high(bad["restore"]["frame"], 3, bad["restore"]["requestedAtNanos"]))
        early = phase_round(1, "UI_HIDDEN", 100 * S, 500 * 1024)
        self.assertFalse(frame_full_high(early["restore"]["frame"], 3, early["restore"]["frame"]["drawnAtNanos"] + 1))
        self.assertFalse(frame_full_high(early["restore"]["frame"], 2, early["restore"]["requestedAtNanos"]))


class CollectCaseCapacityTest(unittest.TestCase):
    def test_capacity_phase_is_only_for_nondiagnostic_runs_with_its_hook(self):
        common = dict(pid=1, process_start_ticks="1", run_id="cap-memory", iteration=1,
                      verify_binding=lambda: None, work_deadline=1e9)
        with tempfile.TemporaryDirectory() as td:
            for mode, hook, capacity in (("pss-components", lambda w: None, True), ("nondiagnostic", None, True),
                                         ("nondiagnostic", lambda w: None, False), ("nondiagnostic", lambda w: None, "yes")):
                with self.assertRaises(ValueError):
                    collect_case(None, "adb", "s", output=Path(td) / "x", mode=mode, on_control_window=hook,
                                 capacity_phase=capacity, **common)


if __name__ == "__main__":
    unittest.main()
