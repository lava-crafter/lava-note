# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import hashlib
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import real_pressure as m
from profile_control_events import read_profile_control_events
from test_capacity_background_phase import Result, frame, S
from test_capacity_pressure_phase import RAW, reading

RAW = dict(RAW, paneCount=3, density=5000)


def registration(path, **changes):
    config = dict(policy=m.POLICY, nonPersonalDevice=True, executionAuthorized=True,
                  helperPath=str(path), helperSha256=hashlib.sha256(path.read_bytes()).hexdigest())
    config.update(changes)
    return dict(questionId=m.QUESTION, matrixSlot={"phase": "real-pressure", "panes": 3, "density": 5000}, realPressure=config)


class RegistrationTest(unittest.TestCase):
    def test_case_driver_keeps_real_experiment_separate_from_matrix_and_ladder(self):
        from test_capacity_matrix import case, plan
        with tempfile.TemporaryDirectory() as td:
            helper = Path(td)/"helper"
            helper.write_bytes(b"helper")
            config = registration(helper)["realPressure"]
            slot = {"phase":"real-pressure", "panes":3, "density":5000, "process":1, "matrixId":"rp"}
            value = plan(td, questionId=m.QUESTION, matrixSlot=slot, realPressure=config)
            with patch("run_capacity_matrix.check_frozen", return_value=None) as frozen:
                driver = case.CapacityMatrixCase(value, Path(td)/"case")
                self.assertEqual(1, frozen.call_count)
            self.assertEqual(m.QUESTION, driver.state["questionId"])
            self.assertEqual(760, driver.measurement_seconds)
            args = case.extras(3, 5000, "real-pressure")
            self.assertIn("capacityRealPressurePhase", args)
            self.assertNotIn("capacityPressurePhase", args)
            self.assertNotIn("capacityBackgroundPhase", args)
            for changes in ({"questionId":case.QUESTION}, {"matrixSlot":dict(slot, phase="pressure")},
                            {"realPressure":dict(config, executionAuthorized=False)}):
                with self.assertRaises(ValueError):
                    with patch("run_capacity_matrix.check_frozen", return_value=None):
                        case.CapacityMatrixCase(dict(value, **changes), Path(td)/"rejected")
            with patch("run_capacity_matrix.check_frozen", return_value="live source changed"), self.assertRaises(ValueError):
                case.CapacityMatrixCase(value, Path(td)/"changed-source")

    def test_requires_explicit_authorization_nonpersonal_device_and_helper_digest(self):
        with tempfile.TemporaryDirectory() as td:
            helper = Path(td) / "helper"
            helper.write_bytes(b"fake helper")
            plan = registration(helper)
            for mutate in (lambda p: p["realPressure"].update(executionAuthorized=False),
                           lambda p: p["realPressure"].update(nonPersonalDevice=False),
                           lambda p: p["realPressure"].update(helperSha256="0" * 64)):
                bad = json.loads(json.dumps(plan)); mutate(bad)
                with self.assertRaises(ValueError): m.validate_registration(bad)
            self.assertIs(m.validate_registration(plan), plan["realPressure"])

    def test_stat_parses_comm_with_spaces_and_parentheses_and_events_filter_token(self):
        # Fields following comm start with state (field 3); starttime is field 22.
        tail = ["S"] + ["0"] * 18 + ["987"]
        self.assertEqual((4321, "987", "S"), m.process_stat("4321 (worker (pressure) task) " + " ".join(tail)))
        rows = [{"token": "right", "event": "start", "step": 2}, {"token": "wrong", "event": "end"}]
        self.assertEqual([rows[0]], m.helper_events("\n".join(map(json.dumps, rows)), "right"))


