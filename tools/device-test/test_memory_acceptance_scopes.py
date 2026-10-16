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

    def invoke(self, scope, mutate=lambda d: None, retrieval_code=0, terminal="measurement-focused-complete", diagnostics=False, sdk_observer=False, graphics_retirement=False, memory_calibration="none", diagnostic_mode="full"):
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
            output = gzip.compress(json.dumps(d).encode()) if "gzip" in args else json.dumps(event) if "logcat" in args else json.dumps(d) if "cat" in args else "OK"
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
                            memory_ink_graphics_retirement=graphics_retirement)
            analysis = json.loads((Path(tmp)/"phase41c-memory-1.analysis.json").read_text())
            events = [json.loads(line) for line in output.with_name("profile-canvas-performance.jsonl").read_text().splitlines()]
        return passed, analysis, events, calls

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
