# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import copy
import subprocess
import unittest

import analyze_phase41c_memory as m
from capacity_gate_evidence import pressure_gate
from capacity_pressure_phase import (CapacityPressureHost, PHASE_CONTRACT, false_completions, own_crash_or_anr,
                                     pressure_evidence)
from profile_control_events import ControlWindow
from test_capacity_background_phase import PACKAGE, Result, S, frame

MIB = 1024 * 1024
RAW = {"runId": "prs-memory", "iteration": 1, "processId": 4321, "processStartTicks": "777", "paneCount": 3, "density": 5000}


def cats(visible=60, guard=20, other=30, hidden=25):
    return {"visible": visible * MIB, "prefetchGuard": guard * MIB, "otherScale": other * MIB, "hiddenPane": hidden * MIB}


def reading(at, **kw):
    return {"atNanos": at, "pssKb": 900_000, "categories": cats(**kw), "allocatorDeniedCount": 0,
            "renderAllocation": {"allocationCount": 100}}


def phase(**override):
    steps = []
    for n, (name, level) in enumerate((("RUNNING_MODERATE", 5), ("RUNNING_LOW", 10), ("RUNNING_CRITICAL", 15)), 1):
        at = n * 10 * S
        steps.append({"step": n, "level": name, "requestedLevel": level, "callbackLevel": level, "callbackAtNanos": at,
                      "firstFrameRequestedAtNanos": at + 1, "firstFrameAfter": frame(at + 2, panes=2),
                      "readings": [reading(at + o * 1_000_000, guard=0, other=0, hidden=0) for o in (250, 500, 1000, 2000, 3000)]})
    recovery_frame = frame(49 * S + 400_000_000, panes=override.get("paneCount", 3))
    value = dict(contract=PHASE_CONTRACT, runId="prs-memory", iteration=1, processId=4321, processStartTicks="777",
                 paneCount=3, density=5000, failure=None, steps=steps,
                 setup={"visiblePaneCount": 2, "hiddenPaneCount": 1, "before": reading(5 * S)},
                 recovery={"requestedAtNanos": 49 * S, "highAtNanos": recovery_frame["committedAtNanos"],
                           "frame": recovery_frame, "afterIdle": reading(55 * S)})
    value.update(override)
    return value


class PressureHostTest(unittest.TestCase):
    def window(self, *events):
        return ControlWindow("", [dict(e, event="capacity-pressure-step") for e in events], 0.0, ())

    def test_each_running_level_is_sent_once_and_nothing_else(self):
        calls = []
        host = CapacityPressureHost(lambda adb, serial, *args, **kw: calls.append(args) or Result(), "adb", "s",
                                    package=PACKAGE, clock=lambda: 0.0)
        steps = [dict(ladderStep=1, level="RUNNING_MODERATE", action="send-trim-running"),
                 dict(ladderStep=2, level="RUNNING_LOW", action="send-trim-running"),
                 dict(ladderStep=3, level="RUNNING_CRITICAL", action="send-trim-running")]
        host(self.window(*steps[:1]))
        host(self.window(*steps))
        self.assertEqual([("shell", "am", "send-trim-memory", PACKAGE, level)
                          for level in ("RUNNING_MODERATE", "RUNNING_LOW", "RUNNING_CRITICAL")], calls)

    def test_ladder_events_pass_the_control_event_scope_check(self):
        # §110: an event payload key "step" overwrote the reserved scope field and the host refused the run.
        import json
        from profile_control_events import read_profile_control_events
        line = json.dumps({"runId": "prs-memory", "step": "profile-canvas-performance", "event": "capacity-pressure-step",
                           "iteration": 1, "ladderStep": 1, "level": "RUNNING_MODERATE", "action": "send-trim-running"})
        window = read_profile_control_events(lambda *a, **k: subprocess.CompletedProcess(a, 0, line + "\n", ""), "adb", "s",
                                             pid=1, run_id="prs-memory", iteration=1, timeout=5, clock=lambda: 0.0)
        calls = []
        CapacityPressureHost(lambda adb, serial, *args, **kw: calls.append(args) or Result(), "adb", "s",
                             package=PACKAGE, clock=lambda: 0.0)(window)
        self.assertEqual([("shell", "am", "send-trim-memory", PACKAGE, "RUNNING_MODERATE")], calls)

    def test_unregistered_steps_are_recorded_not_sent_and_failures_never_raise(self):
        calls = []
        def failing(adb, serial, *args, **kw):
            calls.append(args)
            raise subprocess.TimeoutExpired(args, 15)
        host = CapacityPressureHost(failing, "adb", "s", package=PACKAGE, clock=lambda: 0.0)
        host(self.window(dict(ladderStep=1, level="RUNNING_CRITICAL", action="send-trim-running"),
                         dict(ladderStep=4, level="COMPLETE", action="send-trim-running"),
                         dict(ladderStep=2, level="RUNNING_LOW", action="home"),
                         dict(ladderStep=2, level="RUNNING_LOW", action="send-trim-running")))
        self.assertEqual([("shell", "am", "send-trim-memory", PACKAGE, "RUNNING_LOW")], calls)
        self.assertEqual(4, len(host.actions))
        self.assertTrue(all("error" in a for a in host.actions))