class PressureHostTest(unittest.TestCase):
    def test_ready_once_parser_preserves_scope_and_cleanup_is_identity_bound(self):
        with tempfile.TemporaryDirectory() as td:
            helper = Path(td) / "helper"; helper.write_bytes(b"x")
            config = {"helperPath": str(helper), "helperSha256": hashlib.sha256(b"x").hexdigest()}
            lines = [json.dumps(dict(runId="run", step="profile-canvas-performance", iteration=4,
                                     event="capacity-real-pressure-ready", action="start-real-pressure"))]
            window = read_profile_control_events(lambda *a, **k: subprocess.CompletedProcess(a, 0, "\n".join(lines), ""),
                                                 "adb", "serial", pid=42, run_id="run", iteration=4)
            self.assertEqual(("profile-canvas-performance", "run", 4, "capacity-real-pressure-ready"),
                              tuple(window.events[0][k] for k in ("step", "runId", "iteration", "event")))
            once = m.RealPressureHost(lambda *a, **k: Result(), "adb", "serial", config=config, output=Path(td)/"once",
                                     run_id="run", iteration=4, pid=42, start_ticks="9", clock=lambda: 100)
            once.stat = lambda pid: (pid, "9", "S")
            once.call = lambda *a, **k: "Thermal Status: 0"
            once.refresh = lambda: None
            once.alive = lambda: True
            def started():
                once.started = 100
            with patch.object(once, "start", side_effect=started) as start:
                once(window)
                once(window)
                self.assertEqual(1, start.call_count)
            host = m.RealPressureHost(lambda *a, **k: Result(), "adb", "serial", config=config, output=td,
                                      run_id="run", iteration=4, pid=42, start_ticks="9")
            host.start = lambda: setattr(host, "started", 1)
            commands = []
            host.stat = lambda pid: (pid, "3", "S")
            def command(*args, **kw):
                commands.append(args)
                return "/different/exe" if args[:2] == ("shell", "readlink") else ""
            host.call = command
            host.helper = (77, "3"); host.exe = "/expected"
            host.close()
            self.assertFalse(any("kill" in a or "killall" in a or "pkill" in a for a in commands))
            self.assertTrue(any("identity changed" in e for e in host.state["errors"]))

    def test_failed_ready_and_timeout_retain_host_state(self):
        with tempfile.TemporaryDirectory() as td:
            host = m.RealPressureHost(lambda *a, **k: (_ for _ in ()).throw(subprocess.TimeoutExpired(a, 1)),
                                      "adb", "s", config={"helperPath":"missing", "helperSha256":"x"},
                                      output=td, run_id="r", iteration=1, pid=2, start_ticks="3")
            host.started = 0
            host.close()
            evidence = json.loads((Path(td) / "host-evidence.json").read_text())
            self.assertTrue(evidence["errors"])
            self.assertTrue((Path(td) / "host-evidence.json").exists())


def phase(**changes):
    f = dict(frame(20*S, panes=3), accepted=True)
    value = dict(contract=m.CONTRACT, runId=RAW["runId"], iteration=RAW["iteration"], processId=RAW["processId"],
                 processStartTicks=RAW["processStartTicks"], paneCount=3, density=5000, failure=None,
                 trimCallbacks={"count":0, "maxRecorded":64, "callbacks":[]},
                 setup={"visiblePaneCount": 3, "fullHighFrame":frame(9*S, panes=3), "fullHighAtNanos":9*S+4_000_000},
                 experiment={"overflowBefore": 0, "overflowAfter": 0,
                 "requestedAtNanos": 10*S, "stoppedAtNanos": 25*S, "frames":[f],
                 "readings":[dict(reading(i*S), endedAtNanos=i*S+1_000_000) for i in range(10, 26)]},
                 recovery={"highAtNanos": 30*S+4_000_000, "frame": frame(30*S, panes=3)})
    value.update(changes); return value


def host(**changes):
    value = dict(contract=m.CONTRACT, policy=m.POLICY, runId=RAW["runId"], iteration=RAW["iteration"],
                 processId=RAW["processId"], processStartTicks=RAW["processStartTicks"], helperStopped=True,
                 crashOrAnr=[], targetAliveAfter=True, safetyEvents=[], errors=[], stoppedAtNanos=25*S,
                 token="tok", helperIdentity={"pid": 88, "startTicks": "99"},
                 helperEvents=[{"event":"start", "oomScoreAdj":1000, "token":"tok", "pid":88, "processStartTicks":99,
                                "boottimeNs":11*S, "allocatedBytes":0},
                               {"event":"end", "stopReason":"low_mem_available", "token":"tok", "pid":88, "processStartTicks":99,
                                "boottimeNs":25*S, "allocatedBytes":64*1024*1024, "mappingsReleasedBytes":64*1024*1024,
                                "status":"complete", "initialMemAvailableBytes":1000, "minMemAvailableBytes":99}],
                 callbackObservations=[])
    value.update(changes); return value


