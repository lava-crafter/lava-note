# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import json
import gzip
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import run
from test_analyze_phase41c_memory import lifecycle_batch


class MemoryAcceptanceScopesTest(unittest.TestCase):
    def test_calibration_cli_scope_mode_and_valid_configuration(self):
        base = ["run.py", "--suite", "profile-canvas-performance", "--canvas-focused", "--canvas-focused-kind", "memory", "--memory-calibration", "standard"]
        for extra in ([], ["--memory-lifecycle-reference-probe"], ["--memory-lifecycle-reference-probe", "--memory-diagnostic-mode", "full"]):
            with patch.object(sys, "argv", base + extra), patch.object(sys, "stderr"), self.assertRaises(SystemExit):
                run.parse_args()
        with patch.object(sys, "argv", base + ["--memory-lifecycle-reference-probe", "--memory-diagnostic-mode", "memory-only"]):
            self.assertEqual("standard", run.parse_args().memory_calibration)
        with patch.object(sys, "argv", base[:-2] + ["--memory-calibration", "bogus"]), patch.object(sys, "stderr"), self.assertRaises(SystemExit):
            run.parse_args()

    def test_calibration_requires_scope_before_adb(self):
        for kwargs in ({"memory_calibration": "bad"}, {"memory_calibration": "standard"},
                       {"memory_calibration": "standard", "focused": True, "focused_kind": "memory"}):
            with patch.object(run, "command") as cmd, self.assertRaises(ValueError):
                run.run_profile_workload("adb", "s", "r", Path("unused"), "profile-canvas-performance", **kwargs)
            cmd.assert_not_called()

    def test_calibration_echo_is_exact_and_never_acceptance_eligible(self):
        def echo(d):
            d.update(memoryCalibrationMode="standard", memoryCalibrationDiagnostics=True,
                     lifecycleDiagnosticMode="memory-only", lifecycleReferenceDiagnostics=True,
                     lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
        passed, _, events, calls = self.invoke("phase41c-lifecycle", echo, diagnostics=True,
            memory_calibration="standard", diagnostic_mode="memory-only")
        self.assertFalse(passed)
        self.assertTrue(any("memoryCalibrationMode" in c and "standard" in c for c in calls))
        event = next(e for e in events if e["event"] == "memory-analysis")
        self.assertEqual("standard", event["memoryCalibrationMode"])
        self.assertFalse(event["acceptanceEligible"])
        for mutate in (lambda d: d.pop("memoryCalibrationMode"),
                       lambda d: d.update(memoryCalibrationMode="checkpoints-only"),
                       lambda d: d.update(memoryCalibrationDiagnostics=False)):
            def changed(d, mutate=mutate):
                echo(d); mutate(d)
            self.assertFalse(self.invoke("phase41c-lifecycle", changed, diagnostics=True,
                memory_calibration="standard", diagnostic_mode="memory-only")[0])
        self.assertTrue(self.invoke("phase41c-lifecycle")[0])

    def test_runner_requires_new_outcome_scope_and_explicit_none_mode(self):
        for mutate in (lambda d: d.pop("persistenceOutcomeScope"),
                       lambda d: d.update(persistenceOutcomeScope="unknown")):
            passed, analysis, _, _ = self.invoke("phase41c-lifecycle", mutate)
            self.assertFalse(passed)
            self.assertIn("retrieved identity mismatch", analysis["reasons"])
        passed, analysis, _, _ = self.invoke("phase41c-lifecycle", lambda d: d.pop("lifecycleDiagnosticMode", None))
        self.assertFalse(passed)
        self.assertIn("retrieved identity mismatch", analysis["reasons"])

    def invoke(self, scope, mutate=lambda d: None, retrieval_code=0, terminal="measurement-focused-complete", diagnostics=False, sdk_observer=False, graphics_retirement=False, memory_calibration="none", diagnostic_mode="full", closed_settle=False, extra_events=(), screen_vector_arm=None, closed_policy="immediate"):
        d = lifecycle_batch()
        d.update(lifecycleDiagnosticMode="none", lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
        for row in d["records"]:
            row["pssKb"] = 10**9  # Deliberate 4.1D failure with stable growth.
        mutate(d)
        identity = {"physicalSerial": "device", "fingerprint": "build"}
        calls = []
        event = {"runId": "r", "step": "profile-canvas-performance", "iteration": 1, "event": terminal}
        def command(*args, **kwargs):
            calls.append(args)
            logcat = "\n".join(json.dumps(e) for e in [*extra_events, event])
            output = gzip.compress(json.dumps(d).encode()) if "gzip" in args else logcat if "logcat" in args else json.dumps(d) if "cat" in args else "OK"
            return subprocess.CompletedProcess(args, retrieval_code if "gzip" in args or "cat" in args else 0, output, b"" if "gzip" in args else "")
        outer = run.run_profile_workload
        with tempfile.TemporaryDirectory() as tmp, patch.object(run, "command", side_effect=command), \
                patch.object(run, "snapshot_device_identity", return_value=identity), \
                patch.object(run, "verify_device_identity", return_value=(identity, None)), \
                patch.object(run, "run_profile_workload", return_value=True):
            output = Path(tmp)/"run.txt"
            passed = outer("adb", "device", "r", output, "profile-canvas-performance",
                           focused=True, focused_kind="memory", memory_acceptance=scope,
                            lifecycle_reference_diagnostics=diagnostics,
                            memory_diagnostic_mode=diagnostic_mode, memory_calibration=memory_calibration,
                            memory_sdk_native_pointer_observer=sdk_observer,
                            memory_ink_graphics_retirement=graphics_retirement,
                             memory_closed_settle=closed_settle, screen_vector_arm=screen_vector_arm,
                             memory_closed_policy=closed_policy)
            analysis = json.loads((Path(tmp)/"phase41c-memory-1.analysis.json").read_text())
            events = [json.loads(line) for line in output.with_name("profile-canvas-performance.jsonl").read_text().splitlines()]
        return passed, analysis, events, calls

    def test_stable_policy_cli_scope_and_interventions_fail_before_adb(self):
        base = ["run.py", "--suite", "profile-canvas-performance", "--canvas-focused", "--canvas-focused-kind", "memory",
                "--memory-acceptance", "phase41c-lifecycle", "--memory-closed-policy", "stable-v1"]
        with patch.object(sys, "argv", base):
            self.assertEqual("stable-v1", run.parse_args().memory_closed_policy)
        for extra in (["--screen-vector-arm", "default"], ["--memory-lifecycle-reference-probe"],
                      ["--memory-acceptance", "joint"], ["--memory-closed-policy", "unknown"]):
            with patch.object(sys, "argv", base + extra), patch.object(sys, "stderr"), self.assertRaises(SystemExit):
                run.parse_args()
        for kwargs in ({"memory_acceptance": "joint"}, {"screen_vector_arm": "default"},
                       {"lifecycle_reference_diagnostics": True}, {"memory_closed_settle": True}):
            options = dict(focused=True, focused_kind="memory", memory_acceptance="phase41c-lifecycle",
                           memory_closed_policy="stable-v1") | kwargs
            with patch.object(run, "command") as cmd, self.assertRaises(ValueError):
                run.run_profile_workload("adb", "s", "r", Path("unused"), "profile-canvas-performance", **options)
            cmd.assert_not_called()

    def test_stable_policy_really_launched_and_retrieved_exactly_no_legacy_fallback(self):
        from test_closed_memory_policy import stable_batch
        def stable(d):
            d.clear(); d.update(stable_batch())
            d.update(lifecycleDiagnosticMode="none", lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
        passed, analysis, events, calls = self.invoke("phase41c-lifecycle", stable, closed_policy="stable-v1")
        self.assertTrue(passed, analysis)
        self.assertTrue(any("closedMeasurementPolicy" in c and "stable-v1" in c for c in calls))
        self.assertEqual("stable-v1", next(e for e in events if e["event"] == "memory-analysis")["closedMeasurementPolicy"])
        self.assertFalse(self.invoke("phase41c-lifecycle", closed_policy="stable-v1")[0])
        self.assertFalse(self.invoke("phase41c-lifecycle", stable)[0])

    def test_lifecycle_selection_keeps_joint_failure_and_absolute_budget_evidence(self):
        passed, analysis, events, calls = self.invoke("phase41c-lifecycle")
        self.assertTrue(passed)
        self.assertFalse(analysis["passed"])
        self.assertFalse(analysis["assessments"]["phase41dSystemBudget"]["passed"])
        event = next(e for e in events if e["event"] == "memory-analysis")
        self.assertFalse(event["legacyJointPassed"])
        self.assertEqual("phase41c-lifecycle", event["acceptanceScope"])
        self.assertTrue(any("memoryAcceptance" in call and "phase41c-lifecycle" in call for call in calls))

    def test_sdk_observer_is_explicit_full_only_and_never_acceptance_eligible(self):
        passed, analysis, events, calls = self.invoke("phase41c-lifecycle", lambda d: d.update(
            lifecycleDiagnosticMode="full", lifecycleReferenceDiagnostics=True,
            sdkNativePointerObserverDiagnostics=True), diagnostics=True, sdk_observer=True)
        self.assertFalse(passed)
        self.assertTrue(any("sdkNativePointerObserverDiagnostics" in c for c in calls))
        self.assertTrue(next(e for e in events if e['event'] == 'memory-analysis')['sdkNativePointerObserverDiagnostics'])
        self.assertFalse(analysis['assessments']['phase41cLifecycle']['passed'])
        passed, analysis, _, _ = self.invoke("phase41c-lifecycle", lambda d: d.update(sdkNativePointerObserverDiagnostics=True))
        self.assertFalse(passed)
        self.assertIn('retrieved identity mismatch', analysis['reasons'])

    def test_sdk_observer_rejected_before_adb_without_full_mode(self):
        for enabled, mode in ((False, 'full'), (True, 'memory-only')):
            with patch.object(run, 'command') as cmd, self.assertRaises(ValueError):
                run.run_profile_workload('adb', 's', 'r', Path('unused'), 'profile-canvas-performance',
                    focused=True, focused_kind='memory', lifecycle_reference_diagnostics=enabled,
                    memory_diagnostic_mode=mode, memory_sdk_native_pointer_observer=True)
            cmd.assert_not_called()
        base = ['run.py', '--suite', 'profile-canvas-performance', '--canvas-focused',
                '--canvas-focused-kind', 'memory', '--memory-sdk-native-pointer-observer']
        for extra in ([], ['--memory-lifecycle-reference-probe', '--memory-diagnostic-mode', 'memory-only']):
            with patch.object(sys, 'argv', base + extra), patch.object(sys, 'stderr'), self.assertRaises(SystemExit):
                run.parse_args()
        with patch.object(sys, 'argv', base + ['--memory-lifecycle-reference-probe']):
            self.assertTrue(run.parse_args().memory_sdk_native_pointer_observer)

    def test_graphics_observer_requires_explicit_diagnostics_and_echo(self):
        with patch.object(run, 'command') as cmd, self.assertRaises(ValueError):
            run.run_profile_workload('adb', 's', 'r', Path('unused'), 'profile-canvas-performance',
                focused=True, focused_kind='memory', memory_ink_graphics_retirement=True)
        cmd.assert_not_called()
        passed, _, events, calls = self.invoke('phase41c-lifecycle', lambda d: d.update(
            lifecycleDiagnosticMode='full', lifecycleReferenceDiagnostics=True,
            inkGraphicsRetirementDiagnostics=True), diagnostics=True, graphics_retirement=True)
        self.assertFalse(passed)
        self.assertTrue(any('inkGraphicsRetirementDiagnostics' in c for c in calls))
        self.assertTrue(next(e for e in events if e['event'] == 'memory-analysis')['inkGraphicsRetirementDiagnostics'])
        passed, analysis, _, _ = self.invoke('phase41c-lifecycle', lambda d: d.update(inkGraphicsRetirementDiagnostics=True))
        self.assertFalse(passed)
        self.assertIn('retrieved identity mismatch', analysis['reasons'])
        with patch.object(sys, 'argv', ['run.py', '--memory-ink-graphics-retirement']), \
                patch.object(sys, 'stderr'), self.assertRaises(SystemExit):
            run.parse_args()

    def test_closed_settle_requires_memory_only_without_other_interventions(self):
        for kwargs in ({}, {"lifecycle_reference_diagnostics": True},
                       {"lifecycle_reference_diagnostics": True, "memory_diagnostic_mode": "memory-only",
                        "memory_calibration": "standard"},
                       {"lifecycle_reference_diagnostics": True, "memory_diagnostic_mode": "memory-only",
                        "memory_ink_graphics_retirement": True}):
            with patch.object(run, "command") as cmd, self.assertRaises(ValueError):
                run.run_profile_workload("adb", "s", "r", Path("unused"), "profile-canvas-performance",
                    focused=True, focused_kind="memory", memory_closed_settle=True, **kwargs)
            cmd.assert_not_called()
        base = ["run.py", "--suite", "profile-canvas-performance", "--canvas-focused", "--canvas-focused-kind",
                "memory", "--memory-closed-settle", "--memory-lifecycle-reference-probe"]
        for extra in ([], ["--memory-diagnostic-mode", "full"],
                      ["--memory-diagnostic-mode", "memory-only", "--memory-calibration", "standard"],
                      ["--memory-diagnostic-mode", "memory-only", "--memory-ink-graphics-retirement"]):
            with patch.object(sys, "argv", base + extra), patch.object(sys, "stderr"), self.assertRaises(SystemExit):
                run.parse_args()
        with patch.object(sys, "argv", base + ["--memory-diagnostic-mode", "memory-only"]):
            self.assertTrue(run.parse_args().memory_closed_settle)

    def test_closed_settle_dumps_once_per_ready_cycle_and_is_never_acceptance(self):
        def echo(d):
            d.update(lifecycleDiagnosticMode="memory-only", lifecycleReferenceDiagnostics=True,
                     lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False,
                     closedSettleDiagnostics=True)
        ready = [{"runId": "r", "step": "profile-canvas-performance", "iteration": 1,
                  "event": "memory-closed-settle-dump-ready", "cycle": cycle, "processId": 4242,
                  "readyAtNanos": 1, "holdEndsAtNanos": 2} for cycle in (0, 0, 25)]
        passed, _, events, calls = self.invoke("phase41c-lifecycle", echo, diagnostics=True,
            diagnostic_mode="memory-only", closed_settle=True, extra_events=ready)
        self.assertFalse(passed)
        self.assertTrue(any("closedSettleDiagnostics" in c for c in calls))
        self.assertEqual(2, sum(1 for c in calls if c[-4:] == ("dumpsys", "meminfo", "--local", "4242")))
        self.assertEqual(2, sum(1 for c in calls if c[-2:] == ("gfxinfo", run.APP_PACKAGE)))
        dumps = [e for e in events if e["event"] == "memory-closed-settle-host-dump"]
        self.assertEqual([0, 25], [e["cycle"] for e in dumps])
        self.assertTrue(all(len(d["sha256"]) == 64 for e in dumps for d in e["dumps"]))
        analysis_event = next(e for e in events if e["event"] == "memory-analysis")
        self.assertTrue(analysis_event["closedSettleDiagnostics"])
        self.assertFalse(analysis_event["acceptanceEligible"])
        passed, analysis, _, calls = self.invoke("phase41c-lifecycle", lambda d: d.update(closedSettleDiagnostics=True))
        self.assertFalse(passed)
        self.assertIn("retrieved identity mismatch", analysis["reasons"])
        self.assertFalse(any("dumpsys" in c for c in calls))

    def test_closed_settle_dump_records_timeout_and_rejects_malformed_ready(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertIn("error", run.dump_closed_settle("adb", "s", {"cycle": 1, "processId": "x"}, Path(tmp), "pkg"))
            with patch.object(run, "command", side_effect=subprocess.TimeoutExpired("adb", 6)):
                result = run.dump_closed_settle("adb", "s", {"cycle": 1, "processId": 7}, Path(tmp), "pkg")
        self.assertEqual(["timeout", "timeout"], [d["error"] for d in result["dumps"]])

    def test_screen_vector_arm_is_explicit_echoed_and_never_acceptance(self):
        for kwargs in ({"screen_vector_arm": "path"}, {"screen_vector_arm": "bogus", "focused": True, "focused_kind": "memory"},
                       {"screen_vector_arm": "path", "focused": True, "focused_kind": "joint"}):
            with patch.object(run, "command") as cmd, self.assertRaises(ValueError):
                run.run_profile_workload("adb", "s", "r", Path("unused"), "profile-canvas-performance", **kwargs)
            cmd.assert_not_called()
        with patch.object(sys, "argv", ["run.py", "--suite", "profile-canvas-performance", "--screen-vector-arm", "path"]), \
                patch.object(sys, "stderr"), self.assertRaises(SystemExit):
            run.parse_args()
        with patch.object(sys, "argv", ["run.py", "--suite", "profile-canvas-performance", "--canvas-focused",
                                        "--canvas-focused-kind", "edit-cost", "--screen-vector-arm", "path"]):
            self.assertEqual("path", run.parse_args().screen_vector_arm)
        echo = {"runId": "r", "step": "profile-canvas-performance", "iteration": 1,
                "event": "screen-vector-policy", "forcePathRendering": True}
        passed, analysis, _, calls = self.invoke("phase41c-lifecycle", lambda d: d.update(screenVectorForcePathRendering=True),
                                                 screen_vector_arm="path", extra_events=[echo])
        self.assertFalse(passed)
        self.assertTrue(any("screenVectorForcePath" in c and "true" in c for c in calls))
        self.assertTrue(analysis["assessments"]["phase41cLifecycle"]["evidenceInsufficient"])
        # Default arm echoes false and stays byte-for-byte on the default renderer path.
        passed, _, _, calls = self.invoke("phase41c-lifecycle", screen_vector_arm="default",
                                          extra_events=[dict(echo, forcePathRendering=False)])
        self.assertTrue(passed)
        self.assertTrue(any("screenVectorForcePath" in c and "false" in c for c in calls))
        # Missing app echo or a raw header that disagrees with the arm is rejected.
        self.assertFalse(self.invoke("phase41c-lifecycle", screen_vector_arm="default")[0])
        passed, analysis, _, _ = self.invoke("phase41c-lifecycle", lambda d: d.update(screenVectorForcePathRendering=True),
                                             screen_vector_arm="default", extra_events=[dict(echo, forcePathRendering=False)])
        self.assertIn("retrieved identity mismatch", analysis["reasons"])

    def test_default_joint_result_still_fails_absolute_budget(self):
        self.assertFalse(self.invoke("joint")[0])

    def test_weak_reference_diagnostic_never_accepted_and_mode_echo_required(self):
        passed, analysis, events, calls = self.invoke("phase41c-lifecycle",
            lambda d: d.update(lifecycleReferenceDiagnostics=True, lifecycleDiagnosticMode="full",
                               lifecycleWeakReferenceDiagnostics=True, artGcProgressDiagnostics=True), diagnostics=True)
        self.assertFalse(passed)
        self.assertFalse(analysis["assessments"]["phase41cLifecycle"]["passed"])
        self.assertTrue(any("lifecycleReferenceDiagnostics" in call for call in calls))
        self.assertTrue(next(e for e in events if e["event"] == "memory-analysis")["lifecycleReferenceDiagnostics"])
        self.assertIn("diagnostic", " ".join(analysis["reasons"]))
        self.assertFalse(self.invoke("phase41c-lifecycle", diagnostics=True)[0])
        self.assertFalse(self.invoke("phase41c-lifecycle", lambda d: d.update(lifecycleReferenceDiagnostics=True))[0])

    def test_diagnostic_rejected_outside_memory(self):
        with patch.object(run, "command") as command:
            with self.assertRaises(ValueError):
                run.run_profile_workload("adb", "device", "r", Path("unused"),
                    "profile-canvas-performance", lifecycle_reference_diagnostics=True)
            command.assert_not_called()
        with patch.object(sys, "argv", ["run.py", "--suite", "render-memory", "--memory-lifecycle-reference-probe"]), \
                patch.object(sys, "stderr"), self.assertRaises(SystemExit):
            run.parse_args()

    def test_lifecycle_cannot_hide_identity_missing_cycles_retrieval_or_action_failure(self):
        for mutate in (lambda d: d.update(runId="wrong"), lambda d: d.update(completedCycles=1),
                       lambda d: d.pop("acceptanceRevision")):
            self.assertFalse(self.invoke("phase41c-lifecycle", mutate)[0])
        self.assertFalse(self.invoke("phase41c-lifecycle", retrieval_code=1)[0])
        self.assertFalse(self.invoke("phase41c-lifecycle", terminal="profile-canvas-performance-failed")[0])

    def test_revised_scope_rejected_outside_memory_before_commands(self):
        with patch.object(run, "command") as command:
            with self.assertRaises(ValueError):
                run.run_profile_workload("adb", "device", "r", Path("unused"),
                    "profile-canvas-performance", focused=True, memory_acceptance="phase41c-lifecycle")
            command.assert_not_called()

    def test_cli_scope_is_explicit_and_rejected_for_unrelated_suites(self):
        with patch.object(sys, "argv", ["run.py", "--serial", "device", "--suite", "profile-canvas-performance",
                "--canvas-focused", "--canvas-focused-kind", "memory", "--memory-acceptance", "phase41c-lifecycle"]):
            self.assertEqual("phase41c-lifecycle", run.parse_args().memory_acceptance)
        with patch.object(sys, "argv", ["run.py", "--serial", "device", "--suite", "render-memory",
                "--memory-acceptance", "phase41c-lifecycle"]), patch.object(sys, "stderr"):
            with self.assertRaises(SystemExit):
                run.parse_args()


if __name__ == "__main__":
    unittest.main()