class PressureEvidenceTest(unittest.TestCase):
    def gate(self, value, crashes=()):
        evidence, problems = pressure_evidence(RAW, value, list(crashes) if crashes is not None else None)
        return pressure_gate(RAW, evidence)

    def test_safe_ladder_passes_safety_but_the_gate_waits_for_the_unregistered_parts(self):
        gate, failures = self.gate(phase())
        self.assertEqual("pass", gate["ladderSafety"])
        self.assertEqual("evidence-insufficient", gate["status"])
        self.assertEqual(["RUNNING_MODERATE", "RUNNING_LOW", "RUNNING_CRITICAL"], [s["level"] for s in gate["steps"]])
        self.assertEqual(cats(guard=0, other=0, hidden=0), gate["steps"][-1]["categoriesAfter"])
        self.assertEqual(1, len(failures))
        self.assertIn("not registered", failures[0])

    def test_lost_visible_coverage_crash_or_false_completion_fail(self):
        lost = phase()
        lost["steps"][1]["firstFrameAfter"] = frame(20 * S + 2, panes=2, low=40.0)
        gate, failures = self.gate(lost)
        self.assertEqual("fail", gate["status"])
        self.assertIn("hardlimitfail: capacity pressure RUNNING_LOW lost the visible clear coverage", failures)
        gate, failures = self.gate(phase(), crashes=["am_crash: [0,4321,com.lavacrafter.notes.profile,...]"])
        self.assertEqual("fail", gate["status"])
        claimed = phase()
        layer = claimed["steps"][2]["firstFrameAfter"]["panes"][0]["layers"][0]
        layer.update(allHighTilesComplete=True, highArea=50.0, lowArea=50.0)
        self.assertEqual(["pane 0 pdf"], false_completions(claimed["steps"][2]["firstFrameAfter"]))
        gate, failures = self.gate(claimed)
        self.assertTrue(any("reports incomplete layers complete" in f for f in failures))

    def test_registered_thresholds_release_busy_loop_and_recovery(self):
        gate, failures = self.gate(phase())
        self.assertEqual("phase6-capacity-pressure-thresholds-v1", gate["thresholds"])
        self.assertEqual([0, 0, 0], [s["deniedSinceBefore"] for s in gate["steps"]])
        self.assertAlmostEqual(404.0, gate["recovery"]["recoveryMs"])
        # MODERATE may keep everything; LOW must empty other buckets and hidden panes; CRITICAL also prefetch/guard.
        moderate = phase()
        moderate["steps"][0]["readings"][-1] = reading(10 * S + 3 * S)
        self.assertEqual("pass", self.gate(moderate)[0]["ladderSafety"])
        for index, kept, category in ((1, dict(other=4), "otherScale"), (1, dict(hidden=1), "hiddenPane"),
                                      (2, dict(guard=2), "prefetchGuard")):
            with self.subTest(category=category):
                value = phase()
                value["steps"][index]["readings"][-1] = reading(30 * S, **dict(dict(guard=0, other=0, hidden=0), **kept))
                gate, failures = self.gate(value)
                self.assertEqual("fail", gate["status"])
                self.assertTrue(any(f"kept" in f and category in f for f in failures))
        guard_at_low = phase()
        guard_at_low["steps"][1]["readings"][-1] = reading(20 * S, other=0, hidden=0)
        self.assertEqual("pass", self.gate(guard_at_low)[0]["ladderSafety"])
        # Busy looping: counted from the reading before the callback, so work right after it is not missed.
        denied = phase()
        denied["steps"][1]["readings"][-1]["allocatorDeniedCount"] = 3
        self.assertTrue(any("3 denied reservations" in f for f in self.gate(denied)[1]))
        refill = phase()
        for r in refill["steps"][2]["readings"]:
            r["renderAllocation"] = {"allocationCount": 104}
        gate, failures = self.gate(refill)
        self.assertTrue(any("RUNNING_CRITICAL had 4 new render allocations" in f for f in failures))
        self.assertEqual(0, gate["steps"][2]["deniedDelta"])
        slow = phase()
        slow["recovery"]["frame"] = frame(50 * S, panes=3)
        slow["recovery"]["highAtNanos"] = slow["recovery"]["frame"]["committedAtNanos"]
        self.assertTrue(any("recovery took 1004ms" in f for f in self.gate(slow)[1]))
        unknown = phase()
        unknown["steps"][0]["readings"][-1].pop("renderAllocation")
        self.assertEqual("evidence-insufficient", self.gate(unknown)[0]["ladderSafety"])

    def test_missing_or_unbound_pieces_are_insufficient_never_a_pass(self):
        def no_step(v): v["steps"].pop()
        def wrong_level(v): v["steps"][0]["callbackLevel"] = 10
        def no_readings(v): v["steps"][0]["readings"] = []
        def bad_categories(v): v["steps"][0]["readings"][0]["categories"].pop("hiddenPane")
        def no_setup(v): v.pop("setup")
        def no_recovery(v): v.pop("recovery")
        def failed(v): v["failure"] = "no RUNNING_LOW callback"
        def no_frame(v): v["steps"][1]["firstFrameAfter"] = None
        for mutate in (no_step, wrong_level, no_readings, bad_categories, no_setup, no_recovery, failed, no_frame):
            with self.subTest(mutate=mutate.__name__):
                value = phase()
                mutate(value)
                gate, failures = self.gate(value)
                self.assertEqual("evidence-insufficient", gate["ladderSafety"])
        gate, _ = self.gate(phase(), crashes=None)
        self.assertEqual("evidence-insufficient", gate["ladderSafety"])
        self.assertEqual((None, ["pressure phase processId does not match the raw batch"]),
                         pressure_evidence(RAW, phase(processId=1), []))
        self.assertIsNone(pressure_evidence(RAW, phase(contract="phase6-capacity-background-phase-v1"), [])[0])

    def test_crash_lines_are_only_this_pid_and_package(self):
        log = "\n".join(["I am_crash: [0,4321,com.lavacrafter.notes.profile,1,boom]",
                         "I am_anr: [0,43210,com.lavacrafter.notes.profile,1,x]",
                         "I am_anr: [0,4321,com.lavacrafter.notes,1,x]"])
        self.assertEqual(1, len(own_crash_or_anr(log, 4321, PACKAGE)))