class AnalysisTest(unittest.TestCase):
    def test_missing_binding_pressure_and_synthetic_success(self):
        self.assertEqual("evidence-insufficient", m.analyze_real_pressure(RAW, None, host())["status"])
        self.assertEqual("evidence-insufficient", m.analyze_real_pressure(RAW, phase(), None)["status"])
        mismatch = m.analyze_real_pressure(RAW, phase(runId="wrong"), host())
        self.assertIn("real pressure phase/host binding mismatch", mismatch["problems"])
        no_pressure = m.analyze_real_pressure(RAW, phase(), host(helperEvents=[]))
        self.assertIn("helper start with oom adj 1000 not proven", no_pressure["problems"])
        self.assertEqual("pass", m.analyze_real_pressure(dict(RAW, paneCount=3), phase(), host())["status"])

    def test_sha_bound_index_rejects_changed_source(self):
        with tempfile.TemporaryDirectory() as td:
            path = Path(td)/"index.json"
            entry = {}
            for key, value in (("raw", RAW), ("phase", phase()), ("host", host())):
                source = Path(td)/(key+".json")
                source.write_text(json.dumps(value))
                entry[key] = {"path": source.name, "sha256": hashlib.sha256(source.read_bytes()).hexdigest()}
            path.write_text(json.dumps({"contract":"phase6-real-pressure-inputs-v1", "experiments":[entry]}))
            self.assertEqual(1, len(m.load_inputs(path)))
            (Path(td)/"host.json").write_text("{}")
            with self.assertRaises(ValueError): m.load_inputs(path)

    def test_matrix_requires_two_fresh_same_device_build_experiments(self):
        import copy
        import analyze_phase41c_memory as analyzer
        experiments = []
        for panes in (2, 3):
            r, p, h = dict(RAW, paneCount=panes, processId=100+panes), phase(), host()
            p.update(paneCount=panes, processId=100+panes)
            h.update(processId=100+panes, deviceFingerprint="device", buildIdentity="build")
            p["setup"].update(visiblePaneCount=panes, fullHighFrame=frame(9*S, panes=panes))
            p["experiment"]["frames"] = [dict(frame(20*S, panes=panes), accepted=True)]
            p["recovery"]["frame"] = frame(30*S, panes=panes)
            experiments.append((r,p,h))
        evidence = [{"gpu":{"deviceFingerprint":"device", "buildIdentity":"build"}}]
        validity = {"assessments":{s:{"passed":True} for s in ("measurementValidity", "phase41cLifecycle")}}
        with patch.object(analyzer, "analyze", return_value=validity):
            gates, errors = analyzer._real_pressure(experiments, evidence, set())
            self.assertEqual([], errors)
            self.assertEqual(["pass", "pass"], [g["status"] for g in gates])
            self.assertTrue(analyzer._real_pressure(experiments[:1], evidence, set())[1])
            self.assertTrue(analyzer._real_pressure(experiments, evidence, {(102,"777")})[1])
            wrong = copy.deepcopy(experiments)
            wrong[0][2]["buildIdentity"] = "wrong"
            self.assertTrue(analyzer._real_pressure(wrong, evidence, set())[1])

    def test_coverage_crash_busy_loop_and_slow_recovery_fail(self):
        badframe = frame(20*S, panes=3, low=10)
        result = m.analyze_real_pressure(RAW, phase(experiment=dict(phase()["experiment"], frames=[badframe])), host())
        self.assertEqual("fail", result["status"])
        result = m.analyze_real_pressure(RAW, phase(), host(crashOrAnr=["crash"]))
        self.assertEqual("fail", result["status"])
        readings = [reading(11*S), reading(12*S)]
        readings[1]["allocatorDeniedCount"] = 11
        result = m.analyze_real_pressure(RAW, phase(experiment=dict(phase()["experiment"], readings=readings)), host())
        self.assertEqual("fail", result["status"])
        recovery = {"highAtNanos": 36*S, "frame": frame(36*S, panes=3)}
        result = m.analyze_real_pressure(RAW, phase(recovery=recovery), host())
        self.assertEqual("fail", result["status"])

    def test_malformed_gaps_wrong_helper_and_no_real_pressure_never_pass(self):
        import copy
        self.assertEqual("evidence-insufficient", m.analyze_real_pressure([], {}, {})["status"])
        for mutate in (lambda p,h: h.update(token="wrong"),
                       lambda p,h: p["experiment"].update(stoppedAtNanos=0),
                       lambda p,h: p["experiment"].update(readings=[]),
                       lambda p,h: h["helperEvents"][-1].update(minMemAvailableBytes=900),
                       lambda p,h: h["helperEvents"][-1].update(mappingsReleasedBytes=0)):
            p, h = copy.deepcopy(phase()), copy.deepcopy(host())
            mutate(p, h)
            self.assertNotEqual("pass", m.analyze_real_pressure(RAW, p, h)["status"])

    def test_only_callbacks_inside_the_helper_window_can_establish_real_pressure(self):
        import copy
        h = copy.deepcopy(host())
        h["helperEvents"][-1].update(minMemAvailableBytes=900, stopReason="signal")
        for at, expected in ((9*S, "evidence-insufficient"), (15*S, "pass")):
            h["callbackObservations"] = [{"callbacks":[{"level":10, "atNanos":at}]}]
            self.assertEqual(expected, m.analyze_real_pressure(RAW, phase(), h)["status"])

    def test_sampling_grid_does_not_hide_continuous_three_second_bursts(self):
        import copy
        p = copy.deepcopy(phase())
        # 3 increments per second: no sampled <=3s interval exceeds 10, but
        # polling alone cannot bound an arbitrary interval between sample times.
        for i, r in enumerate(p["experiment"]["readings"]):
            r["allocatorDeniedCount"] = i*3
        report = m.analyze_real_pressure(RAW, p, host())
        self.assertEqual("evidence-insufficient", report["status"])


if __name__ == "__main__": unittest.main()