class MatrixPressureTest(unittest.TestCase):
    def processes(self):
        out = []
        for n, panes in enumerate((1, 2, 3), 1):
            raw = dict(RAW, paneCount=panes, processId=9000 + n, runId=f"prs{panes}-memory")
            value = phase(paneCount=panes, processId=raw["processId"], runId=raw["runId"])
            out.append((raw, pressure_evidence(raw, value, [])[0]))
        return out

    def test_matrix_capacity_needs_one_safe_process_per_pressure_group(self):
        result = m.analyze_matrix([], pressure=self.processes())
        self.assertEqual(3, len(result["metrics"]["pressure"]))
        reasons = result["assessments"]["capacityV1"]["reasons"]
        self.assertFalse(any("one process per group" in r for r in reasons))
        self.assertTrue(any("not registered" in r for r in reasons))
        missing = m.analyze_matrix([], pressure=self.processes()[:2])["assessments"]["capacityV1"]["reasons"]
        self.assertTrue(any("one process per group" in r for r in missing))
        lost = self.processes()
        lost[0][1]["pressure"]["steps"][0]["visibleFullHigh"] = False
        reasons = m.analyze_matrix([], pressure=lost)["assessments"]["capacityV1"]["reasons"]
        self.assertIn("hardlimitfail: capacity pressure RUNNING_MODERATE lost the visible clear coverage", reasons)


if __name__ == "__main__":
    unittest.main()
